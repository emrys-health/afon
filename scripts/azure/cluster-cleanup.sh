#!/usr/bin/env bash
# Removes what is left in Azure of the stack given, by its id or its role (identity, catalog or tre), eg: azure-cluster-cleanup azure-keycloak
# when tofu destroy cannot, eg after its state was lost.  It refuses a stack whose tofu state still has resources, unless given --force after it, and then moves its tofu state aside.
#
# Everything is found by the names that AzureCloudProvider gives from the cluster name of the stack, <stack>-$CLUSTER_NAME, so that
# a stack of another type is left alone.  The resource group AZURE_RESOURCE_GROUP is not deleted, as it holds more than the stack,
# eg the DNS zones and the Key Vault, and the stacks side by side.  The cluster is deleted first, and waited for, as its network
# and identity are in use until it is gone.  Safe to run again: whatever is gone is skipped.
STACK_ARG="${1:-}"
source $AFON_ROOT/scripts/config/afon-source.sh azure
source $AFON_ROOT/scripts/azure/stack-source.sh "$STACK_ARG"

source $AFON_ROOT/scripts/stack/cleanup-source.sh
cleanup_check_not_deployed "${2:-}"
AZURE_RESOURCE_GROUP="${AZURE_RESOURCE_GROUP:?AZURE_RESOURCE_GROUP must be set in afon-azure.properties}"
AZURE_SUBSCRIPTION="${AZURE_SUBSCRIPTION:?AZURE_SUBSCRIPTION must be set in afon-azure.properties}"

cleanup_stack_needs azure

CLEANUP_CLUSTER="$STACK_CLUSTER_NAME"

az_() { az "$@" --subscription "$AZURE_SUBSCRIPTION"; }

# cleanup_dns_record <zone domain> <record domain>: deletes the A record, which tofu destroy removes, but a lost state leaves behind,
# to block the next deploy with 'already exists'.  Azure names a record relative to its zone, @ being the zone itself.
cleanup_dns_record() {
  local ZONE="$1" RECORD="@"
  [ "$2" = "$1" ] || RECORD="${2%.$1}"
  if az_ network dns record-set a show --resource-group "$AZURE_RESOURCE_GROUP" --zone-name "$ZONE" --name "$RECORD" --output none 2>/dev/null; then
    cleanup_delete "DNS record $RECORD of $ZONE" az_ network dns record-set a delete --resource-group "$AZURE_RESOURCE_GROUP" --zone-name "$ZONE" --name "$RECORD" --yes
  fi
}

echo "- Cleaning up the stack $STACK_ID: cluster $CLEANUP_CLUSTER (resource group $AZURE_RESOURCE_GROUP)"

# The cluster, waited for (no --no-wait).
if az_ aks show --resource-group "$AZURE_RESOURCE_GROUP" --name "$CLEANUP_CLUSTER" --output none 2>/dev/null; then
  cleanup_delete "AKS cluster $CLEANUP_CLUSTER" az_ aks delete --resource-group "$AZURE_RESOURCE_GROUP" --name "$CLEANUP_CLUSTER" --yes
else
  echo "- No AKS cluster $CLEANUP_CLUSTER, skipping"
fi

# The network and identity of the stack, named <cluster>-aks-*: the vnet (with its subnet) first, as the NSG is attached to the
# subnet and cannot be deleted before it, then the NSG, then the identity.
for TYPE in Microsoft.Network/virtualNetworks Microsoft.Network/networkSecurityGroups Microsoft.ManagedIdentity/userAssignedIdentities; do
  for ID in $(az_ resource list --resource-group "$AZURE_RESOURCE_GROUP" --resource-type "$TYPE" --query "[?starts_with(name, '$CLEANUP_CLUSTER-aks-')].id" --output tsv); do
    cleanup_delete "$ID" az_ resource delete --ids "$ID"
  done
done

# The lock on Gitea's retained disk, named as AzureRetainedVolume names them, which tofu destroy removes, but a lost state leaves
# behind, to block the next deploy with 'already exists'.  The disk is kept, and the next deploy locks it again.
LOCK_ARGS="--name afon-retained-volume --resource-group $AZURE_RESOURCE_GROUP --resource-type Microsoft.Compute/disks --resource-name gitea-$CLEANUP_CLUSTER"
if az_ lock show $LOCK_ARGS --output none 2>/dev/null; then
  cleanup_delete "lock of disk gitea-$CLEANUP_CLUSTER, which is kept" az_ lock delete $LOCK_ARGS
fi

cleanup_dns_records
cleanup_finish "Azure portal" "${2:-}"
