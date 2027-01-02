#!/usr/bin/env bash
# Sourced by the scripts that read or write the secret files, secret*.properties.  In the envs with SECRETS_STORE_ENABLED=true in
# afon.properties they are not files but secrets of the secret store of the cloud of the run, -c, one per file, which are read into memory
# only.  Else they are the files of the config dir.  It does as SecretFiles does for the ops commands.
source "$(dirname "${BASH_SOURCE[0]}")/../tofu/encryption.sh"

# secrets_required <config-dir>
secrets_required() {
  [ "$(tofu_property "$1" none SECRETS_STORE_ENABLED | tr '[:upper:]' '[:lower:]')" = "true" ]
}

# Prints the cloud of the run, whose secret store has the secrets of the env of the config dir.  SECRETS_RUN_CLOUD is that of a
# script that sources secret-source.sh, which sets CLOUD to its own arg.
secrets_cloud() {
  local FOUND
  for FOUND in "${CLOUD:-}" "${SECRETS_RUN_CLOUD:-}" "${AFON_CLOUD:-}"; do
    FOUND=$(echo "$FOUND" | tr '[:upper:]' '[:lower:]')
    case "$FOUND" in
      aws|azure|gcp) echo "$FOUND"; return ;;
    esac
  done
  echo "Give the cloud of the run, eg with '-c aws': SECRETS_STORE_ENABLED=true in $1/afon.properties needs it to tell which secret store to use" >&2
  return 1
}

# secret_name <cloud> <env> <project> <file>: the name of the secret of the file of the env in the secret store of the cloud.  A project
# stack, which has the PROJECT_ID and the ENV_NAME of the env it is made from, has secrets of its own.
secret_name() {
  local NAME="$4" OWNER="$2${3:+/$3}"
  if [ "$1" = "aws" ]; then
    echo "afon/$OWNER/secrets/$NAME"
  else
    echo "afon-${OWNER//[._\/]/-}-secrets-${NAME//./-}"
  fi
}

# secret_target <config-dir> <file-name>: sets TARGET_CLOUD, TARGET_NAME and, of the cloud, TARGET_REGION, TARGET_VAULT or TARGET_PROJECT
secret_target() {
  local ENV_NAME_VALUE PROJECT_ID_VALUE
  TARGET_REGION="" TARGET_VAULT="" TARGET_PROJECT=""
  TARGET_CLOUD=$(secrets_cloud "$1") || return 1
  ENV_NAME_VALUE=$(tofu_property "$1" "$TARGET_CLOUD" ENV_NAME)
  [ -n "$ENV_NAME_VALUE" ] || { echo "ENV_NAME must be set for the secrets of the store" >&2; return 1; }
  PROJECT_ID_VALUE=$(tofu_property "$1" "$TARGET_CLOUD" PROJECT_ID)
  TARGET_NAME=$(secret_name "$TARGET_CLOUD" "$ENV_NAME_VALUE" "$PROJECT_ID_VALUE" "$2")
  case "$TARGET_CLOUD" in
    aws) TARGET_REGION=$(tofu_property "$1" aws AWS_REGION) ;;
    azure)
      TARGET_VAULT=$(tofu_property "$1" azure AZURE_KEY_VAULT_NAME)
      [ -n "$TARGET_VAULT" ] || { echo "AZURE_KEY_VAULT_NAME must be set for the secrets of the store" >&2; return 1; } ;;
    gcp)
      TARGET_PROJECT=$(tofu_property "$1" gcp GCP_PROJECT_ID)
      [ -n "$TARGET_PROJECT" ] || { echo "GCP_PROJECT_ID must be set for the secrets of the store" >&2; return 1; } ;;
  esac
}

# secret_fetch <config-dir> <file-name>: prints the content of the secret of the file.  Exits with 3 if the store does not have it.
secret_fetch() {
  local TARGET_CLOUD TARGET_NAME TARGET_REGION TARGET_VAULT TARGET_PROJECT OUT ERRORS STATUS=0
  secret_target "$1" "$2" || return 1
  ERRORS=$(mktemp) || return 1
  case "$TARGET_CLOUD" in
    aws) OUT=$(aws secretsmanager get-secret-value --secret-id "$TARGET_NAME" --query SecretString --output text \
           ${TARGET_REGION:+--region "$TARGET_REGION"} 2> "$ERRORS") || STATUS=1 ;;
    # as JSON, which keeps the lines of the value as they are
    azure) OUT=$(az keyvault secret show --vault-name "$TARGET_VAULT" --name "$TARGET_NAME" --query value -o json 2> "$ERRORS") || STATUS=1
           [ $STATUS -ne 0 ] || OUT=$(printf '%s' "$OUT" | jq -r .) || STATUS=1 ;;
    gcp) OUT=$(gcloud secrets versions access latest --secret="$TARGET_NAME" --project="$TARGET_PROJECT" 2> "$ERRORS") || STATUS=1 ;;
  esac
  if [ $STATUS -ne 0 ]; then
    if grep -qE 'ResourceNotFoundException|SecretNotFound|NOT_FOUND' "$ERRORS"; then
      STATUS=3
    else
      cat "$ERRORS" >&2
    fi
  fi
  rm -f "$ERRORS"
  [ $STATUS -ne 0 ] || printf '%s\n' "$OUT"
  return $STATUS
}

