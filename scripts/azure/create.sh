#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh azure
source $AFON_ROOT/scripts/config/secret-source.sh azure || exit 1

# Args, in any order: whether to run as admin, true|false, and the stack the env is created for, given as its id, or its role
# in the cloud (identity, data or tre), which decides the storage, and is required, as what the env needs
# depends on it.  By default not as admin.  What the stack needs is looked up in stacks.yaml and given as the AFON_STACK_* env
# vars: AFON_STACK_ID, AFON_STACK_ROLE, AFON_STACK_DOMAINS and AFON_STACK_COMPONENTS, by the launcher when run by afon-cli.sh, see
# ScriptMain, else by asking the ops command stack-needs, as when run by afon.sh, see scripts/stack/needs-source.sh.
AS_ADMIN=false
STACK_ID=
for ARG in "$@"; do
  case "$ARG" in
    true|false) AS_ADMIN="$ARG" ;;
    azure-*|identity|data|catalog|tre) STACK_ID="$ARG" ;;
    *) echo "-- Unknown argument '$ARG': expected true|false, or a stack by its id or role"; exit 1 ;;
  esac
done
if [ -z "$STACK_ID" ]; then
  echo "-- Requires the stack the env is created for, by its id or role: afon-cli.sh azure-create [true|false] <stack-id|identity|data|tre>"
  exit 1
fi
source $AFON_ROOT/scripts/stack/needs-source.sh
stack_needs azure "$STACK_ID" || exit 1
STACK_ID="$AFON_STACK_ID"

# Whether the stack deploys the kind of component, as named in stacks.yaml, eg Git.
has_component() {
  case " ${AFON_STACK_COMPONENTS:-} " in
    *" $1 "*) return 0 ;;
    *) return 1 ;;
  esac
}

APP_ID="${AZURE_APP_ID:-}"
APP_SP_ID="${AZURE_SP_ID:-}"

echo "- Creating env for stack '$STACK_ID' for subscription '$AZURE_SUBSCRIPTION'"

if [ "$AS_ADMIN" = "true" ]; then
  echo "- AS_ADMIN=true, running create-admin.sh"
  set --
  source $AFON_ROOT/scripts/azure/create-admin.sh || exit 1
elif [ -z "${APP_ID:-}" ] || [ -z "${APP_SP_ID:-}" ]; then
  echo "-- APP_ID or APP_SP_ID are not set."
  echo "-- Ask your admin to run create-admin.sh (or pass AS_ADMIN=true as the first arg if you have az ad permissions)"
  echo "-- Add the printed APP_ID and APP_SP_ID to properties before running create.sh."
  exit 1
fi

## Resource Providers

echo "- Registering resource provides"

AZURE_RESOURCE_PROVIDERS="Microsoft.Authorization Microsoft.Storage Microsoft.Network Microsoft.ManagedIdentity Microsoft.ContainerService Microsoft.Compute Microsoft.KeyVault"

for ns in $AZURE_RESOURCE_PROVIDERS; do
  STATE="$(az provider show --namespace "$ns" --query registrationState -o tsv 2>/dev/null)"
  if [ "$STATE" = "Registered" ]; then
    echo "-- $ns already registered, skipping"
  else
    echo "-- Registering $ns (was: ${STATE:-NotFound}), waiting for it to complete..."
    az provider register --namespace "$ns" --wait || exit 1
  fi
done

# Resource Group

echo "- Creating resource group"

if [ "$(az group exists --name $AZURE_RESOURCE_GROUP)" = "true" ]; then
  echo "- Resource group '$AZURE_RESOURCE_GROUP' already exists, skipping"
else
  echo "- Creating group '$AZURE_RESOURCE_GROUP' in region '$AZURE_REGION'"
  az group create --name $AZURE_RESOURCE_GROUP  --location $AZURE_REGION || exit 1
fi

# Storage

# The minimum TLS version of the storage account: the only place to change it, to upgrade it.
AZURE_TLS_VERSION="TLS1_2"

echo "- Creating storage"

## Storage Account

if az storage account show --name $AZURE_STORAGE_ACCOUNT --resource-group $AZURE_RESOURCE_GROUP -o none 2>/dev/null; then
  echo "- Storage account '$AZURE_STORAGE_ACCOUNT' already exists, skipping creation"
else
  echo "- Creating storage account '$AZURE_STORAGE_ACCOUNT'"
  az storage account create --name $AZURE_STORAGE_ACCOUNT --resource-group $AZURE_RESOURCE_GROUP --location $AZURE_REGION --sku Standard_LRS --kind StorageV2 --enable-hierarchical-namespace false --min-tls-version $AZURE_TLS_VERSION || exit 1
fi

# The minimum TLS version is AZURE_TLS_VERSION, also for an account made before it was set, which was left at TLS 1.0: idempotent, so every run enforces it.
echo "- Setting the minimum TLS version of storage account '$AZURE_STORAGE_ACCOUNT' to $AZURE_TLS_VERSION"
az storage account update --name $AZURE_STORAGE_ACCOUNT --resource-group $AZURE_RESOURCE_GROUP --min-tls-version $AZURE_TLS_VERSION -o none || exit 1

