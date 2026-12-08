#!/usr/bin/env bash
# Removes what is left in AWS of the stack given, by its id or its role (identity, catalog or tre), eg: aws-cleanup-cluster aws-keycloak
# when tofu destroy cannot, eg after its state was lost.  It refuses a stack whose tofu state still has resources, unless given --force after it, and then moves its tofu state aside.
#
# Everything is found by the names that AwsComponentNames gives from the cluster name of the stack, <stack>-$CLUSTER_NAME, so that
# a stack of another type is left alone.  Deletions that complete in the background are waited for, and are done in dependency order,
# so a single run removes the cluster, its load balancers, NAT gateway and Elastic IP, its VPC and its IAM roles and policy.
# Safe to run again: whatever is gone is skipped.
STACK_ARG="${1:-}"
source $AFON_ROOT/scripts/config/afon-source.sh aws
source $AFON_ROOT/scripts/aws/stack-source.sh "$STACK_ARG"

source $AFON_ROOT/scripts/stack/cleanup-source.sh
cleanup_check_not_deployed "${2:-}"

# The properties of the domain names that the stack holds, as AFON_STACK_DOMAINS: given by the launcher, else asked for, before
# anything is deleted, so that the DNS records of the domain names of another stack are left alone.
source $AFON_ROOT/scripts/stack/needs-source.sh
stack_needs aws "$STACK_ID" || exit 1

CLEANUP_CLUSTER="$STACK_CLUSTER_NAME"
CLEANUP_REGION="$AWS_REGION"
CLEANUP_VPC_NAME="cdktf-eks-vpc-$CLEANUP_CLUSTER"
CLEANUP_EIP_NAME="cdktf-eks-egress-ip-$CLEANUP_CLUSTER"
export AWS_PAGER=""
CLEANUP_ACCOUNT_ID="${AWS_ACCOUNT_ID:-$(aws sts get-caller-identity --query Account --output text)}"
aws() { command aws --region "$CLEANUP_REGION" "$@"; }

echo "- Cleaning up the stack $STACK_ID: cluster $CLEANUP_CLUSTER, VPC $CLEANUP_VPC_NAME (region $CLEANUP_REGION)"

# retry_delete <what> <command...>: runs the command until it succeeds, for up to ~5 min, as deletions fail with a dependency
# error while what depends on them is still going.  What is not found counts as deleted.  Reports the last error if it never succeeds.
CLEANUP_FAILED=
retry_delete() {
  local WHAT="$1" OUT ATTEMPT; shift
  for ATTEMPT in $(seq 1 30); do
    OUT=$("$@" 2>&1) && return 0
    case "$OUT" in *NotFound*|*"does not exist"*) return 0 ;; esac
    sleep 10
  done
  echo "  Could not delete $WHAT after retrying: $OUT" >&2
  CLEANUP_FAILED=true
  return 0
}

# cleanup_dns_record <zone domain> <record domain>: deletes the A record of the public zone, which tofu destroy removes, but a lost
# state leaves behind, pointing at a load balancer that is gone.  Route 53 deletes a record given exactly as it is, so it is read first.
cleanup_dns_record() {
  local ZONE="$1." NAME="$2." ZONE_ID RECORD
  ZONE_ID=$(aws route53 list-hosted-zones-by-name --dns-name "$ZONE" --query "HostedZones[?Name=='$ZONE' && Config.PrivateZone==\`false\`].Id | [0]" --output text 2>/dev/null) || return 0
  [ -n "$ZONE_ID" ] && [ "$ZONE_ID" != "None" ] || return 0
  RECORD=$(aws route53 list-resource-record-sets --hosted-zone-id "$ZONE_ID" --query "ResourceRecordSets[?Name=='$NAME' && Type=='A'] | [0]" --output json 2>/dev/null) || return 0
  [ -n "$RECORD" ] && [ "$RECORD" != "null" ] || return 0
  echo "- Deleting DNS record $NAME of zone $ZONE"
  retry_delete "DNS record $NAME" aws route53 change-resource-record-sets --hosted-zone-id "$ZONE_ID" \
    --change-batch "{\"Changes\":[{\"Action\":\"DELETE\",\"ResourceRecordSet\":$RECORD}]}"
}

