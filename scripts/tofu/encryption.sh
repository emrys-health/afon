#!/usr/bin/env bash
# Sourced by the scripts that run tofu or read its state, for the envs with TOFU_ENCRYPTION_ENABLED=true in afon.properties, whose
# state and plans are encrypted with the key of the env in the secret store of the cloud of the stack, which 'tofu-key create' makes.
# It does as TofuEncryption does for the ops commands.  The key and the decrypted state are never written to disk.
# Each function takes the state file, <cdktf-dir>/terraform.<cloud>[-<name>].tfstate.

# Prints the config dir of the env of the state: config-<env> next to its cdktf-<env>, else that of the run.
tofu_config_dir() {
  local CDKTF NAME
  CDKTF=$(cd -P "$(dirname "$1")" 2>/dev/null && pwd) || CDKTF=$(dirname "$1")
  NAME=$(basename "$CDKTF")
  if [[ "$NAME" == cdktf-* ]] && [ -d "$(dirname "$CDKTF")/config-${NAME#cdktf-}" ]; then
    echo "$(dirname "$CDKTF")/config-${NAME#cdktf-}"
  else
    echo "${AFON_CONFIG_DIR:-$AFON_HOME/config}"
  fi
}

# tofu_property <config-dir> <cloud> <name>: prints the value of the property, trimmed
tofu_property() {
  (
    set +eu
    # from the config only: GCP shells often export a PROJECT_ID of their own
    [ "$3" != "PROJECT_ID" ] || unset PROJECT_ID
    set -a
    [ -f "$1/afon.properties" ] && source "$1/afon.properties"
    [ -f "$1/afon-$2.properties" ] && source "$1/afon-$2.properties"
    echo "${!3:-}" | xargs
  )
}

tofu_state_is_encrypted() {
  [ -f "$1" ] && grep -q '"encrypted_data"' "$1"
}

# tofu_key <config-dir> <cloud> [previous]: prints the key of the env from the secret store of the cloud or, with 'previous', the one
# that it replaced, which the store keeps as the previous version of the secret.
tofu_key() {
  local DIR="$1" CLOUD="$2" WHICH="${3:-}" ENV_NAME_VALUE NAME KEY VAULT PROJECT REGION VERSIONS
  ENV_NAME_VALUE=$(tofu_property "$DIR" "$CLOUD" ENV_NAME)
  [ -n "$ENV_NAME_VALUE" ] || { echo "ENV_NAME must be set to fetch the encryption key" >&2; return 1; }
  NAME="afon-key-${ENV_NAME_VALUE//[._]/-}"
  case "$CLOUD" in
    aws)
      REGION=$(tofu_property "$DIR" "$CLOUD" AWS_REGION)
      KEY=$(aws secretsmanager get-secret-value ${REGION:+--region "$REGION"} --secret-id "afon-key/$ENV_NAME_VALUE" \
        ${WHICH:+--version-stage AWSPREVIOUS} --query SecretString --output text) || return 1 ;;
    azure)
      VAULT=$(tofu_property "$DIR" "$CLOUD" AZURE_KEY_VAULT_NAME)
      [ -n "$VAULT" ] || { echo "AZURE_KEY_VAULT_NAME must be set to fetch the encryption key" >&2; return 1; }
      if [ -z "$WHICH" ]; then
        KEY=$(az keyvault secret show --vault-name "$VAULT" --name "$NAME" --query value -o tsv) || return 1
      else
        VERSIONS=$(az keyvault secret list-versions --vault-name "$VAULT" --name "$NAME" \
          --query "sort_by([], &attributes.created)[].id" -o tsv) || return 1
        [ "$(echo "$VERSIONS" | grep -c .)" -gt 1 ] || return 1
        KEY=$(az keyvault secret show --id "$(echo "$VERSIONS" | tail -2 | head -1)" --query value -o tsv) || return 1
      fi ;;
    gcp)
      PROJECT=$(tofu_property "$DIR" "$CLOUD" GCP_PROJECT_ID)
      [ -n "$PROJECT" ] || { echo "GCP_PROJECT_ID must be set to fetch the encryption key" >&2; return 1; }
      VERSIONS=latest
      if [ -n "$WHICH" ]; then
        VERSIONS=$(gcloud secrets versions list "$NAME" --project="$PROJECT" --filter=state=ENABLED --sort-by=~createTime \
          --limit=2 --format="value(name)") || return 1
        [ "$(echo "$VERSIONS" | grep -c .)" -gt 1 ] || return 1
        VERSIONS=$(echo "$VERSIONS" | tail -1)
      fi
      KEY=$(gcloud secrets versions access "$VERSIONS" --secret="$NAME" --project="$PROJECT") || return 1 ;;
    *) echo "Unknown cloud $CLOUD of the encryption key" >&2; return 1 ;;
  esac
  [[ "$KEY" =~ ^[A-Za-z0-9+/=_-]{16,}$ ]] || { echo "The encryption key of env $ENV_NAME_VALUE is not a key of at least 16 characters" >&2; return 1; }
  echo "$KEY"
}

