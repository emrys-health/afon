#!/usr/bin/env bash
# Sourced by the <cloud>/cluster-cleanup.sh scripts, after the stack is known: needs STACK_ID and AFON_CDKTF.
# What the cleanups do the same way is here; each defines cleanup_dns_record <zone domain> <record domain>, which deletes that A
# record if there is one.
# The tofu state of the stack is $AFON_CDKTF/terraform.<stack-id>.tfstate, and its backup the same with .backup.

CLEANUP_STATE="$AFON_CDKTF/terraform.$STACK_ID.tfstate"
CLEANUP_FAILED=

# cleanup_stack_needs <cloud>: the properties of the domain names that the stack holds, as AFON_STACK_DOMAINS, given by the
# launcher, else asked for.  Exits 1 if it cannot, so call it before anything is deleted.
cleanup_stack_needs() {
  source $AFON_ROOT/scripts/stack/needs-source.sh
  stack_needs "$1" "$STACK_ID" || exit 1
}

# cleanup_is_gone <output of a delete>: whether it failed as what it deletes is not there.
cleanup_is_gone() {
  case "$1" in *NotFound*|*notFound*|*"was not found"*|*"could not be found"*|*"does not exist"*) return 0 ;; esac
  return 1
}

# cleanup_delete <what> <command...>: reports what it deletes, and what it cannot, without stopping.
cleanup_delete() {
  local WHAT="$1" OUT; shift
  echo "- Deleting $WHAT"
  if ! OUT=$("$@" 2>&1); then
    cleanup_is_gone "$OUT" && return 0
    echo "  Could not delete $WHAT: $OUT" >&2
    CLEANUP_FAILED=true
  fi
}

# cleanup_dns_records: deletes the DNS records of the domain names that the stack holds, and no others, which tofu destroy removes,
# but a lost state leaves behind.
cleanup_dns_records() {
  local PROPERTY DOMAIN
  for PROPERTY in ${AFON_STACK_DOMAINS:-}; do
    DOMAIN="${!PROPERTY:-}"
    [ -n "${DOMAIN//[[:space:]]/}" ] || continue
    cleanup_dns_record "$DOMAIN" "$DOMAIN"
    # Pomerium, in front of Jupyter, has a record of its own, and in a project so has its Git
    case "$PROPERTY" in
      *_JUPYTER_DOMAIN_NAME)
        cleanup_dns_record "$DOMAIN" "auth.$DOMAIN"
        if [ -n "${PROJECT_ID:-}" ]; then cleanup_dns_record "$DOMAIN" "git.$DOMAIN"; fi ;;
    esac
  done
}

# cleanup_finish <console> [--force]: exits 1 if something could not be deleted, else moves the state aside after a forced cleanup.
cleanup_finish() {
  if [ -n "$CLEANUP_FAILED" ]; then
    echo "Cleanup of $STACK_ID finished, but some resources could not be deleted (see above): run it again, or delete them in the $1."
    exit 1
  fi
  cleanup_move_state_aside "${2:-}"
  echo "Cleanup of $STACK_ID complete."
}

# cleanup_check_not_deployed [--force]
# Exits 1 if the stack is deployed, ie its tofu state still has resources, as tofu destroy deletes it, unless forced.
cleanup_check_not_deployed() {
  local CONTENT=""
  source $AFON_ROOT/scripts/tofu/encryption.sh
  if [ "${1:-}" != "--force" ] && [ -f "$CLEANUP_STATE" ]; then
    # a state that cannot be read may have resources, so it is not taken to have none
    CONTENT=$(tofu_state_content "$CLEANUP_STATE") || { echo "Could not read the tofu state $CLEANUP_STATE of stack $STACK_ID."; exit 1; }
  fi
  if echo "$CONTENT" | tr -d ' \n\t' | grep -q '"instances":\[{'; then
    echo "Stack $STACK_ID is deployed: its tofu state $CLEANUP_STATE has resources, which tofu destroy deletes, eg with 'manage-stack delete $STACK_ID'."
    echo "To delete what it has in the cloud all the same, add --force after the stack."
    exit 1
  fi
}

# cleanup_move_state_aside [--force]
# After a forced cleanup, moves the tofu state of the stack, and its backup, aside to <file>.cleaned-<timestamp>, as it lists
# resources that are now gone, which would make the next deploy, delete or cleanup of the stack act on them.  Moved, not deleted,
# so it can be looked at; the names do not end in .tfstate, so nothing takes them for the state of a stack.
cleanup_move_state_aside() {
  [ "${1:-}" = "--force" ] || return 0
  local STAMP FILE
  STAMP=$(date +%Y%m%d%H%M%S)
  for FILE in "$CLEANUP_STATE" "$CLEANUP_STATE.backup"; do
    if [ -f "$FILE" ]; then
      mv "$FILE" "$FILE.cleaned-$STAMP"
      echo "- Moved the tofu state aside, as the cleanup deleted what it lists: $FILE.cleaned-$STAMP"
    fi
  done
}
