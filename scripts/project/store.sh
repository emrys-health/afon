#!/usr/bin/env bash
# Stores snapshots of the definition of a project stack in the object storage of a cloud, and retrieves them by a tag: AWS S3, Azure Blob
# Storage or GCP Cloud Storage, so that it can be shared with another deployer or a job, or recovered if the machine is lost.  As
# cdktf-store does for the state of the stacks, and config-vault for the config of an env.
#
# project-store {push|pull|delete <project-stack> <tag>|list [<project-stack>]} -c|--cloud {aws|azure|gcp|all} [--region <region>] [--account <name>] [--project <id>] [--force] [--dry-run]
#
# The cloud is required, to be clear which store is used: it is where the snapshot is kept, whatever cloud the project stack deploys to.  For
# push only, it can be all, which pushes to the stores of all three clouds, each in turn (one failing does not stop the others, but the exit
# status is then 1).  Then --region, --account and --project are not given: each cloud uses its config or defaults.
#
# What is stored, of the project stack in <afon-home>/projects/<project-stack>, are the files that the deployer owns:
#   project.yaml                            its definition
#   members.csv                             its members, which manage-identity keeps
#   secrets/**                              the secrets of its clients and the smoke members
# What 'manage-project-stack configure' makes again from them is left out (home, env-home), as are the backups of project.yaml (*.bak).
# The secrets are in plain text, so the store is private and encrypted, and versioned, so that what a push --force or a delete replaced
# can be recovered from the previous versions.  Restrict who can read the store.
#
# The tag is required by push, pull and delete, after the project stack.  It is free-form text of letters, digits and . _ -, eg a release, a git tag or a name.  The
# objects are named <project-stack>/<tag>/<file>, eg lon/v1/project.yaml, in the store of the cloud:
#   aws    the S3 bucket afon-projects-<account-id>, created on first push in the region of --region, else of the aws CLI
#   azure  the container afon-projects of the storage account of afon-azure.properties (AZURE_STORAGE_ACCOUNT) or --account
#   gcp    the Cloud Storage bucket afon-projects-<project-id>, created on first push in the location of --region, else
#          GCP_REGION of afon-gcp.properties
# (the bucket names of aws and gcp are global, hence the account or project in them.)  The account and project are read from the active
# config, or the config of the project stack's home when run by manage-project-stack run.
#
# 'push' stores the files of the project stack in the snapshot of the tag.  Replacing files that the snapshot already has needs --force.
# 'pull' compares the files of the snapshot with those of the project stack's dir, and writes back those that differ or are missing, readable
# by their owner only.  Overwriting the files that differ needs --force.  Files that the snapshot does not have are left alone.
# 'list' lists the snapshots, of the project stack if given, and 'delete' removes the snapshot of the tag.
#
# The project stack can be all, for push, pull and delete, to apply the action to all the project stacks: those of <afon-home>/projects that
# have a project.yaml, for push, and those that the snapshots of the tag hold, for pull and delete.  One failing does not stop the others, but
# the exit status is then 1.  So all is not the id of a project stack here.
#
# Requires jq and the CLI of the cloud (aws, az or gcloud), logged in with the permissions to list, read and write the objects, and to
# create the bucket or container on first push.
set -euo pipefail