# The EKS cluster, with its node groups and Fargate profiles, waiting for each, as the cluster's network interfaces stay in the
# subnets until it is gone.
if aws eks describe-cluster --name "$CLEANUP_CLUSTER" >/dev/null 2>&1; then
  for NODEGROUP in $(aws eks list-nodegroups --cluster-name "$CLEANUP_CLUSTER" --query nodegroups --output text); do
    echo "- Deleting node group $NODEGROUP"
    retry_delete "node group $NODEGROUP" aws eks delete-nodegroup --cluster-name "$CLEANUP_CLUSTER" --nodegroup-name "$NODEGROUP"
    aws eks wait nodegroup-deleted --cluster-name "$CLEANUP_CLUSTER" --nodegroup-name "$NODEGROUP" || true
  done
  for PROFILE in $(aws eks list-fargate-profiles --cluster-name "$CLEANUP_CLUSTER" --query fargateProfileNames --output text); do
    echo "- Deleting Fargate profile $PROFILE"
    retry_delete "Fargate profile $PROFILE" aws eks delete-fargate-profile --cluster-name "$CLEANUP_CLUSTER" --fargate-profile-name "$PROFILE"
    aws eks wait fargate-profile-deleted --cluster-name "$CLEANUP_CLUSTER" --fargate-profile-name "$PROFILE" || true
  done
  echo "- Deleting EKS cluster $CLEANUP_CLUSTER"
  retry_delete "EKS cluster $CLEANUP_CLUSTER" aws eks delete-cluster --name "$CLEANUP_CLUSTER"
  aws eks wait cluster-deleted --name "$CLEANUP_CLUSTER" || true
else
  echo "- No EKS cluster $CLEANUP_CLUSTER, skipping"
fi

# Several VPCs may share the Name tag, as left by a failed deploy or destroy: clean each.
VPCS=$(aws ec2 describe-vpcs --filters "Name=tag:Name,Values=$CLEANUP_VPC_NAME" --query "Vpcs[].VpcId" --output text)
if [ -z "$VPCS" ]; then
  echo "- No VPC named $CLEANUP_VPC_NAME, skipping"
