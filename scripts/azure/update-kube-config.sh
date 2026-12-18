#!/usr/bin/env bash
# Writes the kubeconfig of the AKS cluster of the given stack, $AFON_CDKTF/kube/<stack-id>.config, not ~/.kube/config, by its id or its role (identity, data or tre), eg:
# azure-update-kube-config tre [--dry-run]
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
source $AFON_ROOT/scripts/config/afon-source.sh azure
source $AFON_ROOT/scripts/azure/stack-source.sh "$STACK_ARG"

source $AFON_ROOT/scripts/kube/kubeconfig-source.sh
KUBECONFIG_FILE=$(kubeconfig_path "$STACK_ID")
if [ "$DRY_RUN" == "true" ]; then
  echo "Would write the kubeconfig of $STACK_ID, $KUBECONFIG_FILE, for the AKS cluster $STACK_CLUSTER_NAME in the resource group $AZURE_RESOURCE_GROUP"
  exit 0
fi
mkdir -p "$(dirname "$KUBECONFIG_FILE")"
UPDATED=false
az aks get-credentials --resource-group "$AZURE_RESOURCE_GROUP" --name "$STACK_CLUSTER_NAME" --file "$KUBECONFIG_FILE" --overwrite-existing && UPDATED=true
# The cluster uses Azure RBAC, so kubectl needs the kubeconfig converted to use the az login, as the AzureCloudProvider does
kubelogin convert-kubeconfig -l azurecli --kubeconfig "$KUBECONFIG_FILE"
kubeconfig_current "$STACK_ID"
echo "kubeconfig of $STACK_ID: export KUBECONFIG=$KUBECONFIG_FILE"
# says if you cannot use the cluster, eg as it was not given to you
[ "$UPDATED" != "true" ] || kubeconfig_check_access azure "$STACK_ID"
