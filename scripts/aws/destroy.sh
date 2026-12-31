#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh aws

if aws iam get-role --role-name S3ReadWriteRoleSA >/dev/null 2>&1 && aws iam list-attached-role-policies --role-name S3ReadWriteRoleSA --query "AttachedPolicies[?PolicyArn=='arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList'].PolicyArn" --output text | grep -q AfonBucketWhiteList; then
  echo "- Detaching policy arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList from S3ReadWriteRoleSA"
  aws iam detach-role-policy --role-name S3ReadWriteRoleSA --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList
else
  echo "- Policy arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList not attached to S3ReadWriteRoleSA, skipping"
fi

if aws iam get-role --role-name S3ReadWriteRole >/dev/null 2>&1 && aws iam list-attached-role-policies --role-name S3ReadWriteRole --query "AttachedPolicies[?PolicyArn=='arn:aws:iam::aws:policy/AfonBucketWhiteList'].PolicyArn" --output text | grep -q AfonBucketWhiteList; then
  echo "- Detaching policy arn:aws:iam::aws:policy/AfonBucketWhiteList from S3ReadWriteRole"
  aws iam detach-role-policy --role-name S3ReadWriteRole --policy-arn arn:aws:iam::aws:policy/AfonBucketWhiteList
else
  echo "- Policy arn:aws:iam::aws:policy/AfonBucketWhiteList not attached to S3ReadWriteRole, skipping"
fi

if aws iam get-role --role-name S3ReadWriteRole >/dev/null 2>&1; then
  if aws iam list-attached-role-policies --role-name S3ReadWriteRole --query "AttachedPolicies[?PolicyArn=='arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList'].PolicyArn" --output text | grep -q AfonBucketWhiteList; then
    echo "- Detaching policy AfonBucketWhiteList from S3ReadWriteRole"
    aws iam detach-role-policy --role-name S3ReadWriteRole --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList
  else
    echo "- Policy AfonBucketWhiteList not attached to S3ReadWriteRole, skipping"
  fi

  echo "- Deleting role S3ReadWriteRole"
  aws iam delete-role --role-name S3ReadWriteRole
else
  echo "- Role S3ReadWriteRole does not exist, skipping"
fi

delete_bucket_if_present() {
  local BUCKET="$1"
  if aws s3api head-bucket --bucket "$BUCKET" 2>/dev/null; then
    echo "- Emptying and deleting bucket $BUCKET"
    aws s3 rm s3://$BUCKET --recursive
    aws s3api delete-bucket --bucket "$BUCKET"
  else
    echo "- Bucket $BUCKET does not exist, skipping"
  fi
}

# Reads AWS_BUCKET_NAME_<id>, echoing "" instead of erroring under `set -u` if that catalog (eg a
# custom type with no bucket of its own) never defined one.
bucket_of() {
  local VAR="AWS_BUCKET_NAME_$1"
  if [ -n "${!VAR+x}" ]; then
    echo "${!VAR}"
  fi
}

IFS=',' read -ra CATALOG_IDS <<< "$AWS_CATALOG_IDS"
# the catalogs of a Data Provider that a TRE project reads are not made, nor deleted, here: their storage is the Data Provider's
source $AFON_ROOT/scripts/config/catalog-source.sh
own_catalog_ids AWS CATALOG_IDS
for ID in "${CATALOG_IDS[@]}"; do
  BUCKET="$(bucket_of "$ID")"
  if [ -n "$BUCKET" ]; then
    delete_bucket_if_present "$BUCKET"
  fi
done

# Loki's bucket, made by create.sh for the stacks with monitoring
if [ -n "${AWS_LOKI_BUCKET:-}" ]; then
  delete_bucket_if_present "$AWS_LOKI_BUCKET"
fi

if aws iam get-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList >/dev/null 2>&1; then
  echo "- Deleting policy AfonBucketWhiteList"
  aws iam delete-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonBucketWhiteList
else
  echo "- Policy AfonBucketWhiteList does not exist, skipping"
fi

if aws iam get-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AWSLoadBalancerControllerIAMPolicy >/dev/null 2>&1; then
  echo "- Deleting policy AWSLoadBalancerControllerIAMPolicy"
  aws iam delete-policy --policy-arn arn:aws:iam::$AWS_ACCOUNT_ID:policy/AWSLoadBalancerControllerIAMPolicy
else
  echo "- Policy AWSLoadBalancerControllerIAMPolicy does not exist, skipping"
fi

# The policy that denies deleting Gitea's retained volume, made by create.sh, detached from whoever it was attached to.  The volume is
# not deleted here: with the policy gone it can be deleted by hand, see cluster.md.
PROTECT_ARN="arn:aws:iam::$AWS_ACCOUNT_ID:policy/AfonRetainedVolumeProtect"
if aws iam get-policy --policy-arn "$PROTECT_ARN" >/dev/null 2>&1; then
  for G in $(aws iam list-entities-for-policy --policy-arn "$PROTECT_ARN" --query "PolicyGroups[].GroupName" --output text); do
    echo "- Detaching policy AfonRetainedVolumeProtect from group $G"
    aws iam detach-group-policy --group-name "$G" --policy-arn "$PROTECT_ARN"
  done
  for U in $(aws iam list-entities-for-policy --policy-arn "$PROTECT_ARN" --query "PolicyUsers[].UserName" --output text); do
    echo "- Detaching policy AfonRetainedVolumeProtect from user $U"
    aws iam detach-user-policy --user-name "$U" --policy-arn "$PROTECT_ARN"
  done
  for R in $(aws iam list-entities-for-policy --policy-arn "$PROTECT_ARN" --query "PolicyRoles[].RoleName" --output text); do
    echo "- Detaching policy AfonRetainedVolumeProtect from role $R"
    aws iam detach-role-policy --role-name "$R" --policy-arn "$PROTECT_ARN"
  done
  echo "- Deleting policy AfonRetainedVolumeProtect"
  aws iam delete-policy --policy-arn "$PROTECT_ARN"
else
  echo "- Policy AfonRetainedVolumeProtect does not exist, skipping"
fi
