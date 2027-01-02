#!/usr/bin/env bash
usage(){
  echo "Usage: ${BASH_SOURCE[0]} [--stack <stack-id>]"
  echo "Shows the state of Gitea on the cloud of the stack, ie the start of its id, aws|azure|gcp: its retained volume(s), and whether each is"
  echo "attached to a machine, ie its stack is running, and its Postgres database(s).  They are only meaningful together, as one without the"
  echo "other leaves Gitea listing repositories that it has no files for, and answering HTTP 500 for them.  Changes nothing."
  echo "The volumes are the gitea-<stack type>-<CLUSTER_NAME> ones of the cloud, the databases gitea_<cloud>_<stack type>_<CLUSTER_NAME>"
  echo "of GITEA_DB_HOST (non-alphanumerics as _)."
  echo
  echo "The databases are found by psql in a short-lived pod (the postgres-alpine image) in the cluster of a running stack of this env, which is"
  echo "never the current kubectl context:"
  echo "  --stack <stack-id>   a stack that is running, eg azure-polaris, whose cloud is the one of Gitea.  Required.  afon-cli.sh takes its own"
  echo "                       --stack|-s, or AFON_STACK, before the command, and gives it to this as AFON_STACK, which this reads when it is not"
  echo "                       given.  The kubeconfig of the stack is written first, as <cloud>-update-kube-config does, so it is not a stale one."
  echo "The pod connects from the egress IP of the cloud, <CLOUD>_EGRESS_IP, which must be set, and allowed on the Postgres (db-whitelist)."
  echo "Nothing is installed here, and your own IP needs no whitelisting.  The pod and the secret with the password go when this ends."
}

CLOUD=""
STACK=""
while [ $# -gt 0 ]; do
  case "$1" in
    --stack) shift; STACK="${1:-}" ;;
    --help|-h) usage; exit 0 ;;
    *) echo "- Unknown argument '$1'"; usage; exit 1 ;;
  esac
  shift
done
# afon-cli.sh consumes its own --stack, so that it reaches this as AFON_STACK; the flag of this script, as run by afon.sh, wins over it
STACK="${STACK:-${AFON_STACK:-}}"
if [ -z "$STACK" ]; then
  echo "- No cluster named: give --stack <stack-id> of a running stack, to run the pod in"
  usage
  exit 1
fi
# The cloud is the start of the id of the stack: the Gitea that is looked at is the one of the cloud of the stack that hosts the pod
CLOUD="${STACK%%-*}"
case "$CLOUD" in
  aws|azure|gcp) ;;
  *) echo "- '$STACK' is not the id of a stack: it starts with aws-, azure- or gcp-, eg azure-polaris"; exit 1 ;;
esac

# The AWS credentials of the env now, ie of your login, saved before the secrets of the cloud are read, which export those of the IAM user
# of secret-aws.properties.  The token of the kubeconfig is made when kubectl runs, by aws eks get-token, from the credentials of its env, which
# must be your login, as for aws-cluster, which reads no secrets, so the cluster is reached by as_login.
LOGIN_VARS="AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_PROFILE AWS_DEFAULT_PROFILE"
for NAME in $LOGIN_VARS; do
  if [ -n "${!NAME+x}" ]; then printf -v "LOGIN_$NAME" '%s' "${!NAME}"; fi
done
# Runs the command with the AWS credentials of the login, set as they were, or unset if they were not
as_login() {
  (
    for NAME in $LOGIN_VARS; do
      SAVED="LOGIN_$NAME"
      if [ -n "${!SAVED+x}" ]; then export "$NAME=${!SAVED}"; else unset "$NAME"; fi
    done
    "$@"
  )
}

source $AFON_ROOT/scripts/config/afon-source.sh "$CLOUD"
source $AFON_ROOT/scripts/config/secret-source.sh "$CLOUD" || exit 1
source $AFON_ROOT/scripts/stack/docker-image-source.sh

for VAR in CLUSTER_NAME GITEA_DB_HOST GITEA_DB_USERNAME GITEA_DB_PASSWORD; do
  if [ -z "${!VAR:-}" ]; then
    echo "- $VAR is not set"
    exit 1
  fi
done