fi
for VPC_ID in $VPCS; do
  echo "- Cleaning VPC $VPC_ID"

  # Load balancers, waited for: their network interfaces linger for ~1 min after the delete returns.
  LBS=$(aws elbv2 describe-load-balancers --query "LoadBalancers[?VpcId=='$VPC_ID'].LoadBalancerArn" --output text)
  for LB in $LBS; do
    echo "  Deleting load balancer $LB"
    aws elbv2 delete-load-balancer --load-balancer-arn "$LB" || true
  done
  for LB in $LBS; do
    aws elbv2 wait load-balancers-deleted --load-balancer-arns "$LB" 2>/dev/null || true
  done
  for ELB in $(aws elb describe-load-balancers --query "LoadBalancerDescriptions[?VPCId=='$VPC_ID'].LoadBalancerName" --output text); do
    echo "  Deleting classic load balancer $ELB"
    aws elb delete-load-balancer --load-balancer-name "$ELB" || true
  done
  for TG in $(aws elbv2 describe-target-groups --query "TargetGroups[?VpcId=='$VPC_ID'].TargetGroupArn" --output text); do
    echo "  Deleting target group $TG"
    retry_delete "target group $TG" aws elbv2 delete-target-group --target-group-arn "$TG"
  done

  # NAT gateways, waited for: each keeps its network interface and its Elastic IP in use until it is deleted (~1 min), and
  # the internet gateway cannot be detached while an address is in use in the VPC.
  NATS=$(aws ec2 describe-nat-gateways --filter "Name=vpc-id,Values=$VPC_ID" "Name=state,Values=pending,available,failed" --query "NatGateways[].NatGatewayId" --output text)
  for NAT in $NATS; do
    echo "  Deleting NAT gateway $NAT"
    aws ec2 delete-nat-gateway --nat-gateway-id "$NAT" >/dev/null || true
  done
  for NAT in $NATS; do
    aws ec2 wait nat-gateway-deleted --nat-gateway-ids "$NAT" 2>/dev/null || true
  done

  ENDPOINTS=$(aws ec2 describe-vpc-endpoints --filters "Name=vpc-id,Values=$VPC_ID" --query "VpcEndpoints[].VpcEndpointId" --output text)
  if [ -n "$ENDPOINTS" ]; then
    echo "  Deleting VPC endpoints $ENDPOINTS"
    aws ec2 delete-vpc-endpoints --vpc-endpoint-ids $ENDPOINTS >/dev/null || true
  fi

  # The network interfaces that the deletions above release, which can take a minute: delete them as they become unattached.
  for ATTEMPT in $(seq 1 30); do
    ENIS=$(aws ec2 describe-network-interfaces --filters "Name=vpc-id,Values=$VPC_ID" --query "NetworkInterfaces[].[NetworkInterfaceId,Status]" --output text)
    [ -z "$ENIS" ] && break
    for ENI in $(echo "$ENIS" | awk '$2=="available" {print $1}'); do
      echo "  Deleting network interface $ENI"
      aws ec2 delete-network-interface --network-interface-id "$ENI" 2>/dev/null || true
    done
    [ -z "$(aws ec2 describe-network-interfaces --filters "Name=vpc-id,Values=$VPC_ID" --query "NetworkInterfaces[].NetworkInterfaceId" --output text)" ] && break
    sleep 10
  done

  # Internet gateways, once the NAT gateways and their addresses are gone.
  for IGW in $(aws ec2 describe-internet-gateways --filters "Name=attachment.vpc-id,Values=$VPC_ID" --query "InternetGateways[].InternetGatewayId" --output text); do
    echo "  Deleting internet gateway $IGW"
    retry_delete "detaching internet gateway $IGW" aws ec2 detach-internet-gateway --internet-gateway-id "$IGW" --vpc-id "$VPC_ID"
    retry_delete "internet gateway $IGW" aws ec2 delete-internet-gateway --internet-gateway-id "$IGW"
  done

  for SUBNET in $(aws ec2 describe-subnets --filters "Name=vpc-id,Values=$VPC_ID" --query "Subnets[].SubnetId" --output text); do
    echo "  Deleting subnet $SUBNET"
    retry_delete "subnet $SUBNET" aws ec2 delete-subnet --subnet-id "$SUBNET"
  done

  # Every association of each route table, not only the first; the main route table goes with the VPC.
  for RTB in $(aws ec2 describe-route-tables --filters "Name=vpc-id,Values=$VPC_ID" --query "RouteTables[?length(Associations[?Main==\`true\`])==\`0\`].RouteTableId" --output text); do
    for ASSOC in $(aws ec2 describe-route-tables --route-table-ids "$RTB" --query "RouteTables[0].Associations[].RouteTableAssociationId" --output text); do
      echo "  Disassociating route table $RTB: $ASSOC"
      aws ec2 disassociate-route-table --association-id "$ASSOC" || true
    done
    echo "  Deleting route table $RTB"
    retry_delete "route table $RTB" aws ec2 delete-route-table --route-table-id "$RTB"
  done

  # Security groups can reference each other: drop the rules that do, then the groups.
  for SG in $(aws ec2 describe-security-groups --filters "Name=vpc-id,Values=$VPC_ID" --query "SecurityGroups[?GroupName!='default'].GroupId" --output text); do
    PERMISSIONS=$(aws ec2 describe-security-groups --group-ids "$SG" --query "SecurityGroups[0].IpPermissions" --output json)
    if [ "$PERMISSIONS" != "[]" ]; then
      aws ec2 revoke-security-group-ingress --group-id "$SG" --ip-permissions "$PERMISSIONS" >/dev/null 2>&1 || true
    fi
  done
  for SG in $(aws ec2 describe-security-groups --filters "Name=vpc-id,Values=$VPC_ID" --query "SecurityGroups[?GroupName!='default'].GroupId" --output text); do
    echo "  Deleting security group $SG"
    retry_delete "security group $SG" aws ec2 delete-security-group --group-id "$SG"
  done

  for NACL in $(aws ec2 describe-network-acls --filters "Name=vpc-id,Values=$VPC_ID" --query "NetworkAcls[?IsDefault==\`false\`].NetworkAclId" --output text); do
    echo "  Deleting network ACL $NACL"
    retry_delete "network ACL $NACL" aws ec2 delete-network-acl --network-acl-id "$NACL"
  done

  echo "  Deleting VPC $VPC_ID"
  retry_delete "VPC $VPC_ID" aws ec2 delete-vpc --vpc-id "$VPC_ID"