## Storage access of the signed-in principal

# The principal that runs this needs the data role on the account to create the containers with the login, and later to use the
# cdktf store (cdktf-store), which keeps its state in a container of this account: the roles of the subscription (Owner, Contributor) do
# not include it.  Granted here, rather than by hand, so a new env is usable at once.
source $AFON_ROOT/scripts/azure/rbac.sh
source $AFON_ROOT/scripts/azure/account-principal.sh
require_role_assignment_rights $PRINCIPAL_ID create create.sh
STORAGE_ACCOUNT_SCOPE="/subscriptions/$AZURE_SUBSCRIPTION/resourceGroups/$AZURE_RESOURCE_GROUP/providers/Microsoft.Storage/storageAccounts/$AZURE_STORAGE_ACCOUNT"
CALLER_ROLE="Storage Blob Data Contributor"
if [ -n "$(az role assignment list --assignee-object-id $PRINCIPAL_ID --role "$CALLER_ROLE" --scope "$STORAGE_ACCOUNT_SCOPE" --query "[].id" -o tsv)" ]; then
  echo "- Role '$CALLER_ROLE' already assigned to '$PRINCIPAL_ID' on '$AZURE_STORAGE_ACCOUNT', skipping"
else
  if az ad signed-in-user show --query id -o tsv > /dev/null 2>&1; then CALLER_TYPE=User; else CALLER_TYPE=ServicePrincipal; fi
  echo "- Assigning role '$CALLER_ROLE' to '$PRINCIPAL_ID' on '$AZURE_STORAGE_ACCOUNT'"
  az role assignment create --role "$CALLER_ROLE" --assignee-object-id $PRINCIPAL_ID --assignee-principal-type $CALLER_TYPE --scope "$STORAGE_ACCOUNT_SCOPE" -o none || exit 1
  echo "- A new role may take a few minutes to apply: if the containers cannot be created yet, run this again shortly"
fi

## Lock rights of the signed-in principal

# The stacks with Git put a CanNotDelete lock on Gitea's disk, which needs Microsoft.Authorization/locks/write, held by Owner and User Access
# Administrator, not by Contributor nor by Role Based Access Control Administrator, which is enough to get here.  So the principal is given User
# Access Administrator on the resource group, unless it holds one of the two there, or above.
if has_component Git; then
  RESOURCE_GROUP_SCOPE="/subscriptions/$AZURE_SUBSCRIPTION/resourceGroups/$AZURE_RESOURCE_GROUP"
  LOCK_ROLE="User Access Administrator"
  if [ -n "$(az role assignment list --assignee-object-id $PRINCIPAL_ID --include-groups --include-inherited --scope "$RESOURCE_GROUP_SCOPE" --query "[?roleDefinitionName=='Owner' || roleDefinitionName=='$LOCK_ROLE'].id" -o tsv)" ]; then
    echo "- '$PRINCIPAL_ID' can create the lock on Gitea's disk, skipping"
  else
    if az ad signed-in-user show --query id -o tsv > /dev/null 2>&1; then LOCK_CALLER_TYPE=User; else LOCK_CALLER_TYPE=ServicePrincipal; fi
    echo "- Assigning role '$LOCK_ROLE' to '$PRINCIPAL_ID' on resource group '$AZURE_RESOURCE_GROUP', to lock Gitea's disk"
    az role assignment create --role "$LOCK_ROLE" --assignee-object-id $PRINCIPAL_ID --assignee-principal-type $LOCK_CALLER_TYPE --scope "$RESOURCE_GROUP_SCOPE" -o none || exit 1
    echo "- A new role may take a few minutes to apply, and needs a new login: run 'az login' again before deploying the stack"
  fi
fi

## Storage Buckets

create_container_if_absent() {
  local CONTAINER="$1"
  if [ "$(az storage container exists --account-name $AZURE_STORAGE_ACCOUNT --name $CONTAINER --auth-mode login --query exists -o tsv)" = "true" ]; then
    echo "- Bucket '$CONTAINER' already exists, skipping"
  else
    echo "- Creating bucket '$CONTAINER'"
    az storage container create --account-name $AZURE_STORAGE_ACCOUNT --name $CONTAINER --auth-mode login || exit 1
  fi
}

# Reads AZURE_BUCKET_NAME_<id>/AZURE_ADMIN_GRANTS_<id>, echoing "" instead of erroring under
# `set -u` if a catalog (eg a custom type with no bucket of its own) never defined one.
bucket_of() {
  local VAR="AZURE_BUCKET_NAME_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  fi
}
admin_grants_of() {
  local VAR="AZURE_ADMIN_GRANTS_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  else
    echo "true"
  fi
}

