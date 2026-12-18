#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh aws

DEFAULT_ROLE="afon-deployer"
DEFAULT_GROUP="afon-deployers"
DEFAULT_PROFILE="afon-deployer"
# Broad: see "Stack deployer" in roles.md, which says what is needed, to narrow them for anything but a development account
DEFAULT_POLICIES=("arn:aws:iam::aws:policy/PowerUserAccess" "arn:aws:iam::aws:policy/IAMFullAccess")
# The name of the policy of the group that lets its users assume the role
ASSUME_POLICY="assume-deployer-role"

usage(){
  echo "Usage: ${BASH_SOURCE[0]} [show|create|delete] [<role>] [--group <name>] [--policy-arn <arn>]... [--profile <name>]"
  echo "Sets up the IAM role (default: $DEFAULT_ROLE) that the people who deploy the stacks of the account AWS_ACCOUNT_ID share, so that whoever deploys,"
  echo "the creator of a cluster, which is the only one that has access to it before it is given to others, is the role.  See roles.md."
  echo "It must run as a user who can manage IAM, in the account AWS_ACCOUNT_ID, except for show.  Safe to repeat: what exists is skipped."
  echo "  show       (default) shows the role, its trust, policies and who can assume it, and how to use it; changes nothing"
  echo "  create     creates the role, unless it exists, which the principals of the account may assume if they are allowed to (its trust), with the"
  echo "             policies given by --policy-arn, repeated (default: PowerUserAccess and IAMFullAccess), which are only attached when it is created;"
  echo "             and lets the users of the group (default: $DEFAULT_GROUP, created if it does not exist) assume it, with the policy $ASSUME_POLICY"
  echo "  delete     deletes the role, with its policies, and the policy $ASSUME_POLICY of the group, which is not deleted.  A cluster that the role created"
  echo "             has the role as its creator, so only others given access to the cluster can use it after that"
  echo "--profile <name> (default: $DEFAULT_PROFILE) is the profile that is shown, to put in ~/.aws/config; this changes nothing in ~/.aws."
}

ACTION="show"
case "${1:-}" in
  show|create|delete) ACTION="$1"; shift ;;
esac

ROLE="$DEFAULT_ROLE"
GROUP="$DEFAULT_GROUP"
POLICIES=()
PROFILE="$DEFAULT_PROFILE"
ROLE_GIVEN=false
while [ $# -gt 0 ]; do
  case "$1" in
    --group)      [ -n "${2:-}" ] || { usage; exit 1; }; GROUP="$2"; shift ;;
    --policy-arn) [ -n "${2:-}" ] || { usage; exit 1; }; POLICIES+=("$2"); shift ;;
    --profile)    [ -n "${2:-}" ] || { usage; exit 1; }; PROFILE="$2"; shift ;;
    -*)           usage; exit 1 ;;
    *)            [ "$ROLE_GIVEN" = false ] || { usage; exit 1; }; ROLE="$1"; ROLE_GIVEN=true ;;
  esac
  shift
