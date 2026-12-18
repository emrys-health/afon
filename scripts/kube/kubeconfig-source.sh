#!/usr/bin/env bash
# Sourced by the scripts that write the kubeconfig of a stack.  Not run on its own.
# Every stack has one kubeconfig, $AFON_CDKTF/kube/<stack-id>.config, the only place its credentials are written: the
# default ~/.kube/config is never written, as concurrent stacks would switch each other's current context.
# kubeconfig_path <stack-id>: prints the path of the kubeconfig of the stack
kubeconfig_path() {
  echo "${AFON_CDKTF:-${CDKTF_DIR:-$HOME/.afon/cdktf}}/kube/$1.config"
}

# kubeconfig_current <stack-id>: points <kube dir>/current.config at the kubeconfig of the stack, for the convenience of
# users: export KUBECONFIG=<kube dir>/current.config.  Nothing depends on it.
kubeconfig_current() {
  ln -sfn "$(kubeconfig_path "$1")" "$(dirname "$(kubeconfig_path "$1")")/current.config"
}

# kubeconfig_check_access <cloud> <stack-id>: after the kubeconfig of the stack is written, says if the signed-in user cannot use the cluster with it, which
# is so of one whom the cluster was not given to, and what an admin of the cluster can run to give it.  Only a warning, as the kubeconfig is right.  Nothing is said
# if there is no kubeconfig or kubectl, and a cluster that cannot be reached is said so, not to be a lack of access.
# Reads what the script that sources this has set: STACK_CLUSTER_NAME, and AWS_REGION, AZURE_RESOURCE_GROUP or GCP_PROJECT_ID.
kubeconfig_check_access() {
  local CLOUD_NAME="$1" STACK="$2" FILE RESULT
  FILE=$(kubeconfig_path "$STACK")
  { [ -s "$FILE" ] && command -v kubectl > /dev/null 2>&1; } || return 0
  RESULT=$(kubectl --kubeconfig "$FILE" --request-timeout=20s auth can-i get namespaces 2>&1) && return 0
  case "$RESULT" in
    no|*nauthorized*|*"must be logged in"*|*orbidden*) ;;
    *)
      echo "WARNING: Could not check that you can use the cluster $STACK_CLUSTER_NAME with kubectl: $(echo "$RESULT" | head -1)" >&2
      return 0 ;;
  esac
  echo "WARNING: You cannot use the cluster $STACK_CLUSTER_NAME with kubectl: $(echo "$RESULT" | head -1)" >&2
  echo "Someone who has access to it can give you access, eg as cluster admin, with:" >&2
  local ARN PRINCIPAL USER_NAME ACCOUNT MEMBER
  case "$CLOUD_NAME" in
    aws)
      ARN=$(aws sts get-caller-identity --query Arn --output text 2>/dev/null || true)
      PRINCIPAL="$ARN"
      # a role that is assumed is the principal of the entry, not the session
      case "$ARN" in
        arn:aws:sts::*:assumed-role/*) PRINCIPAL="arn:aws:iam::$(echo "$ARN" | cut -d: -f5):role/$(echo "$ARN" | cut -d/ -f2)" ;;
      esac
      PRINCIPAL="${PRINCIPAL:-<principal-arn>}"
      echo "  aws eks create-access-entry --cluster-name $STACK_CLUSTER_NAME --region ${AWS_REGION:-<region>} --principal-arn $PRINCIPAL" >&2
      echo "  aws eks associate-access-policy --cluster-name $STACK_CLUSTER_NAME --region ${AWS_REGION:-<region>} --principal-arn $PRINCIPAL \\" >&2
      echo "    --policy-arn arn:aws:eks::aws:cluster-access-policy/AmazonEKSClusterAdminPolicy --access-scope type=cluster" >&2
      echo "(a role with a path, eg an SSO one, is given by its ARN with the path)" >&2 ;;
    azure)
      USER_NAME=$(az account show --query user.name -o tsv 2>/dev/null || true)
      echo "  az role assignment create --role \"Azure Kubernetes Service RBAC Cluster Admin\" --assignee ${USER_NAME:-<user>} \\" >&2
      echo "    --scope \$(az aks show --resource-group ${AZURE_RESOURCE_GROUP:-<resource-group>} --name $STACK_CLUSTER_NAME --query id -o tsv)" >&2
      echo "(a role assignment may take a few minutes to apply)" >&2 ;;
    gcp)
      ACCOUNT=$(gcloud config get-value account 2>/dev/null || true)
      MEMBER="user:${ACCOUNT:-<account>}"
      case "$ACCOUNT" in *.gserviceaccount.com) MEMBER="serviceAccount:$ACCOUNT" ;; esac
      echo "  gcloud projects add-iam-policy-binding ${GCP_PROJECT_ID:-<project>} --member=\"$MEMBER\" --role=\"roles/container.admin\"" >&2 ;;
  esac
  case "$CLOUD_NAME" in
    aws|azure) echo "To have it done by the deploy for everyone who needs it, list them (or a role or group of them) in $(echo "$CLOUD_NAME" | tr a-z A-Z)_CLUSTER_ADMINS, see docs/projects.md" >&2 ;;
  esac
  return 0
}