# tofu_settings <key> [migrating]: prints the value of TF_ENCRYPTION for the key.  When migrating, tofu may read a state that is not
# encrypted, and writes it encrypted.  Otherwise encryption is enforced.
tofu_settings() {
  local UNENCRYPTED="" METHOD="method = method.aes_gcm.env
  enforced = true"
  if [ -n "${2:-}" ]; then
    UNENCRYPTED='method "unencrypted" "migrate" {}'
    METHOD="method = method.aes_gcm.env
  fallback {
    method = method.unencrypted.migrate
  }"
  fi
  cat <<EOF
key_provider "pbkdf2" "env" {
  passphrase = "$1"
}
method "aes_gcm" "env" {
  keys = key_provider.pbkdf2.env
}
$UNENCRYPTED
state {
  $METHOD
}
plan {
  $METHOD
}
EOF
}

# Prints the value of TF_ENCRYPTION for the tofu runs on the state, or nothing if its env does not encrypt.
tofu_encryption_settings() {
  local STATE="$1" DIR CLOUD KEY MIGRATING=""
  DIR=$(tofu_config_dir "$STATE")
  CLOUD=$(basename "$STATE" .tfstate)
  CLOUD=${CLOUD#terraform.}
  CLOUD=${CLOUD%%-*}
  if [ "$(tofu_property "$DIR" "$CLOUD" TOFU_ENCRYPTION_ENABLED | tr '[:upper:]' '[:lower:]')" != "true" ]; then
    if tofu_state_is_encrypted "$STATE"; then
      echo "The tofu state $STATE is encrypted: set TOFU_ENCRYPTION_ENABLED=true in $DIR/afon.properties, or run 'tofu-key decrypt -c $CLOUD'" >&2
      return 1
    fi
    return 0
  fi
  KEY=$(tofu_key "$DIR" "$CLOUD") || return 1
  if [ -s "$STATE" ] && ! tofu_state_is_encrypted "$STATE"; then
    MIGRATING=migrating
  fi
  tofu_settings "$KEY" $MIGRATING
}

# tofu_warn_plain <config-dir>: warns if the env keeps its secrets in the store, but not the state and plans encrypted
tofu_warn_plain() {
  [ "$(tofu_property "$1" none SECRETS_STORE_ENABLED | tr '[:upper:]' '[:lower:]')" = "true" ] || return 0
  [ "$(tofu_property "$1" none TOFU_ENCRYPTION_ENABLED | tr '[:upper:]' '[:lower:]')" != "true" ] || return 0
  echo "WARNING: The secrets of $1 are in the secret store, but its tofu state and plans hold them in plain text: set TOFU_ENCRYPTION_ENABLED=true in $1/afon.properties" >&2
}

# Exports TF_ENCRYPTION for the tofu runs on the state, if its env encrypts.
tofu_use_encryption() {
  local SETTINGS
  SETTINGS=$(tofu_encryption_settings "$1") || return 1
  if [ -n "$SETTINGS" ]; then
    export TF_ENCRYPTION="$SETTINGS"
  else
    tofu_warn_plain "$(tofu_config_dir "$1")"
  fi
}

# Prints the content of the state, decrypted if it is encrypted.
tofu_state_content() {
  if ! tofu_state_is_encrypted "$1"; then
    cat "$1"
    return
  fi
  local SETTINGS DIR STATUS=0
  SETTINGS=$(tofu_encryption_settings "$1") || return 1
  # a dir with nothing but a copy of the state, which tofu reads as that of the local backend, with no init
  DIR=$(mktemp -d) || return 1
  cp "$1" "$DIR/terraform.tfstate" && ( cd "$DIR" && TF_ENCRYPTION="$SETTINGS" tofu state pull ) || STATUS=1
  rm -rf "$DIR"
  return $STATUS
}
