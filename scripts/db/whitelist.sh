#!/usr/bin/env bash
source $AFON_ROOT/scripts/config/afon-source.sh ""
source $AFON_ROOT/scripts/config/secret-source.sh ALL

usage(){
  echo "Usage: ${BASH_SOURCE[0]} [--dry-run] [<aws|azure|gcp|all> ...]"
  echo "Allows the egress IP of each cloud given (default and \"all\": all three), ie its <CLOUD>_EGRESS_IP and, for its Keycloak stack,"
  echo "<CLOUD>_KEYCLOAK_EGRESS_IP, on the server of each database that its config names, by adding the address/32 to the firewall of the"
  echo "instance on its port: POLARIS_DB_HOST, KEYCLOAK_DB_URL (if KEYCLOAK_DB is postgres), GUACAMOLE_DB_HOST and GITEA_DB_HOST.  A cloud"
  echo "with no <CLOUD>_EGRESS_IP is skipped, as its egress IP is not pinned.  An IP that is allowed already is left as it is.  With"
  echo "--dry-run, only says what it would add."
  echo "The cloud that hosts the instances is POLARIS_DB_CLOUD, set in this script (${POLARIS_DB_CLOUD}) until it is configurable."
  echo "The providers supported are: ${PROVIDERS[*]}."
}

# The cloud that hosts the databases, which is not configured yet: set it here to another of the providers below if it moves
POLARIS_DB_CLOUD=aws

# The providers that host the database, ie those that have the functions provider_<provider>_find, _allowed and _allow below
PROVIDERS=(aws)

DRY_RUN=false
CLOUDS=()
for ARG in "$@"; do
  case "$ARG" in
    --dry-run) DRY_RUN=true ;;
    --help|-h) usage; exit 0 ;;
    aws|azure|gcp) CLOUDS+=("$ARG") ;;
    all) CLOUDS+=(aws azure gcp) ;;
    *) echo "- Unknown argument '$ARG'"; usage; exit 1 ;;
  esac
