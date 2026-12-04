#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh gcp

# Deletes what create-biglake.sh makes: the BigLake Iceberg REST catalog and its bucket, with the bindings of external-sa and the BigLake service agent on it.
# The bucket is the project's, not an env's, so no env's destroy.sh deletes it.  The service accounts are not deleted, nor the APIs disabled.
# The BigLake service agent's role on GCP_SERVICE_ACCOUNT, which the envs of the project share, is only revoked with --delete-service-accounts.

DELETE_SERVICE_ACCOUNTS=false
for ARG in "$@"; do
  case "$ARG" in
    --delete-service-accounts) DELETE_SERVICE_ACCOUNTS=true ;;
    *) echo "-- Unknown argument '$ARG': expected only --delete-service-accounts"; exit 1 ;;
  esac
done

PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"
BIGLAKE_BUCKET="emrys_afon_core_2"
EXTERNAL_SA="external-sa@$PROJECT_ID.iam.gserviceaccount.com"
BLIRC_SA="blirc-600159231093-i76b@gcp-sa-biglakerestcatalog.iam.gserviceaccount.com"

# The catalog is deleted first, as it is named after the bucket and keeps its tables there.
if gcloud biglake iceberg catalogs describe "$BIGLAKE_BUCKET" --project=$PROJECT_ID >/dev/null 2>&1; then
  echo "- Deleting BigLake catalog $BIGLAKE_BUCKET"
  gcloud biglake iceberg catalogs delete "$BIGLAKE_BUCKET" --project=$PROJECT_ID --quiet
else
  echo "- BigLake catalog $BIGLAKE_BUCKET does not exist, skipping"
fi

if gcloud storage buckets describe "gs://$BIGLAKE_BUCKET" >/dev/null 2>&1; then
  if gcloud storage buckets get-iam-policy "gs://$BIGLAKE_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectAdmin AND bindings.members=serviceAccount:$EXTERNAL_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
    echo "- Revoking storage.objectAdmin on $BIGLAKE_BUCKET from $EXTERNAL_SA"
    gcloud storage buckets remove-iam-policy-binding "gs://$BIGLAKE_BUCKET" --member="serviceAccount:$EXTERNAL_SA" --role="roles/storage.objectAdmin"
  else
    echo "- Role storage.objectAdmin not granted to $EXTERNAL_SA on $BIGLAKE_BUCKET, skipping"
  fi
  if gcloud storage buckets get-iam-policy "gs://$BIGLAKE_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectUser AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
    echo "- Revoking storage.objectUser on $BIGLAKE_BUCKET from $BLIRC_SA"
    gcloud storage buckets remove-iam-policy-binding "gs://$BIGLAKE_BUCKET" --member="serviceAccount:$BLIRC_SA" --role="roles/storage.objectUser"
  else
    echo "- Role storage.objectUser not granted to $BLIRC_SA on $BIGLAKE_BUCKET, skipping"
  fi
  echo "- Deleting bucket $BIGLAKE_BUCKET"
  gcloud storage rm -r "gs://$BIGLAKE_BUCKET"
else
  echo "- Bucket $BIGLAKE_BUCKET does not exist, skipping"
fi

if [ "$DELETE_SERVICE_ACCOUNTS" = true ]; then
  if gcloud iam service-accounts describe $GCP_SERVICE_ACCOUNT >/dev/null 2>&1; then
    if gcloud iam service-accounts get-iam-policy $GCP_SERVICE_ACCOUNT --flatten="bindings[].members" --filter="bindings.role=roles/iam.serviceAccountTokenCreator AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
      echo "- Revoking iam.serviceAccountTokenCreator on $GCP_SERVICE_ACCOUNT from $BLIRC_SA"
      gcloud iam service-accounts remove-iam-policy-binding $GCP_SERVICE_ACCOUNT --member="serviceAccount:$BLIRC_SA" --role="roles/iam.serviceAccountTokenCreator" --project $PROJECT_ID
    else
      echo "- Role iam.serviceAccountTokenCreator not granted to $BLIRC_SA on $GCP_SERVICE_ACCOUNT, skipping"
    fi
  else
    echo "- Service account $GCP_SERVICE_ACCOUNT does not exist, skipping its role for $BLIRC_SA"
  fi
else
  echo "- Keeping iam.serviceAccountTokenCreator on $GCP_SERVICE_ACCOUNT for $BLIRC_SA, shared with the other envs of $PROJECT_ID: use --delete-service-accounts to revoke it"
fi

echo "GCP BigLake catalog and bucket destroyed."