usage(){
  echo "Usage: ${BASH_SOURCE[0]} {push|pull|delete <project-stack> <tag>|list [<project-stack>]} -c|--cloud {aws|azure|gcp|all} [--region <region>] [--account <name>] [--project <id>] [--force] [--dry-run]"
  echo "actions:  push   :  writes the project.yaml, members.csv and secrets of the project stack to the snapshot of the tag.  Refuses"
  echo "                    to replace files that the snapshot already has without --force"
  echo "          pull   :  writes the files held in the snapshot of the tag back into the project stack's dir, if they differ."
  echo "                    Refuses to overwrite the files that differ without --force"
  echo "          list   :  lists the snapshots, of the project stack if given"
  echo "          delete :  removes the snapshot of the tag"
  echo "cloud:      the cloud of the store: aws (S3), azure (Blob Storage) or gcp (Cloud Storage), given by -c or --cloud"
  echo "            (or AFON_CLOUD).  Required: there is no default.  For push only it can also be all, to push to the"
  echo "            stores of all clouds."
  echo "project-stack: the id of the project stack, eg lon, whose dir is AFON_HOME/projects/<project-stack>.  Required by push, pull"
  echo "            and delete.  all applies the action to all the project stacks: those of AFON_HOME/projects, for push, and those"
  echo "            of the snapshots of the tag, for pull and delete."
  echo "tag:        the tag of the snapshot, of letters, digits and . _ -.  Required by push, pull and delete, after the project stack."
  echo "region:     the AWS region or GCP location of the bucket created on first push.  Defaults to the one of the aws CLI,"
  echo "            or GCP_REGION of afon-gcp.properties.  Only for aws and gcp."
  echo "account:    the Azure storage account.  Defaults to AZURE_STORAGE_ACCOUNT of afon-azure.properties.  Only for azure."
  echo "project:    the GCP project.  Defaults to GCP_PROJECT_ID of afon-gcp.properties.  Only for gcp."
  echo "force:      the flag to let push replace files of the snapshot, and pull overwrite the files that differ."
  echo "dry-run:    the flag to report what would be done, without writing anything."
  echo "The afon home is the global one (--home, AFON_HOME)."
}

STORE_NAME="afon-projects"

ACTION="${1:-}"
shift || true
case "$ACTION" in
  -h|--help) usage; exit 0 ;;
esac

TAG=
PROJECT_STACK=
REGION=
ACCOUNT=
STORE_PROJECT=
FORCE=false
DRY_RUN=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --region)
      REGION="$2"; shift 2 ;;
    --account)
      ACCOUNT="$2"; shift 2 ;;
    --project)
      STORE_PROJECT="$2"; shift 2 ;;
    --force)
      FORCE=true; shift ;;
    --dry-run)
      DRY_RUN=true; shift ;;
    --help|-h)
      usage; exit 0 ;;
    --)
      # Separates the options of the script, which the command may pass on.
      shift ;;
    -*)
      echo "Unknown option: $1" >&2; usage; exit 1 ;;
    *)
      # list takes only the project stack, the other actions the project stack, then the tag.
      if [ -z "$PROJECT_STACK" ]; then
        PROJECT_STACK="$1"
      elif [ "$ACTION" != "list" ] && [ -z "$TAG" ]; then
        TAG="$1"
      else
        echo "Unexpected arg: $1" >&2; usage; exit 1
      fi
      shift ;;
  esac
done

case "$ACTION" in
  push|pull|delete|list) ;;
  *) usage; exit 1 ;;
esac
# list has all the project stacks without one, so all is that
[ "$ACTION" == "list" ] && [ "$PROJECT_STACK" == "all" ] && PROJECT_STACK=

