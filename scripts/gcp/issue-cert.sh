#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh gcp

usage(){
  echo "Usage: ${BASH_SOURCE[0]} [--check] [--stack <stack-id>] [acme]"
  echo "With --stack, which is that of the project stack in the home of one, only the domain names that the stack serves, and, as aws-issue-cert, only those whose cert is not cached already."
  echo "Without --stack, the stack is that of AFON_STACK, if set."
  echo "With --check, issues nothing: reports whether the cert of each domain name is cached in Secret Manager, and succeeds only if all are."
  echo "A stack restores the cert from there, rather than asking Let's Encrypt anew on each deploy, which allows only 5 certs a week of"
  echo "the same names."
  echo "Issue and stores in GCP Secret Manager the cert of each domain name that is configured, ie not blank, of"
  echo "GCP_POLARIS_DOMAIN_NAME, GCP_JUPYTER_DOMAIN_NAME (and auth.<jupyter> for Pomerium) and OIDC_DOMAIN_NAME."
  echo "The supported issuers are:"
  echo " - acme via Let's Encrypt (free - default)"
}

CHECK=false
STACK=""
ISSUER=""
while [ $# -gt 0 ]; do
  case "$1" in
    --check) CHECK=true ;;
    --stack)
      if [ -z "${2:-}" ]; then usage; exit 1; fi
      STACK="$2"
      shift ;;
    *) ISSUER="$1" ;;
  esac
  shift
done
ISSUER="${ISSUER:-acme}"
# afon-cli.sh takes --stack for itself, and hands it on as AFON_STACK: the stack, unless one is given
if [ -z "$STACK" ] && [ -n "${AFON_STACK:-}" ]; then
  STACK="$AFON_STACK"
fi

: "${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"
ACME_HOME="${ACME_HOME:-$AFON_HOME/acme}"
# The release of acme.sh fetched, rather than its master branch, which can be broken at any commit
ACME_VERSION="${ACME_VERSION:-3.1.6}"

# The domain names to issue the certs of, those configured, without duplicates
DOMAIN_NAMES=""
add_domain() {
  local domain="$1"
  case " $DOMAIN_NAMES " in
    *" $domain "*) ;;
    *) DOMAIN_NAMES="$DOMAIN_NAMES $domain" ;;
  esac
}
source $AFON_ROOT/scripts/dns/zones-source.sh
# in the home of a project stack, those of its stack, whether or not it is given
STACK="${STACK:-$(dns_project_stack)}"
if [ -n "$STACK" ]; then
  # only those that the stack serves
  echo "- Using the domains of the stack $STACK"
  dns_set_stack_cert_names gcp "$STACK" || exit 1
  for ENTRY in $DNS_CERT_NAMES; do
    add_domain "${ENTRY%%|*}"
  done
else
  for DOMAIN_PROPERTY in GCP_POLARIS_DOMAIN_NAME GCP_JUPYTER_DOMAIN_NAME OIDC_DOMAIN_NAME; do
    DOMAIN_NAME="${!DOMAIN_PROPERTY:-}"
    if [ -z "$DOMAIN_NAME" ]; then
      echo "- $DOMAIN_PROPERTY is not set, skipping its cert"
    else
      add_domain "$DOMAIN_NAME"
      if [ "$DOMAIN_PROPERTY" = "GCP_JUPYTER_DOMAIN_NAME" ]; then
        add_domain "auth.$DOMAIN_NAME"
      fi
    fi
  done
fi
# is_cached <domain name>: whether its cert is in Secret Manager, under the secret names the restore step of the stack reads
is_cached() {
  local KEBAB="${1//./-}"
  gcloud secrets describe "${KEBAB}-tls-crt" --project="$GCP_PROJECT_ID" > /dev/null 2>&1 \
    && gcloud secrets describe "${KEBAB}-tls-key" --project="$GCP_PROJECT_ID" > /dev/null 2>&1
}

