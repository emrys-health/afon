#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh gcp


# The service accounts, GCP_SERVICE_ACCOUNT and external-sa, may be shared across envs so deleting them breaks the other envs,
# whose bucket bindings then point at a deleted account and whose HMAC key and JSON key stop working.
# They are therefore kept, with everything else shared with the other envs, unless --delete-service-accounts is given,
# which is for destroying the last env of the project.
DELETE_SERVICE_ACCOUNTS=false
for ARG in "$@"; do
  case "$ARG" in
    --delete-service-accounts) DELETE_SERVICE_ACCOUNTS=true ;;
    *) echo "-- Unknown argument '$ARG': expected only --delete-service-accounts"; exit 1 ;;
  esac
done
PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"
EXTERNAL_SA="external-sa@$PROJECT_ID.iam.gserviceaccount.com"
BLIRC_SA="blirc-600159231093-i76b@gcp-sa-biglakerestcatalog.iam.gserviceaccount.com"
ICEBERG_BUCKET="emrys_afon_core_2"

# Reads GCP_BUCKET_NAME_<id>/GCP_CATALOG_TYPE_<id>/GCP_ADMIN_GRANTS_<id>, echoing "" instead of
# erroring under `set -u` if a catalog (eg a custom type with no bucket of its own) never defined
# one. GCP_ADMIN_GRANTS_<id> defaults to "true" when unset, matching AfonCatalogs' own default.
bucket_of() {
  local VAR="GCP_BUCKET_NAME_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  fi
}
type_of() {
  local VAR="GCP_CATALOG_TYPE_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  fi
}
admin_grants_of() {
  local VAR="GCP_ADMIN_GRANTS_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  else
    echo "true"
  fi
}

IFS=',' read -ra CATALOG_IDS <<< "$GCP_CATALOG_IDS"
# the catalogs of a Data Provider that a TRE project reads are not made, nor deleted, here: their storage is the Data Provider's
source $AFON_ROOT/scripts/config/catalog-source.sh
own_catalog_ids GCP CATALOG_IDS

# The roles of the service accounts on the project and their bindings are shared with the other envs, so only revoked with --delete-service-accounts.
if [ "$DELETE_SERVICE_ACCOUNTS" = true ]; then
  if gcloud projects get-iam-policy $PROJECT_ID --flatten="bindings[].members" --filter="bindings.role=roles/serviceusage.serviceUsageConsumer AND bindings.members=serviceAccount:$GCP_SERVICE_ACCOUNT" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
    echo "- Revoking serviceusage.serviceUsageConsumer on project $PROJECT_ID from $GCP_SERVICE_ACCOUNT"
    gcloud projects remove-iam-policy-binding $PROJECT_ID --member="serviceAccount:$GCP_SERVICE_ACCOUNT" --role="roles/serviceusage.serviceUsageConsumer"
  else
    echo "- Role serviceusage.serviceUsageConsumer not granted to $GCP_SERVICE_ACCOUNT on project $PROJECT_ID, skipping"
  fi

  if gcloud projects get-iam-policy $PROJECT_ID --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectViewer AND bindings.members=serviceAccount:$GCP_SERVICE_ACCOUNT" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
    echo "- Revoking storage.objectViewer on project $PROJECT_ID from $GCP_SERVICE_ACCOUNT"
    gcloud projects remove-iam-policy-binding $PROJECT_ID --member="serviceAccount:$GCP_SERVICE_ACCOUNT" --role="roles/storage.objectViewer"
  else
    echo "- Role storage.objectViewer not granted to $GCP_SERVICE_ACCOUNT on project $PROJECT_ID, skipping"
  fi

  if gcloud iam service-accounts describe $GCP_SERVICE_ACCOUNT >/dev/null 2>&1; then
    if gcloud iam service-accounts get-iam-policy $GCP_SERVICE_ACCOUNT --flatten="bindings[].members" --filter="bindings.role=roles/iam.serviceAccountTokenCreator AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
      echo "- Revoking iam.serviceAccountTokenCreator on $GCP_SERVICE_ACCOUNT from $BLIRC_SA"
      gcloud iam service-accounts remove-iam-policy-binding $GCP_SERVICE_ACCOUNT --member="serviceAccount:$BLIRC_SA" --role="roles/iam.serviceAccountTokenCreator" --project $PROJECT_ID
    else
      echo "- Role iam.serviceAccountTokenCreator not granted to $BLIRC_SA on $GCP_SERVICE_ACCOUNT, skipping"
    fi

    if [ -n "${GCP_USER_ACCOUNT:-}" ]; then
      if gcloud iam service-accounts get-iam-policy $GCP_SERVICE_ACCOUNT --flatten="bindings[].members" --filter="bindings.role=roles/iam.serviceAccountTokenCreator AND bindings.members=user:$GCP_USER_ACCOUNT" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
        echo "- Revoking iam.serviceAccountTokenCreator on $GCP_SERVICE_ACCOUNT from $GCP_USER_ACCOUNT"
        gcloud iam service-accounts remove-iam-policy-binding $GCP_SERVICE_ACCOUNT --member="user:$GCP_USER_ACCOUNT" --role="roles/iam.serviceAccountTokenCreator"
      else
        echo "- Role iam.serviceAccountTokenCreator not granted to $GCP_USER_ACCOUNT on $GCP_SERVICE_ACCOUNT, skipping"
      fi
    fi
  else
    echo "- Service account $GCP_SERVICE_ACCOUNT does not exist, skipping its role bindings"
  fi
