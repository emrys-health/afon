#!/usr/bin/env bash
# Stores snapshots of a project stack in the object storage of a cloud, and retrieves them by a tag: AWS S3, Azure Blob Storage or GCP Cloud
# Storage, so that it can be shared with another deployer or a job, or recovered if the machine is lost.  A snapshot has all that a project stack
# is on a machine: its definition, its config and the state of its stacks.
#
# project-store {push|pull|delete <project-stack> <tag>|list [<project-stack>]} -c|--cloud {aws|azure|gcp|all} [--region <region>] [--account <name>] [--project <id>] [--with-needs] [--with-kubeconfigs] [--unless-newer] [--force] [--dry-run]
#
# The cloud is required, to be clear which store is used: it is where the snapshot is kept, whatever cloud the project stack deploys to.  For
# push only, it can be all, which pushes to the stores of all three clouds, each in turn (one failing does not stop the others, but the exit
# status is then 1).  Then --region, --account and --project are not given: each cloud uses its config or defaults.
#
# What is stored of a project stack, as <name in the snapshot>:
#   <afon-home>/projects/<project-stack>    project.yaml, members.csv (which manage-identity keeps) and secrets/**, the secrets of its clients and
#                                           the smoke members
#   <afon-home>/config-<project-stack>      config/<file>: the config files (see config-files.sh) and the project.yaml that configure copied there
#   <afon-home>/cdktf-<project-stack>       cdktf/terraform.<stack-id>.tfstate, the tofu states, and cdktf/stacks/**, their plans
#   <afon-home>/logs/<project-stack>.last-run   last-run: how the last up, down or nightly of it ended
# and config-stale, empty, if project.yaml had changed since the project stack was configured.  The times of files are not stored: pull sets that of
# the copy of project.yaml in the config, so that it looks changed since it was configured only if it was where it was pushed from.
# Left out are what is made again where it is pulled: home and env-home, the kubeconfigs (kube/), .terraform, and the backups of project.yaml
# and of the states.
# The config, the states and the plans name files of the afon home, eg the kubeconfig of the identity, so the afon home is stored as
# @AFON_HOME@, which pull replaces with the one that it writes to.
#
# The secrets, config and states are in plain text, so the store is private and encrypted, and versioned, so that what a push or a delete
# replaced can be recovered from the previous versions.  Restrict who can read the store: whoever can, has the admin secrets.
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
# 'push' stores the files of the project stack in the snapshot of the tag, and 'pull' writes those of the snapshot back, readable by their owner
# only.  Both compare the two first, and write only what differs or is missing.  Which of the two is newer is told by the tofu states, by their
# lineage and serial, and by the states that a down has removed:
#   the one written is older    push replaces the files.  pull replaces the states and plans, but other files that differ need --force
#   the one written is newer    needs --force
#   it cannot be told           files that differ need --force.  It cannot be told of a project stack with no state, or whose states differ
#                               in both directions, or are of different lineages
# Files that are only where they are written to are left alone.
# 'list' lists the snapshots, of the project stack if given, and 'delete' removes the snapshot of the tag.
#
# --with-needs, for push and pull, takes too the project stacks that the project stack needs, and those that they need: the identity and the
# Data Providers that its project.yaml names.  Each is stored under its own id, with the same tag, so one that several project stacks need, eg
# the identity, is stored once.  One that there is nothing of to take is left out, and one that is newer where it would be written is kept, and
# neither is a failure.
#
# --with-kubeconfigs, for pull, then fetches the kubeconfigs, which are not stored, of the clusters that the states of the project stacks pulled
# have, each with manage-project-stack run <project-stack> <cloud>-update-kube-config <stack>, so it needs the CLI of that cloud logged in, with
# access to the cluster.  One that fails is only a warning.
#
# --unless-newer, for push, also replaces files that differ when which is newer cannot be told, as after a run on this machine that changed no
# state.  A snapshot that is newer, or in conflict, still needs --force.  manage-project-stack up, down and nightly push with --force when the project
# stack's config has PROJECT_STORE_ENABLED=true: the run has just changed the states, so its end wins over what is stored.
#
# The project stack can be all, for push, pull and delete, to apply the action to all the project stacks: those of <afon-home>/projects that
# have a project.yaml, for push, and those that the snapshots of the tag hold, for pull and delete.  One failing does not stop the others, but
# the exit status is then 1.  So all is not the id of a project stack here.
#
# Requires jq, perl and the CLI of the cloud (aws, az or gcloud), logged in with the permissions to list, read and write the objects, and to
# create the bucket or container on first push.
set -euo pipefail

