#!/usr/bin/env bash
set -euo pipefail

# Generates synthetic FHIR EHR data of a cohort (NSCLC, diabetic retinopathy, aortic stenosis or a mix of the last two)
# for one site, then imports the resulting parquet files via SparkTestImporter:
#   - for the site of a Data Provider's project stack (london, north-west: the project stacks lon and nw), in project mode:
#     into the 'staging' namespace of the project stack's catalog, as the admin of its Polaris, with
#     'manage-project-stack run <project-stack> spark-test-importer'; the tables are then released with 'manage-data release';
#   - for any other site, into the env of the site.
# See README.md for the underlying python usage.
#
# Runs in the common python env (scripts/python).  The afon commands are 'data-synthetic-ehr --site <site>'.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AFON_ROOT="${AFON_ROOT:-$(cd "$SCRIPT_DIR/../.." && pwd)}"

# Runs the afon command $1 with the args $2...: with afon.sh, if the script runs from the source tree, else with the
# afon-cli.sh of the cli distribution it runs from, or that in AFON_CLI_DIR.
afon() {
  local command="$1"
  shift
  if [ -x "$AFON_ROOT/afon.sh" ]; then
    "$AFON_ROOT/afon.sh" -a "$command" -- "$@"
  else
    SPRING_MAIN_BANNER_MODE="${SPRING_MAIN_BANNER_MODE:-off}" "${AFON_CLI_DIR:-$AFON_ROOT}/afon-cli.sh" "$command" "$@"
  fi
}

COHORTS=(nsclc diabetic_retinopathy aortic_stenosis)

# A site has the data of one cohort, so that what a Data Provider holds is of one disease: the sites of the Data Providers' project
# stacks are london (the project stack lon: aortic_stenosis) and north-west (nw: diabetic_retinopathy).
PROJECT_SITES=(london north-west)

# The site of the cohort $1.
sites_of() {
  case "$1" in
    nsclc) echo "emrys" ;;
    diabetic_retinopathy) echo "north-west" ;;
    aortic_stenosis) echo "london" ;;
  esac
}

# The cohort of the site $1, empty if there is none.
cohort_of_site() {
  case "$1" in
    emrys) echo "nsclc" ;;
    north-west) echo "diabetic_retinopathy" ;;
    london) echo "aortic_stenosis" ;;
  esac
}

# The afon env (the project stack of a Data Provider) of the site $1: the sites london and north-west are the project stacks
# lon and nw, the other sites are their own env.
env_of() {
  case "$1" in
    london) echo "lon" ;;
    north-west) echo "nw" ;;
    *) echo "$1" ;;
  esac
}

# Whether the site $1 is that of a Data Provider's project stack, written in project mode.
is_project_site() {
  [[ " ${PROJECT_SITES[*]} " == *" $1 "* ]]
}

# The first catalog of the project stack $1, from the catalogs of its project.yaml, eg 'catalogs: [cvd]'.
first_catalog_of() {
  local file="${AFON_HOME:-$HOME/.afon}/projects/$1/project.yaml"
  if [[ ! -f "$file" ]]; then
    echo "No project stack file $file: give the catalog with --catalog" >&2
    return 1
  fi
  sed -n 's/^catalogs:[[:space:]]*\[[[:space:]]*\([A-Za-z0-9_]*\).*/\1/p' "$file" | head -1
}

# The site of the name $1, which may be the env: lon is london, nw is north-west.
site_of() {
  case "$1" in
    lon) echo "london" ;;
    nw) echo "north-west" ;;
    *) echo "$1" ;;
  esac
}

