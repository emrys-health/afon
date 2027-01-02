#!/usr/bin/env bash
# Creates or replaces the encryption key of an env in the secret store of a cloud, for the envs with TOFU_ENCRYPTION_ENABLED=true:
#
# tofu-key {create|replace|reencrypt|decrypt|status} -c|--cloud {aws|azure|gcp} [-e|--env|--config-env <env>]
#
# The key is a random passphrase, kept as the secret afon-key/<env> in AWS Secrets Manager, and afon-key-<env> in the Key Vault
# AZURE_KEY_VAULT_NAME or in GCP Secret Manager, <env> being ENV_NAME.  'create' never replaces an existing key.  An env deployed to more than one cloud needs the same key in each: run it for the first only,
# and copy the secret to the others.
#
# 'replace' adds a new key as a new version of the secret, and re-encrypts with it the states of the cloud in the cdktf dir.  The
# store keeps the replaced key as the previous version.  'reencrypt' re-encrypts the states that are still under that one, eg after a
# replace that was interrupted, or on a copy of the states pulled from cdktf-store.  No deploy or delete may run meanwhile.
# 'decrypt' writes the encrypted states of the cloud in the cdktf dir as plain text, the way back from TOFU_ENCRYPTION_ENABLED.
# 'status' changes nothing: it says whether the switch is on, whether the store has a key, and how each state of the cloud in the
# cdktf dir is held.  It exits with 1 if tofu would refuse one of them.
#
# Who can read the key can read the state, so grant it apart from the access to the config snapshots of config-vault.
# Requires openssl and the CLI of the cloud, logged in with the permission to create secrets.
usage(){
  echo "Usage: tofu-key {create|replace|reencrypt|decrypt|status} -c|--cloud {aws|azure|gcp} [-e|--env <env>]"
  echo "actions:  create    :  creates the encryption key of the env in the secret store, never replacing one"
  echo "          replace   :  adds a new key, and re-encrypts with it the states of the cloud in the cdktf dir"
  echo "          reencrypt :  re-encrypts the states that are still under the previous key"
  echo "          decrypt   :  writes the encrypted states as plain text, to turn TOFU_ENCRYPTION_ENABLED off"
  echo "          status    :  shows whether encryption is on, whether there is a key and how each state is held"
}

# before the config is read, which the help does not need
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
esac

# the launcher says ALL when given no cloud, which has no config file of its own
[ "${CLOUD:-}" != "ALL" ] || CLOUD=""
source $AFON_ROOT/scripts/config/afon-source.sh "${CLOUD:-}"
set -euo pipefail


ACTION="${1:-}"
case "$ACTION" in create|replace|reencrypt|decrypt|status) ;; *) usage; exit 1 ;; esac
[ -n "${ENV_NAME:-}" ] || { echo "ENV_NAME must be set" >&2; exit 1; }
[[ "$ACTION" != create && "$ACTION" != replace ]] || command -v openssl > /dev/null 2>&1 || { echo "Requires openssl on the PATH" >&2; exit 1; }

NAME="afon-key-${ENV_NAME//[._]/-}"
[ "${CLOUD:-}" != "aws" ] || NAME="afon-key/$ENV_NAME"
new_key(){
  openssl rand -hex 32 | tr -d '\n'
}

case "${CLOUD:-}" in
  aws|azure|gcp) ;;
  *) echo "Specify the cloud of the secret store: -c|--cloud {aws|azure|gcp}" >&2; exit 1 ;;
esac

create_key(){
  case "${CLOUD:-}" in
    aws)
      new_key | aws secretsmanager create-secret --name "$NAME" --secret-string file:///dev/stdin --output text --query Name > /dev/null ;;
    azure)
      VAULT="${AZURE_KEY_VAULT_NAME:-}"
      [ -n "$VAULT" ] || { echo "AZURE_KEY_VAULT_NAME must be set, to a Key Vault made by azure-keyvault create" >&2; exit 1; }
      # set replaces a secret, so the names are listed first, which fails rather than finding none if they cannot be read
      EXISTING=$(az keyvault secret list --vault-name "$VAULT" --query "[?name=='$NAME'].name" -o tsv)
      [ -z "$EXISTING" ] || { echo "The key $NAME already exists in $VAULT" >&2; exit 1; }
      new_key | az keyvault secret set --vault-name "$VAULT" --name "$NAME" --file /dev/stdin --output none ;;
    gcp)
      new_key | gcloud secrets create "$NAME" --data-file=- --replication-policy=automatic --project="$GCP_PROJECT_ID" ;;
  esac
  echo "Created the encryption key $NAME of env $ENV_NAME"
}

