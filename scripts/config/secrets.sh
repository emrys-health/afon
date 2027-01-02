#!/usr/bin/env bash
# The secrets of an env, ie the content of its secret*.properties files:
#
# config-secrets {generate|push|pull|edit <file>|list|diff} [-c|--cloud {aws|azure|gcp}] [-e|--env|--config-env <env>]
#
# With SECRETS_STORE_ENABLED=true in afon.properties each file is a secret of the secret store of the cloud.  'push' writes the secret
# files of the config dir to the store, and removes each once it is read back from it; with '-c all' it does so for each cloud that the
# config says where to find, secret-<cloud>.properties going to its cloud only.  'edit' opens one in $EDITOR, as a copy that only the
# user can read and that is removed after, and writes it back, to the other clouds that have it too for secret.properties.  'generate'
# sets random values for the secrets of secret.properties that are the deployer's to choose and are not set, without showing them,
# and never replaces one that is set.  'pull'
# writes the files of the store back into the config dir, readable only by the user, eg to stop keeping them in the store; it never replaces a file
# that differs.  'list'
# prints the files that the store of the cloud has.  'diff' compares secret.properties of that store with that of the others.
# Without the property, 'edit' and 'generate' work on the files.
# Requires the CLI of each cloud, logged in with the permission to read, and for 'generate', 'push' and 'edit' to write, the secrets.
# 'generate' requires openssl.
usage(){
  echo "Usage: config-secrets {generate|push|pull|edit <file>|list|diff} [-c|--cloud {aws|azure|gcp|all}] [-e|--env <env>]"
  echo "actions:  generate :  sets random values for the secrets of secret.properties that are the deployer's to choose and are not set"
  echo "          push     :  writes the secret files of the config dir to the secret store, and removes each once read back from it"
  echo "          pull     :  writes the files of the secret store back into the config dir, never replacing one that differs"
  echo "          edit     :  opens the file of the secret store in \$EDITOR, and writes it back"
  echo "          list     :  prints the files that the secret store has"
  echo "          diff     :  compares secret.properties of the secret stores of the clouds, by the names of the properties"
  echo "cloud:    -c all, for push, pull, list and diff, is each cloud that the config says where to find"
}

# before the config is read, which the help does not need
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
esac

ALL_CLOUDS_ASKED=""
if [ "${CLOUD:-}" = "all" ]; then
  ALL_CLOUDS_ASKED=true
  CLOUD=""
fi
source $AFON_ROOT/scripts/config/afon-source.sh "${CLOUD:-}"
set -euo pipefail
source $AFON_ROOT/scripts/config/secret-files.sh
source $AFON_ROOT/scripts/config/diff-source.sh

ACTION="${1:-}"
case "$ACTION" in generate|push|pull|edit|list|diff) ;; *) usage; exit 1 ;; esac
CONFIG_DIR="${AFON_CONFIG_DIR:-$AFON_HOME/config}"

if [ "$ACTION" = "edit" ]; then
  [ -n "${2:-}" ] || { usage; exit 1; }
  FILE="$CONFIG_DIR/$(basename "$2")"
  WORK=$(mktemp -d)
  trap 'rm -rf "$WORK"' EXIT
  (umask 077 && secret_content "$FILE" > "$WORK/$(basename "$FILE")")
  cp "$WORK/$(basename "$FILE")" "$WORK/before"
  ${EDITOR:-vi} "$WORK/$(basename "$FILE")"
  if cmp -s "$WORK/before" "$WORK/$(basename "$FILE")"; then
    echo "$(basename "$FILE"): unchanged"
  else
    secret_write "$FILE" < "$WORK/$(basename "$FILE")"
    echo "$(basename "$FILE"): updated"
  fi
  exit 0
fi

