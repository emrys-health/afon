#!/usr/bin/env bash
# Sourced by the egress-ip scripts, which name the address after what holds it, rather than take a name:
#
# egress_ip_name <cloud> [<stack-id|role>]
#   Sets IP_NAME, the name of the address, and IP_FOR_IDENTITY, whether it is that of the identity stack:
#     run for a project stack          afon-egress-ip-<project-stack>
#     for the identity stack           afon-egress-ip-<stack>-<CLUSTER_NAME>, eg afon-egress-ip-keycloak-dev-cluster, its own,
#                                      as it runs beside the stacks holding <CLOUD>_EGRESS_IP, and envs may share a cloud account
#     for any other stack, or none     afon-egress-ip-<CLUSTER_NAME>, that of <CLOUD>_EGRESS_IP, which those stacks share
#                                      IP_FORMER_NAME is then set to the name it had, without the cluster, see egress_ip_former_name
#   Returns 1, saying why, if the stack is not one of the cloud.
egress_ip_name() {
  local cloud="$1" stack="${2:-}"
  IP_NAME=""
  IP_FORMER_NAME=""
  IP_FOR_IDENTITY=false
  if [ -n "${AFON_PROJECT_STACK:-}" ]; then
    IP_NAME="afon-egress-ip-$AFON_PROJECT_STACK"
    return 0
  fi
  if [ -n "$stack" ]; then
    source $AFON_ROOT/scripts/stack/needs-source.sh
    stack_needs "$cloud" "$stack" || return 1
    [ "${AFON_STACK_ROLE:-}" != "identity" ] || IP_FOR_IDENTITY=true
  fi
  if [ -z "${CLUSTER_NAME:-}" ]; then
    echo "- CLUSTER_NAME is not set, cannot name the address"
    return 1
  fi
  if [ "$IP_FOR_IDENTITY" = "true" ]; then
    IP_NAME="afon-egress-ip-${AFON_STACK_ID#"$cloud"-}-$CLUSTER_NAME"
  else
    IP_NAME="afon-egress-ip-$CLUSTER_NAME"
    IP_FORMER_NAME="afon-egress-ip"
  fi
}

# egress_ip_former_name <configured-address>
#   Keeps to an address created as afon-egress-ip, before the name had the cluster's: IP_NAME becomes it if there is none under the new name and its address is
#   the configured one, <CLOUD>_EGRESS_IP, so that the address of another env sharing the cloud account is never taken for this one's.
#   The caller defines ip_address, which prints the address named $IP_NAME, or nothing if there is none.
egress_ip_former_name() {
  local configured="$1" name="$IP_NAME"
  [ -n "${IP_FORMER_NAME:-}" ] && [ -n "$configured" ] || return 0
  [ -z "$(ip_address 2>/dev/null)" ] || return 0
  IP_NAME="$IP_FORMER_NAME"
  [ "$(ip_address 2>/dev/null)" = "$configured" ] || IP_NAME="$name"
}