# secret_store <config-dir> <file-name>: sets the secret of the file to what it reads from stdin, making it if need be.  The content is
# given to the cloud CLI on its stdin, so that it is not in the process list.
secret_store() {
  local TARGET_CLOUD TARGET_NAME TARGET_REGION TARGET_VAULT TARGET_PROJECT CONTENT ERRORS STATUS=0
  secret_target "$1" "$2" || return 1
  CONTENT=$(cat)
  ERRORS=$(mktemp) || return 1
  case "$TARGET_CLOUD" in
    aws)
      if ! printf '%s\n' "$CONTENT" | aws secretsmanager put-secret-value --secret-id "$TARGET_NAME" --secret-string file:///dev/stdin \
             ${TARGET_REGION:+--region "$TARGET_REGION"} > /dev/null 2> "$ERRORS"; then
        if grep -q ResourceNotFoundException "$ERRORS"; then
          printf '%s\n' "$CONTENT" | aws secretsmanager create-secret --name "$TARGET_NAME" --secret-string file:///dev/stdin \
            ${TARGET_REGION:+--region "$TARGET_REGION"} > /dev/null 2> "$ERRORS" || STATUS=1
        else
          STATUS=1
        fi
      fi ;;
    azure)
      printf '%s\n' "$CONTENT" | az keyvault secret set --vault-name "$TARGET_VAULT" --name "$TARGET_NAME" --file /dev/stdin \
        --output none 2> "$ERRORS" || STATUS=1 ;;
    gcp)
      if ! printf '%s\n' "$CONTENT" | gcloud secrets versions add "$TARGET_NAME" --data-file=- --project="$TARGET_PROJECT" \
             > /dev/null 2> "$ERRORS"; then
        if grep -q NOT_FOUND "$ERRORS"; then
          printf '%s\n' "$CONTENT" | gcloud secrets create "$TARGET_NAME" --data-file=- --replication-policy=automatic \
            --project="$TARGET_PROJECT" > /dev/null 2> "$ERRORS" || STATUS=1
        else
          STATUS=1
        fi
      fi ;;
  esac
  [ $STATUS -eq 0 ] || cat "$ERRORS" >&2
  rm -f "$ERRORS"
  return $STATUS
}

# Prints the clouds whose secret store the config dir says where to find
secrets_configured_clouds() {
  [ -z "$(tofu_property "$1" aws AWS_REGION)" ] || echo aws
  [ -z "$(tofu_property "$1" azure AZURE_SUBSCRIPTION)" ] || echo azure
  [ -z "$(tofu_property "$1" gcp GCP_PROJECT_ID)" ] || echo gcp
}

# secret_update_copies <config-dir> <file-name>: after a write of the common file, sets it to what is read from stdin in the stores of the
# other clouds that have it
secret_update_copies() {
  local CURRENT OTHER CONTENT STATUS
  CURRENT=$(secrets_cloud "$1") || return 1
  CONTENT=$(cat)
  for OTHER in $(secrets_configured_clouds "$1"); do
    [ "$OTHER" != "$CURRENT" ] || continue
    STATUS=0
    CLOUD=$OTHER secret_fetch "$1" "$2" > /dev/null 2>&1 || STATUS=$?
    if [ $STATUS -eq 0 ]; then
      printf '%s\n' "$CONTENT" | CLOUD=$OTHER secret_store "$1" "$2" || return 1
      echo "Updated the copy of $2 in the secret store of $OTHER" >&2
    elif [ $STATUS -ne 3 ]; then
      echo "Could not check for a copy of $2 in the secret store of $OTHER: compare them with 'config-secrets diff'" >&2
    fi
  done
}

# secret_available <file>: whether there may be secrets to read for the file, which need not be there if they are in the store
secret_available() {
  [ -f "$1" ] || secrets_required "$(dirname "$1")"
}

# secret_content <file>: prints the content of the secret file, from the secret store if its env keeps its secrets there
secret_content() {
  local DIR FILE_NAME STATUS=0
  DIR=$(dirname "$1")
  FILE_NAME=$(basename "$1")
  if ! secrets_required "$DIR"; then
    cat "$1"
    return
  fi
  if [ -f "$1" ] && grep -q '[^[:space:]]' "$1"; then
    echo "$1 must not be there, as SECRETS_STORE_ENABLED=true keeps the secrets in the secret store: 'config-secrets push' moves it there" >&2
    return 1
  fi
  secret_fetch "$DIR" "$FILE_NAME" || STATUS=$?
  [ $STATUS -eq 3 ] || return $STATUS
  # the secrets of all the clouds are in the common file, which every env has
  [ "$FILE_NAME" != "secret.properties" ] || { echo "The secret store has no secret of $FILE_NAME" >&2; return 1; }
}

# secret_replace <file> <command>...: writes to the file what the command prints, keeping the file as it is if the command fails.  The
# file is rewritten in place, so that it keeps its permissions, and stays a link if it is one.
secret_replace() {
  local FILE="$1" NEW STATUS=0
  shift
  NEW=$(mktemp) || return 1
  "$@" > "$NEW" && cat "$NEW" > "$FILE" || STATUS=1
  rm -f "$NEW"
  return $STATUS
}

# secret_write <file>: writes what it reads from stdin to the file, or, if its env keeps its secrets in the store, to the secret of the file
# in that of the cloud of the run, and for the common file in those of the other clouds that have it
secret_write() {
  local DIR FILE_NAME CONTENT
  DIR=$(dirname "$1")
  FILE_NAME=$(basename "$1")
  if ! secrets_required "$DIR"; then
    secret_replace "$1" cat
    return
  fi
  CONTENT=$(cat)
  printf '%s\n' "$CONTENT" | secret_store "$DIR" "$FILE_NAME" || return 1
  [ "$FILE_NAME" != "secret.properties" ] || printf '%s\n' "$CONTENT" | secret_update_copies "$DIR" "$FILE_NAME"
}

# Sets, as 'source' does, the properties of the secret file.  'eval' rather than 'source', which needs the content in a file.
secret_source() {
  local SECRET_CONTENT
  SECRET_CONTENT=$(secret_content "$1") || return 1
  eval "$SECRET_CONTENT"
}
