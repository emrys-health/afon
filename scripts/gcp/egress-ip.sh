#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh gcp

usage(){
  echo "Usage: ${BASH_SOURCE[0]} <create|show|delete> [<stack-id|role>]"
  echo "Creates, or shows, the static IP in GCP_PROJECT_ID that the outbound traffic of the cluster egresses from, through its Cloud"
  echo "NAT, when GCP_EGRESS_IP is set to its address, see docs/cluster.md#egress-ip-gcp.  It is a regional, external static IP, in"
  echo "GCP_REGION, which the stack looks up rather than manages, so it is not deleted with the stack: only delete deletes it, and never while it is in use, ie while a stack uses it."
  echo "The name of the static IP is not chosen: it is afon-egress-ip-<CLUSTER_NAME>, that of GCP_EGRESS_IP, or, for the Keycloak stack, eg gcp-keycloak,"
  echo "afon-egress-ip-keycloak-<CLUSTER_NAME>, that of GCP_KEYCLOAK_EGRESS_IP, or, run for a project stack, afon-egress-ip-<project-stack>."
}

ACTION="${1:-}"
source $AFON_ROOT/scripts/stack/egress-name-source.sh
egress_ip_name gcp "${2:-}" || exit 1

for PROPERTY in GCP_PROJECT_ID GCP_REGION; do
  if [ -z "${!PROPERTY:-}" ]; then
    echo "- $PROPERTY is not set - set it in afon-gcp.properties"
    exit 1
  fi
done

# Prints the field $1 of the static IP, as gcloud formats it, eg address
ip_field() {
  gcloud compute addresses describe $IP_NAME --region $GCP_REGION --project $GCP_PROJECT_ID --format="value($1)"
}

# Whether the static IP exists
ip_exists() {
  gcloud compute addresses describe $IP_NAME --region $GCP_REGION --project $GCP_PROJECT_ID --format="value(address)" >/dev/null 2>&1
}

# Prints the address of the static IP, warns if it cannot serve as the egress IP, and tells how to configure it
show_address() {
  IP_ADDRESS="$(ip_field address)"
  IP_TYPE="$(ip_field addressType)"
  IP_STATUS="$(ip_field status)"
  echo "- Static IP $IP_NAME in $GCP_PROJECT_ID, $GCP_REGION: $IP_ADDRESS ($IP_TYPE, $IP_STATUS)"
  if [ "$IP_TYPE" != "EXTERNAL" ]; then
    echo "- WARNING: the Cloud NAT can only use a regional, external static IP"
  fi
  if [ -n "${AFON_PROJECT_STACK:-}" ]; then
    # a project stack carries its own address, not the env's
    echo "- Set it as egressIp in the projectStack section of the file of the project stack $AFON_PROJECT_STACK, ~/.afon/projects/$AFON_PROJECT_STACK/project.yaml:"
    echo "egressIp: $IP_ADDRESS"
  else
    local property=GCP_EGRESS_IP
    [ "$IP_FOR_IDENTITY" != "true" ] || property=GCP_KEYCLOAK_EGRESS_IP
    if [ "${!property:-}" = "$IP_ADDRESS" ]; then
      echo "- $property is already set to it"
    else
      echo "- Set it in afon-gcp.properties:"
      echo "$property=$IP_ADDRESS"
    fi
  fi
}

# The address named $IP_NAME, or nothing if there is none
ip_address() {
  ip_field address
}
egress_ip_former_name "${GCP_EGRESS_IP:-}"

case "$ACTION" in
  create)
    if ip_exists; then
      echo "- Static IP $IP_NAME already exists in $GCP_PROJECT_ID, $GCP_REGION, skipping"
    else
      echo "- Creating static IP $IP_NAME in $GCP_PROJECT_ID, $GCP_REGION"
      gcloud compute addresses create $IP_NAME --region $GCP_REGION --project $GCP_PROJECT_ID || exit 1
    fi
    show_address
    ;;

  show)
    if ip_exists; then
      show_address
    else
      echo "- Static IP $IP_NAME does not exist in $GCP_PROJECT_ID, $GCP_REGION"
    fi
    ;;

  delete)
    if ! ip_exists; then
      echo "- Static IP $IP_NAME does not exist in $GCP_PROJECT_ID, $GCP_REGION, nothing to delete"
      exit 0
    fi
    IP_ADDRESS="$(ip_field address)"
    IP_STATUS="$(ip_field status)"
    if [ "$IP_STATUS" != "RESERVED" ]; then
      echo "- Static IP $IP_NAME ($IP_ADDRESS) is $IP_STATUS, not RESERVED, so a stack uses it: delete that stack first, nothing is deleted"
      exit 1
    fi
    echo "- Deleting static IP $IP_NAME ($IP_ADDRESS) in $GCP_PROJECT_ID, $GCP_REGION"
    gcloud compute addresses delete $IP_NAME --region $GCP_REGION --project $GCP_PROJECT_ID --quiet || exit 1
    echo "- Deleted $IP_ADDRESS: anything that allowed it, eg a database or a Data Provider, no longer has this address to allow"
    ;;

  *)
    usage
    exit 1
    ;;
esac
