#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh gcp

PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"

for API in bigquery.googleapis.com bigqueryconnection.googleapis.com biglake.googleapis.com iamcredentials.googleapis.com; do
  if gcloud services list --enabled --project=$PROJECT_ID --filter="config.name=$API" --format="value(config.name)" 2>/dev/null | grep -q "^$API$"; then
    echo "- API $API already enabled, skipping"
  else
    echo "- Enabling API $API"
    gcloud services enable $API --project=$PROJECT_ID || exit 1
  fi
done

BIGLAKE_BUCKET="emrys_afon_core_2"
EXTERNAL_SA="external-sa@$PROJECT_ID.iam.gserviceaccount.com"
BLIRC_SA="blirc-600159231093-i76b@gcp-sa-biglakerestcatalog.iam.gserviceaccount.com"

# The BigLake service agent impersonates the service account, which gcp-create makes, to reach the bucket.
if gcloud iam service-accounts get-iam-policy $GCP_SERVICE_ACCOUNT --flatten="bindings[].members" --filter="bindings.role=roles/iam.serviceAccountTokenCreator AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
  echo "- Role iam.serviceAccountTokenCreator already granted to $BLIRC_SA on $GCP_SERVICE_ACCOUNT, skipping"
else
  echo "- Granting iam.serviceAccountTokenCreator on $GCP_SERVICE_ACCOUNT to $BLIRC_SA"
  gcloud iam service-accounts add-iam-policy-binding \
      $GCP_SERVICE_ACCOUNT \
      --member="serviceAccount:$BLIRC_SA" \
      --role="roles/iam.serviceAccountTokenCreator" \
      --project $PROJECT_ID || exit 1
fi

if gcloud storage buckets describe "gs://$BIGLAKE_BUCKET" >/dev/null 2>&1; then
  echo "- Bucket $BIGLAKE_BUCKET already exists, skipping"
else
  echo "- Creating bucket $BIGLAKE_BUCKET"
  gcloud storage buckets create "gs://$BIGLAKE_BUCKET" --location=$GCP_REGION --project=$PROJECT_ID || exit 1
fi

if gcloud storage buckets get-iam-policy "gs://$BIGLAKE_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectAdmin AND bindings.members=serviceAccount:$EXTERNAL_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
  echo "- Role storage.objectAdmin already granted to $EXTERNAL_SA on $BIGLAKE_BUCKET, skipping"
else
  echo "- Granting storage.objectAdmin on $BIGLAKE_BUCKET to $EXTERNAL_SA"
  gcloud storage buckets add-iam-policy-binding "gs://$BIGLAKE_BUCKET" --member="serviceAccount:$EXTERNAL_SA" --role="roles/storage.objectAdmin" || exit 1
fi

if gcloud storage buckets get-iam-policy "gs://$BIGLAKE_BUCKET" --flatten="bindings[].members" --filter="bindings.role=roles/storage.objectUser AND bindings.members=serviceAccount:$BLIRC_SA" --format="value(bindings.members)" 2>/dev/null | grep -q .; then
  echo "- Role storage.objectUser already granted to $BLIRC_SA on $BIGLAKE_BUCKET, skipping"
else
  echo "- Granting storage.objectUser on $BIGLAKE_BUCKET to $BLIRC_SA"
  gcloud storage buckets add-iam-policy-binding "gs://$BIGLAKE_BUCKET" --member="serviceAccount:$BLIRC_SA" --role="roles/storage.objectUser" || exit 1
fi

# The catalog of a gcs-bucket type is named after its bucket, and keeps its namespaces and tables there.  The credentials are vended, as the
# Spark and Polaris clients ask for them (X-Iceberg-Access-Delegation).
if gcloud biglake iceberg catalogs describe "$BIGLAKE_BUCKET" --project=$PROJECT_ID >/dev/null 2>&1; then
  echo "- BigLake catalog $BIGLAKE_BUCKET already exists, skipping"
else
  echo "- Creating BigLake catalog $BIGLAKE_BUCKET"
  gcloud biglake iceberg catalogs create "$BIGLAKE_BUCKET" --catalog-type=gcs-bucket --credential-mode=vended-credentials --project=$PROJECT_ID || exit 1
fi

echo "GCP BigLake catalog and bucket created."
