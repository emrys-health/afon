#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh aws

usage(){
  echo "Usage: ${BASH_SOURCE[0]} [all|keycloak|jupyter|jupyter-auth|polaris|--stack <stack id>] [--force|--check]"
  echo "Requests a new ACM certificate (DNS validation) for the given stack's domain,"
  echo "creates the validation CNAME in the Route53 hosted zone named after the domain"
  echo "(or the Jupyter hosted zone for jupyter-auth / auth.<jupyter>),"
  echo "and waits for ACM to issue it. The domains come from afon.properties/afon-aws.properties,"
  echo "same as the CDK stacks themselves use. Defaults to 'all'."
  echo ""
  echo "With --stack, issues the certificate of each domain name that the stack serves from its cluster, as dns-create-zones makes"
  echo "their zones, which is what a project's up does, after it delegates them."
  echo "With neither --stack nor a name, the stack is that of AFON_STACK, if set."
  echo ""
  echo "A domain that already has an ISSUED certificate is skipped, so that this is safe to repeat, unless --force"
  echo "requests a new one. ACM renews the certificates in use by itself, as long as their validation record stays."
  echo ""
  echo "With --check, requests nothing: reports whether each domain has an ISSUED certificate, and succeeds only if all do."
  echo ""
  echo "Nothing needs to be configured with the result: the stacks look up the latest issued"
  echo "certificate of their domain in ACM, and its hosted zone in Route53, when they are deployed."
}

NAME=""
STACK=""
FORCE=false
CHECK=false
while [ $# -gt 0 ]; do
  case "$1" in
    --force) FORCE=true ;;
    --check) CHECK=true ;;
    --stack)
      if [ -z "${2:-}" ]; then usage; exit 1; fi
      STACK="$2"
      shift ;;
    *)       NAME="$1" ;;
  esac
  shift
done
# afon-cli.sh takes --stack for itself, and hands it on as AFON_STACK: the stack, unless one or a certificate is given
if [ -z "$STACK$NAME" ] && [ -n "${AFON_STACK:-}" ]; then
  STACK="$AFON_STACK"
fi
NAME="${NAME:-all}"

# Issues one certificate: request, wait for the validation record, upsert its CNAME, then
# block until ACM reports it issued. Exits (returning to the caller) rather than aborting the
# whole script on failure, so 'all' can keep going and report the other domains' results too.
issue_cert() {
  local domain="$1" name="$2" zone="${3:-$1}"

  if [ -z "$domain" ]; then
    echo "- Domain name for $name is blank - check afon.properties/afon-aws.properties"
    return 1
  fi

  # The hosted zone is the one named after the domain (or the parent zone, e.g. jupyter for auth.<jupyter>)
  local dns_zone
  dns_zone=$(aws route53 list-hosted-zones-by-name --dns-name "$zone" --max-items 1 \
    --query "HostedZones[?Name=='$zone.'].Id | [0]" --output text) || return 1
  if [ -z "$dns_zone" ] || [ "$dns_zone" = "None" ]; then
    echo "- No Route53 hosted zone named $zone for $name - create it first, see docs/dns_config.md"
    return 1
  fi

  # Skipped if the domain has an issued certificate, as the stacks look up the latest one: another would only replace it
  if ! $FORCE; then
    local existing
    existing=$(aws acm list-certificates --certificate-statuses ISSUED --region "$AWS_REGION" \
      --query "CertificateSummaryList[?DomainName=='$domain'].CertificateArn | [0]" --output text) || return 1
    if [ -n "$existing" ] && [ "$existing" != "None" ]; then
      echo "- $name certificate for $domain already issued: $existing, skipping (--force requests a new one)"
      return 0
    fi
  fi

  echo "- Requesting ACM certificate for $domain (DNS validation) in $AWS_REGION"
  local cert_arn
  cert_arn=$(aws acm request-certificate \
    --domain-name "$domain" \
    --validation-method DNS \
    --region "$AWS_REGION" \
    --query CertificateArn --output text) || return 1
  echo "- Requested $cert_arn"

  # ACM populates the validation record's details asynchronously after request-certificate
  # returns, typically within a few seconds - poll rather than assuming it's there immediately.
  echo "- Waiting for the validation record details..."
  local record_name=""
  for i in $(seq 1 12); do
    record_name=$(aws acm describe-certificate --certificate-arn "$cert_arn" --region "$AWS_REGION" \
      --query 'Certificate.DomainValidationOptions[0].ResourceRecord.Name' --output text 2>/dev/null)
    [ -n "$record_name" ] && [ "$record_name" != "None" ] && break
    sleep 5
  done
  if [ -z "$record_name" ] || [ "$record_name" = "None" ]; then
    echo "- Validation record details did not appear in time for $cert_arn"
    return 1
  fi
  local record_value
  record_value=$(aws acm describe-certificate --certificate-arn "$cert_arn" --region "$AWS_REGION" \
    --query 'Certificate.DomainValidationOptions[0].ResourceRecord.Value' --output text)

  echo "- Creating validation CNAME $record_name in zone $dns_zone"
  aws route53 change-resource-record-sets --hosted-zone-id "$dns_zone" --change-batch "{
    \"Changes\": [{
      \"Action\": \"UPSERT\",
      \"ResourceRecordSet\": {
        \"Name\": \"$record_name\",
        \"Type\": \"CNAME\",
        \"TTL\": 300,
        \"ResourceRecords\": [{\"Value\": \"$record_value\"}]
      }
    }]
  }" || return 1

  # This is what timed out last time - the CNAME above was never created (or never propagated)
  # before ACM gave up. The wait below is what surfaces that early instead of leaving a
  # VALIDATION_TIMED_OUT (terminal - needs a fresh request-certificate) cert wired into config.
  echo "- Waiting for $domain to validate and the certificate to be issued (can take a few minutes)..."
  if ! aws acm wait certificate-validated --certificate-arn "$cert_arn" --region "$AWS_REGION"; then
    echo "- Certificate did not validate in time. Check DNS propagation of $record_name, then either"
    echo "  re-run this script (a fresh request; the old one may still validate on its own) or inspect:"
    echo "    aws acm describe-certificate --certificate-arn $cert_arn --region $AWS_REGION"
    return 1
  fi

  echo "- $name certificate issued: $cert_arn"
  RESULTS+=("$name=$cert_arn")
}