usage() {
  echo "Usage: $0 --site <site> [--cohort <cohort>] [--cloud <cloud>] [--catalog <catalog>] [--patients <n>] [--seed <n>] [--output <dir>] [--help|-h]"
  echo "  --site      Site/env to generate for (required): emrys (nsclc), london (aortic_stenosis, the env lon), north-west (diabetic_retinopathy, the env nw)"
  echo "  --cohort    Cohort to generate, one of: ${COHORTS[*]} (default that of the site, which is the only one it accepts)"
  echo "  --cloud     Cloud to deploy to (default azure)"
  echo "  --catalog   Project mode (london, north-west) only: the catalog to write in the 'staging' namespace (default the first of the project stack's project.yaml)"
  echo "  --patients  Number of patients to generate (default 800)"
  echo "  --seed      Random seed for reproducibility (default (RANDOM % 100) + 1)"
  echo "  --output    Output root directory (default $AFON_ROOT/target/synthetic-ehr); parquet files are written to <output>/<site>"
}

patients=800
seed="$(( (RANDOM % 100) + 1 ))"
output="$AFON_ROOT/target/synthetic-ehr"
site=
cohort=
cloud="azure"
catalog=

while [[ $# -gt 0 ]]; do
  case "$1" in
    --site) site="$2"; shift 2 ;;
    --cohort) cohort="$2"; shift 2 ;;
    --cloud) cloud="$2"; shift 2 ;;
    --catalog) catalog="$2"; shift 2 ;;
    --patients) patients="$2"; shift 2 ;;
    --seed) seed="$2"; shift 2 ;;
    --output) output="$2"; shift 2 ;;
    --help|-h) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 1 ;;
  esac
done

if [[ -z "$site" ]]; then
  echo "Missing required --site argument." >&2
  usage
  exit 1
fi
site="$(site_of "$site")"
if [[ -z "$cohort" ]]; then
  cohort="$(cohort_of_site "$site")"
  if [[ -z "$cohort" ]]; then
    echo "Invalid --site '$site'. Choices: emrys london north-west (or their envs lon, nw)" >&2
    exit 1
  fi
fi
if [[ ! " ${COHORTS[*]} " == *" $cohort "* ]]; then
  echo "Invalid --cohort '$cohort'. Choices: ${COHORTS[*]}" >&2
  exit 1
fi
if [[ ! " $(sites_of "$cohort") " == *" $site "* ]]; then
  echo "Invalid --site '$site' for cohort '$cohort'. Choices: $(sites_of "$cohort")" >&2
  exit 1
fi

env="$(env_of "$site")"
if is_project_site "$site"; then
  # project mode: no env, the commands run in the home of the project stack, which is the env of the site
  if [[ -z "$catalog" ]]; then
    catalog="$(first_catalog_of "$env")"
  fi
  if [[ -z "$catalog" ]]; then
    echo "No catalog found for project stack '$env': give it with --catalog" >&2
    exit 1
  fi
else
  if [[ -n "$catalog" ]]; then
    echo "--catalog is for the sites of the project stacks: ${PROJECT_SITES[*]}" >&2
    exit 1
  fi
  # the afon env is that of the site (--env <env>): the config read, and used by every afon command, is
  # $AFON_HOME/config-<env>
  export AFON_ENV="$env"
fi

source "$AFON_ROOT/scripts/python/python-source.sh"

site_output="$output/$site"
echo "Generating $patients synthetic '$cohort' patients for site '$site' (seed $seed)..."
python "$SCRIPT_DIR/synthetic_ehr.py" \
  --patients "$patients" \
  --site "$site" \
  --cohort "$cohort" \
  --seed "$seed" \
  --output "$site_output"

site_dir="$(cd "$site_output" && pwd)"
if is_project_site "$site"; then
  echo "Importing parquet files from $site_dir into the staging namespace of catalog '$catalog' of project stack '$env' via SparkTestImporter..."
  afon manage-project-stack run "$env" spark-test-importer "$cloud" "$catalog" staging any "$site_dir"
  echo "The tables are in staging, no project can read them: release each with 'afon-cli.sh manage-project-stack run $env manage-data release $catalog <table>' (see README.md)"
else
  echo "Importing parquet files from $site_dir into cloud/catalog '$cloud' env '$env' via SparkTestImporter..."
  afon spark-test-importer "$cloud" "$cloud" synthetic_ehr any "$site_dir"
fi
