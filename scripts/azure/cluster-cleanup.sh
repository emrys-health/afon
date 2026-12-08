#!/usr/bin/env bash
# Removes what is left in Azure of the stack given, by its id or its role (identity, catalog or tre), eg: azure-cleanup-cluster azure-keycloak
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

# The properties of the domain names that the stack holds, as AFON_STACK_DOMAINS: given by the launcher, else asked for, before
# anything is deleted, so that the DNS records of the domain names of another stack are left alone.
source $AFON_ROOT/scripts/stack/needs-source.sh
stack_needs azure "$STACK_ID" || exit 1

CLEANUP_CLUSTER="$STACK_CLUSTER_NAME"
CLEANUP_FAILED=

az_() { az "$@" --subscription "$AZURE_SUBSCRIPTION"; }

# cleanup_delete <what> <command...>: reports what it deletes, and what it cannot, without stopping.
cleanup_delete() {
  local WHAT="$1" OUT; shift
  echo "- Deleting $WHAT"
  if ! OUT=$("$@" 2>&1); then
    case "$OUT" in *NotFound*|*"could not be found"*) return 0 ;; esac
    echo "  Could not delete $WHAT: $OUT" >&2
    CLEANUP_FAILED=true
  fi
}

# cleanup_dns_record <zone> <record>: deletes the A record, which tofu destroy removes, but a lost state leaves behind, to block the
# next deploy with 'already exists'.
cleanup_dns_record() {
  local ZONE="$1" RECORD="$2"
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

for DOMAIN_PROPERTY in ${AFON_STACK_DOMAINS:-}; do
  DOMAIN="${!DOMAIN_PROPERTY:-}"
  [ -n "${DOMAIN//[[:space:]]/}" ] || continue
  cleanup_dns_record "$DOMAIN" "@"
  # Pomerium, in front of Jupyter, has a record of its own
  [ "$DOMAIN_PROPERTY" = "AZURE_JUPYTER_DOMAIN_NAME" ] && cleanup_dns_record "$DOMAIN" "auth"
done

if [ -n "$CLEANUP_FAILED" ]; then
  echo "Cleanup of $STACK_ID finished, but some resources could not be deleted (see above): run it again, or delete them in the Azure portal."
  exit 1
fi
cleanup_move_state_aside "${2:-}"
echo "Cleanup of $STACK_ID complete."
