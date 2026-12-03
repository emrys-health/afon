#!/usr/bin/env bash
# Sets up a config env for the CI tests workflows (the smoke tests and acceptance-tests-container) on a cloud, in one go: the steps of the section
# Env setup of docs/github_workflows.md, for each cloud given, after checking that the login of each is done, so that nothing is changed if one is not.
#
# github-env-setup {aws|azure|gcp|all} [--tag <tag>] [--push-config] [--repo <owner/repo>] [--dry-run]
#
# The config env is the global one of afon-cli.sh and afon.sh (--env or --config-env, which also switch the config to it), eg
#   afon-cli.sh --env emrys3 github-env-setup aws
# Before it changes anything, it checks that gh, jq and the tools of each cloud are there, and that gh and the cloud are logged in, and it says
# what it is logged in to: the cloud must be a TESTING account, never a production one.  Then, for each cloud:
#   1. github-cloud-identity create: the identity that the jobs log in as, and its trust, for the environment ci-tests-<cloud>
#   2. github-cloud-env create: the environment ci-tests-<cloud> and its variables and secrets
#   3. the snapshot of the env in the vault of the cloud, tagged --tag (current by default): pushed, with config-vault, only if there is none,
#      or always with --push-config
# and, once, for the repo: the repository variables CI_TESTS_CONFIG_ENV, the env, and CI_TESTS_CONFIG_TAG, the tag, that the workflows read.
# It stops at the first step that fails, saying what was done, and it can be repeated, as every step is idempotent.
#
# On AWS and GCP, step 1 replaces the subject of the trust, so the environment that it was trusted for before stops logging in at once: it
# says so before it starts.  It does not ask, as every step is idempotent; --dry-run reports what the steps would write, and writes nothing.
#
# The vault, the project and the account of each cloud are those of the config of the env, as for the steps themselves.
# The repo is --repo, else env variable GH_REPO, else emrys-health/afon.  See docs/github_workflows.md, section Env setup.
set -euo pipefail

DEFAULT_REPO="emrys-health/afon"

usage(){
  echo "Usage: ${BASH_SOURCE[0]} {aws|azure|gcp|all} [--tag <tag>] [--push-config] [--repo <owner/repo>] [--dry-run]"
  echo "config env: the global --env or --config-env of afon-cli.sh and afon.sh, which the config is switched to, eg"
  echo "            afon-cli.sh --env emrys3 github-env-setup aws"
  echo "tag:        the tag of the snapshot of the config in the vault, and the value of the variable CI_TESTS_CONFIG_TAG.  Defaults to current."
  echo "push-config: pushes the config to the vault of each cloud even if it has a snapshot with the tag, which replaces it."
  echo "            Without it, the snapshot is pushed only if there is none."
  echo "repo:       the target repo.  Defaults to env variable GH_REPO, if set, else to $DEFAULT_REPO."
  echo "dry-run:    reports what would be done, without writing anything to the clouds or to GitHub."
  echo "See docs/github_workflows.md, section Env setup."
}

die(){
  echo "$1" >&2
  exit 1
}

# Runs the command, or says it would, with --dry-run.
write(){
  if [ "$SETUP_DRY_RUN" == "true" ]; then
    echo "would run: $*"
  else
    "$@"
  fi
}

# The first of: the global env of afon-cli.sh and afon.sh, else the env that the config symlink is on.
config_env(){
  local ENV_NAME="${CONFIG_ENV:-}"
  if [ -z "$ENV_NAME" ] && [ -L "${AFON_HOME:-$HOME/.afon}/config" ]; then
    ENV_NAME="$(basename "$(readlink "${AFON_HOME:-$HOME/.afon}/config")")"
    ENV_NAME="${ENV_NAME#config-}"
  fi
  [[ "$ENV_NAME" =~ ^[A-Za-z0-9_.-]+$ ]] || die "No config env: give the global --env or --config-env, eg afon-cli.sh --env emrys3 github-env-setup aws"
  echo "$ENV_NAME"
}

need(){
  command -v "$1" > /dev/null 2>&1 || die "Requires $1 on the PATH"
}