else
  echo "- Keeping the roles and bindings of the service accounts on the project, shared with the other envs of $PROJECT_ID"
fi

## Storage Buckets

# Every catalog's bucket is revoked and deleted, including gcp_external's, as create.sh creates them all.
for ID in "${CATALOG_IDS[@]}"; do
  BUCKET="$(bucket_of "$ID")"
  if [ -z "$BUCKET" ]; then
    continue
  fi
  if [ "$(type_of "$ID")" = "external" ]; then
    PRINCIPAL="$EXTERNAL_SA"
  elif [ "$(admin_grants_of "$ID")" = "true" ]; then
    PRINCIPAL="$GCP_SERVICE_ACCOUNT"
  else
    PRINCIPAL=""
  fi
  if gcloud storage buckets describe "gs://$BUCKET" >/dev/null 2>&1; then
    if [ -n "$PRINCIPAL" ]; then
      if gcloud storage buckets get-iam-policy "gs://$BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectAdmin AND bindings.members=serviceAccount:$PRINCIPAL" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
        echo "- Revoking storage.objectAdmin on $BUCKET from $PRINCIPAL"
        gcloud storage buckets remove-iam-policy-binding "gs://$BUCKET" --member="serviceAccount:$PRINCIPAL" --role="roles/storage.objectAdmin"
      else
        echo "- Role storage.objectAdmin not granted to $PRINCIPAL on $BUCKET, skipping"
      fi
    fi
    echo "- Deleting bucket $BUCKET"
    gcloud storage rm -r "gs://$BUCKET"
  else
    echo "- Bucket $BUCKET does not exist, skipping"
  fi
done

## Gitea and the logs of Polaris

# What create.sh makes for the stacks with Git, none of which deleting a stack deletes: the repositories' disks of every stack of the
# cluster name, named gitea-<stack type>-<CLUSTER_NAME>, Gitea's bucket and the one of Polaris' logs.
DISK_ZONE="${GCP_REGION}-a"
for DISK in $(gcloud compute disks list --project=$PROJECT_ID --zones=$DISK_ZONE --filter="name~^gitea-.*-${CLUSTER_NAME:-NO_CLUSTER_NAME}$" --format="value(name)" 2>/dev/null); do
  echo "- Deleting disk $DISK"
  gcloud compute disks delete "$DISK" --zone=$DISK_ZONE --project=$PROJECT_ID --quiet
done

for BUCKET in "${GCP_GITEA_BUCKET:-}" "${GCP_POLARIS_LOG_BUCKET:-}"; do
  if [ -z "$BUCKET" ]; then
    continue
  fi
  if gcloud storage buckets describe "gs://$BUCKET" >/dev/null 2>&1; then
    echo "- Deleting bucket $BUCKET"
    gcloud storage rm -r "gs://$BUCKET"
  else
    echo "- Bucket $BUCKET does not exist, skipping"
  fi