usage(){
  echo "Usage: ${BASH_SOURCE[0]} {push|pull|delete <project-stack> <tag>|list [<project-stack>]} -c|--cloud {aws|azure|gcp|all} [--region <region>] [--account <name>] [--project <id>] [--with-needs] [--with-kubeconfigs] [--unless-newer] [--force] [--dry-run]"
  echo "actions:  push   :  writes the definition, config and state of the project stack to the snapshot of the tag.  Refuses without"
  echo "                    --force to replace a newer snapshot, or files that differ when which is newer cannot be told"
  echo "          pull   :  writes the files held in the snapshot of the tag back into the afon home, if they differ.  Refuses without"
  echo "                    --force to overwrite newer state, or files that differ other than older state and plans"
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
  echo "with-needs: the flag to let push and pull take too the identity and Data Provider project stacks that the project stack needs."
  echo "unless-newer: the flag to let push replace the files that differ, unless the snapshot is newer or in conflict."
  echo "with-kubeconfigs: the flag to let pull fetch the kubeconfigs of the clusters of the project stacks that it pulled."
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
WITH_NEEDS=false
UNLESS_NEWER=false
WITH_KUBECONFIGS=false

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
    --with-needs)
      WITH_NEEDS=true; shift ;;
    --unless-newer)
      UNLESS_NEWER=true; shift ;;
    --with-kubeconfigs)
      WITH_KUBECONFIGS=true; shift ;;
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

