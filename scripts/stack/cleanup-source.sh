#!/usr/bin/env bash
# Sourced by the <cloud>/cluster-cleanup.sh scripts, after the stack is known: needs STACK_ID and AFON_CDKTF.
# The tofu state of the stack is $AFON_CDKTF/terraform.<stack-id>.tfstate, and its backup the same with .backup.

CLEANUP_STATE="$AFON_CDKTF/terraform.$STACK_ID.tfstate"

# cleanup_check_not_deployed [--force]
# Exits 1 if the stack is deployed, ie its tofu state still has resources, as tofu destroy deletes it, unless forced.
cleanup_check_not_deployed() {
  if [ "${1:-}" != "--force" ] && [ -f "$CLEANUP_STATE" ] && tr -d ' \n\t' < "$CLEANUP_STATE" | grep -q '"instances":\[{'; then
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