# Checks the login of the cloud, and says what it is of.  Nothing is changed before all the logins are checked.
check_login(){
  local WHO
  case "$1" in
    aws)
      need aws
      WHO="$(aws sts get-caller-identity --query Account --output text 2> /dev/null)" \
        || die "aws is not logged in: no usable credentials.  Run aws-login"
      echo "aws:    logged in to the account $WHO" ;;
    azure)
      need az
      WHO="$(az account show --query '[name, id]' -o tsv 2> /dev/null | tr '\t' ' ')" && [ -n "$WHO" ] \
        || die "azure is not logged in.  Run azure-login"
      echo "azure:  logged in to the subscription $WHO" ;;
    gcp)
      need gcloud
      WHO="$(gcloud auth list --filter=status:ACTIVE --format='value(account)' 2> /dev/null | head -1)"
      [ -n "$WHO" ] || die "gcp is not logged in.  Run gcp-login"
      echo "gcp:    logged in as $WHO, project $(gcloud config get-value project 2> /dev/null || true)" ;;
  esac
}

# Runs a script of the dir github, with the arguments, as it is run by afon-cli.sh, in a subshell, as it stops with exit.
run_github_script(){
  local SCRIPT="$1"
  shift
  ( source "$AFON_ROOT/scripts/github/$SCRIPT.sh" "$@" )
}

# The snapshot of the env in the vault of the cloud, if there is none with the tag, or --push-config.
vault_snapshot(){
  local CLOUD_NAME="$1" LISTED
  if [ "$SETUP_PUSH_CONFIG" != "true" ]; then
    LISTED="$( ( CLOUD="$CLOUD_NAME"; source "$AFON_ROOT/scripts/config/vault.sh" list ) 2>&1 )" \
      || die "Cannot list the snapshots of the vault of $CLOUD_NAME: $LISTED"
    if grep -Eq "[[:space:]]tag ${SETUP_TAG}([[:space:]]|\$)" <<< "$LISTED"; then
      echo "The vault of $CLOUD_NAME has a snapshot of $SETUP_ENV tagged $SETUP_TAG: left as it is (--push-config replaces it)"
      return 0
    fi
    echo "The vault of $CLOUD_NAME has no snapshot of $SETUP_ENV tagged $SETUP_TAG: pushing the config"
  fi
  ( CLOUD="$CLOUD_NAME"; source "$AFON_ROOT/scripts/config/vault.sh" push "$SETUP_TAG" ${SETUP_DRY_ARGS[@]+"${SETUP_DRY_ARGS[@]}"} )
}

SETUP_TARGET=
SETUP_TAG=current
SETUP_PUSH_CONFIG=false
SETUP_REPO=
SETUP_DRY_RUN=false
SETUP_DRY_ARGS=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    aws|azure|gcp|all) [ -z "$SETUP_TARGET" ] || die "One cloud only: $SETUP_TARGET, and $1"; SETUP_TARGET="$1"; shift ;;
    --push-config) SETUP_PUSH_CONFIG=true; shift ;;
    --dry-run) SETUP_DRY_RUN=true; SETUP_DRY_ARGS=(--dry-run); shift ;;
    -h|--help) usage; exit 0 ;;
    --tag|--repo)
      [ $# -ge 2 ] || die "Option $1 requires a value"
      if [ "$1" == "--tag" ]; then SETUP_TAG="$2"; else SETUP_REPO="$2"; fi
      shift 2 ;;
    --) shift ;;
    *) usage >&2; die "Unknown option or cloud $1" ;;
  esac
done

# The cloud is the first argument, or the global one (--cloud, AFON_CLOUD) of afon-cli.sh and afon.sh.
[ -n "$SETUP_TARGET" ] || SETUP_TARGET="$(echo "${CLOUD:-}" | tr '[:upper:]' '[:lower:]')"
case "$SETUP_TARGET" in
  aws|azure|gcp|all) ;;
  *) usage >&2; die "Give the cloud: aws, azure, gcp or all" ;;
esac
if [ "$SETUP_TARGET" == "all" ]; then
  SETUP_CLOUDS=(aws azure gcp)