# Adds a new key as the new version of the secret
add_key_version(){
  case "$CLOUD" in
    aws) new_key | aws secretsmanager put-secret-value ${AWS_REGION:+--region "$AWS_REGION"} --secret-id "afon-key/$ENV_NAME" \
           --secret-string file:///dev/stdin --output text --query Name > /dev/null ;;
    azure) new_key | az keyvault secret set --vault-name "$AZURE_KEY_VAULT_NAME" --name "$NAME" --file /dev/stdin --output none ;;
    gcp) new_key | gcloud secrets versions add "$NAME" --data-file=- --project="$GCP_PROJECT_ID" ;;
  esac
}

# Prints the state file of each state of the cloud in the cdktf dir
cloud_states(){
  local STATE
  for STATE in "$STATES_DIR/terraform.$CLOUD.tfstate" "$STATES_DIR/terraform.$CLOUD"-*.tfstate ; do {
    [ ! -f "$STATE" ] || echo "$STATE"
  } done
}

check_not_locked(){
  local STATE
  while IFS= read -r -u 3 STATE ; do {
    [ -n "$STATE" ] || continue
    [ ! -f "$(dirname "$STATE")/.$(basename "$STATE").lock.info" ] \
      || { echo "The tofu state $STATE is locked: wait for the deploy or delete that is running to finish" >&2; exit 1; }
  } done 3<<< "$STATES"
}

# reencrypt_file <state-file> <work-dir>: rewrites with the current key the file, if it is under the previous one.  It is read by tofu
# with one key, and pushed with the other into an empty dir, so it is never on disk in plain text.  Exits with 3 if it was under the
# current key already.
reencrypt_file(){
  local FILE="$1" WORK="$2"
  rm -rf "$WORK/from" "$WORK/to"
  mkdir "$WORK/from" "$WORK/to"
  cp "$FILE" "$WORK/from/terraform.tfstate"
  if (cd "$WORK/from" && TF_ENCRYPTION="$(tofu_settings "$CURRENT")" tofu state pull > /dev/null 2>&1); then
    return 3
  elif [ -n "$PREVIOUS" ] \
      && (cd "$WORK/from" && TF_ENCRYPTION="$(tofu_settings "$PREVIOUS")" tofu state pull) \
         | (cd "$WORK/to" && TF_ENCRYPTION="$(tofu_settings "$CURRENT")" tofu state push -) \
      && [ -s "$WORK/to/terraform.tfstate" ]; then
    cp "$WORK/to/terraform.tfstate" "$FILE.new" && mv "$FILE.new" "$FILE"
  else
    return 1
  fi
}

# Writes with the current key the states that are under the previous one.  One that is not encrypted is left to its next deploy.
reencrypt(){
  local CURRENT PREVIOUS STATE WORK STATUS
  CURRENT=$(tofu_key "$CONFIG_DIR" "$CLOUD")
  PREVIOUS=$(tofu_key "$CONFIG_DIR" "$CLOUD" previous 2>/dev/null) || PREVIOUS=""
  while IFS= read -r -u 3 STATE ; do {
    [ -n "$STATE" ] || continue
    tofu_state_is_encrypted "$STATE" || continue
    WORK=$(mktemp -d)
    STATUS=0
    reencrypt_file "$STATE" "$WORK" || STATUS=$?
    rm -rf "$WORK"
    case $STATUS in
      0) echo "- Re-encrypted $(basename "$STATE")" ;;
      3) echo "- $(basename "$STATE") is under the current key" ;;
      *) echo "The tofu state $STATE cannot be read with the current or the previous key" >&2; exit 1 ;;
    esac
  } done 3<<< "$STATES"
}

# Writes the encrypted states as plain text, readable only by the user, so that they can be used with TOFU_ENCRYPTION_ENABLED off.  The key
# stays in the store, for the other copies of the states.
decrypt(){
  local CURRENT PREVIOUS STATE WORK KEY DECRYPTED FOUND=0
  CURRENT=$(tofu_key "$CONFIG_DIR" "$CLOUD")
  PREVIOUS=$(tofu_key "$CONFIG_DIR" "$CLOUD" previous 2>/dev/null) || PREVIOUS=""
  while IFS= read -r -u 3 STATE ; do {
    [ -n "$STATE" ] || continue
    tofu_state_is_encrypted "$STATE" || continue
    FOUND=1
    # a dir with nothing but a copy of the state, which tofu reads as that of the local backend, with no init
    WORK=$(mktemp -d)
    cp "$STATE" "$WORK/terraform.tfstate"
    DECRYPTED=""
    for KEY in "$CURRENT" $PREVIOUS ; do {
      if (cd "$WORK" && umask 077 && TF_ENCRYPTION="$(tofu_settings "$KEY")" tofu state pull > plain 2>/dev/null) && [ -s "$WORK/plain" ]; then
        DECRYPTED=true
        break
      fi
    } done
    if [ -z "$DECRYPTED" ]; then
      rm -rf "$WORK"
      echo "The tofu state $STATE cannot be read with the current or the previous key" >&2
      exit 1
    fi
    # made beside the state, to replace it in one step
    (umask 077 && cp "$WORK/plain" "$STATE.new") && mv "$STATE.new" "$STATE"
    rm -rf "$WORK"
    echo "- Decrypted $(basename "$STATE")"
  } done 3<<< "$STATES"
  if [ "$FOUND" -eq 0 ]; then
    echo "No encrypted tofu state of $CLOUD in $STATES_DIR"
  else
    echo "Set TOFU_ENCRYPTION_ENABLED=false in $CONFIG_DIR/afon.properties before the next deploy, which would encrypt them again."
  fi
}

