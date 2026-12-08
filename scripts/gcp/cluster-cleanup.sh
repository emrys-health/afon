#!/usr/bin/env bash
# Removes what is left in GCP of the stack given, by its id or its role (identity, catalog or tre), eg: gcp-cleanup-cluster gcp-keycloak
# when tofu destroy cannot, eg after its state was lost.  It refuses a stack whose tofu state still has resources, unless given --force after it, and then moves its tofu state aside.
#
# Everything is found by the names that GcpCloudProvider gives from the cluster name of the stack, <stack>-$CLUSTER_NAME, so that
# a stack of another type is left alone.  The cluster is deleted first, and waited for, as its network, routes and forwarding rules
# stay in use until it is gone.  Safe to run again: whatever is gone is skipped.
STACK_ARG="${1:-}"
source $AFON_ROOT/scripts/config/afon-source.sh gcp
source $AFON_ROOT/scripts/gcp/stack-source.sh "$STACK_ARG"

source $AFON_ROOT/scripts/stack/cleanup-source.sh
cleanup_check_not_deployed "${2:-}"
GCP_PROJECT_ID="${GCP_PROJECT_ID:?GCP_PROJECT_ID must be set in afon-gcp.properties}"
GCP_REGION="${GCP_REGION:?GCP_REGION must be set in afon-gcp.properties}"

# The properties of the domain names that the stack holds, as AFON_STACK_DOMAINS: given by the launcher, else asked for, before
# anything is deleted, so that the DNS records of the domain names of another stack are left alone.
source $AFON_ROOT/scripts/stack/needs-source.sh
stack_needs gcp "$STACK_ID" || exit 1

CLEANUP_CLUSTER="$STACK_CLUSTER_NAME"
VPC_NAME="gke-private-vpc-$CLEANUP_CLUSTER"
SUBNET_NAME="gke-private-subnet-$CLEANUP_CLUSTER"
ROUTER_NAME="gke-router-$CLEANUP_CLUSTER"
CLEANUP_FAILED=

# cleanup_delete <what> <command...>: reports what it deletes, and what it cannot, without stopping.
cleanup_delete() {
  local WHAT="$1" OUT; shift
  echo "- Deleting $WHAT"
  if ! OUT=$("$@" 2>&1); then
    case "$OUT" in *"was not found"*|*notFound*) return 0 ;; esac
    echo "  Could not delete $WHAT: $OUT" >&2
    CLEANUP_FAILED=true
  fi
}

# cleanup_dns_record <zone domain> <record domain>: deletes the A record, which tofu destroy removes, but a lost state leaves behind,
# to block the next deploy with 'already exists'.  The zone is named as GcpCloudProvider.dnsZoneName names it.
cleanup_dns_record() {
  local ZONE="${1//./-}" RECORD="$2."
  if gcloud dns record-sets describe "$RECORD" --type A --zone "$ZONE" --project "$GCP_PROJECT_ID" >/dev/null 2>&1; then
    cleanup_delete "DNS record $RECORD of zone $ZONE" gcloud dns record-sets delete "$RECORD" --type A --zone "$ZONE" --project "$GCP_PROJECT_ID" --quiet
  fi
}

echo "- Cleaning up the stack $STACK_ID: cluster $CLEANUP_CLUSTER, VPC $VPC_NAME (project $GCP_PROJECT_ID, region $GCP_REGION)"

# The cluster, waited for (no --async), with its node pools.
if gcloud container clusters describe "$CLEANUP_CLUSTER" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" >/dev/null 2>&1; then
  cleanup_delete "GKE cluster $CLEANUP_CLUSTER" gcloud container clusters delete "$CLEANUP_CLUSTER" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" --quiet
else
  echo "- No GKE cluster $CLEANUP_CLUSTER, skipping"
fi

if ! gcloud compute networks describe "$VPC_NAME" --project "$GCP_PROJECT_ID" >/dev/null 2>&1; then
  echo "- No VPC network $VPC_NAME, skipping"
else
  for FR in $(gcloud compute forwarding-rules list --project "$GCP_PROJECT_ID" --filter "network~/$VPC_NAME\$ OR network~/$VPC_NAME/" --format "value(name)"); do
    cleanup_delete "forwarding rule $FR" gcloud compute forwarding-rules delete "$FR" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" --quiet
  done
  for RULE in $(gcloud compute firewall-rules list --project "$GCP_PROJECT_ID" --filter "network~/$VPC_NAME\$" --format "value(name)"); do
    cleanup_delete "firewall rule $RULE" gcloud compute firewall-rules delete "$RULE" --project "$GCP_PROJECT_ID" --quiet
  done
  for ADDR in $(gcloud compute addresses list --project "$GCP_PROJECT_ID" --regions "$GCP_REGION" --filter "subnetwork~/$SUBNET_NAME\$" --format "value(name)"); do
    cleanup_delete "address $ADDR" gcloud compute addresses delete "$ADDR" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" --quiet
  done
  if gcloud compute routers describe "$ROUTER_NAME" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" >/dev/null 2>&1; then
    cleanup_delete "router $ROUTER_NAME, with its NAT" gcloud compute routers delete "$ROUTER_NAME" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" --quiet
  fi
  for SUBNET in $(gcloud compute networks subnets list --project "$GCP_PROJECT_ID" --network "$VPC_NAME" --format "value(name)"); do
    cleanup_delete "subnet $SUBNET" gcloud compute networks subnets delete "$SUBNET" --region "$GCP_REGION" --project "$GCP_PROJECT_ID" --quiet
  done
  cleanup_delete "VPC network $VPC_NAME" gcloud compute networks delete "$VPC_NAME" --project "$GCP_PROJECT_ID" --quiet
fi

for DOMAIN_PROPERTY in ${AFON_STACK_DOMAINS:-}; do
  DOMAIN="${!DOMAIN_PROPERTY:-}"
  [ -n "${DOMAIN//[[:space:]]/}" ] || continue
  cleanup_dns_record "$DOMAIN" "$DOMAIN"
  # Pomerium, in front of Jupyter, has a record of its own
  [ "$DOMAIN_PROPERTY" = "GCP_JUPYTER_DOMAIN_NAME" ] && cleanup_dns_record "$DOMAIN" "auth.$DOMAIN"
done

if [ -n "$CLEANUP_FAILED" ]; then
  echo "Cleanup of $STACK_ID finished, but some resources could not be deleted (see above): run it again, or delete them in the GCP console."
  exit 1
fi
cleanup_move_state_aside "${2:-}"
echo "Cleanup of $STACK_ID complete."
