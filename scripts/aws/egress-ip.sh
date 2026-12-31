#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh aws

usage(){
  echo "Usage: ${BASH_SOURCE[0]} <create|show|delete> [<stack-id|role>]"
  echo "Creates, or shows, the Elastic IP in AWS_REGION that the outbound traffic of the cluster egresses from, through its NAT"
  echo "gateway, when AWS_EGRESS_IP is set to its address, see docs/cluster.md#egress-ip-aws.  It is a VPC Elastic IP, found by its"
  echo "Name tag, which the stack looks up rather than manages, so it is not released with the stack: only delete releases it, and never while it is associated, ie while a stack uses it."
  echo "The name of the Elastic IP is not chosen: it is afon-egress-ip-<CLUSTER_NAME>, that of AWS_EGRESS_IP, or, for the Keycloak stack, eg aws-keycloak,"
  echo "afon-egress-ip-keycloak-<CLUSTER_NAME>, that of AWS_KEYCLOAK_EGRESS_IP, or, run for a project stack, afon-egress-ip-<project-stack>."
}

ACTION="${1:-}"
source $AFON_ROOT/scripts/stack/egress-name-source.sh
egress_ip_name aws "${2:-}" || exit 1

if [ -z "${AWS_REGION:-}" ]; then
  echo "- AWS_REGION is not set - set it in afon-aws.properties"
  exit 1
fi

# Prints the field $1 of the Elastic IP named by its Name tag, as the AWS CLI queries it, eg PublicIp, or nothing if there is none
ip_field() {
  local value
  value="$(aws ec2 describe-addresses --region $AWS_REGION --filters "Name=tag:Name,Values=$IP_NAME" \
             --query "Addresses[0].$1" --output text 2>/dev/null)" || return 0
  if [ "$value" != "None" ]; then
    echo "$value"
  fi
}

# Whether the Elastic IP exists
ip_exists() {
  [ -n "$(ip_field PublicIp)" ]
}

# Prints the address of the Elastic IP, warns if it cannot serve as the egress IP, and tells how to configure it
show_address() {
  IP_ADDRESS="$(ip_field PublicIp)"
  IP_DOMAIN="$(ip_field Domain)"
  IP_ASSOCIATION="$(ip_field AssociationId)"
  echo "- Elastic IP $IP_NAME in $AWS_REGION: $IP_ADDRESS (${IP_DOMAIN:-unknown domain}, ${IP_ASSOCIATION:+associated}${IP_ASSOCIATION:-unassociated})"
  if [ "$IP_DOMAIN" != "vpc" ]; then
    echo "- WARNING: the NAT gateway can only use a VPC Elastic IP"
  fi
  if [ -n "$IP_ASSOCIATION" ]; then
    echo "- WARNING: it is already associated, so it may be in use by another stack: one Elastic IP can serve one NAT gateway"
  fi
  if [ -n "${AFON_PROJECT_STACK:-}" ]; then
    # a project stack carries its own address, not the env's
    echo "- Set it as egressIp in the projectStack section of the file of the project stack $AFON_PROJECT_STACK, ~/.afon/projects/$AFON_PROJECT_STACK/project.yaml:"
    echo "egressIp: $IP_ADDRESS"
  else
    local property=AWS_EGRESS_IP
    [ "$IP_FOR_IDENTITY" != "true" ] || property=AWS_KEYCLOAK_EGRESS_IP
    if [ "${!property:-}" = "$IP_ADDRESS" ]; then
      echo "- $property is already set to it"
    else
      echo "- Set it in afon-aws.properties:"
      echo "$property=$IP_ADDRESS"
    fi
  fi
}

# The address named $IP_NAME, or nothing if there is none
ip_address() {
  ip_field PublicIp
}
egress_ip_former_name "${AWS_EGRESS_IP:-}"

case "$ACTION" in
  create)
    if ip_exists; then
      echo "- Elastic IP $IP_NAME already exists in $AWS_REGION, skipping"
    else
      echo "- Allocating Elastic IP $IP_NAME in $AWS_REGION"
      aws ec2 allocate-address --region $AWS_REGION --domain vpc \
        --tag-specifications "ResourceType=elastic-ip,Tags=[{Key=Name,Value=$IP_NAME}]" --output text >/dev/null || exit 1
    fi
    show_address
    ;;

  show)
    if ip_exists; then
      show_address
    else
      echo "- Elastic IP $IP_NAME does not exist in $AWS_REGION"
    fi
    ;;

  delete)
    if ! ip_exists; then
      echo "- Elastic IP $IP_NAME does not exist in $AWS_REGION, nothing to release"
      exit 0
    fi
    IP_ADDRESS="$(ip_field PublicIp)"
    IP_ALLOCATION_ID="$(ip_field AllocationId)"
    IP_ASSOCIATION="$(ip_field AssociationId)"
    if [ -n "$IP_ASSOCIATION" ]; then
      echo "- Elastic IP $IP_NAME ($IP_ADDRESS) is associated ($IP_ASSOCIATION), so a stack uses it: delete that stack first, nothing is released"
      exit 1
    fi
    echo "- Releasing Elastic IP $IP_NAME ($IP_ADDRESS, $IP_ALLOCATION_ID) in $AWS_REGION"
    aws ec2 release-address --region $AWS_REGION --allocation-id "$IP_ALLOCATION_ID" || exit 1
    echo "- Released $IP_ADDRESS: anything that allowed it, eg a database or a Data Provider, no longer has this address to allow"
    ;;

  *)
    usage
    exit 1
    ;;
esac