done
[ ${#CLOUDS[@]} -eq 0 ] && CLOUDS=(aws azure gcp)
# the clouds once each, as "all" may come with one of them
CLOUDS=($(printf "%s\n" "${CLOUDS[@]}" | awk '!seen[$0]++'))

# Prints the values of the properties $2... as the config of the cloud $1 has them, a line each, blank if not set: read in a subshell, so
# that the clouds do not mix
properties_of() {
  (
    set +eu
    source $AFON_ROOT/scripts/config/afon-source.sh "$1" > /dev/null 2>&1
    source $AFON_ROOT/scripts/config/secret-source.sh "$1" > /dev/null 2>&1
    shift
    for NAME in "$@"; do
      printf '%s\n' "${!NAME:-}"
    done
  )
}

# Prints "<host> <cloud> <property>" for each database that the config of the cloud $1 names
databases_of() {
  local PROPERTY HOST KEYCLOAK_DB_KIND
  KEYCLOAK_DB_KIND="$(properties_of $1 KEYCLOAK_DB | tr '[:upper:]' '[:lower:]')"
  for PROPERTY in POLARIS_DB_HOST KEYCLOAK_DB_URL GUACAMOLE_DB_HOST GITEA_DB_HOST; do
    # as the deploy does, which gives Keycloak no database on a server otherwise
    [ "$PROPERTY" == "KEYCLOAK_DB_URL" ] && [ "$KEYCLOAK_DB_KIND" != "postgres" ] && continue
    HOST="$(properties_of $1 $PROPERTY)"
    if [ "$PROPERTY" == "KEYCLOAK_DB_URL" ]; then
      # jdbc:postgresql://host[:port]/database[?params]
      HOST="${HOST#jdbc:postgresql://}"
      HOST="${HOST%%/*}"
      HOST="${HOST%%:*}"
    fi
    HOST="${HOST//[[:space:]]/}"
    [ -z "$HOST" ] || echo "$HOST $1 $PROPERTY"
  done
}

# --- AWS: an RDS instance, whose security group has the rules ---------------------------------------------------------------------------
# Each provider has three functions, which share what they find in the variables DB_PORT and FIREWALL:
#   provider_<p>_find <host> <properties>: sets DB_PORT and FIREWALL (what holds the rules) for the server, or says why not and returns 1
#   provider_<p>_allowed:     prints the CIDRs that are allowed to connect, separated by spaces
#   provider_<p>_allow <cidr> <description>: allows the CIDR to connect
provider_aws_find() {
  local HOST="$1" NAMED_BY="$2" INSTANCE DB_ID GROUP_COUNT
  AWS_REGION="$(properties_of aws AWS_REGION)"
  if [ -z "$AWS_REGION" ]; then
    echo "- AWS_REGION is not set"
    return 1
  fi
  INSTANCE="$(aws rds describe-db-instances --region $AWS_REGION \
    --query "DBInstances[?Endpoint.Address=='$HOST']|[0].[DBInstanceIdentifier,Endpoint.Port,VpcSecurityGroups[0].VpcSecurityGroupId,length(VpcSecurityGroups)]" \
    --output text)" || return 1
  read -r DB_ID DB_PORT FIREWALL GROUP_COUNT <<< "$INSTANCE"
  if [ -z "${DB_ID:-}" ] || [ "$DB_ID" == "None" ]; then
    echo "- No RDS instance in $AWS_REGION has the endpoint of $NAMED_BY, or the AWS account is not the one of the instance"
    return 1
  fi
  if [ "$GROUP_COUNT" != "1" ]; then
    echo "- The instance '$DB_ID' has $GROUP_COUNT security groups, not one: add the rules by hand"
    return 1
  fi
  echo "- RDS instance '$DB_ID' ($NAMED_BY), port $DB_PORT, security group '$FIREWALL'"
}

provider_aws_allowed() {
  aws ec2 describe-security-groups --region $AWS_REGION --group-ids $FIREWALL \
    --query "SecurityGroups[0].IpPermissions[?IpProtocol=='tcp' && FromPort<=\`$DB_PORT\` && ToPort>=\`$DB_PORT\`].IpRanges[].CidrIp" \
    --output text | tr '\t' ' '
}

provider_aws_allow() {
  aws ec2 authorize-security-group-ingress --region $AWS_REGION --group-id $FIREWALL \
    --ip-permissions "IpProtocol=tcp,FromPort=$DB_PORT,ToPort=$DB_PORT,IpRanges=[{CidrIp=$1,Description=$2}]" \
    --output text > /dev/null
}

# --- main ---------------------------------------------------------------------------------------------------------------------------------
PROVIDER="$POLARIS_DB_CLOUD"
if [[ ! " ${PROVIDERS[*]} " == *" $PROVIDER "* ]]; then
  echo "- The database is hosted by '$PROVIDER', which this script does not support (supported: ${PROVIDERS[*]})."
  echo "- Add the egress IPs to its firewall by hand."
  exit 1
fi
DATABASES="$(for CLOUD in "${CLOUDS[@]}"; do databases_of $CLOUD; done)"
if [ -z "$DATABASES" ]; then
  echo "- None of POLARIS_DB_HOST, KEYCLOAK_DB_URL, GUACAMOLE_DB_HOST and GITEA_DB_HOST is set"
  exit 1
fi

# Allows the address of the property $2 of the cloud $1, if it is set.  Returns 1 if it is not.
allow_egress_of() {
  local IP CIDR
  IP="$(properties_of $1 $2)"
  IP="${IP//[[:space:]]/}"
  [ -n "$IP" ] || return 1
  CIDR="$IP/32"
  if [[ " $ALLOWED " == *" $CIDR "* ]]; then
    echo "- $CIDR ($2) is allowed already, skipping"
  elif [ "$DRY_RUN" == "true" ]; then
    echo "- Would allow $CIDR ($2) on port $DB_PORT of '$FIREWALL'"
  else
    echo "- Allowing $CIDR ($2) on port $DB_PORT of '$FIREWALL'"
    provider_${PROVIDER}_allow "$CIDR" "afon ${ENV_NAME:-} $3 egress" || exit 1
    ALLOWED="$ALLOWED $CIDR"
  fi
}

# Each server once, however many databases and clouds name it.  One that cannot be found does not stop the others.
FAILED=0
for HOST in $(echo "$DATABASES" | awk '!seen[$1]++ {print $1}'); do
  NAMED_BY="$(echo "$DATABASES" | awk -v host="$HOST" '$1 == host && !seen[$3]++ {names = names (names ? ", " : "") $3} END {print names}')"
  DB_PORT=""
  FIREWALL=""
  if ! provider_${PROVIDER}_find "$HOST" "$NAMED_BY"; then
    FAILED=1
    continue
  fi
  ALLOWED="$(provider_${PROVIDER}_allowed)" || exit 1
  # the clouds whose config names this server
  for CLOUD in $(echo "$DATABASES" | awk -v host="$HOST" '$1 == host && !seen[$2]++ {print $2}'); do
    PREFIX="$(echo $CLOUD | tr '[:lower:]' '[:upper:]')"
    allow_egress_of $CLOUD ${PREFIX}_EGRESS_IP $CLOUD || echo "- ${PREFIX}_EGRESS_IP is not set, skipping $CLOUD"
    # that of the Keycloak stack of the env, which a project stack has not: its identity leaves from its <CLOUD>_EGRESS_IP
    if [ -z "$(properties_of $CLOUD PROJECT_ID)" ]; then
      allow_egress_of $CLOUD ${PREFIX}_KEYCLOAK_EGRESS_IP "$CLOUD keycloak" || true
    fi
  done
done
exit $FAILED
