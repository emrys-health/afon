#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh azure

usage(){
  echo "Usage: ${BASH_SOURCE[0]} <create|show|delete> [<stack-id|role>]"
  echo "Creates, or shows, the public IP in AZURE_RESOURCE_GROUP that the outbound traffic of the cluster egresses from, when"
  echo "AZURE_EGRESS_IP is set to its address, see docs/cluster.md#egress-ip-azure.  It is a Standard SKU, static public IP,"
  echo "in AZURE_REGION, which the stack looks up rather than manages, so it is not deleted with the stack: only delete deletes it, and never while it is attached, ie while a stack uses it."
  echo "The name of the public IP is not chosen: it is afon-egress-ip-<CLUSTER_NAME>, that of AZURE_EGRESS_IP, or, for the Keycloak stack, eg azure-keycloak,"
  echo "afon-egress-ip-keycloak-<CLUSTER_NAME>, that of AZURE_KEYCLOAK_EGRESS_IP, or, run for a project stack, afon-egress-ip-<project-stack>."
}

ACTION="${1:-}"
source $AFON_ROOT/scripts/stack/egress-name-source.sh
egress_ip_name azure "${2:-}" || exit 1

for PROPERTY in AZURE_RESOURCE_GROUP AZURE_REGION; do
  if [ -z "${!PROPERTY:-}" ]; then
    echo "- $PROPERTY is not set - set it in afon-azure.properties"
    exit 1
  fi
done

# Whether the public IP exists
ip_exists() {
  az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP -o none 2>/dev/null
}

# Prints the address of the public IP, warns if it cannot serve as the egress IP, and tells how to configure it
show_address() {
  IP_ADDRESS="$(az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query ipAddress -o tsv)"
  IP_SKU="$(az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query sku.name -o tsv)"
  IP_ALLOCATION="$(az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query publicIPAllocationMethod -o tsv)"
  echo "- Public IP $IP_NAME in $AZURE_RESOURCE_GROUP: $IP_ADDRESS ($IP_SKU, $IP_ALLOCATION)"
  if [ "$IP_SKU" != "Standard" ] || [ "$IP_ALLOCATION" != "Static" ]; then
    echo "- WARNING: the cluster's load balancer can only use a Standard SKU, static public IP as its outbound IP"
  fi
  if [ -n "${AFON_PROJECT_STACK:-}" ]; then
    # a project stack carries its own address, not the env's
    echo "- Set it as egressIp in the projectStack section of the file of the project stack $AFON_PROJECT_STACK, ~/.afon/projects/$AFON_PROJECT_STACK/project.yaml:"
    echo "egressIp: $IP_ADDRESS"
  else
    local property=AZURE_EGRESS_IP
    [ "$IP_FOR_IDENTITY" != "true" ] || property=AZURE_KEYCLOAK_EGRESS_IP
    if [ "${!property:-}" = "$IP_ADDRESS" ]; then
      echo "- $property is already set to it"
    else
      echo "- Set it in afon-azure.properties:"
      echo "$property=$IP_ADDRESS"
    fi
  fi
}

# The address named $IP_NAME, or nothing if there is none
ip_address() {
  az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query ipAddress -o tsv
}
egress_ip_former_name "${AZURE_EGRESS_IP:-}"

case "$ACTION" in
  create)
    if ip_exists; then
      echo "- Public IP $IP_NAME already exists in $AZURE_RESOURCE_GROUP, skipping"
    else
      echo "- Creating public IP $IP_NAME in $AZURE_RESOURCE_GROUP, in $AZURE_REGION"
      az network public-ip create --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --location $AZURE_REGION \
        --sku Standard --allocation-method Static -o none || exit 1
    fi
    show_address
    ;;

  show)
    if ip_exists; then
      show_address
    else
      echo "- Public IP $IP_NAME does not exist in $AZURE_RESOURCE_GROUP"
    fi
    ;;

  delete)
    if ! ip_exists; then
      echo "- Public IP $IP_NAME does not exist in $AZURE_RESOURCE_GROUP, nothing to delete"
      exit 0
    fi
    IP_ADDRESS="$(az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query ipAddress -o tsv)"
    # attached to a load balancer's frontend, or a NAT gateway: a stack uses it
    IP_ATTACHED="$(az network public-ip show --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP --query "ipConfiguration.id || natGateway.id" -o tsv)"
    if [ -n "$IP_ATTACHED" ]; then
      echo "- Public IP $IP_NAME ($IP_ADDRESS) is attached to $IP_ATTACHED, so a stack uses it: delete that stack first, nothing is deleted"
      exit 1
    fi
    echo "- Deleting public IP $IP_NAME ($IP_ADDRESS) in $AZURE_RESOURCE_GROUP"
    az network public-ip delete --name $IP_NAME --resource-group $AZURE_RESOURCE_GROUP || exit 1
    echo "- Deleted $IP_ADDRESS: anything that allowed it, eg a database or a Data Provider, no longer has this address to allow"
    ;;

  *)
    usage
    exit 1
    ;;
esac
