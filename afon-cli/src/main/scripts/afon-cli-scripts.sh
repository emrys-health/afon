#!/usr/bin/env bash
# Runs the afon-cli scripts
set -euo pipefail

usage(){
  echo "Usage: $0 [--home <dir>] [--cdktf <dir>] [--cloud|-c <cloud>]"
  echo "          [--config-env <env>] [--cdktf-env <env>] [--env|-e <env>] [--debug] [--lenient]"
  echo "          <script-path|action> [script-args...]"
  echo "          <script-path> is relative to the scripts dir, eg 'config/switch.sh'; a kebab-case"
  echo "          <action> name (eg 'config-switch') is also accepted, matching afon.sh's own actions."
  echo "options, settable via the flags above or the equivalent AFON_* env var (a flag wins over its env var):"
  echo "  --home / AFON_HOME:             the afon home dir.  Defaults to '$HOME/.afon'."
  echo "  --cdktf / AFON_CDKTF:           the afon cdktf dir.  Defaults to 'AFON_HOME/cdktf'."
  echo "  --cloud / AFON_CLOUD:           the cloud to target.  One of aws|azure|gcp."
  echo "  --cdktf-env / AFON_CDKTF_ENV:   the cdktf env name.  If set, switches AFON_CDKTF to 'AFON_CDKTF-<env>' before running the script."
  echo "  --config-env / AFON_CONFIG_ENV: the config env name.  If set, switches AFON_HOME/config to 'config-<env>' before running the script."
  echo "  --env / AFON_ENV:               sets both --cdktf-env and --config-env.  Overrides them if also set."
  echo "  --debug / AFON_DEBUG=true:      explains why a script failed: traces every command the script runs (with file:line and"
  echo "                                  function) and, on failure, reports the failing command, its exit code and the call stack."
  echo "  --lenient / AFON_LENIENT=true:  runs the script without 'set -e' and 'pipefail', so a failing command does not abort it."
  echo "  AFON_CLI_DIR (env only):        the cli distribution dir. Defaults to 'AFON_HOME/cli'."
  echo "options specific to a single script (eg config/export.sh's zip path) are not flags here -"
  echo "pass them as script-args, eg: $0 config/export.sh myconfig.zip"
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# The dir the command was run from, as the scripts run from their own dir: a script that takes a local path resolves it against this.
export AFON_CALLER_DIR="${AFON_CALLER_DIR:-$PWD}"
AFON_HOME="${AFON_HOME:-}"
AFON_CLI_DIR="${AFON_CLI_DIR:-}"
AFON_CLOUD="${AFON_CLOUD:-}"
AFON_CDKTF="${AFON_CDKTF:-}"
AFON_CDKTF_ENV="${AFON_CDKTF_ENV:-}"
AFON_CONFIG_ENV="${AFON_CONFIG_ENV:-}"
AFON_ENV="${AFON_ENV:-}"
AFON_DEBUG="${AFON_DEBUG:-}"
AFON_LENIENT="${AFON_LENIENT:-}"

ARGS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --home)
      AFON_HOME="$2"; shift 2 ;;
    --cdktf)
      AFON_CDKTF="$2"; shift 2 ;;
    --cloud|-c)
      AFON_CLOUD="$2"; shift 2 ;;
    --config-env)
      AFON_CONFIG_ENV="$2"; shift 2 ;;
    --cdktf-env)
      AFON_CDKTF_ENV="$2"; shift 2 ;;
    --env|-e)
      AFON_ENV="$2"; shift 2 ;;
    --debug)
      AFON_DEBUG=true; shift ;;
    --lenient)
      AFON_LENIENT=true; shift ;;
    --help|-h)
      # Only show this script's own usage when no script-path has been given yet; once one is
      # in ARGS, forward -h/--help through as a plain script-arg instead of swallowing it.
      if [ ${#ARGS[@]} -eq 0 ]; then
        usage; exit 0
      fi
      ARGS+=("$1"); shift ;;
    *)
      ARGS+=("$1"); shift ;;
  esac
done
# macOS ships bash 3.2, which throws "unbound variable" expanding "${ARGS[@]}" under set -u
# when ARGS is empty (fixed in bash 4.4+), so guard the expansion instead of using it directly.
if [ ${#ARGS[@]} -gt 0 ]; then
  set -- "${ARGS[@]}"
else
  set --
fi

AFON_HOME="${AFON_HOME:-$HOME/.afon}"
AFON_CLI_DIR="${AFON_CLI_DIR:-"$AFON_HOME/cli"}"
if [ -z "$AFON_CLI_DIR" ]; then
  echo "AFON_CLI_DIR env must be set."
  exit 0
else
  AFON_ROOT="$AFON_CLI_DIR"
fi
# Run from the source tree, eg by an ops command that afon.sh started, the scripts are those of the tree, not of a cli distribution.
if [[ "$SCRIPT_DIR" == */afon-cli/src/main/scripts ]]; then
  AFON_ROOT="$(cd "$SCRIPT_DIR/../../../.." && pwd)"
fi
source "$AFON_ROOT/scripts/config/pin-source.sh"
unpin_cdktf
AFON_CDKTF="${AFON_CDKTF:-$AFON_HOME/cdktf}"

if [ -n "$AFON_ENV" ]; then
  echo "Using env=$AFON_ENV"
  echo "Both cdktf and config env are set to $AFON_ENV"
  AFON_CDKTF_ENV="$AFON_ENV"
  AFON_CONFIG_ENV="$AFON_ENV"
fi

CLOUD="$AFON_CLOUD"
CDKTF_DIR="$AFON_CDKTF"
CDKTF_ENV="$AFON_CDKTF_ENV"
CONFIG_DIR="$AFON_HOME/config"
CONFIG_ENV="$AFON_CONFIG_ENV"

cd $AFON_ROOT/scripts

# CONFIG_ENV/CDKTF_ENV are global: if set, apply the switch commands upstream
# so it applies to all commands, not just for the config-*/cdktf-* commands.
# If afon-cli.sh already did this switch, skip repeating it here.
CONFIG_SWITCHED="${AFON_CONFIG_SWITCHED:-}"
SWITCHED_CONFIG_HERE=
SWITCHED_CDKTF_HERE=
if [ -n "$CONFIG_ENV" ] && [ -z "$CONFIG_SWITCHED" ]; then
  source config/switch.sh
  CONFIG_SWITCHED=true
  SWITCHED_CONFIG_HERE=true
fi
CDKTF_SWITCHED="${AFON_CDKTF_SWITCHED:-}"
if [ -n "$CDKTF_ENV" ] && [ -z "$CDKTF_SWITCHED" ]; then
  source cdktf/switch.sh
  CDKTF_SWITCHED=true
  SWITCHED_CDKTF_HERE=true
fi
pin_dirs "$SWITCHED_CONFIG_HERE" "$SWITCHED_CDKTF_HERE"

AFON_SCRIPT=${1:-}
if [ -z "$AFON_SCRIPT" ]; then
  echo "$0 requires a script path relative to $AFON_ROOT/scripts dir."
  usage; exit 0
fi
shift

# Accept either a literal script path (eg "config/switch.sh") or a kebab-case "<dir>-<name>"
# action name (eg "config-switch", matching afon.sh's own action naming), resolved the same way
# afon.sh's resolve_script_path does: hyphens in the name are tried as-is first, then converted
# to underscores, so eg "aws-create-federated-permissions" still finds
# aws/create_federated_permissions.sh.
if [ ! -f "$AFON_SCRIPT" ]; then
  DIR="${AFON_SCRIPT%%-*}"
  NAME="${AFON_SCRIPT#*-}"
  if [ -f "$DIR/$NAME.sh" ]; then
    AFON_SCRIPT="$DIR/$NAME.sh"
  elif [ -f "$DIR/${NAME//-/_}.sh" ]; then
    AFON_SCRIPT="$DIR/${NAME//-/_}.sh"
  else
    echo "Script not found: $AFON_SCRIPT (relative to $AFON_ROOT/scripts, or as a <dir>-<name> action)"
    usage; exit 0
  fi
fi

ACTION="${AFON_SCRIPT%.sh}"
ACTION="${ACTION//\//-}"

# The scripts act on the pinned dirs, except those that, given an env, name the dir of it after the symlink, eg config-<env>.
case "$ACTION:${CONFIG_ENV:+env}" in
  config-switch:*|config-init:env|config-import:env|config-export:env) ;;
  *) CONFIG_DIR="$AFON_CONFIG_DIR" ;;
esac
case "$ACTION:${CDKTF_ENV:+env}" in
  cdktf-switch:*|cdktf-init:env) CDKTF_DIR="$AFON_CDKTF_LINK" ;;
  *) CDKTF_DIR="$AFON_CDKTF" ;;
esac

# Skip re-running config-switch/cdktf-switch: the global handling above already ran them.
ALREADY_RUN=
[ "$ACTION" == "config-switch" ] && [ -n "$CONFIG_SWITCHED" ] && ALREADY_RUN=true
[ "$ACTION" == "cdktf-switch" ] && [ -n "$CDKTF_SWITCHED" ] && ALREADY_RUN=true
if [ -z "$ALREADY_RUN" ]; then
  if [ "$AFON_DEBUG" == "true" ]; then
    source "$AFON_ROOT/scripts/debug/debug-source.sh"
    debug_enable "$AFON_SCRIPT"
  fi
  if [ "$AFON_LENIENT" == "true" ]; then
    set +e +o pipefail
  fi
  source $AFON_SCRIPT "$@"
  if [ "$AFON_LENIENT" == "true" ]; then
    set -e -o pipefail
  fi
  if [ "$AFON_DEBUG" == "true" ]; then
    debug_disable
  fi
fi