done

# The access id of the HMAC key, read from the secret files, not from the environment: afon-source.sh does not load them, and sourcing
# secret-gcp.properties would also run its GOOGLE_APPLICATION_CREDENTIALS, a JSON key on one line, through the shell.
configured_hmac_access_id() {
  local FILE
  for FILE in "$AFON_HOME/config/secret.properties" "$AFON_HOME/config/secret-gcp.properties"; do
    # no match, or no file, is not a failure: the id is then empty, as under set -e with pipefail it would end the script without a word
    { [ -f "$FILE" ] && grep -E '^[[:space:]]*GCP_HMAC_ACCESS_ID[[:space:]]*=' "$FILE"; } || true
  done | tail -1 | cut -d= -f2- | tr -d '\r' | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//'
}

# The HMAC key, the service accounts and the Iceberg bucket are shared with the other envs, so only deleted with --delete-service-accounts.
if [ "$DELETE_SERVICE_ACCOUNTS" = true ]; then
  HMAC_ACCESS_ID="$(configured_hmac_access_id)"
  if [ -n "$HMAC_ACCESS_ID" ]; then
    if gcloud storage hmac describe "$HMAC_ACCESS_ID" --project=$PROJECT_ID >/dev/null 2>&1; then
      echo "- Deleting HMAC key $HMAC_ACCESS_ID"
      gcloud storage hmac update "$HMAC_ACCESS_ID" --deactivate --project=$PROJECT_ID
      gcloud storage hmac delete "$HMAC_ACCESS_ID" --project=$PROJECT_ID
    else
      echo "- HMAC key $HMAC_ACCESS_ID does not exist, skipping"
    fi
  fi

  if gcloud iam service-accounts describe $GCP_SERVICE_ACCOUNT >/dev/null 2>&1; then
    echo "- Deleting service account $GCP_SERVICE_ACCOUNT"
    gcloud iam service-accounts delete $GCP_SERVICE_ACCOUNT --quiet
  else
    echo "- Service account $GCP_SERVICE_ACCOUNT does not exist, skipping"
  fi

  if gcloud iam service-accounts describe $EXTERNAL_SA >/dev/null 2>&1; then
    echo "- Deleting service account $EXTERNAL_SA"
    gcloud iam service-accounts delete $EXTERNAL_SA --quiet
  else
    echo "- Service account $EXTERNAL_SA does not exist, skipping"
  fi

  if gcloud storage buckets describe "gs://$ICEBERG_BUCKET" >/dev/null 2>&1; then
    if gcloud storage buckets get-iam-policy "gs://$ICEBERG_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectAdmin AND bindings.members=serviceAccount:$EXTERNAL_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
      echo "- Revoking storage.objectAdmin on $ICEBERG_BUCKET from $EXTERNAL_SA"
      gcloud storage buckets remove-iam-policy-binding "gs://$ICEBERG_BUCKET" --member="serviceAccount:$EXTERNAL_SA" --role="roles/storage.objectAdmin"
    else
      echo "- Role storage.objectAdmin not granted to $EXTERNAL_SA on $ICEBERG_BUCKET, skipping"
    fi
    if gcloud storage buckets get-iam-policy "gs://$ICEBERG_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectUser AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
      echo "- Revoking storage.objectUser on $ICEBERG_BUCKET from $BLIRC_SA"
      gcloud storage buckets remove-iam-policy-binding "gs://$ICEBERG_BUCKET" --member="serviceAccount:$BLIRC_SA" --role="roles/storage.objectUser"
    else
      echo "- Role storage.objectUser not granted to $BLIRC_SA on $ICEBERG_BUCKET, skipping"
    fi
    echo "- Deleting bucket $ICEBERG_BUCKET"
    gcloud storage rm -r "gs://$ICEBERG_BUCKET"
  else
    echo "- Bucket $ICEBERG_BUCKET does not exist, skipping"
  fi
else
  echo "- Keeping the HMAC key, the service accounts $GCP_SERVICE_ACCOUNT and $EXTERNAL_SA, and the Iceberg bucket $ICEBERG_BUCKET, shared with the other envs of $PROJECT_ID: use --delete-service-accounts to delete them"
fi

