#!/usr/bin/env bash
# Sourced by the scripts that run commands of Afon, whichever way they are run themselves.
#
# afon <command> [args...]
#   Runs the command with the launcher of the tree the script is from: afon.sh, if AFON_ROOT is the source tree, else the afon-cli.sh
#   of the cli distribution in AFON_CLI_DIR, or else in AFON_ROOT.  The settings in AFON_ENVS, then those in AFON_RUN_ENVS, both
#   NAME=VALUE pairs separated by spaces, are given to its java process as system properties.
afon() {
  local command="$1" envs="${AFON_ENVS:-}"
  shift
  envs="${envs:+$envs }${AFON_RUN_ENVS:-}"
  if [ -x "${AFON_ROOT:-}/afon.sh" ]; then
    "$AFON_ROOT/afon.sh" -a "$command" --exec-envs "$envs" -- "$@"
  else
    AFON_ENVS="$envs" SPRING_MAIN_BANNER_MODE="${SPRING_MAIN_BANNER_MODE:-off}" "${AFON_CLI_DIR:-${AFON_ROOT:-}}/afon-cli.sh" "$command" "$@"
  fi
}
