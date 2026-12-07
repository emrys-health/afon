#!/usr/bin/env bash
# Administers the users of the KeyCloak of a cluster, with KeyCloak's admin CLI, kcadm, run in its pod, so that it needs neither the admin
# console, which redirects to the public domain name of KeyCloak even through a port-forward, nor this machine to be admitted to it by
# <CLOUD>_KEYCLOAK_ALLOWED_CIDRS.  It logs in as the bootstrap admin, whose credentials the pod already has.
#
# Usage:
#   ./keycloak-admin.sh <aws|azure|gcp> reset-otp <username> [--realm <realm>] [--stack <stack-id>]
#
#   reset-otp   deletes the one-time password credentials of the user, who enrols an authenticator again at their next login.  Their
#               password is left as it is.
#
# The realm is polaris, unless --realm says otherwise.  With --stack, the cluster is that of the stack, by its id, eg azure-full, as its
# kubeconfig in the cdktf dir has it, written by `<cloud>-update-kube-config`, whatever KUBECONFIG is; else it is that of kubectl's current context.
#
# Examples:
#   afon-cli.sh azure-update-kube-config azure-full
#   afon-cli.sh kube-keycloak-admin azure reset-otp jane@example.org --stack azure-full

set -euo pipefail

AFON_ROOT="${AFON_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"

DEPLOYMENT="deploy/keycloak-deployment"
KCADM="/opt/keycloak/bin/kcadm.sh"
# kcadm keeps the admin's token in its config file, so that it is one of its own, removed on exit
KCADM_CONFIG="/tmp/kcadm-$$.config"

usage() {
  sed -n '/^# Usage:/,/^# Examples:/p' "${BASH_SOURCE[0]}" | sed '$d; s/^# \{0,1\}//' >&2
}

fail() {
  echo "$1" >&2
  exit 1
}

CLOUD=$(echo "${1:-}" | tr '[:upper:]' '[:lower:]')
ACTION="${2:-}"
case "$CLOUD" in
  aws|azure|gcp) ;;
  *) echo "The cloud should be aws, azure or gcp, not '${1:-}'" >&2; usage; exit 1 ;;
esac
case "$ACTION" in
  reset-otp) ;;
  *) echo "The action should be reset-otp, not '$ACTION'" >&2; usage; exit 1 ;;
esac
shift 2

USERNAME=
REALM=polaris
# afon-cli.sh takes --stack for itself, and hands it on as AFON_STACK
STACK="${AFON_STACK:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --realm) [ -n "${2:-}" ] || fail "--realm takes a realm"; REALM="$2"; shift ;;
    --stack) [ -n "${2:-}" ] || fail "--stack takes a stack id"; STACK="$2"; shift ;;
    -*) echo "Unknown option: $1" >&2; usage; exit 1 ;;
    *) [ -z "$USERNAME" ] || fail "Only one username may be given"; USERNAME="$1" ;;
  esac
  shift
done
[ -n "$USERNAME" ] || { echo "reset-otp takes a username" >&2; usage; exit 1; }

command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"

KUBECTL=(kubectl)
if [ -n "$STACK" ]; then
  source "$AFON_ROOT/scripts/config/afon-source.sh" "$CLOUD"
  source "$AFON_ROOT/scripts/kube/kubeconfig-source.sh"
  STACK_KUBECONFIG="$(kubeconfig_path "$STACK")"
  [ -f "$STACK_KUBECONFIG" ] \
    || fail "There is no kubeconfig of the stack $STACK, $STACK_KUBECONFIG: write it with 'afon-cli.sh $CLOUD-update-kube-config $STACK'"
  KUBECTL+=(--kubeconfig "$STACK_KUBECONFIG")
fi

in_pod() {
  "${KUBECTL[@]}" exec -n default "$DEPLOYMENT" -- "$@"
}

kcadm() {
  in_pod "$KCADM" "$@" --config "$KCADM_CONFIG"
}

trap 'in_pod rm -f "$KCADM_CONFIG" >/dev/null 2>&1 || true' EXIT

# the credentials are expanded by the shell of the pod, so they never reach this machine
in_pod sh -c "$KCADM config credentials --config $KCADM_CONFIG --server http://localhost:8080 --realm master"' --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD"' \
  || fail "Could not log in to KeyCloak as its bootstrap admin"

# exact, as KeyCloak otherwise matches every username containing it
USER_ID=$(kcadm get users -r "$REALM" -q "username=$USERNAME" -q exact=true --fields id --format csv --noquotes)
[ -n "$USER_ID" ] || fail "There is no user '$USERNAME' in the realm $REALM"

CREDENTIALS=$(kcadm get "users/$USER_ID/credentials" -r "$REALM" --fields id,type --format csv --noquotes)
OTP_IDS=$(echo "$CREDENTIALS" | tr -d '\r' | awk -F, '$2 == "otp" { print $1 }')
if [ -z "$OTP_IDS" ]; then
  echo "- User '$USERNAME' of the realm $REALM has no one-time password: nothing to reset"
  exit 0
fi

for OTP_ID in $OTP_IDS; do
  kcadm delete "users/$USER_ID/credentials/$OTP_ID" -r "$REALM"
done
echo "- Reset the one-time password of user '$USERNAME' of the realm $REALM: they enrol an authenticator again at their next login"