# The secrets that the env's own setup creates a client or a login with, so that any random value will do.  Not eg the passwords of the
# databases, which are those of a server that is there already.
GENERATED="OAUTH2_CLIENT_SECRET OAUTH2_COOKIE_SECRET POMERIUM_SHARED_SECRET POMERIUM_COOKIE_SECRET POLARIS_SECRET
  KEYCLOAK_BOOTSTRAP_ADMIN_PASSWORD GITEA_ADMIN_PASSWORD JUPYTER_VNC_PASSWORD"

# whether the properties, in the first arg, give the name of the second a value
is_set(){
  printf '%s\n' "$1" | grep -qE "^[[:space:]]*$2[[:space:]]*[=:][[:space:]]*[^[:space:]]"
}

# Prints the content of the file of the config dir, or of its secret, which may be in neither
current_content(){
  local STATUS=0
  if ! secrets_required "$CONFIG_DIR"; then
    [ ! -f "$CONFIG_DIR/$1" ] || cat "$CONFIG_DIR/$1"
    return
  fi
  if [ -f "$CONFIG_DIR/$1" ] && grep -q '[^[:space:]]' "$CONFIG_DIR/$1"; then
    echo "$CONFIG_DIR/$1 must not be there, as SECRETS_STORE_ENABLED=true keeps the secrets in the secret store: 'config-secrets push' moves it there" >&2
    return 1
  fi
  secret_fetch "$CONFIG_DIR" "$1" || STATUS=$?
  [ $STATUS -eq 3 ] || return $STATUS
}

generate(){
  local CONTENT OWN="" NAME VALUE OTHER STATUS CURRENT="" ADDED=""
  command -v openssl > /dev/null 2>&1 || { echo "Requires openssl on the PATH" >&2; exit 1; }
  if secrets_required "$CONFIG_DIR"; then
    CURRENT=$(secrets_cloud "$CONFIG_DIR")
  fi
  CONTENT=$(current_content secret.properties)
  [ -z "$CURRENT" ] || OWN=$(current_content "secret-$CURRENT.properties")
  # with none in this store but some in that of another cloud, new values would replace theirs
  if [ -n "$CURRENT" ] && [ -z "$CONTENT" ]; then
    for OTHER in $(secrets_configured_clouds "$CONFIG_DIR") ; do {
      [ "$OTHER" != "$CURRENT" ] || continue
      STATUS=0
      CLOUD=$OTHER secret_fetch "$CONFIG_DIR" secret.properties > /dev/null || STATUS=$?
      [ $STATUS -eq 3 ] && continue
      [ $STATUS -ne 0 ] || echo "The secret store of $OTHER has secret.properties, and that of $CURRENT does not: run 'config-secrets generate -c $OTHER'" >&2
      exit 1
    } done
  fi
  for NAME in $GENERATED ; do {
    is_set "$CONTENT" "$NAME" || is_set "$OWN" "$NAME" && continue
    # Pomerium takes 32 bytes in base64
    case "$NAME" in
      POMERIUM_*) VALUE=$(openssl rand -base64 32) ;;
      *) VALUE=$(openssl rand -hex 32) ;;
    esac
    # in the env of awk, rather than its args, which others can see
    CONTENT=$(printf '%s\n' "$CONTENT" | NAME="$NAME" VALUE="$VALUE" awk '
      $0 ~ "^[[:space:]]*" ENVIRON["NAME"] "[[:space:]]*[=:]" { if (!done) print ENVIRON["NAME"] "=" ENVIRON["VALUE"]; done = 1; next }
      { print }
      END { if (!done) print ENVIRON["NAME"] "=" ENVIRON["VALUE"] }')
    ADDED="$ADDED $NAME"
  } done
  if [ -n "$ADDED" ]; then
    printf '%s\n' "$CONTENT" | secret_write "$CONFIG_DIR/secret.properties"
    for NAME in $ADDED ; do echo "$NAME: generated" ; done
  else
    echo "Nothing to generate: every secret that can be is set"
  fi
  [ -n "$CURRENT" ] || return 0
  # every cloud of the env needs the common file
  for OTHER in $(secrets_configured_clouds "$CONFIG_DIR") ; do {
    [ "$OTHER" != "$CURRENT" ] || continue
    STATUS=0
    CLOUD=$OTHER secret_fetch "$CONFIG_DIR" secret.properties > /dev/null || STATUS=$?
    if [ $STATUS -eq 3 ] && [ -n "$CONTENT" ]; then
      printf '%s\n' "$CONTENT" | CLOUD=$OTHER secret_store "$CONFIG_DIR" secret.properties
      echo "secret.properties: copied to the secret store of $OTHER"
    fi
  } done
}