# Reports whether the cert of each domain name is cached in Secret Manager, under the secret names the restore step of the stack reads.
# Succeeds if all are, or if the secrets are not enabled, GCP_SECRETS_ENABLED, as then the certs are not cached by design.
check_cached_certs() {
  local DOMAIN KEBAB MISSING=0
  if [ "${GCP_SECRETS_ENABLED:-}" != "true" ]; then
    echo "- GCP_SECRETS_ENABLED is not true: the certs are not cached, each deploy asks Let's Encrypt for them"
    return 0
  fi
  for DOMAIN in $DOMAIN_NAMES; do
    KEBAB="${DOMAIN//./-}"
    if is_cached "$DOMAIN"; then
      echo "- $DOMAIN: cert cached in Secret Manager of $GCP_PROJECT_ID (${KEBAB}-tls-crt)"
    else
      echo "- $DOMAIN: cert NOT cached in Secret Manager of $GCP_PROJECT_ID"
      MISSING=1
    fi
  done
  if [ $MISSING -ne 0 ]; then
    echo "- Issue and cache the missing certs with: gcp-issue-cert acme  (Let's Encrypt allows 5 certs a week of the same names)"
  fi
  return $MISSING
}

require_domain_names() {
  if [ -z "$DOMAIN_NAMES" ]; then
    echo "- No domain name is configured, nothing to issue: set them in afon-gcp.properties before caching a cert"
    exit 1
  fi
}

# Fetches the acme.sh script directly rather than running its install.sh - we invoke it
# by explicit path with --config-home every time, so install.sh's cron job and shell
# profile setup (and its own argument parsing, which chokes on --home in some versions)
# aren't needed.
install_acme() {
  if [ ! -x "$ACME_HOME/acme.sh" ]; then
    echo "- Fetching acme.sh to $ACME_HOME"
    mkdir -p "$ACME_HOME"
    FETCH_DIR="$(mktemp -d)"
    curl -sfL "https://github.com/acmesh-official/acme.sh/archive/refs/tags/$ACME_VERSION.tar.gz" | tar xz -C "$FETCH_DIR" || exit 1
    cp -R "$FETCH_DIR/acme.sh-$ACME_VERSION/." "$ACME_HOME/" || exit 1
    chmod +x "$ACME_HOME/acme.sh"
    rm -rf "$FETCH_DIR"
  fi
}

# Issues (or renews, idempotently) the domain's cert directly against Let's Encrypt via DNS01.
# Free, but subject to letsencrypt's 90-day validity and usage rate limits.
# acme.sh's dns_gcloud hook uses the active gcloud account (and CLOUDSDK_CORE_PROJECT) to
# create/delete the _acme-challenge TXT record in the project's Cloud DNS zone, so that
# account needs the DNS Administrator role on it.
issue_via_acme() {
  install_acme

  export CLOUDSDK_CORE_PROJECT=$GCP_PROJECT_ID

  for DOMAIN_NAME in $DOMAIN_NAMES; do
    if [ -n "$STACK" ] && is_cached "$DOMAIN_NAME"; then
      echo "- $DOMAIN_NAME: cert cached already"
      continue
    fi
    echo "- Requesting/renewing $DOMAIN_NAME via Let's Encrypt (DNS-01)"
    # The CLI runs scripts under set -e, so capture the exit code without aborting on it
    ACME_EXIT=0
    "$ACME_HOME/acme.sh" --config-home "$ACME_HOME" --issue --dns dns_gcloud \
      -d "$DOMAIN_NAME" \
      --keylength 2048 \
      --server letsencrypt \
      --accountemail "admin@$DOMAIN_NAME" || ACME_EXIT=$?
    # acme.sh exits 2 for "not yet due for renewal" - not an error, the cached cert is
    # still valid and gets re-pushed below unchanged.
    if [ $ACME_EXIT -ne 0 ] && [ $ACME_EXIT -ne 2 ]; then
      echo "- acme.sh issue failed for $DOMAIN_NAME (exit $ACME_EXIT)"
      exit 1
    fi

    CERT_DIR="$ACME_HOME/$DOMAIN_NAME"
    # AFON_ROOT and AFON_HOME are plain shell variables in the CLI, so pass them explicitly to the child script
    AFON_ROOT="$AFON_ROOT" AFON_HOME="$AFON_HOME" "$AFON_ROOT/scripts/gcp/secrets.sh" store "$CERT_DIR/fullchain.cer" "$CERT_DIR/$DOMAIN_NAME.key" "$DOMAIN_NAME" || exit 1
  done
}

require_domain_names

if [ "$CHECK" == "true" ]; then
  if check_cached_certs; then exit 0; else exit 1; fi
fi

if [ -n "$STACK" ] && [ "${GCP_SECRETS_ENABLED:-}" != "true" ]; then
  echo "- GCP_SECRETS_ENABLED is not true: the certs are not cached, each deploy asks Let's Encrypt for them"
  exit 0
fi

case "$ISSUER" in
  acme)
    issue_via_acme
    ;;

  *)
    usage
    exit 1
    ;;
esac