# The project stack id is a lower-case DNS label of at most 30 characters, which also keeps it from naming a path.
if [ -n "$PROJECT_STACK" ] && { [ ${#PROJECT_STACK} -gt 30 ] || [[ ! "$PROJECT_STACK" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]]; }; then
  echo "Invalid project stack id $PROJECT_STACK: it must be a lower-case DNS label of at most 30 characters, eg xyz-yyyy-nnnn" >&2; exit 1
fi
if [ "$ACTION" != "list" ] && [ -z "$PROJECT_STACK" ]; then
  echo "Missing project stack, required by $ACTION" >&2
  usage; exit 1
fi

# The cloud is required, so that it is always clear which store is used.  all is accepted by push only.
CLOUD_GIVEN=$(echo "${CLOUD:-}" | tr '[:upper:]' '[:lower:]')
if [ -z "$CLOUD_GIVEN" ]; then
  echo "Missing cloud, required by project-store: specify -c|--cloud {aws|azure|gcp|all} or set AFON_CLOUD" >&2
  usage; exit 1
fi
if [ "$CLOUD_GIVEN" == "all" ]; then
  if [ "$ACTION" != "push" ]; then
    echo "Cloud all is for push only: $ACTION needs one of aws, azure or gcp" >&2
    usage; exit 1
  fi
  if [ -n "$REGION" ] || [ -n "$ACCOUNT" ] || [ -n "$STORE_PROJECT" ]; then
    echo "--region, --account and --project are for one cloud: with cloud all, each cloud uses its config or defaults" >&2
    exit 1
  fi
fi

AFON_HOME="${AFON_HOME:-$HOME/.afon}"
PROJECT_DIR="$AFON_HOME/projects/$PROJECT_STACK"

# What follows is independent of the cloud.  The files are named by their path relative to the project stack's dir.

# Prints the paths of the local files of the project stack that are stored.
local_files(){
  cd "$PROJECT_DIR" 2>/dev/null || return 0
  [ -f project.yaml ] && echo "project.yaml"
  [ -f members.csv ] && echo "members.csv"
  [ -d secrets ] && find secrets -type f
  return 0
}

# Prints the paths, relative to the snapshot, of the objects of the snapshot.
remote_files(){
  local PREFIX="$PROJECT_STACK/$TAG/" KEY KEYS
  KEYS=$(store_keys "$PREFIX") || { access_hint read; exit 1; }
  printf '%s\n' "$KEYS" | while IFS= read -r KEY ; do {
    [ -z "$KEY" ] && continue
    echo "${KEY#$PREFIX}"
  } done || true
}

push(){
  local FILES COUNT REL EXISTING=() REMOTE
  FILES=$(local_files)
  COUNT=$(printf '%s' "$FILES" | grep -c . || true)
  if [ "$COUNT" -eq 0 ] || ! printf '%s\n' "$FILES" | grep -qx 'project.yaml'; then
    fail "No project.yaml to push for project stack $PROJECT_STACK in $PROJECT_DIR"
  fi
  if [ "$DRY_RUN" == "true" ]; then
    echo "$PROJECT_STACK/$TAG: would store $COUNT files from $PROJECT_DIR"
    printf '%s\n' "$FILES" | sed 's/^/  /'
    return
  fi
  if ! store_exists; then
    store_create || { access_hint create; fail "Failed to create $BUCKET"; }
  fi
  # The files that the snapshot already has are replaced only with --force.
  REMOTE=$(remote_files)
  for REL in $FILES ; do {
    if printf '%s\n' "$REMOTE" | grep -qxF -- "$REL"; then
      EXISTING+=("$REL")
    fi
  } done
  if [ ${#EXISTING[@]} -gt 0 ] && [ "$FORCE" != "true" ]; then
    printf '%s\n' "${EXISTING[@]}" | sed 's/^/  /' >&2
    fail "$PROJECT_STACK/$TAG already has ${#EXISTING[@]} of these files.  Use --force to replace them, or delete them first."
  fi
  for REL in $FILES ; do {
    store_put "$PROJECT_DIR/$REL" "$PROJECT_STACK/$TAG/$REL" || { access_hint write; fail "Failed to store $REL"; }
    echo "$REL: stored"
  } done
  echo "$PROJECT_STACK/$TAG: stored $COUNT files in $BUCKET"
}

pull(){
  if ! store_exists; then
    fail "No store $BUCKET: nothing was pushed yet"
  fi
  local FILES REL
  FILES=$(remote_files)
  if [ -z "$FILES" ]; then
    fail "No snapshot of project stack $PROJECT_STACK tagged $TAG: see project-store list $PROJECT_STACK"
  fi
  # The files are all downloaded first, so that a failure leaves the project stack's dir alone, and so that they can be compared
  # with those in it.
  umask 077
  rm -rf "$WORK_DIR/pull"
  for REL in $FILES ; do {
    # Only plain relative paths are taken, whatever the store holds.
    if [[ "$REL" == /* ]] || [[ "/$REL/" == */../* ]]; then
      fail "$REL: not a plain path"
    fi
    mkdir -p "$WORK_DIR/pull/$(dirname "$REL")"
    store_get "$PROJECT_STACK/$TAG/$REL" "$WORK_DIR/pull/$REL" || { access_hint read; fail "Failed to read $REL"; }
  } done

  local CHANGED=() ADDED=() UNCHANGED=0
  for REL in $FILES ; do {
    if [ ! -f "$PROJECT_DIR/$REL" ]; then
      ADDED+=("$REL")
    elif cmp -s "$WORK_DIR/pull/$REL" "$PROJECT_DIR/$REL"; then
      UNCHANGED=$((UNCHANGED + 1))
    else
      CHANGED+=("$REL")
    fi
  } done
  for REL in ${CHANGED[@]+"${CHANGED[@]}"} ; do echo "$REL: differs from $PROJECT_STACK/$TAG" ; done
  for REL in ${ADDED[@]+"${ADDED[@]}"} ; do echo "$REL: missing from $PROJECT_DIR" ; done
  echo "$UNCHANGED files unchanged, ${#CHANGED[@]} changed and ${#ADDED[@]} missing in $PROJECT_DIR"

  if [ ${#CHANGED[@]} -eq 0 ] && [ ${#ADDED[@]} -eq 0 ]; then
    echo "Project stack dir $PROJECT_DIR is up to date with $PROJECT_STACK/$TAG"
    return
  fi
  if [ "$DRY_RUN" == "true" ]; then
    echo "$PROJECT_STACK/$TAG: would write $((${#CHANGED[@]} + ${#ADDED[@]})) files to $PROJECT_DIR$([ ${#CHANGED[@]} -gt 0 ] && [ "$FORCE" != "true" ] && echo ", with --force")"
    return
  fi
  if [ ${#CHANGED[@]} -gt 0 ] && [ "$FORCE" != "true" ]; then
    fail "Project stack dir $PROJECT_DIR has ${#CHANGED[@]} files that differ from $PROJECT_STACK/$TAG.  Use --force to overwrite them."
  fi
  for REL in ${CHANGED[@]+"${CHANGED[@]}"} ${ADDED[@]+"${ADDED[@]}"} ; do {
    mkdir -p "$PROJECT_DIR/$(dirname "$REL")"
    cp "$WORK_DIR/pull/$REL" "$PROJECT_DIR/$REL"
    chmod 600 "$PROJECT_DIR/$REL"
    echo "$REL: written to $PROJECT_DIR"
  } done
  echo "Pulled $((${#CHANGED[@]} + ${#ADDED[@]})) files from $PROJECT_STACK/$TAG to $PROJECT_DIR"
}

list(){
  if ! store_exists; then
    echo "No store $BUCKET: nothing was pushed yet"
    return
  fi
  local PREFIX="" OBJECTS
  [ -n "$PROJECT_STACK" ] && PREFIX="$PROJECT_STACK/"
  OBJECTS=$(store_objects "$PREFIX") || { access_hint read; exit 1; }
  # Each key is <project-stack>/<tag>/<file>: one line per project stack and tag, with the number of files and the time of the latest,
  # and the type of the project stack, the role in the project.yaml of the snapshot.
  local STACK_ID SNAPSHOT_TAG COUNT CHANGED TYPE
  printf '%s\n' "$OBJECTS" | awk -F'\t' 'NF >= 2 { split($1, p, "/"); k = p[1] "\t" p[2]; n[k]++; if ($2 > c[k]) c[k] = $2 }
      END { for (k in n) print k "\t" n[k] (n[k] == 1 ? " file" : " files") "\tchanged " c[k] }' \
    | sort -t$'\t' -k4,4r \
    | while IFS=$'\t' read -r STACK_ID SNAPSHOT_TAG COUNT CHANGED ; do {
      TYPE=$(snapshot_type "$STACK_ID" "$SNAPSHOT_TAG")
      printf '%s\t%s\t%s\t%s\t%s\n' "$STACK_ID" "$TYPE" "$SNAPSHOT_TAG" "$COUNT" "$CHANGED"
    } done | column -t -s$'\t'
}

# Prints the type of the project stack of a snapshot: the role in its project.yaml, identity, data or tre, which is the default as it is in
# the file; ? if the snapshot has no readable project.yaml.
snapshot_type(){
  local FILE="$WORK_DIR/type.yaml"
  rm -f "$FILE"
  store_get "$1/$2/project.yaml" "$FILE" > /dev/null 2>&1 || { echo "?"; return; }
  awk '/^projectStack:/ { in_section = 1; next }
       /^[^ #]/ { in_section = 0 }
       in_section && $1 == "role:" { role = $2; gsub(/["\047]/, "", role); found = 1; exit }
       END { print (found && role != "") ? role : "tre" }' "$FILE"
}

delete(){
  if ! store_exists; then
    fail "No store $BUCKET: nothing was pushed yet"
  fi
  local FILES REL COUNT
  FILES=$(remote_files)
  COUNT=$(printf '%s' "$FILES" | grep -c . || true)
  if [ "$COUNT" -eq 0 ]; then
    fail "No snapshot of project stack $PROJECT_STACK tagged $TAG: see project-store list $PROJECT_STACK"
  fi
  if [ "$DRY_RUN" == "true" ]; then
    echo "$PROJECT_STACK/$TAG: would delete $COUNT files"
    printf '%s\n' "$FILES" | sed 's/^/  /'
    return
  fi
  for REL in $FILES ; do {
    store_delete "$PROJECT_STACK/$TAG/$REL" || { access_hint write; fail "Failed to delete $REL"; }
    echo "$REL: deleted"
  } done
  echo "$PROJECT_STACK/$TAG: deleted $COUNT files from $BUCKET"
}

# Prints the ids of the project stacks that the action applies to, when it is given all: for push those of the afon home that have a
# project.yaml, for pull and delete those that the snapshots of the tag hold.
all_project_stacks(){
  local DIR ID
  if [ "$ACTION" == "push" ]; then
    for DIR in "$AFON_HOME"/projects/*/ ; do {
      [ -f "$DIR/project.yaml" ] || continue
      ID=$(basename "$DIR")
      if [ ${#ID} -le 30 ] && [[ "$ID" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]] && [ "$ID" != "all" ]; then
        echo "$ID"
      else
        echo "Skipping $DIR: $ID is not the id of a project stack" >&2
      fi
    } done
  else
    store_exists || fail "No store $BUCKET: nothing was pushed yet"
    store_keys "" | awk -F/ -v tag="$TAG" '$2 == tag { print $1 }' | sort -u
  fi
}

# Runs the action on each of the project stacks, each in a subshell, as it stops with exit, so that a failure on one does not keep the
# others from being done.
run_on_all(){
  local IDS ID FAILED=()
  IDS=$(all_project_stacks)
  [ -n "$IDS" ] || fail "No project stack to $ACTION$([ "$ACTION" == "push" ] && echo " in $AFON_HOME/projects" || echo ": no snapshot tagged $TAG")"
  for ID in $IDS ; do {
    PROJECT_STACK="$ID"
    PROJECT_DIR="$AFON_HOME/projects/$ID"
    echo "== $ACTION $ID/$TAG"
    ( $ACTION ) || FAILED+=("$ID")
  } done
  if [ ${#FAILED[@]} -gt 0 ]; then
    echo "Failed to $ACTION: ${FAILED[*]}" >&2
    exit 1
  fi
}

# Runs the action on the cloud CLOUD.  It is run in a subshell, as it stops with exit, so that with cloud all a failure
# on one cloud does not keep the others from being pushed.
run_on_cloud(){
  source "$AFON_ROOT/scripts/store/object-store-source.sh"
  check_store_options
  # The env whose config says the account or project of the store: the active one, which is that of the project stack's home when run in it.
  STORE_ENV="${CONFIG_ENV:-}"
  if [ -z "$STORE_ENV" ] && [ -L "$AFON_HOME/config" ]; then
    STORE_ENV=$(basename "$(readlink "$AFON_HOME/config")")
    STORE_ENV="${STORE_ENV#config-}"
  fi

  check_tools
  case "$ACTION" in
    push|pull|delete)
      check_tag
      set_store "$STORE_NAME"
      if [ "$PROJECT_STACK" == "all" ]; then
        echo "Running $ACTION of all the project stacks tagged $TAG on $STORE_CLOUD in $BUCKET"
        run_on_all
      else
        echo "Running $ACTION of $PROJECT_STACK/$TAG on $STORE_CLOUD in $BUCKET"
        $ACTION
      fi
      ;;
    list)
      set_store "$STORE_NAME"
      echo "Running list${PROJECT_STACK:+ of $PROJECT_STACK} on $STORE_CLOUD in $BUCKET"
      list
      ;;
  esac
}

if [ "$CLOUD_GIVEN" == "all" ]; then
  FAILED=()
  for CLOUD in aws azure gcp ; do {
    echo "== Pushing to $CLOUD"
    ( run_on_cloud ) || FAILED+=("$CLOUD")
  } done
  if [ ${#FAILED[@]} -gt 0 ]; then
    echo "Failed to push to: ${FAILED[*]}" >&2
    exit 1
  fi
else
  run_on_cloud
fi