# reads_with <state-file> <key> <work-dir>: whether the key decrypts the state
reads_with(){
  cp "$1" "$3/terraform.tfstate"
  (cd "$3" && TF_ENCRYPTION="$(tofu_settings "$2")" tofu state pull > /dev/null 2>&1)
}

status(){
  local SWITCH=off CURRENT="" PREVIOUS="" ERRORS STATE WORK HELD PROBLEM=0
  [ "$(tofu_property "$CONFIG_DIR" "$CLOUD" TOFU_ENCRYPTION_ENABLED | tr '[:upper:]' '[:lower:]')" != "true" ] || SWITCH=on
  echo "TOFU_ENCRYPTION_ENABLED: $SWITCH"
  tofu_warn_plain "$CONFIG_DIR"
  ERRORS=$(mktemp)
  if CURRENT=$(tofu_key "$CONFIG_DIR" "$CLOUD" 2> "$ERRORS"); then
    echo "key: $NAME is in the store of $CLOUD"
    PREVIOUS=$(tofu_key "$CONFIG_DIR" "$CLOUD" previous 2>/dev/null) || PREVIOUS=""
  elif grep -qE 'ResourceNotFoundException|SecretNotFound|NOT_FOUND' "$ERRORS"; then
    echo "key: none in the store of $CLOUD"
    [ "$SWITCH" = off ] || { echo "  make it with 'tofu-key create -c $CLOUD'"; PROBLEM=1; }
  else
    echo "key: cannot be read from the store of $CLOUD"
    sed 's/^/  /' "$ERRORS"
    PROBLEM=1
  fi
  rm -f "$ERRORS"
  [ -n "$STATES" ] || echo "No tofu state of $CLOUD in $STATES_DIR"
  while IFS= read -r -u 3 STATE ; do {
    [ -n "$STATE" ] || continue
    if ! tofu_state_is_encrypted "$STATE"; then
      HELD="plain text"
      [ "$SWITCH" = off ] || HELD="plain text, encrypted by its next manage-stack deploy or tofu-apply"
    else
      WORK=$(mktemp -d)
      if [ -z "$CURRENT" ]; then
        HELD="encrypted, and there is no key to check it with"
        PROBLEM=1
      elif reads_with "$STATE" "$CURRENT" "$WORK"; then
        HELD="encrypted with the current key"
      elif [ -n "$PREVIOUS" ] && reads_with "$STATE" "$PREVIOUS" "$WORK"; then
        HELD="encrypted with the previous key: run 'tofu-key reencrypt -c $CLOUD'"
        PROBLEM=1
      else
        HELD="encrypted, and cannot be read with the current or the previous key"
        PROBLEM=1
      fi
      rm -rf "$WORK"
      if [ "$SWITCH" = off ]; then
        HELD="$HELD; tofu refuses it with the switch off: set it on, or run 'tofu-key decrypt -c $CLOUD'"
        PROBLEM=1
      fi
    fi
    echo "$(basename "$STATE"): $HELD"
  } done 3<<< "$STATES"
  return $PROBLEM
}

if [ "$ACTION" = "create" ]; then
  create_key
  exit 0
fi

source $AFON_ROOT/scripts/config/secret-files.sh
source $AFON_ROOT/scripts/tofu/encryption.sh
CONFIG_DIR="${AFON_CONFIG_DIR:-$AFON_HOME/config}"
STATES_DIR="${AFON_CDKTF:-${CDKTF_DIR:-$AFON_HOME/cdktf}}"
STATES=$(cloud_states) || { echo "Cannot list the tofu states of $CLOUD" >&2; exit 1; }
if [ "$ACTION" = "status" ]; then
  status
  exit
fi
check_not_locked
if [ "$ACTION" = "decrypt" ]; then
  decrypt
  exit 0
fi
# before a replace, so that no state is left under a key older than the one replaced, which nothing would then read
reencrypt
if [ "$ACTION" = "replace" ]; then
  add_key_version
  echo "Added a new version of the encryption key $NAME of env $ENV_NAME"
  reencrypt
  echo "If the env is deployed to other clouds too, copy the new key to each of them, and run 'tofu-key reencrypt' for each."
  echo "Push the states with cdktf-store if the env keeps them there: its older snapshots are under the replaced key."
fi