if [ "$ACTION" = "generate" ]; then
  generate
  exit 0
fi

# 'pull' also once the property is no longer set
[ "$ACTION" = "pull" ] || secrets_required "$CONFIG_DIR" || { echo "Set SECRETS_STORE_ENABLED=true in $CONFIG_DIR/afon.properties first" >&2; exit 1; }
if [ -n "$ALL_CLOUDS_ASKED" ]; then
  CLOUDS=$(secrets_configured_clouds "$CONFIG_DIR" | xargs)
  [ -n "$CLOUDS" ] || { echo "Set AWS_REGION, AZURE_SUBSCRIPTION or GCP_PROJECT_ID to say where the secret stores are" >&2; exit 1; }
else
  CLOUDS=$(secrets_cloud "$CONFIG_DIR")
fi
FILE_NAMES="secret.properties secret-aws.properties secret-azure.properties secret-gcp.properties"

# whether the store of the cloud has the content for the file
has_content(){
  local STORED
  STORED=$(CLOUD=$1 secret_fetch "$CONFIG_DIR" "$2" 2>/dev/null) && [ "$STORED" = "$3" ]
}

push(){
  local NAME LOCAL CONTENT TARGETS OWN TARGET LACKING PUSHED=0
  for NAME in $FILE_NAMES ; do {
    LOCAL="$CONFIG_DIR/$NAME"
    [ -f "$LOCAL" ] && grep -q '[^[:space:]]' "$LOCAL" || continue
    TARGETS="$CLOUDS"
    if [ "$NAME" != "secret.properties" ]; then
      OWN=${NAME#secret-}
      OWN=${OWN%.properties}
      case " $CLOUDS " in
        *" $OWN "*) TARGETS="$OWN" ;;
        *) echo "$NAME: kept, push it with -c $OWN"; continue ;;
      esac
    fi
    CONTENT=$(cat "$LOCAL")
    for TARGET in $TARGETS ; do {
      printf '%s\n' "$CONTENT" | CLOUD=$TARGET secret_store "$CONFIG_DIR" "$NAME"
      has_content "$TARGET" "$NAME" "$CONTENT" || { echo "$NAME: not read back from the store of $TARGET, so kept" >&2; exit 1; }
      echo "$NAME: written to the secret store of $TARGET"
      PUSHED=$((PUSHED + 1))
    } done
    LACKING=""
    if [ "$NAME" = "secret.properties" ]; then
      # the common file is removed only once every cloud of the env has it
      for TARGET in $(secrets_configured_clouds "$CONFIG_DIR") ; do {
        has_content "$TARGET" "$NAME" "$CONTENT" || LACKING="$LACKING $TARGET"
      } done
    fi
    if [ -n "$LACKING" ]; then
      echo "$NAME: kept, as the store of$LACKING does not have it: push it with -c all"
    else
      rm "$LOCAL"
      echo "$NAME: removed from $CONFIG_DIR"
    fi
  } done
  [ "$PUSHED" -gt 0 ] || echo "No secret file in $CONFIG_DIR to push"
}