done
if [ ${#POLICIES[@]} -eq 0 ]; then
  POLICIES=("${DEFAULT_POLICIES[@]}")
fi

if [ -z "${AWS_ACCOUNT_ID:-}" ]; then
  echo "-- AWS_ACCOUNT_ID is not set - set it in afon-aws.properties"
  exit 1
fi

# The account is the one of the config, not whichever the credentials happen to be for
CALLER_ARN="$(aws sts get-caller-identity --query Arn --output text)" || {
  echo "-- Not logged in to AWS: run afon-cli.sh aws-login"
  exit 1
}
CALLER_ACCOUNT="$(echo "$CALLER_ARN" | cut -d: -f5)"
if [ "$CALLER_ACCOUNT" != "$AWS_ACCOUNT_ID" ]; then
  echo "-- Logged in to AWS account $CALLER_ACCOUNT, not AWS_ACCOUNT_ID $AWS_ACCOUNT_ID"
  exit 1
fi

ROLE_ARN="arn:aws:iam::$AWS_ACCOUNT_ID:role/$ROLE"
role_exists() { aws iam get-role --role-name "$ROLE" >/dev/null 2>&1; }
group_exists() { aws iam get-group --group-name "$GROUP" >/dev/null 2>&1; }

# Who may assume the role is the account: a principal of it also needs the permission to, which the group gives its users
trust_policy() {
  cat <<JSON
{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":"arn:aws:iam::$AWS_ACCOUNT_ID:root"},"Action":"sts:AssumeRole"}]}
JSON
}

assume_policy() {
  cat <<JSON
{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Action":"sts:AssumeRole","Resource":"$ROLE_ARN"}]}
JSON
}

usage_of_role() {
  echo "- To deploy as the role, put this in ~/.aws/config, with the profile that has your access key as source_profile, and deploy with AWS_PROFILE=$PROFILE:"
  echo "    [profile $PROFILE]"
  echo "    role_arn = $ROLE_ARN"
  echo "    source_profile = default"
  echo "    region = ${AWS_REGION:-<region>}"
  echo "  Then aws sts get-caller-identity --query Arn --output text says: arn:aws:sts::$AWS_ACCOUNT_ID:assumed-role/$ROLE/<session>"
}

show_role() {
  if ! role_exists; then
    echo "- Role $ROLE does not exist in account $AWS_ACCOUNT_ID: create it with: afon-cli.sh aws-deployer-role create"
    return 0
  fi
  echo "- Role $ROLE_ARN"
  echo "- Who may assume it (its trust):"
  aws iam get-role --role-name "$ROLE" --query "Role.AssumeRolePolicyDocument.Statement[].Principal.AWS" --output text | tr '\t' '\n' | sed 's/^/    /'
  echo "- Policies attached to the role:"
  aws iam list-attached-role-policies --role-name "$ROLE" --query "AttachedPolicies[].PolicyName" --output text | tr '\t' '\n' | sed 's/^/    /'
  if group_exists; then
    if aws iam get-group-policy --group-name "$GROUP" --policy-name "$ASSUME_POLICY" >/dev/null 2>&1; then
      echo "- The users of the group $GROUP may assume it:"
      aws iam get-group --group-name "$GROUP" --query "Users[].UserName" --output text | tr '\t' '\n' | sed 's/^/    /'
    else
      echo "- The group $GROUP has no policy $ASSUME_POLICY, so its users may not assume it unless another policy lets them"
    fi
  else
    echo "- The group $GROUP does not exist, so no one may assume it unless a policy lets them"
  fi
  usage_of_role
}

create_role() {
  if role_exists; then
    echo "- Role $ROLE already exists, skipping its policies"
  else
    echo "- Creating role $ROLE"
    # 12 hours, the longest, as a deploy that creates a cluster takes long and the session may not be renewed
    aws iam create-role --role-name "$ROLE" --assume-role-policy-document "$(trust_policy)" --max-session-duration 43200 \
      --tags Key=created-by,Value=afon >/dev/null || exit 1
    for POLICY in "${POLICIES[@]}"; do
      echo "- Attaching policy $POLICY to role $ROLE"
      aws iam attach-role-policy --role-name "$ROLE" --policy-arn "$POLICY" || exit 1
    done
  fi

  if group_exists; then
    echo "- Group $GROUP already exists"
  else
    echo "- Creating group $GROUP"
    aws iam create-group --group-name "$GROUP" >/dev/null || exit 1
  fi
  echo "- Letting the users of group $GROUP assume the role"
  aws iam put-group-policy --group-name "$GROUP" --policy-name "$ASSUME_POLICY" --policy-document "$(assume_policy)" || exit 1
  usage_of_role
}

delete_role() {
  if role_exists; then
    for POLICY in $(aws iam list-attached-role-policies --role-name "$ROLE" --query "AttachedPolicies[].PolicyArn" --output text); do
      echo "- Detaching policy $POLICY from role $ROLE"
      aws iam detach-role-policy --role-name "$ROLE" --policy-arn "$POLICY" || exit 1
    done
    for POLICY in $(aws iam list-role-policies --role-name "$ROLE" --query "PolicyNames[]" --output text); do
      echo "- Deleting policy $POLICY of role $ROLE"
      aws iam delete-role-policy --role-name "$ROLE" --policy-name "$POLICY" || exit 1
    done
    echo "- Deleting role $ROLE"
    aws iam delete-role --role-name "$ROLE" || exit 1
  else
    echo "- Role $ROLE does not exist, skipping"
  fi
  if group_exists && aws iam get-group-policy --group-name "$GROUP" --policy-name "$ASSUME_POLICY" >/dev/null 2>&1; then
    echo "- Deleting the policy $ASSUME_POLICY of group $GROUP"
    aws iam delete-group-policy --group-name "$GROUP" --policy-name "$ASSUME_POLICY" || exit 1
  fi
}

case "$ACTION" in
  show)   show_role ;;
  create) create_role ;;
  delete) delete_role ;;
esac