IFS=',' read -ra CATALOG_IDS <<< "$AZURE_CATALOG_IDS"
# the catalogs of a Data Provider that a TRE project reads are not made, nor deleted, here: their storage is the Data Provider's
source $AFON_ROOT/scripts/config/catalog-source.sh
own_catalog_ids AZURE CATALOG_IDS
for ID in "${CATALOG_IDS[@]}"; do
  BUCKET="$(bucket_of "$ID")"
  if [ -z "$BUCKET" ]; then
    continue
  fi
  create_container_if_absent "$BUCKET"
done

# Gitea, deployed by the stacks with Git, keeps its blobs in a container of its own, which it reaches with the account key of
# AZURE_CONNECTION_STRING, so it needs no role assignment.
if has_component Git; then
  if [ -z "${AZURE_GITEA_BUCKET:-}" ]; then
    echo "-- AZURE_GITEA_BUCKET is not set, which stack '$STACK_ID' needs for Gitea's blob container"
    exit 1
  fi
  create_container_if_absent "$AZURE_GITEA_BUCKET"
fi

# Loki, of the stacks with monitoring, keeps the logs of the cluster in a container used for nothing else, which it reaches with the
# account key of AZURE_CONNECTION_STRING, so it needs no role assignment.
if has_component Monitoring; then
  if [ -z "${AZURE_LOKI_BUCKET:-}" ]; then
    echo "-- AZURE_LOKI_BUCKET is not set, which stack '$STACK_ID' needs for Loki's blob container"
    exit 1
  fi
  create_container_if_absent "$AZURE_LOKI_BUCKET"
fi

# The container Polaris' logs are shipped to, if it is set: it is optional, so there is no logging of Polaris without it.
if [ -n "${AZURE_POLARIS_LOG_BUCKET:-}" ]; then
  create_container_if_absent "$AZURE_POLARIS_LOG_BUCKET"
fi

## Role Assignment

echo "- Creating role assignments"


echo "- Using APP_SP_ID='$APP_SP_ID' as assignee for creating role assignments"
ASSIGNEE_ID="$APP_SP_ID"
STORAGE_BUCKET_ROLE="Storage Blob Data Contributor"
STORAGE_ACCOUNT_ROLE="Storage Blob Delegator"

# Every catalog's bucket gets this role, except those with AZURE_ADMIN_GRANTS_<id>=false (eg
# azure_forbidden) - deliberately left without it, so it stays inaccessible to prove that guarantee.
for ID in "${CATALOG_IDS[@]}"; do
  BUCKET="$(bucket_of "$ID")"
  if [ -z "$BUCKET" ] || [ "$(admin_grants_of "$ID")" != "true" ]; then
    continue
  fi
  BUCKET_SCOPE="/subscriptions/$AZURE_SUBSCRIPTION/resourceGroups/$AZURE_RESOURCE_GROUP/providers/Microsoft.Storage/storageAccounts/$AZURE_STORAGE_ACCOUNT/blobServices/default/containers/$BUCKET"
  if [ -n "$(az role assignment list --assignee-object-id $ASSIGNEE_ID --role "$STORAGE_BUCKET_ROLE" --scope "$BUCKET_SCOPE" --query "[].id" -o tsv)" ]; then
    echo "- Role '$STORAGE_BUCKET_ROLE' already assigned on '$BUCKET', skipping"
  else
    echo "- Assigning role '$STORAGE_BUCKET_ROLE' to bucket '$BUCKET'"
    az role assignment create --role "$STORAGE_BUCKET_ROLE" --assignee-object-id $ASSIGNEE_ID --assignee-principal-type ServicePrincipal --scope "$BUCKET_SCOPE" || exit 1
  fi
done

if [ -n "$(az role assignment list --assignee-object-id $ASSIGNEE_ID --role "$STORAGE_ACCOUNT_ROLE" --scope "$STORAGE_ACCOUNT_SCOPE" --query "[].id" -o tsv)" ]; then
  echo "- Role '$STORAGE_ACCOUNT_ROLE' already assigned on '$AZURE_STORAGE_ACCOUNT', skipping"
else
  echo "- Assigning role '$STORAGE_ACCOUNT_ROLE' to '$AZURE_STORAGE_ACCOUNT'"
  az role assignment create --role "$STORAGE_ACCOUNT_ROLE" --assignee-object-id $ASSIGNEE_ID --assignee-principal-type ServicePrincipal --scope "$STORAGE_ACCOUNT_SCOPE" || exit 1
fi

warn_if_operational_identity_can_manage_roles $ASSIGNEE_ID

# The account may have been recreated, which gives it new keys, so that the connection string of the config is stale: say so
# now, not when what uses it fails to start.  It is also not set on the first run, as it is only known once the account exists.
source $AFON_ROOT/scripts/azure/check-storage.sh || echo "-- Set AZURE_CONNECTION_STRING, then check it with: afon-cli.sh azure-check-storage"

echo "Env created."