done

# The Elastic IP of the NAT gateway, released once the NAT gateway is gone.
for ALLOCATION in $(aws ec2 describe-addresses --filters "Name=tag:Name,Values=$CLEANUP_EIP_NAME" --query "Addresses[].AllocationId" --output text); do
  echo "- Releasing Elastic IP $ALLOCATION ($CLEANUP_EIP_NAME)"
  retry_delete "Elastic IP $ALLOCATION" aws ec2 release-address --allocation-id "$ALLOCATION"
done

# The IAM roles of the stack, and the policy and secret that earlier stacks created.
for ROLE in "cdktf-eks-cluster-role-$CLEANUP_CLUSTER" "cdktf-eks-nodegroup-role-$CLEANUP_CLUSTER" \
            "AmazonEKSLoadBalancerControllerRole$CLEANUP_CLUSTER" "cdktf-eks-fluent-bit-role-$CLEANUP_CLUSTER" \
            "cdktf-eks-kyverno-ecr-role-$CLEANUP_CLUSTER" "cdktf-eks-ebs-csi-role-$CLEANUP_CLUSTER" "cdktf-eks-dlm-role-$CLEANUP_CLUSTER"; do
  if ! aws iam get-role --role-name "$ROLE" >/dev/null 2>&1; then
    echo "- Role $ROLE does not exist, skipping"
    continue
  fi
  echo "- Deleting role $ROLE"
  for POLICY in $(aws iam list-role-policies --role-name "$ROLE" --query PolicyNames --output text); do
    aws iam delete-role-policy --role-name "$ROLE" --policy-name "$POLICY" || true
  done
  for ARN in $(aws iam list-attached-role-policies --role-name "$ROLE" --query "AttachedPolicies[].PolicyArn" --output text); do
    aws iam detach-role-policy --role-name "$ROLE" --policy-arn "$ARN" || true
  done
  for PROFILE in $(aws iam list-instance-profiles-for-role --role-name "$ROLE" --query "InstanceProfiles[].InstanceProfileName" --output text); do
    aws iam remove-role-from-instance-profile --instance-profile-name "$PROFILE" --role-name "$ROLE" || true
  done
  retry_delete "role $ROLE" aws iam delete-role --role-name "$ROLE"
done

ACCESS_POLICY_ARN="arn:aws:iam::$CLEANUP_ACCOUNT_ID:policy/EKS-Secret-Access-Policy-$CLEANUP_CLUSTER"
if aws iam get-policy --policy-arn "$ACCESS_POLICY_ARN" >/dev/null 2>&1; then
  echo "- Deleting policy $ACCESS_POLICY_ARN"
  retry_delete "policy $ACCESS_POLICY_ARN" aws iam delete-policy --policy-arn "$ACCESS_POLICY_ARN"
fi
SECRET="cdktf-app-config-secret-$CLEANUP_CLUSTER"
if aws secretsmanager describe-secret --secret-id "$SECRET" >/dev/null 2>&1; then
  echo "- Deleting secret $SECRET"
  aws secretsmanager delete-secret --secret-id "$SECRET" --force-delete-without-recovery >/dev/null || true
fi

for DOMAIN_PROPERTY in ${AFON_STACK_DOMAINS:-}; do
  DOMAIN="${!DOMAIN_PROPERTY:-}"
  [ -n "${DOMAIN//[[:space:]]/}" ] || continue
  cleanup_dns_record "$DOMAIN" "$DOMAIN"
  # Pomerium, in front of Jupyter, has a record of its own
  [ "$DOMAIN_PROPERTY" = "AWS_JUPYTER_DOMAIN_NAME" ] && cleanup_dns_record "$DOMAIN" "auth.$DOMAIN"
done

if [ -n "$CLEANUP_FAILED" ]; then
  echo "Cleanup of $STACK_ID finished, but some resources could not be deleted (see above): run it again, or delete them in the AWS console."
  exit 1
fi
cleanup_move_state_aside "${2:-}"
echo "Cleanup of $STACK_ID complete."