# The pod connects from the egress IP of the cloud, which is only the one allowed on the Postgres if it is pinned, ie set.
EGRESS_IP_VAR="$(printf '%s' "$CLOUD" | tr 'a-z' 'A-Z')_EGRESS_IP"
if [ -z "${!EGRESS_IP_VAR:-}" ]; then
  echo "- $EGRESS_IP_VAR is not set: without it the pod's address is not one that is allowed on the Postgres at $GITEA_DB_HOST"
  echo "-- Pin it ($CLOUD-egress-ip create), allow it (db-whitelist $CLOUD), and deploy the stack with it, then run this again"
  exit 1
fi

command -v kubectl >/dev/null 2>&1 || { echo "- kubectl not found"; exit 1; }

NAMESPACE=default
POD_IMAGE="$(docker_image postgres-alpine)" || exit 1

# The cluster name as the databases have it, as Postgres identifiers allow, see GiteaConfig.databaseName
DB_CLUSTER="$(printf '%s' "$CLUSTER_NAME" | sed 's/[^A-Za-z0-9_]/_/g')"
DB_PATTERN="gitea\\_${CLOUD}\\_%\\_${DB_CLUSTER}"

# --- the volumes of each cloud: volumes_<cloud> prints their ids, one per line; attached_<cloud> <id> what the volume is attached to, if
# --- anything ------------------------------------------------------------------------------------------------------------------------

volumes_aws() {
  aws ec2 describe-volumes --region "$AWS_REGION" --filters "Name=tag:Name,Values=gitea-*-${CLUSTER_NAME}" \
    --query 'Volumes[].VolumeId' --output text | tr '\t' '\n'
}
attached_aws() { aws ec2 describe-volumes --region "$AWS_REGION" --volume-ids "$1" --query 'Volumes[0].Attachments[].InstanceId' --output text | tr '\t' ' '; }

volumes_azure() {
  az disk list --resource-group "$AZURE_RESOURCE_GROUP" \
    --query "[?starts_with(name, 'gitea-') && ends_with(name, '-${CLUSTER_NAME}')].id" --output tsv
}
attached_azure() { az disk show --ids "$1" --query managedBy --output tsv; }

volumes_gcp() {
  gcloud compute disks list --project="${GCP_PROJECT_ID:-}" --zones="${GCP_REGION}-a" \
    --filter="name~^gitea-.*-${CLUSTER_NAME}\$" --format="value(name)"
}
attached_gcp() { gcloud compute disks describe "$1" --zone="${GCP_REGION}-a" --project="${GCP_PROJECT_ID:-}" --format="value(users)"; }

# --- the databases, by psql in a pod -------------------------------------------------------------------------------------------------

POD_NAME="gitea-db-$$-$(date +%s)"
kube() { as_login kubectl --kubeconfig "$KUBECONFIG_FILE" --context "$CONTEXT" -n "$NAMESPACE" "$@"; }

cleanup() {
  [ -n "${CONTEXT:-}" ] || return 0
  kube delete pod "$POD_NAME" --ignore-not-found >/dev/null 2>&1 || true
  kube delete secret "$POD_NAME" --ignore-not-found >/dev/null 2>&1 || true
}
trap cleanup EXIT INT TERM

# The password goes to the pod in a secret made from stdin, so it is never an argument of a command, which others on the machine can see
start_pod() {
  if ! printf '%s' "$GITEA_DB_PASSWORD" | kube create secret generic "$POD_NAME" --from-file=password=/dev/stdin >/dev/null; then
    echo "- Could not create the secret in context '$CONTEXT' ($KUBECONFIG_FILE)."
    echo "-- If it said Unauthorized, your login of $CLOUD, which the token of the kubeconfig is made from, is not valid for that cluster, eg it expired: afon-cli.sh $CLOUD-login"
    return 1
  fi
  kube apply -f - >/dev/null <<EOF || return 1
apiVersion: v1
kind: Pod
metadata:
  name: $POD_NAME
  labels:
    app: gitea-db
spec:
  restartPolicy: Never
  containers:
    - name: psql
      image: $POD_IMAGE
      command: ["sleep", "900"]
      env:
        - name: PGHOST
          value: "$GITEA_DB_HOST"
        - name: PGPORT
          value: "5432"
        - name: PGUSER
          value: "$GITEA_DB_USERNAME"
        - name: PGSSLMODE
          value: "${GITEA_DB_SSL_MODE:-require}"
        - name: PGPASSWORD
          valueFrom:
            secretKeyRef:
              name: $POD_NAME
              key: password
EOF
  kube wait --for=condition=Ready "pod/$POD_NAME" --timeout=120s >/dev/null || {
    echo "- The pod did not become Ready in context '$CONTEXT': is the image allowed there? See: kubectl --kubeconfig $KUBECONFIG_FILE --context $CONTEXT -n $NAMESPACE describe pod $POD_NAME"
    return 1
  }
}