list(){
  local TARGET NAME STATUS
  for TARGET in $CLOUDS ; do {
    for NAME in $FILE_NAMES ; do {
      STATUS=0
      CLOUD=$TARGET secret_fetch "$CONFIG_DIR" "$NAME" > /dev/null || STATUS=$?
      case $STATUS in
        0) echo "$TARGET: $NAME" ;;
        3) ;;
        *) exit 1 ;;
      esac
    } done
  } done
}

# writes each file of the stores into the config dir.  secret.properties has a copy in each store, which are to be the same, and
# secret-<cloud>.properties is that of its cloud
pull(){
  local NAME TARGET OWN CONTENT FETCHED FROM STATUS LOCAL FOUND=0 FAILED=0
  for NAME in $FILE_NAMES ; do {
    CONTENT="" FROM=""
    for TARGET in $CLOUDS ; do {
      if [ "$NAME" != "secret.properties" ]; then
        OWN=${NAME#secret-}
        [ "${OWN%.properties}" = "$TARGET" ] || continue
      fi
      STATUS=0
      FETCHED=$(CLOUD=$TARGET secret_fetch "$CONFIG_DIR" "$NAME") || STATUS=$?
      [ $STATUS -ne 3 ] || continue
      [ $STATUS -eq 0 ] || exit 1
      if [ -n "$FROM" ] && [ "$FETCHED" != "$CONTENT" ]; then
        echo "$NAME: not written, as the stores of $FROM and $TARGET differ: see 'config-secrets diff -c all', or pull one with -c <cloud>" >&2
        FAILED=1 FROM=""
        break
      fi
      CONTENT="$FETCHED" FROM="$TARGET"
    } done
    [ -n "$FROM" ] || continue
    FOUND=1
    LOCAL="$CONFIG_DIR/$NAME"
    if [ -f "$LOCAL" ] && grep -q '[^[:space:]]' "$LOCAL"; then
      if [ "$(cat "$LOCAL")" = "$CONTENT" ]; then
        echo "$NAME: already in $CONFIG_DIR"
      else
        echo "$NAME: kept, as that of $CONFIG_DIR differs from that of the store of $FROM: remove it to pull it" >&2
        FAILED=1
      fi
      continue
    fi
    (umask 077 && printf '%s\n' "$CONTENT" > "$LOCAL")
    chmod 600 "$LOCAL"
    echo "$NAME: written to $CONFIG_DIR from the secret store of $FROM"
  } done
  [ "$FOUND" -ne 0 ] || [ "$FAILED" -ne 0 ] || echo "The secret store has no secret file to pull"
  if [ "$FOUND" -ne 0 ] && secrets_required "$CONFIG_DIR"; then
    echo "Set SECRETS_STORE_ENABLED=false in $CONFIG_DIR/afon.properties to use these files: other commands refuse to run while both are there."
  fi
  return $FAILED
}

# compares the common file of the clouds, whose copies are to be the same
diff_clouds(){
  local FIRST="" CONTENT OTHER OTHER_CONTENT DIFFERENCES
  for OTHER in $CLOUDS $(secrets_configured_clouds "$CONFIG_DIR") ; do {
    [ "$OTHER" != "$FIRST" ] || continue
    if ! OTHER_CONTENT=$(CLOUD=$OTHER secret_fetch "$CONFIG_DIR" secret.properties); then
      echo "$OTHER: no secret.properties, or it cannot be read"
    elif [ -z "$FIRST" ]; then
      FIRST="$OTHER"
      CONTENT="$OTHER_CONTENT"
    else
      DIFFERENCES=$(diff_properties <(printf '%s\n' "$CONTENT") <(printf '%s\n' "$OTHER_CONTENT") "$FIRST" "$OTHER")
      echo "secret.properties of $FIRST and $OTHER: ${DIFFERENCES:+they differ}${DIFFERENCES:-no property differs}"
      [ -z "$DIFFERENCES" ] || echo "$DIFFERENCES"
    fi
  } done
}

case "$ACTION" in
  push) push ;;
  pull) pull ;;
  list) list ;;
  diff) diff_clouds ;;
esac
