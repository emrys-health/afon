#!/usr/bin/env bash
# Sourced by the tofu scripts, whose args ($@) are passed on to tofu, after the optional stack id, eg:
# tofu-plan aws-polaris -target=...
# Each stack has its own dir stacks/<cloud>-<name> and tofu state terraform.<cloud>-<name>.tfstate,
# eg stacks/aws-keycloak, or the legacy stacks/<cloud> and terraform.<cloud>.tfstate shared by all the stacks
# of the cloud.  If the first arg is the id of a stack with a dir, it is shifted off and tofu runs in that dir.  So it is if it is
# <cloud>-<role>, eg aws-tre, the stack of the cloud with that role in stacks.yaml, if that has a dir, which is looked up by the
# launcher, or by asking the ops command stack-needs, see scripts/stack/needs-source.sh.
# Else tofu runs in the dir of the only stack of the cloud with a tofu state, else in the only dir of the cloud,
# eg a stack synthesised but not yet applied.
TOFU_DIR=
if [ -n "${1:-}" ] && [[ "$1" != -* ]] && [ -d "$CDKTF_DIR/stacks/$1" ]; then
  TOFU_DIR="$CDKTF_DIR/stacks/$1"
  shift
elif [ -n "${1:-}" ] && [[ "$1" =~ ^[A-Za-z]+-[A-Za-z0-9]+$ ]]; then
  # not the id of a stack with a dir, but may be the role of one in its cloud, which is not an error if it is not: the arg is
  # then one for tofu, as before
  TOFU_ARG_LOWER=$(echo "$1" | tr '[:upper:]' '[:lower:]')
  case "$TOFU_ARG_LOWER" in
    aws-*|azure-*|gcp-*)
      source $AFON_ROOT/scripts/stack/needs-source.sh
      unset AFON_STACK_ID
      if stack_needs "${TOFU_ARG_LOWER%%-*}" "$TOFU_ARG_LOWER" >/dev/null 2>&1 && [ -d "$CDKTF_DIR/stacks/${AFON_STACK_ID:-/}" ]; then
        TOFU_DIR="$CDKTF_DIR/stacks/$AFON_STACK_ID"
        shift
      fi ;;
  esac
fi
TOFU_CLOUD="$CLOUD"
if [ -z "$TOFU_CLOUD" ] || [ "$TOFU_CLOUD" == "ALL" ]; then
  # afon.sh leaves CLOUD empty by default; afon-cli.sh's default is the literal string "ALL"
  # (its sentinel for "no --cloud given"). Tofu always targets exactly one cloud, so both mean
  # the same thing here: fall back to aws.
  TOFU_CLOUD="aws"
fi
if [ -z "$TOFU_DIR" ]; then
  STACK_DIRS=
  DEPLOYED_DIRS=
  for STACK_DIR in "$CDKTF_DIR/stacks/$TOFU_CLOUD" "$CDKTF_DIR/stacks/$TOFU_CLOUD"-*; do
    if [ -d "$STACK_DIR" ]; then
      STACK_DIRS="$STACK_DIRS $STACK_DIR"
      if [ -f "$CDKTF_DIR/terraform.$(basename "$STACK_DIR").tfstate" ]; then
        DEPLOYED_DIRS="$DEPLOYED_DIRS $STACK_DIR"
      fi
    fi
  done
  # not using `set --` to count the dirs, as the sourcing script passes its own args ($@) on to tofu
  for CANDIDATE_DIRS in "$DEPLOYED_DIRS" "$STACK_DIRS"; do
    CANDIDATE_COUNT=$(echo $CANDIDATE_DIRS | wc -w | tr -d ' ')
    if [ "$CANDIDATE_COUNT" -eq 1 ]; then
      TOFU_DIR=$(echo $CANDIDATE_DIRS); break
    elif [ "$CANDIDATE_COUNT" -gt 1 ]; then
      echo "Found more than one stack dir in cloud $TOFU_CLOUD:$CANDIDATE_DIRS"
      echo "Give the stack id as first arg, eg: afon-cli.sh tofu-plan $(basename $(echo $CANDIDATE_DIRS | cut -d' ' -f1))"
      usage; exit 0
    fi
  done
fi
if [ -z "$TOFU_DIR" ]; then
  echo "No stack dir found in $CDKTF_DIR/stacks for cloud $TOFU_CLOUD.  Execute deploy first."
  usage; exit 0
fi
echo "Using tofu dir $TOFU_DIR"
source $AFON_ROOT/scripts/tofu/encryption.sh
tofu_use_encryption "$CDKTF_DIR/terraform.$(basename "$TOFU_DIR").tfstate" || exit 1

# tofu_use_variables: exports, as TF_VAR_<name>, the values of the secrets that the plan of TOFU_DIR names as variables, if it does, which
# the ops command tofu-variables gives, synthesising the stack again to have them.  For the scripts whose tofu command uses them.
tofu_use_variables() {
  grep -q '"afon_secret_' "$TOFU_DIR/cdk.tf.json" 2>/dev/null || return 0
  local STACK OUTPUT TAG NAME VALUE DECODED RUN_CLOUD="${AFON_CLOUD:-${CLOUD:-}}"
  STACK=$(basename "$TOFU_DIR")
  # the launcher says ALL when given no cloud, which would override the one that the command takes from the stack
  if [ -z "$RUN_CLOUD" ] || [ "$RUN_CLOUD" = "ALL" ]; then
    RUN_CLOUD=${STACK%%-*}
  fi
  echo "Synthesising $STACK for the secrets of its plan"
  if [ -x "${AFON_ROOT:-}/afon-cli.sh" ]; then
    OUTPUT=$(AFON_CLOUD="$RUN_CLOUD" AFON_TOFU_SCRIPT=true "$AFON_ROOT/afon-cli.sh" tofu-variables "$STACK")
  elif [ -x "${AFON_ROOT:-}/afon.sh" ]; then
    OUTPUT=$(AFON_CLOUD="$RUN_CLOUD" AFON_TOFU_SCRIPT=true "$AFON_ROOT/afon.sh" --quiet ${AFON_HOME:+--home "$AFON_HOME"} -a tofu-variables -- "$STACK")
  elif [ -x "${AFON_CLI_DIR:-}/afon-cli.sh" ]; then
    OUTPUT=$(AFON_CLOUD="$RUN_CLOUD" AFON_TOFU_SCRIPT=true "$AFON_CLI_DIR/afon-cli.sh" tofu-variables "$STACK")
  else
    echo "Cannot get the secrets of the plan: run this script with afon-cli.sh or afon.sh" >&2
    return 1
  fi || { printf '%s\n' "$OUTPUT" | grep -v '^AFON_TF_VAR ' >&2; return 1; }
  while read -r TAG NAME VALUE; do
    [ "$TAG" = "AFON_TF_VAR" ] || continue
    # with a character after it, as $( ) would drop the line breaks that end a value
    DECODED=$(printf '%s' "$VALUE" | base64 --decode && printf x) || return 1
    export "TF_VAR_$NAME=${DECODED%x}"
  done <<< "$OUTPUT"
}