# Reports whether the domain has an ISSUED certificate in ACM, as the stacks look it up when they are deployed.
check_cert() {
  local domain="$1" name="$2" existing
  existing=$(aws acm list-certificates --certificate-statuses ISSUED --region "$AWS_REGION" \
    --query "CertificateSummaryList[?DomainName=='$domain'].CertificateArn | [0]" --output text) || return 1
  if [ -n "$existing" ] && [ "$existing" != "None" ]; then
    # the id of the certificate, ie the last part of its ARN, as the ARN has the account id in it
    echo "- $name: $domain has a Route53 issued cert (${existing##*/})"
  else
    echo "- $name: $domain has NO Route53 issued cert: issue it with aws-issue-cert $name"
    return 1
  fi
}

RESULTS=()
FAILED=()

# The certificates that the stack serves, once each (including auth.<Jupyter> in the Jupyter zone): the certificates are those of the stack, not of the env
if [ -n "$STACK" ]; then
  echo "- Using the domains of the stack $STACK"
  source $AFON_ROOT/scripts/dns/zones-source.sh
  dns_set_stack_cert_names aws "$STACK" || exit 1
  MISSING=()
  for ENTRY in $DNS_CERT_NAMES; do
    DOMAIN="${ENTRY%%|*}"
    ZONE="${ENTRY##*|}"
    if [ "$CHECK" == "true" ]; then
      check_cert "$DOMAIN" "$DOMAIN" || MISSING+=("$DOMAIN")
    else
      issue_cert "$DOMAIN" "$DOMAIN" "$ZONE" || FAILED+=("$DOMAIN")
    fi
  done
  if [ ${#MISSING[@]} -gt 0 ]; then exit 1; fi
  if [ ${#RESULTS[@]} -gt 0 ]; then
    echo ""
    echo "Issued:"
    for result in "${RESULTS[@]}"; do
      echo "  $result"
    done
  fi
  if [ ${#FAILED[@]} -gt 0 ]; then
    echo "Failed: ${FAILED[*]}"
    exit 1
  fi
  exit 0
fi

if [ "$CHECK" == "true" ]; then
  MISSING=()
  case "$NAME" in
    all|keycloak) check_cert "$OIDC_DOMAIN_NAME" keycloak || MISSING+=(keycloak) ;;
  esac
  case "$NAME" in
    all|jupyter) check_cert "$AWS_JUPYTER_DOMAIN_NAME" jupyter || MISSING+=(jupyter) ;;
  esac
  case "$NAME" in
    all|jupyter-auth) check_cert "${AWS_JUPYTER_DOMAIN_NAME:+auth.$AWS_JUPYTER_DOMAIN_NAME}" jupyter-auth || MISSING+=(jupyter-auth) ;;
  esac
  case "$NAME" in
    all|polaris) check_cert "$AWS_POLARIS_DOMAIN_NAME" polaris || MISSING+=(polaris) ;;
  esac
  if [ ${#MISSING[@]} -gt 0 ]; then exit 1; else exit 0; fi
fi

case "$NAME" in
  all)
    issue_cert "$OIDC_DOMAIN_NAME" "keycloak" || FAILED+=("keycloak")
    issue_cert "$AWS_JUPYTER_DOMAIN_NAME" "jupyter" || FAILED+=("jupyter")
    issue_cert "${AWS_JUPYTER_DOMAIN_NAME:+auth.$AWS_JUPYTER_DOMAIN_NAME}" "jupyter-auth" "$AWS_JUPYTER_DOMAIN_NAME" || FAILED+=("jupyter-auth")
    issue_cert "$AWS_POLARIS_DOMAIN_NAME" "polaris" || FAILED+=("polaris")
    ;;
  keycloak)     issue_cert "$OIDC_DOMAIN_NAME" "keycloak" || FAILED+=("keycloak") ;;
  jupyter)      issue_cert "$AWS_JUPYTER_DOMAIN_NAME" "jupyter" || FAILED+=("jupyter") ;;
  jupyter-auth) issue_cert "${AWS_JUPYTER_DOMAIN_NAME:+auth.$AWS_JUPYTER_DOMAIN_NAME}" "jupyter-auth" "$AWS_JUPYTER_DOMAIN_NAME" || FAILED+=("jupyter-auth") ;;
  polaris)      issue_cert "$AWS_POLARIS_DOMAIN_NAME" "polaris" || FAILED+=("polaris") ;;
  *) usage; exit 1 ;;
esac

echo ""
if [ ${#RESULTS[@]} -gt 0 ]; then
  echo "Issued:"
  for result in "${RESULTS[@]}"; do
    echo "  $result"
  done
fi
if [ ${#FAILED[@]} -gt 0 ]; then
  echo "Failed: ${FAILED[*]}"
  exit 1
fi
