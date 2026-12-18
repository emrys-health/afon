#!/usr/bin/env bash
# Writes the kubeconfig of the GKE cluster of the given stack, $AFON_CDKTF/kube/<stack-id>.config, not ~/.kube/config, by its id or its role (identity, data or tre), eg:
# gcp-update-kube-config catalog [--dry-run]
# Then says, as a warning, if you cannot use the cluster with it, eg as it was not given to you, and what an admin of the cluster can run to give it.
# The stack, and --dry-run, which says what would be written, and writes nothing
STACK_ARG=
DRY_RUN=false
for ARG in "$@"; do
  case "$ARG" in
    --dry-run) DRY_RUN=true ;;
    *) [ -n "$STACK_ARG" ] || STACK_ARG="$ARG" ;;
  esac
done
source $AFON_ROOT/scripts/config/afon-source.sh gcp
source $AFON_ROOT/scripts/gcp/stack-source.sh "$STACK_ARG"

GCP_PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"
GCP_REGION="${GCP_REGION:?GCP_REGION must be set in afon-gcp.properties}"

source $AFON_ROOT/scripts/kube/kubeconfig-source.sh
KUBECONFIG_FILE=$(kubeconfig_path "$STACK_ID")
if [ "$DRY_RUN" == "true" ]; then
  echo "Would write the kubeconfig of $STACK_ID, $KUBECONFIG_FILE, for the GKE cluster $STACK_CLUSTER_NAME of the project $GCP_PROJECT_ID"
  exit 0
fi
mkdir -p "$(dirname "$KUBECONFIG_FILE")"
UPDATED=false
KUBECONFIG="$KUBECONFIG_FILE" gcloud container clusters get-credentials "$STACK_CLUSTER_NAME" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" && UPDATED=true
kubeconfig_current "$STACK_ID"
echo "kubeconfig of $STACK_ID: export KUBECONFIG=$KUBECONFIG_FILE"
# says if you cannot use the cluster, eg as it was not given to you
[ "$UPDATED" != "true" ] || kubeconfig_check_access gcp "$STACK_ID"
# kubectl reaches the cluster through the plugin that the kubeconfig names, which gcloud does not install with the credentials
if ! command -v gke-gcloud-auth-plugin >/dev/null 2>&1; then
  echo "WARNING: gke-gcloud-auth-plugin not found, so kubectl cannot reach the cluster (install it with: afon-cli.sh local-setup -c gcp)"
fi
