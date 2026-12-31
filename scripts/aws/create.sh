#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh aws

# The stack the env is created for, given as its id, or its role in the cloud (identity, data or tre), which is required,
# as what the env needs depends on it, eg the bucket of Gitea, which the stacks deploying Git need.  What the stack needs is
# looked up in stacks.yaml and given as the AFON_STACK_* env vars: AFON_STACK_ID, AFON_STACK_ROLE, AFON_STACK_DOMAINS and
# AFON_STACK_COMPONENTS, by the launcher when run by afon-cli.sh, see ScriptMain, else by asking the ops command stack-needs,
# as when run by afon.sh, see scripts/stack/needs-source.sh.
STACK_ID="${1:-}"
if [ -z "$STACK_ID" ]; then
  echo "-- Requires the stack the env is created for, by its id or role: aws-create <stack-id|identity|data|tre>"
  exit 1
fi
source $AFON_ROOT/scripts/stack/needs-source.sh
stack_needs aws "$STACK_ID" || exit 1
STACK_ID="$AFON_STACK_ID"

# Whether the stack deploys the kind of component, as named in stacks.yaml, eg Git.
has_component() {
  case " ${AFON_STACK_COMPONENTS:-} " in
    *" $1 "*) return 0 ;;
    *) return 1 ;;
  esac
}

IFS=',' read -ra CATALOG_IDS <<< "$AWS_CATALOG_IDS"
# the catalogs of a Data Provider that a TRE project reads are not made, nor deleted, here: their storage is the Data Provider's
source $AFON_ROOT/scripts/config/catalog-source.sh
own_catalog_ids AWS CATALOG_IDS

# Derives an IAM statement Sid fragment from a catalog id, eg "aws_forbidden" -> "AwsForbidden".
sid_of() {
  echo "$1" | awk -F'_' '{ for (i=1; i<=NF; i++) { $i = toupper(substr($i,1,1)) substr($i,2) } print }' OFS=''
}

# Reads AWS_BUCKET_NAME_<id>, echoing "" instead of erroring under `set -u` if that catalog (eg a
# custom type with no bucket of its own) never defined one.
bucket_of() {
  local VAR="AWS_BUCKET_NAME_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  fi
}

# Reads AWS_ADMIN_GRANTS_<id>, echoing "true" if unset (matching AfonCatalogs' own default).
admin_grants_of() {
  local VAR="AWS_ADMIN_GRANTS_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  else
    echo "true"
  fi
}

create_bucket_if_absent() {
  local BUCKET="$1"
  if aws s3api head-bucket --bucket "$BUCKET" 2>/dev/null; then
    echo "- Bucket $BUCKET already exists, skipping"
  else
    echo "- Creating bucket $BUCKET"
    aws s3api create-bucket --bucket "$BUCKET" --region $AWS_REGION --create-bucket-configuration LocationConstraint=$AWS_REGION || exit 1
  fi
}

# Creates every catalog's bucket (from AWS_CATALOG_IDS); every catalog with
# AWS_ADMIN_GRANTS_<id>=true also gets an IAM whitelist entry, so a new catalog needs no change
# here - only an entry in catalogs-aws.properties. aws_forbidden's bucket is still created, but
# excluded from the whitelist (matching azure/create.sh and gcp/create.sh's own grant loops) -
# a separate, explicit IAM Deny statement is what actually protects it, so this exclusion is
# redundant-but-safe defense in depth alongside that Deny, not a substitute for it.
STATEMENTS=""
for ID in "${CATALOG_IDS[@]}"; do
  BUCKET="$(bucket_of "$ID")"
  if [ -z "$BUCKET" ]; then
    continue
  fi
  create_bucket_if_absent "$BUCKET"
  if [ "$(admin_grants_of "$ID")" != "true" ]; then
    continue
  fi
  SID=$(sid_of "$ID")
  if [ -n "$STATEMENTS" ]; then STATEMENTS="$STATEMENTS,"; fi
  STATEMENTS="$STATEMENTS
    {
      \"Sid\": \"AllowBucket${SID}List\",
      \"Effect\": \"Allow\",
      \"Action\": \"s3:ListBucket\",
      \"Resource\": \"arn:aws:s3:::$BUCKET\"
    },
    {
      \"Sid\": \"AllowBucket${SID}Objects\",
      \"Effect\": \"Allow\",
      \"Action\": \"s3:*\",
      \"Resource\": \"arn:aws:s3:::$BUCKET/*\"
    }"
done

# Gitea, deployed by the stacks with Git, keeps its blobs in a bucket of its own (which may be a catalog's), which it reaches
# with AWS_ACCESS_KEY_ID, so it is not in the whitelist of the role.
if has_component Git; then
  if [ -z "${AWS_GITEA_BUCKET:-}" ]; then
    echo "-- AWS_GITEA_BUCKET is not set, which stack '$STACK_ID' needs for Gitea's bucket"
    exit 1
  fi
  create_bucket_if_absent "$AWS_GITEA_BUCKET"
fi

# Loki, of the stacks with monitoring, keeps the logs of the cluster in a bucket used for nothing else, which it reaches with
# AWS_ACCESS_KEY_ID, so it is not in the whitelist of the role, through which the data of the catalogs is read.
if has_component Monitoring; then
  if [ -z "${AWS_LOKI_BUCKET:-}" ]; then
    echo "-- AWS_LOKI_BUCKET is not set, which stack '$STACK_ID' needs for Loki's bucket"
    exit 1
  fi
  create_bucket_if_absent "$AWS_LOKI_BUCKET"