psql_gitea() { kube exec "$POD_NAME" -- psql -d postgres -tA "$@"; }

# --- the volumes -----------------------------------------------------------------------------------------------------------------------

VOLUMES=()
while IFS= read -r LINE; do [ -n "$LINE" ] && VOLUMES+=("$LINE"); done < <("volumes_$CLOUD")

# Whether each volume is attached to a machine, ie its stack is running
ATTACHMENTS=()
for VOLUME in ${VOLUMES[@]+"${VOLUMES[@]}"}; do
  ATTACHED_TO="$("attached_$CLOUD" "$VOLUME")" || { echo "- Could not find out whether volume $VOLUME is attached"; exit 1; }
  ATTACHMENTS+=("$ATTACHED_TO")
done

# --- the cluster of the pod --------------------------------------------------------------------------------------------------------------

# The kubeconfig of the stack is written now, so it is never a stale one, by <cloud>-update-kube-config.  It reads the cloud and writes the
# file in the cdktf dir of the stack, and does not touch the cluster.
source $AFON_ROOT/scripts/kube/kubeconfig-source.sh
KUBECONFIG_FILE="$(kubeconfig_path "$STACK")"
if ! UPDATE_OUTPUT="$(AFON_ROOT="$AFON_ROOT" as_login bash "$AFON_ROOT/scripts/$CLOUD/update-kube-config.sh" "$STACK" 2>&1)"; then
  echo "$UPDATE_OUTPUT"
  echo "- Could not write the kubeconfig of stack '$STACK': is it running?"
  exit 1
fi
if [ ! -f "$KUBECONFIG_FILE" ]; then
  # <cloud>-update-kube-config can end well without writing it, eg when the cluster does not exist, and says why
  echo "$UPDATE_OUTPUT"
  echo "- Stack '$STACK' has no cluster to run the pod in: is it deleted?  --stack names a stack that is running"
  exit 1
fi
CONTEXT="$(kubectl --kubeconfig "$KUBECONFIG_FILE" config current-context 2>/dev/null || true)"
if [ -z "$CONTEXT" ]; then
  echo "- The kubeconfig $KUBECONFIG_FILE has no current context after $CLOUD-update-kube-config $STACK"
  exit 1
fi

start_pod || exit 1
if ! psql_gitea -c "SELECT 1" >/dev/null 2>&1; then
  echo "- The pod cannot connect to $GITEA_DB_HOST: is $EGRESS_IP_VAR (${!EGRESS_IP_VAR}) allowed on it (db-whitelist $CLOUD), and is context '$CONTEXT' a cluster of $CLOUD that has that egress IP?"
  exit 1
fi
DATABASES=()
while IFS= read -r LINE; do [ -n "$LINE" ] && DATABASES+=("$LINE"); done \
  < <(psql_gitea -c "SELECT datname FROM pg_database WHERE datname LIKE '${DB_PATTERN}' ORDER BY 1")

# --- the state -----------------------------------------------------------------------------------------------------------------------

echo "- Gitea on $CLOUD (cluster '$CLUSTER_NAME'):"
I=0
for VOLUME in ${VOLUMES[@]+"${VOLUMES[@]}"}; do
  if [ -n "${ATTACHMENTS[$I]}" ]; then NOTE="attached to ${ATTACHMENTS[$I]}"; else NOTE="not attached"; fi
  echo "    volume    $VOLUME  $NOTE"
  I=$((I + 1))
done
[ ${#VOLUMES[@]} -eq 0 ] && echo "    (no volume)"
for DATABASE in ${DATABASES[@]+"${DATABASES[@]}"}; do echo "    database  $DATABASE  on $GITEA_DB_HOST"; done
[ ${#DATABASES[@]} -eq 0 ] && echo "    (no database)"
exit 0