# Whether it is the id of a project stack, which also keeps it from naming a path: all is not one.
is_project_stack_id(){
  [ ${#1} -le 30 ] && [[ "$1" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]] && [ "$1" != "all" ]
}

# The project stack id is a lower-case DNS label of at most 30 characters, which also keeps it from naming a path.
if [ -n "$PROJECT_STACK" ] && { [ ${#PROJECT_STACK} -gt 30 ] || [[ ! "$PROJECT_STACK" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]]; }; then
  echo "Invalid project stack id $PROJECT_STACK: it must be a lower-case DNS label of at most 30 characters, eg xyz-yyyy-nnnn" >&2; exit 1
fi
if [ "$ACTION" != "list" ] && [ -z "$PROJECT_STACK" ]; then
  echo "Missing project stack, required by $ACTION" >&2
  usage; exit 1
fi

if [ "$WITH_NEEDS" == "true" ] && [ "$ACTION" != "push" ] && [ "$ACTION" != "pull" ]; then
  echo "--with-needs is for push and pull only" >&2
  usage; exit 1
fi

if [ "$UNLESS_NEWER" == "true" ] && [ "$ACTION" != "push" ]; then
  echo "--unless-newer is for push only" >&2
  usage; exit 1
fi

if [ "$WITH_KUBECONFIGS" == "true" ] && [ "$ACTION" != "pull" ]; then
  echo "--with-kubeconfigs is for pull only" >&2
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
# In the home of a project stack, as manage-project-stack run gives, there is no config-<project-stack> nor cdktf-<project-stack>: they are in the
# afon home that it is part of.  The env of its config, which says the account or project of the store, is kept.
if [[ "$AFON_HOME" =~ ^(.+)/projects/[^/]+/(home|env-home)/?$ ]]; then
  OUTER_HOME="${BASH_REMATCH[1]}"
  if [ -z "${CONFIG_ENV:-}" ] && [ -L "$AFON_HOME/config" ]; then
    CONFIG_ENV=$(basename "$(readlink "$AFON_HOME/config")")
    CONFIG_ENV="${CONFIG_ENV#config-}"
  fi
  AFON_HOME="$OUTER_HOME"
fi
# The files of the config that are stored, of all the clouds.
CONFIG_FILES=$(CLOUD= ; source "$AFON_ROOT/scripts/config/config-files.sh" > /dev/null; echo "$CONFIG_FILES")
HOME_TOKEN="@AFON_HOME@"

# What follows is independent of the cloud.  The files of a project stack are named as in its snapshot, see above.

# Prints the path in the afon home of the file of the snapshot of the project stack PROJECT_STACK.
local_path(){
  case "$1" in
    config/*) echo "$AFON_HOME/config-$PROJECT_STACK/${1#config/}" ;;
    cdktf/*)  echo "$AFON_HOME/cdktf-$PROJECT_STACK/${1#cdktf/}" ;;
    last-run) echo "$AFON_HOME/logs/$PROJECT_STACK.last-run" ;;
    *)        echo "$AFON_HOME/projects/$PROJECT_STACK/$1" ;;
  esac
}

# Prints the names of the local files of the project stack that are stored.
local_files(){
  local FILE
  (
    cd "$AFON_HOME/projects/$PROJECT_STACK" 2>/dev/null || exit 0
    [ ! -f project.yaml ] || echo "project.yaml"
    [ ! -f members.csv ] || echo "members.csv"
    [ ! -d secrets ] || find secrets -type f
  )
  for FILE in $CONFIG_FILES project.yaml ; do {
    [ ! -f "$AFON_HOME/config-$PROJECT_STACK/$FILE" ] || echo "config/$FILE"
  } done
  (
    cd "$AFON_HOME/cdktf-$PROJECT_STACK" 2>/dev/null || exit 0
    for FILE in terraform.*.tfstate ; do {
      [ ! -f "$FILE" ] || echo "cdktf/$FILE"
    } done
    [ ! -d stacks ] || find stacks -type f -not -path '*/.terraform/*' -not -name '.terraform.lock.hcl' | sed 's|^|cdktf/|'
  )
  [ ! -f "$AFON_HOME/logs/$PROJECT_STACK.last-run" ] || echo "last-run"
}

# Copies the file, replacing in it the text FROM by TO, where it is not followed by more of a file name.  Binary files are copied as they are.
copy_replacing(){
  local SOURCE="$1" TARGET="$2"
  if grep -qIF -- "$3" "$SOURCE"; then
    FROM="$3" TO="$4" perl -0777 -pe 's/\Q$ENV{FROM}\E(?![A-Za-z0-9_.-])/$ENV{TO}/g' "$SOURCE" > "$TARGET"
  else
    cp "$SOURCE" "$TARGET"
  fi
}

# Copies the local files of the project stack to the work dir, as they are stored.
stage_local(){
  local DIR="$WORK_DIR/local/$PROJECT_STACK" REL REAL_HOME
  rm -rf "$DIR" && mkdir -p "$DIR"
  REAL_HOME=$(cd "$AFON_HOME" 2>/dev/null && pwd -P) || REAL_HOME="$AFON_HOME"
  local_files > "$WORK_DIR/local-files"
  while IFS= read -r REL ; do {
    mkdir -p "$DIR/$(dirname "$REL")"
    copy_replacing "$(local_path "$REL")" "$DIR/$REL" "$AFON_HOME" "$HOME_TOKEN"
    if [ "$REAL_HOME" != "$AFON_HOME" ]; then
      copy_replacing "$DIR/$REL" "$DIR/$REL.real" "$REAL_HOME" "$HOME_TOKEN"
      mv "$DIR/$REL.real" "$DIR/$REL"
    fi
  } done < "$WORK_DIR/local-files"
  ! changed_since_configure || : > "$DIR/config-stale"
}

# Whether project.yaml of the project stack was changed after configure made the copy of it in its config.
changed_since_configure(){
  local COPY="$AFON_HOME/config-$PROJECT_STACK/project.yaml"
  [ -f "$COPY" ] && [ "$AFON_HOME/projects/$PROJECT_STACK/project.yaml" -nt "$COPY" ]
}

# Sets the time of the copy of project.yaml in the config, after a pull, which writes files in no particular order: older than project.yaml if the
# first arg is true, else newer.
set_configured_time(){
  local COPY="$AFON_HOME/config-$PROJECT_STACK/project.yaml"
  [ -f "$COPY" ] || return 0
  if [ "$1" == "true" ]; then
    touch -t 200001010000 "$COPY"
  else
    touch "$COPY"
  fi
}

# Whether the name is that of a file that a snapshot may have: whatever the store holds, pull writes nowhere else.
is_snapshot_file(){
  [[ "$1" != /* ]] && [[ "/$1/" != */../* ]] || return 1
  case "$1" in
    project.yaml|members.csv|last-run|config-stale|secrets/*|cdktf/stacks/*) return 0 ;;
    cdktf/terraform.*.tfstate|cdktf/terraform.*.tfstate.deleted) [[ "${1#cdktf/}" != */* ]] ;;
    config/*) [[ " $CONFIG_FILES project.yaml " == *" ${1#config/} "* ]] ;;
    *) return 1 ;;
  esac
}

# Prints the names of the objects of the snapshot of the project stack.
remote_files(){
  local PREFIX="$PROJECT_STACK/$TAG/" KEY KEYS
  KEYS=$(store_keys "$PREFIX") || { access_hint read; exit 1; }
  printf '%s\n' "$KEYS" | while IFS= read -r KEY ; do {
    [ -z "$KEY" ] && continue
    echo "${KEY#$PREFIX}"
  } done || true
}

# Downloads the snapshot of the project stack to the work dir.
fetch_remote(){
  local DIR="$WORK_DIR/remote/$PROJECT_STACK" REL
  rm -rf "$DIR" && mkdir -p "$DIR"
  remote_files > "$WORK_DIR/remote-files"
  while IFS= read -r REL ; do {
    is_snapshot_file "$REL" || fail "$REL: not a file of a project stack"
    mkdir -p "$DIR/$(dirname "$REL")"
    store_get "$PROJECT_STACK/$TAG/$REL" "$DIR/$REL" < /dev/null || { access_hint read; fail "Failed to read $REL"; }
  } done < "$WORK_DIR/remote-files"
}

# Prints the names of the files of the dir.
files_in(){
  ( cd "$1" && find . -type f | sed 's|^\./||' | sort )
}

# Prints the units of the names on stdin, each once: the plan of a stack, its many assets, is reported as one.
units(){
  awk '{ u = $0; if (match($0, /^cdktf\/stacks\/[^\/]+\//)) u = substr($0, 1, RLENGTH - 1); if (!(u in seen)) { seen[u] = 1; print u } }'
}

# Prints the record of a state in the dir of a snapshot or of a cdktf dir: whether it is there (present) or was removed (deleted), then its
# lineage and serial, or nothing if neither.  What says that it was removed is the .deleted of a snapshot, or the backup that tofu leaves.
state_record(){
  local STATE="$1" REMOVED="$2"
  if [ -f "$STATE" ]; then
    echo "present $(jq -r '"\(.lineage // "?") \(.serial // 0)"' "$STATE" 2>/dev/null || echo "? 0")"
  elif [ -f "$REMOVED" ]; then
    echo "deleted $(jq -r '"\(.lineage // "?") \(.serial // 0)"' "$REMOVED" 2>/dev/null || echo "? 0")"
  fi
}

# Compares the states of the local and the stored project stack.  Sets VERDICT to the one that is newer (local, remote), to conflict, or to
# nothing if the states do not tell, and REMOVED_LOCAL and REMOVED_REMOTE to the states that each has removed and the other has not.
compare_states(){
  local LOCAL_DIR="$AFON_HOME/cdktf-$PROJECT_STACK" REMOTE_DIR="$WORK_DIR/remote/$PROJECT_STACK/cdktf"
  local NAME NAMES L R L_IS L_LINEAGE L_SERIAL R_IS R_LINEAGE R_SERIAL NEWER LOCAL_NEWER=false REMOTE_NEWER=false CONFLICT=false
  REMOVED_LOCAL=()
  REMOVED_REMOTE=()
  NAMES=$( { ( cd "$LOCAL_DIR" 2>/dev/null && ls terraform.*.tfstate 2>/dev/null ) || true
             ( cd "$REMOTE_DIR" 2>/dev/null && ls terraform.*.tfstate terraform.*.tfstate.deleted 2>/dev/null | sed 's/\.deleted$//' ) || true
           } | sort -u )
  for NAME in $NAMES ; do {
    L=$(state_record "$LOCAL_DIR/$NAME" "$LOCAL_DIR/$NAME.backup")
    R=$(state_record "$REMOTE_DIR/$NAME" "$REMOTE_DIR/$NAME.deleted")
    read -r L_IS L_LINEAGE L_SERIAL <<< "$L" || true
    read -r R_IS R_LINEAGE R_SERIAL <<< "$R" || true
    NEWER=
    if [ -z "$L" ]; then
      [ "$R_IS" != "present" ] || NEWER=remote
    elif [ -z "$R" ]; then
      [ "$L_IS" != "present" ] || NEWER=local
    elif [ "$L_IS" == "deleted" ] && [ "$R_IS" == "deleted" ]; then
      NEWER=
    elif [ "$L_IS" == "present" ] && [ "$R_IS" == "present" ] && cmp -s "$WORK_DIR/local/$PROJECT_STACK/cdktf/$NAME" "$REMOTE_DIR/$NAME"; then
      NEWER=
    elif [ "$L_LINEAGE" == "$R_LINEAGE" ]; then
      if [ "$L_SERIAL" -gt "$R_SERIAL" ]; then NEWER=local
      elif [ "$R_SERIAL" -gt "$L_SERIAL" ]; then NEWER=remote
      elif [ "$L_IS" == "deleted" ]; then NEWER=local
      elif [ "$R_IS" == "deleted" ]; then NEWER=remote
      else NEWER=conflict
      fi
    # A state that is made again after a down is of a new lineage
    elif [ "$L_IS" == "deleted" ]; then NEWER=remote
    elif [ "$R_IS" == "deleted" ]; then NEWER=local
    else NEWER=conflict
    fi
    case "$NEWER" in
      local) LOCAL_NEWER=true ;;
      remote) REMOTE_NEWER=true ;;
      conflict) CONFLICT=true ;;
    esac
    [ "$L_IS" == "deleted" ] && [ "$R_IS" == "present" ] && REMOVED_LOCAL+=("$NAME")
    [ "$R_IS" == "deleted" ] && [ "$L_IS" == "present" ] && REMOVED_REMOTE+=("$NAME")
    true
  } done
  VERDICT=
  if [ "$CONFLICT" == "true" ] || { [ "$LOCAL_NEWER" == "true" ] && [ "$REMOTE_NEWER" == "true" ]; }; then
    VERDICT=conflict
  elif [ "$LOCAL_NEWER" == "true" ]; then
    VERDICT=local
  elif [ "$REMOTE_NEWER" == "true" ]; then
    VERDICT=remote
  fi
}

# Sets CHANGED and ADDED: of the files of the dir FROM, those that differ in the dir TO, and those that it lacks.  How the last run ended does
# not make project stacks differ: it goes with what else is written, so it is in LAST_RUN.
compare_files(){
  local FROM="$1" TO="$2" REL
  CHANGED=()
  ADDED=()
  LAST_RUN=()
  files_in "$FROM" > "$WORK_DIR/from-files"
  while IFS= read -r REL ; do {
    case "$REL" in *.tfstate.deleted) continue ;; esac
    if [ -f "$TO/$REL" ] && cmp -s "$FROM/$REL" "$TO/$REL"; then
      continue
    fi
    if [ "$REL" == "last-run" ]; then
      LAST_RUN=("$REL")
    elif [ -f "$TO/$REL" ]; then
      CHANGED+=("$REL")
    else
      ADDED+=("$REL")
    fi
  } done < "$WORK_DIR/from-files"
}

# Prints a line for each unit of the names given, ending with the text.
report(){
  local TEXT="$1"
  shift
  [ $# -gt 0 ] || return 0
  printf '%s\n' "$@" | units | sed "s|\$|: $TEXT|"
}

# Stops if a deploy or a delete of the project stack is under way, as its states are not yet what they will be.
check_not_locked(){
  local LOCK
  for LOCK in "$AFON_HOME/cdktf-$PROJECT_STACK"/.terraform.*.tfstate.lock.info ; do {
    [ ! -f "$LOCK" ] || [ "$FORCE" == "true" ] || fail "$LOCK: a deploy or a delete of $PROJECT_STACK is running, or was killed.  Use --force if it is not running."
  } done
}

push(){
  local REL NAME COUNT LOCAL_DIR="$WORK_DIR/local/$PROJECT_STACK" REMOTE_DIR="$WORK_DIR/remote/$PROJECT_STACK"
  if [ ! -f "$AFON_HOME/projects/$PROJECT_STACK/project.yaml" ]; then
    [ "$NEEDED" != "true" ] || { echo "$PROJECT_STACK: left out, as there is no project.yaml of it in $AFON_HOME/projects"; return; }
    fail "No project.yaml to push for project stack $PROJECT_STACK in $AFON_HOME/projects/$PROJECT_STACK"
  fi
  check_not_locked
  if changed_since_configure; then
    echo "WARNING: project.yaml of $PROJECT_STACK has changed since it was configured: the config that is stored is older than it"
  fi
  umask 077
  stage_local
  if store_exists; then
    fetch_remote
  elif [ "$DRY_RUN" == "true" ]; then
    mkdir -p "$REMOTE_DIR"
  else
    store_create || { access_hint create; fail "Failed to create $BUCKET"; }
    mkdir -p "$REMOTE_DIR"
  fi
  compare_states
  compare_files "$LOCAL_DIR" "$REMOTE_DIR"
  local REMOVED=(${REMOVED_LOCAL[@]+"${REMOVED_LOCAL[@]}"})
  COUNT=$((${#CHANGED[@]} + ${#ADDED[@]}))
  # The snapshot no longer says that project.yaml changed since it was configured, once it was configured again
  local CONFIGURED=false
  { [ ! -f "$REMOTE_DIR/config-stale" ] || [ -f "$LOCAL_DIR/config-stale" ]; } || CONFIGURED=true
  # After a run, how it ended is stored even if nothing else changed
  if [ $((COUNT + ${#REMOVED[@]})) -eq 0 ] && [ "$CONFIGURED" != "true" ] && { [ "$UNLESS_NEWER" != "true" ] || [ ${#LAST_RUN[@]} -eq 0 ]; }; then
    echo "$PROJECT_STACK/$TAG: up to date"
    return
  fi

  local BLOCKED=
  case "$VERDICT" in
    remote) BLOCKED="$PROJECT_STACK/$TAG is newer than $PROJECT_STACK here" ;;
    conflict) BLOCKED="Which of $PROJECT_STACK here and $PROJECT_STACK/$TAG is newer cannot be told from their states" ;;
    "") [ ${#CHANGED[@]} -eq 0 ] || [ "$UNLESS_NEWER" == "true" ] || BLOCKED="$PROJECT_STACK/$TAG already has ${#CHANGED[@]} of these files, which differ" ;;
  esac
  if [ -n "$BLOCKED" ] && [ "$FORCE" != "true" ]; then
    if [ "$NEEDED" == "true" ] && [ "$VERDICT" == "remote" ]; then
      echo "$PROJECT_STACK/$TAG: kept, as it is newer than $PROJECT_STACK here"
      return
    fi
    report "differs from $PROJECT_STACK/$TAG" ${CHANGED[@]+"${CHANGED[@]}"} >&2
    [ "$DRY_RUN" != "true" ] || { echo "$PROJECT_STACK/$TAG: would store $((COUNT + ${#LAST_RUN[@]})) files, with --force"; return; }
    fail "$BLOCKED.  Use --force to replace it."
  fi
  COUNT=$((COUNT + ${#LAST_RUN[@]}))
  local WRITE=(${CHANGED[@]+"${CHANGED[@]}"} ${ADDED[@]+"${ADDED[@]}"} ${LAST_RUN[@]+"${LAST_RUN[@]}"})
  if [ "$DRY_RUN" == "true" ]; then
    echo "$PROJECT_STACK/$TAG: would store $COUNT files"
    [ "$COUNT" -eq 0 ] || printf '%s\n' "${WRITE[@]}" | units | sed 's/^/  /'
    report "would be removed, as it was taken down" ${REMOVED[@]+"${REMOVED[@]}"}
    return
  fi
  for REL in ${WRITE[@]+"${WRITE[@]}"} ; do {
    store_put "$LOCAL_DIR/$REL" "$PROJECT_STACK/$TAG/$REL" || { access_hint write; fail "Failed to store $REL"; }
  } done
  # A state that was taken down is removed from the snapshot, leaving what says so
  for NAME in ${REMOVED[@]+"${REMOVED[@]}"} ; do {
    jq -c '{lineage, serial}' "$AFON_HOME/cdktf-$PROJECT_STACK/$NAME.backup" > "$WORK_DIR/deleted"
    store_put "$WORK_DIR/deleted" "$PROJECT_STACK/$TAG/cdktf/$NAME.deleted" || { access_hint write; fail "Failed to store $NAME.deleted"; }
    store_delete "$PROJECT_STACK/$TAG/cdktf/$NAME" || { access_hint write; fail "Failed to delete $NAME"; }
  } done
  # and what said that a state was taken down, once there is one again
  for REL in ${WRITE[@]+"${WRITE[@]}"} ; do {
    if [ -f "$REMOTE_DIR/$REL.deleted" ]; then
      store_delete "$PROJECT_STACK/$TAG/$REL.deleted" || { access_hint write; fail "Failed to delete $REL.deleted"; }
    fi
  } done
  if [ "$CONFIGURED" == "true" ]; then
    store_delete "$PROJECT_STACK/$TAG/config-stale" || { access_hint write; fail "Failed to delete config-stale"; }
  fi
  report "stored" ${WRITE[@]+"${WRITE[@]}"}
  report "removed, as it was taken down" ${REMOVED[@]+"${REMOVED[@]}"}
  echo "$PROJECT_STACK/$TAG: stored $COUNT files in $BUCKET"
}

pull(){
  local REL NAME TARGET LOCAL_DIR="$WORK_DIR/local/$PROJECT_STACK" REMOTE_DIR="$WORK_DIR/remote/$PROJECT_STACK"
  if ! store_exists; then
    fail "No store $BUCKET: nothing was pushed yet"
  fi
  # The files are all downloaded first, so that a failure leaves the afon home alone, and so that they can be compared with those in it.
  umask 077
  fetch_remote
  if [ -z "$(files_in "$REMOTE_DIR")" ]; then
    [ "$NEEDED" != "true" ] || { echo "$PROJECT_STACK: left out, as there is no snapshot of it tagged $TAG"; return; }
    fail "No snapshot of project stack $PROJECT_STACK tagged $TAG: see project-store list $PROJECT_STACK"
  fi
  stage_local
  compare_states
  # It is not a file of the afon home
  local STALE=false
  [ ! -f "$REMOTE_DIR/config-stale" ] || { STALE=true; rm "$REMOTE_DIR/config-stale"; }
  compare_files "$REMOTE_DIR" "$LOCAL_DIR"
  local REMOVED=(${REMOVED_REMOTE[@]+"${REMOVED_REMOTE[@]}"})
  local COUNT=$((${#CHANGED[@]} + ${#ADDED[@]}))
  report "differs from $PROJECT_STACK/$TAG" ${CHANGED[@]+"${CHANGED[@]}"}
  report "missing from $AFON_HOME" ${ADDED[@]+"${ADDED[@]}"}
  report "taken down in $PROJECT_STACK/$TAG" ${REMOVED[@]+"${REMOVED[@]}"}
  if [ $((COUNT + ${#REMOVED[@]})) -eq 0 ]; then
    [ "$DRY_RUN" == "true" ] || set_configured_time "$STALE"
    echo "$PROJECT_STACK is up to date with $PROJECT_STACK/$TAG"
    return
  fi

  # What is here is not versioned, so only the older states and plans are overwritten without --force
  local BLOCKED= OTHERS=0
  for REL in ${CHANGED[@]+"${CHANGED[@]}"} ; do {
    [[ "$REL" == cdktf/* ]] || OTHERS=$((OTHERS + 1))
  } done
  case "$VERDICT" in
    local) BLOCKED="$PROJECT_STACK here is newer than $PROJECT_STACK/$TAG" ;;
    conflict) BLOCKED="Which of $PROJECT_STACK here and $PROJECT_STACK/$TAG is newer cannot be told from their states" ;;
    remote) [ $OTHERS -eq 0 ] || BLOCKED="$PROJECT_STACK has $OTHERS files, other than states and plans, that differ from $PROJECT_STACK/$TAG" ;;
    "") [ ${#CHANGED[@]} -eq 0 ] || BLOCKED="$PROJECT_STACK has ${#CHANGED[@]} files that differ from $PROJECT_STACK/$TAG" ;;
  esac
  if [ -n "$BLOCKED" ] && [ "$FORCE" != "true" ]; then
    if [ "$NEEDED" == "true" ] && [ "$VERDICT" == "local" ]; then
      echo "$PROJECT_STACK: kept, as it is newer than $PROJECT_STACK/$TAG"
      return
    fi
    [ "$DRY_RUN" != "true" ] || { echo "$PROJECT_STACK/$TAG: would write $COUNT files, with --force"; return; }
    fail "$BLOCKED.  Use --force to overwrite."
  fi
  COUNT=$((COUNT + ${#LAST_RUN[@]}))
  if [ "$DRY_RUN" == "true" ]; then
    echo "$PROJECT_STACK/$TAG: would write $COUNT files to $AFON_HOME"
    return
  fi
  check_not_locked
  for REL in ${CHANGED[@]+"${CHANGED[@]}"} ${ADDED[@]+"${ADDED[@]}"} ${LAST_RUN[@]+"${LAST_RUN[@]}"} ; do {
    TARGET=$(local_path "$REL")
    mkdir -p "$(dirname "$TARGET")"
    copy_replacing "$REMOTE_DIR/$REL" "$TARGET" "$HOME_TOKEN" "$AFON_HOME"
    chmod 600 "$TARGET"
  } done
  for NAME in ${REMOVED[@]+"${REMOVED[@]}"} ; do {
    mv "$AFON_HOME/cdktf-$PROJECT_STACK/$NAME" "$AFON_HOME/cdktf-$PROJECT_STACK/$NAME.backup"
  } done
  set_configured_time "$STALE"
  # A configured project stack has a cdktf dir, though it may hold no state yet
  [ ! -d "$AFON_HOME/config-$PROJECT_STACK" ] || mkdir -p "$AFON_HOME/cdktf-$PROJECT_STACK"
  echo "Pulled $COUNT files from $PROJECT_STACK/$TAG to $AFON_HOME"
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
      if is_project_stack_id "$ID"; then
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

# Prints the ids of the project stacks that the project.yaml names, as identity.projectStack and in dataProviders.
needs_of(){
  [ -f "$1" ] || return 0
  awk '{ sub(/(^|[ \t])#.*/, "") }
       /^[^ \t-]/ { section = $0; sub(/:.*/, "", section) }
       section == "identity" || section == "dataProviders" {
         line = $0
         while (match(line, /projectStack:[ \t]*["\047]?[A-Za-z0-9-]+/)) {
           id = substr(line, RSTART, RLENGTH); sub(/projectStack:[ \t]*["\047]?/, "", id); print id
           line = substr(line, RSTART + RLENGTH)
         }
       }' "$1"
}

# Runs an Afon command with the launcher of the tree this script is from, as a run of its own: the dirs, env and cloud that this run was given are
# not passed on to it.
launch(){
  local AS_NEW=(env -u AFON_CONFIG_ENV -u AFON_CDKTF_ENV -u AFON_ENV -u AFON_CLOUD -u AFON_STACK -u AFON_CDKTF -u AFON_CDKTF_LINK
    -u AFON_CDKTF_PINNED -u AFON_CONFIG_LINK -u AFON_CONFIG_DIR -u AFON_CONFIG_SWITCHED -u AFON_CDKTF_SWITCHED -u CLOUD -u CONFIG_ENV
    -u CDKTF_ENV -u CDKTF_DIR)
  local COMMAND="$1"
  shift
  if [ -x "$AFON_ROOT/afon-cli.sh" ]; then
    "${AS_NEW[@]}" "$AFON_ROOT/afon-cli.sh" --home "$AFON_HOME" "$COMMAND" "$@"
  elif [ -x "$AFON_ROOT/afon.sh" ]; then
    "${AS_NEW[@]}" "$AFON_ROOT/afon.sh" --quiet --home "$AFON_HOME" -a "$COMMAND" -- "$@"
  else
    "${AS_NEW[@]}" "${AFON_CLI_DIR:-$AFON_HOME/cli}/afon-cli.sh" --home "$AFON_HOME" "$COMMAND" "$@"
  fi
}

# Prints the stacks of the project stack that have a cluster, as their states say: not those that were taken down, nor those that make none.
cluster_stacks(){
  local FILE NAME CONTENT
  source $AFON_ROOT/scripts/tofu/encryption.sh
  for FILE in "$AFON_HOME/cdktf-$1"/terraform.*.tfstate ; do {
    [ -f "$FILE" ] || continue
    CONTENT=$(tofu_state_content "$FILE") || { echo "WARNING: Could not read the tofu state $FILE" >&2; continue; }
    echo "$CONTENT" | jq -e 'any(.resources[]?; .mode == "managed"
        and (.type == "aws_eks_cluster" or .type == "azurerm_kubernetes_cluster" or .type == "google_container_cluster"))' \
      > /dev/null 2>&1 || continue
    NAME=$(basename "$FILE" .tfstate)
    echo "${NAME#terraform.}"
  } done
}

# Fetches the kubeconfigs of the clusters of the project stacks given.
fetch_kubeconfigs(){
  local ID STACK COMMAND
  for ID in "$@" ; do {
    for STACK in $(cluster_stacks "$ID") ; do {
      COMMAND="${STACK%%-*}-update-kube-config"
      echo "== kubeconfig of $STACK of $ID"
      launch manage-project-stack run "$ID" "$COMMAND" "$STACK" < /dev/null \
        || echo "WARNING: Could not fetch the kubeconfig of $STACK of $ID.  Fix the cause, eg log in to the cloud, and run: afon-cli.sh manage-project-stack run $ID $COMMAND $STACK" >&2
    } done
  } done
}

# Runs the action on the project stacks and, with --with-needs, on those that they need, each in a subshell, as it stops with exit, so that a
# failure on one does not keep the others from being done.
run_on_stacks(){
  local IDS=("$@") GIVEN=$# INDEX=0 ID NEED FILE STATUS FAILED=() DONE=()
  while [ $INDEX -lt ${#IDS[@]} ] ; do {
    ID="${IDS[$INDEX]}"
    PROJECT_STACK="$ID"
    NEEDED=false
    [ $INDEX -lt $GIVEN ] || NEEDED=true
    INDEX=$((INDEX + 1))
    echo "== $ACTION $ID/$TAG"
    # not as ( $ACTION ) || ..., in which the subshell would not stop on an error
    set +e
    ( set -e; $ACTION )
    STATUS=$?
    set -e
    if [ $STATUS -eq 0 ]; then DONE+=("$ID"); else FAILED+=("$ID"); fi
    [ "$WITH_NEEDS" == "true" ] || continue
    # What the snapshot says it needs, for a pull, else what the project stack here says
    FILE="$WORK_DIR/remote/$ID/project.yaml"
    { [ "$ACTION" == "pull" ] && [ -f "$FILE" ]; } || FILE="$AFON_HOME/projects/$ID/project.yaml"
    for NEED in $(needs_of "$FILE") ; do {
      if is_project_stack_id "$NEED" && [[ " ${IDS[*]} " != *" $NEED "* ]]; then
        IDS+=("$NEED")
      fi
    } done
  } done
  # After all are pulled, as a project stack is run with those that it names
  if [ "$WITH_KUBECONFIGS" == "true" ]; then
    if [ "$DRY_RUN" == "true" ]; then
      echo "Would then fetch the kubeconfigs of the clusters of: ${DONE[*]-}"
    else
      fetch_kubeconfigs ${DONE[@]+"${DONE[@]}"}
    fi
  fi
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
  command -v perl > /dev/null 2>&1 || fail "Requires perl on the PATH"
  case "$ACTION" in
    push|pull|delete)
      check_tag
      set_store "$STORE_NAME"
      if [ "$PROJECT_STACK" == "all" ]; then
        echo "Running $ACTION of all the project stacks tagged $TAG on $STORE_CLOUD in $BUCKET"
        local IDS
        IDS=$(all_project_stacks)
        [ -n "$IDS" ] || fail "No project stack to $ACTION$([ "$ACTION" == "push" ] && echo " in $AFON_HOME/projects" || echo ": no snapshot tagged $TAG")"
        run_on_stacks $IDS
      else
        echo "Running $ACTION of $PROJECT_STACK/$TAG on $STORE_CLOUD in $BUCKET"
        if [ "$ACTION" == "delete" ]; then
          delete
        else
          run_on_stacks "$PROJECT_STACK"
        fi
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