else
  SETUP_CLOUDS=("$SETUP_TARGET")
fi
[[ "$SETUP_TAG" =~ ^[A-Za-z0-9_.-]+$ ]] || die "Invalid tag $SETUP_TAG"
[ -n "$SETUP_REPO" ] || SETUP_REPO="${GH_REPO:-$DEFAULT_REPO}"
[[ "$SETUP_REPO" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || die "Invalid repo $SETUP_REPO: expected <owner>/<repo>"
SETUP_ENV="$(config_env)"
SETUP_NOTE=""
[ "$SETUP_DRY_RUN" != "true" ] || SETUP_NOTE=" (dry run: nothing is written)"
SETUP_REPO_ARGS=(--repo "$SETUP_REPO")

echo "Setting up the env $SETUP_ENV, tag $SETUP_TAG, for ${SETUP_CLOUDS[*]}, repo $SETUP_REPO${SETUP_NOTE}"
echo "Checking the tools and the logins:"
need gh
need jq
gh auth status > /dev/null 2>&1 || die "gh is not logged in: run gh auth login, or set GH_TOKEN"
echo "gh:     logged in"
for SETUP_CLOUD in "${SETUP_CLOUDS[@]}"; do
  check_login "$SETUP_CLOUD"
done

echo
echo "For each of ${SETUP_CLOUDS[*]}, it will:"
echo "  1. set the trust of the cloud to the environment ci-tests-<cloud>, which replaces the subject that the cloud trusts on AWS and GCP"
echo "  2. create the GitHub environment ci-tests-<cloud> in $SETUP_REPO, with the values of the config of $SETUP_ENV"
if [ "$SETUP_PUSH_CONFIG" == "true" ]; then
  echo "  3. push the config of $SETUP_ENV to the vault, replacing the snapshot tagged $SETUP_TAG, if any"
else
  echo "  3. push the config of $SETUP_ENV to the vault, if it has no snapshot tagged $SETUP_TAG"
fi
echo "and set the repository variables CI_TESTS_CONFIG_ENV=$SETUP_ENV and CI_TESTS_CONFIG_TAG=$SETUP_TAG."

SETUP_DONE=()
for SETUP_CLOUD in "${SETUP_CLOUDS[@]}"; do
  echo
  echo "== $SETUP_CLOUD: the identity and its trust"
  run_github_script cloud-identity create "$SETUP_CLOUD" "${SETUP_REPO_ARGS[@]}" ${SETUP_DRY_ARGS[@]+"${SETUP_DRY_ARGS[@]}"} \
    || die "Failed at the identity of $SETUP_CLOUD, which is the first step.  Done: ${SETUP_DONE[*]:-none}"
  echo
  echo "== $SETUP_CLOUD: the GitHub environment"
  run_github_script cloud-env create "$SETUP_CLOUD" "${SETUP_REPO_ARGS[@]}" ${SETUP_DRY_ARGS[@]+"${SETUP_DRY_ARGS[@]}"} \
    || die "Failed at the GitHub environment of $SETUP_CLOUD.  Done: ${SETUP_DONE[*]:-none}, and the identity of $SETUP_CLOUD"
  echo
  echo "== $SETUP_CLOUD: the snapshot of the config in the vault"
  vault_snapshot "$SETUP_CLOUD" \
    || die "Failed at the vault of $SETUP_CLOUD.  Done: ${SETUP_DONE[*]:-none}, and the identity and environment of $SETUP_CLOUD"
  SETUP_DONE+=("$SETUP_CLOUD")
done

echo
echo "== the repository variables"
write gh variable set CI_TESTS_CONFIG_ENV --body "$SETUP_ENV" --repo "$SETUP_REPO"
write gh variable set CI_TESTS_CONFIG_TAG --body "$SETUP_TAG" --repo "$SETUP_REPO"

echo
echo "Done for ${SETUP_DONE[*]}${SETUP_NOTE}."
echo "Next: run a workflow to check, eg the smoke tests of the cloud, and, once it has passed, remove the old environments, see docs/github_workflows.md, section Env setup."