fi

# The bucket Polaris' logs are shipped to, if it is set: it is optional, so there is no logging of Polaris without it.
if [ -n "${AWS_POLARIS_LOG_BUCKET:-}" ]; then
  create_bucket_if_absent "$AWS_POLARIS_LOG_BUCKET"
fi

if aws iam get-role --role-name S3ReadWriteRole >/dev/null 2>&1; then
  echo "- Role S3ReadWriteRole already exists, skipping"
else
  echo "- Creating role S3ReadWriteRole"
  aws iam create-role --role-name S3ReadWriteRole --assume-role-policy-document "{
  \"Version\": \"2012-10-17\",
  \"Statement\": [
    {
      \"Effect\": \"Allow\",
      \"Principal\": {
              \"AWS\": \"arn:aws:iam::$AWS_ACCOUNT_ID:root\"
      } ,
      \"Action\": \"sts:AssumeRole\"
    }
  ]
}" || exit 1
fi

if aws iam get-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList >/dev/null 2>&1; then
  echo "- Policy AfonBucketWhiteList already exists, skipping"
else
  echo "- Creating policy AfonBucketWhiteList"
  aws iam create-policy --policy-name AfonBucketWhiteList  --policy-document "{
  \"Version\": \"2012-10-17\",
  \"Statement\": [$STATEMENTS
  ]
}" || exit 1
fi

if aws iam list-attached-role-policies --role-name S3ReadWriteRole --query "AttachedPolicies[?PolicyName=='AfonBucketWhiteList'].PolicyName" --output text | grep -q AfonBucketWhiteList; then
  echo "- Policy AfonBucketWhiteList already attached to S3ReadWriteRole, skipping"
else
  echo "- Attaching policy AfonBucketWhiteList to S3ReadWriteRole"
  aws iam attach-role-policy   --role-name S3ReadWriteRole  --policy-arn  arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList || exit 1
fi
# This is too coarse grained
#aws iam attach-role-policy   --role-name S3ReadWriteRole  --policy-arn arn:aws:iam::aws:policy/AmazonS3FullAccess

# Terrafrom assumes the loadblancer policy is provided
if aws iam get-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AWSLoadBalancerControllerIAMPolicy >/dev/null 2>&1; then
  echo "- Policy AWSLoadBalancerControllerIAMPolicy already exists, skipping"
else
  echo "- Creating policy AWSLoadBalancerControllerIAMPolicy"
  curl -o iam_policy.json https://raw.githubusercontent.com/kubernetes-sigs/aws-load-balancer-controller/main/docs/install/iam_policy.json || exit 1
  aws iam create-policy --policy-name AWSLoadBalancerControllerIAMPolicy  --policy-document file://iam_policy.json || exit 1
fi

# EBS has no lock, so Gitea's retained volume, tagged afon-retained-volume=true by the stack, is protected from being deleted by hand with
# a policy that denies ec2:DeleteVolume on it, attached to the group of the deployers, who run the stacks.  Other principals that can delete
# volumes have to be given it too.  aws-destroy removes it; to delete the volume for good, detach it first, see cluster.md.
if has_component Git; then
  PROTECT_POLICY="AfonRetainedVolumeProtect"
  PROTECT_ARN="arn:aws:iam::$AWS_ACCOUNT_ID:policy/$PROTECT_POLICY"
  DEPLOYERS_GROUP="afon-deployers"
  if aws iam get-policy --policy-arn "$PROTECT_ARN" >/dev/null 2>&1; then
    echo "- Policy $PROTECT_POLICY already exists, skipping"
  else
    echo "- Creating policy $PROTECT_POLICY"
    aws iam create-policy --policy-name "$PROTECT_POLICY" --description "Refuses to delete the volumes tagged afon-retained-volume=true" --policy-document '{
  "Version": "2012-10-17",
  "Statement": [{
    "Sid": "DenyDeletingRetainedVolumes",
    "Effect": "Deny",
    "Action": "ec2:DeleteVolume",
    "Resource": "arn:aws:ec2:*:*:volume/*",
    "Condition": {"StringEquals": {"aws:ResourceTag/afon-retained-volume": "true"}}
  }]
}' >/dev/null || exit 1
  fi
  if ! aws iam get-group --group-name "$DEPLOYERS_GROUP" >/dev/null 2>&1; then
    echo "- Group $DEPLOYERS_GROUP does not exist, so $PROTECT_POLICY is not attached: attach it to whoever can delete volumes (see aws-user)"
  elif aws iam list-attached-group-policies --group-name "$DEPLOYERS_GROUP" --query "AttachedPolicies[?PolicyName=='$PROTECT_POLICY'].PolicyName" --output text | grep -q "$PROTECT_POLICY"; then
    echo "- Policy $PROTECT_POLICY already attached to group $DEPLOYERS_GROUP, skipping"
  else
    echo "- Attaching policy $PROTECT_POLICY to group $DEPLOYERS_GROUP"
    aws iam attach-group-policy --group-name "$DEPLOYERS_GROUP" --policy-arn "$PROTECT_ARN" || exit 1
  fi
fi

echo "AWS env created."
