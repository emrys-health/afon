#!/usr/bin/env bash
# Writes the kubeconfig of the EKS cluster of the given stack, $AFON_CDKTF/kube/<stack-id>.config, not ~/.kube/config, by its id or its role (identity, data or tre), eg:
# aws-update-kube-config tre [--dry-run]
# Then says, as a warning, if you cannot use the cluster with it, eg as it was not given to you, and what an admin of the cluster can run to give it.
# The stack, and --dry-run, which says what would be written, and writes nothing
STACK_ARG=
DRY_RUN=false
for ARG in "$@"; do
  case "$ARG" in
    --dry-run) DRY_RUN=true ;;
    *) [ -n "$STACK_ARG" ] || STACK_ARG="$ARG" ;;
  esac
done
source $AFON_ROOT/scripts/config/afon-source.sh aws
source $AFON_ROOT/scripts/aws/stack-source.sh "$STACK_ARG"

source $AFON_ROOT/scripts/kube/kubeconfig-source.sh
KUBECONFIG_FILE=$(kubeconfig_path "$STACK_ID")
if [ "$DRY_RUN" == "true" ]; then
  echo "Would write the kubeconfig of $STACK_ID, $KUBECONFIG_FILE, for the EKS cluster $STACK_CLUSTER_NAME in $AWS_REGION"
  exit 0
fi
mkdir -p "$(dirname "$KUBECONFIG_FILE")"
UPDATED=false
aws eks update-kubeconfig --name $STACK_CLUSTER_NAME --region $AWS_REGION --kubeconfig "$KUBECONFIG_FILE" && UPDATED=true
kubeconfig_current "$STACK_ID"
echo "kubeconfig of $STACK_ID: export KUBECONFIG=$KUBECONFIG_FILE"
# says if you cannot use the cluster, eg as it was not given to you
[ "$UPDATED" != "true" ] || kubeconfig_check_access aws "$STACK_ID"
