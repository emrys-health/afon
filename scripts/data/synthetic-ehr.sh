#!/usr/bin/env bash
set -euo pipefail

# Generates synthetic FHIR EHR data of a cohort (NSCLC, diabetic retinopathy or aortic stenosis) for one site, then imports
# the resulting parquet files via SparkTestImporter:
#   - for the site of a Data Provider's project stack (london, north-west: the project stacks lon and nw), in project mode:
#     for each catalog of the project stack, the cohort of the catalog (cvd: aortic_stenosis, diab: diabetic_retinopathy),
#     into the 'staging' namespace of the catalog, as the admin of its Polaris, with
#     'manage-project-stack run <project-stack> spark-test-importer'; the tables are then released with 'manage-data release'.
#     The data of a site differs from that of the other in its case mix and, by default, its seed;
#   - for any other site, the cohort of the site, into the env of the site.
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

# The sites of the Data Providers' project stacks: london (the project stack lon) and north-west (nw).  Each holds the data of
# both cohorts, one in each of its catalogs, see cohort_of_catalog.
PROJECT_SITES=(london north-west)

# The sites of the cohort $1.
sites_of() {
  case "$1" in
    nsclc) echo "emrys" ;;
    diabetic_retinopathy|aortic_stenosis) echo "${PROJECT_SITES[*]}" ;;
  esac
}

# The cohort of the site $1, empty if it has none of its own: the sites of the project stacks have one for each catalog.
cohort_of_site() {
  case "$1" in
    emrys) echo "nsclc" ;;
  esac
}

# The cohort of the catalog $1 of a project stack, empty if there is none: cvd is cardiovascular, so aortic stenosis, and diab is
# diabetes, so diabetic retinopathy.
cohort_of_catalog() {
  case "$1" in
    cvd) echo "aortic_stenosis" ;;
    diab) echo "diabetic_retinopathy" ;;
  esac
}

# The catalog of the cohort $1, empty if there is none.
catalog_of_cohort() {
  case "$1" in
    aortic_stenosis) echo "cvd" ;;
    diabetic_retinopathy) echo "diab" ;;
  esac
}

# The default seed of the site $1 in project mode, which differs from that of the other so that the Data Providers hold different data
# even of the same cohort.  The cohorts differ in the models, which makes the catalogs of one site differ.
seed_of_site() {
  case "$1" in
    london) echo 11 ;;
    north-west) echo 22 ;;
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

# The catalogs of the project stack $1, from the catalogs of its project.yaml, eg 'catalogs: [cvd, diab]', one to a line.
catalogs_of() {
  local file="${AFON_HOME:-$HOME/.afon}/projects/$1/project.yaml"
  if [[ ! -f "$file" ]]; then
    echo "No project stack file $file: give the catalog with --catalog" >&2
    return 1
  fi
  sed -n 's/^catalogs:[[:space:]]*\[\(.*\)\].*/\1/p' "$file" | head -1 | tr ', ' '\n\n' | sed '/^$/d'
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
  echo "  --site      Site/env to generate for (required): emrys (nsclc), london (the env lon) or north-west (the env nw), which hold both aortic_stenosis and diabetic_retinopathy"
  echo "  --cohort    Cohort to generate, one of: ${COHORTS[*]} (default that of the site, or, for london and north-west, that of each catalog)"
  echo "  --cloud     Cloud to deploy to (default azure)"
  echo "  --catalog   Project mode (london, north-west) only: the catalog to write in the 'staging' namespace (default each of the catalogs of the project stack's project.yaml,"
  echo "              with the cohort of the catalog: cvd is aortic_stenosis, diab is diabetic_retinopathy)"
  echo "  --patients  Number of patients to generate (default 800)"
  echo "  --seed      Random seed for reproducibility (default (RANDOM % 100) + 1, but for london and north-west $(seed_of_site london) and $(seed_of_site north-west), so that they differ)"
  echo "  --output    Output root directory (default $AFON_ROOT/target/synthetic-ehr); parquet files are written to <output>/<site>, or, for london and north-west, <output>/<site>/<catalog>"
}

patients=800
seed=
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
if [[ -n "$cohort" && ! " ${COHORTS[*]} " == *" $cohort "* ]]; then
  echo "Invalid --cohort '$cohort'. Choices: ${COHORTS[*]}" >&2
  exit 1
fi
if [[ -n "$cohort" && ! " $(sites_of "$cohort") " == *" $site "* ]]; then
  echo "Invalid --site '$site' for cohort '$cohort'. Choices: $(sites_of "$cohort")" >&2
  exit 1
fi

env="$(env_of "$site")"
if is_project_site "$site"; then
  # project mode: no env, the commands run in the home of the project stack, which is the env of the site.  The catalogs written are
  # the one given, or the one of the cohort given, or else each of the project stack's, each with its cohort
  if [[ -n "$catalog" ]]; then
    catalogs="$catalog"
  elif [[ -n "$cohort" ]]; then
    catalogs="$(catalog_of_cohort "$cohort")"
  else
    catalogs="$(catalogs_of "$env")"
  fi
  if [[ -z "$catalogs" ]]; then
    echo "No catalog found for project stack '$env': give it with --catalog" >&2
    exit 1
  fi
  if [[ -z "$seed" ]]; then
    seed="$(seed_of_site "$site")"
  fi
else
  if [[ -n "$catalog" ]]; then
    echo "--catalog is for the sites of the project stacks: ${PROJECT_SITES[*]}" >&2
    exit 1
  fi
  if [[ -z "$cohort" ]]; then
    cohort="$(cohort_of_site "$site")"
    if [[ -z "$cohort" ]]; then
      echo "Invalid --site '$site'. Choices: emrys london north-west (or their envs lon, nw)" >&2
      exit 1
    fi
  fi
  if [[ ! " $(sites_of "$cohort") " == *" $site "* ]]; then
    echo "Invalid --site '$site' for cohort '$cohort'. Choices: $(sites_of "$cohort")" >&2
    exit 1
  fi
  if [[ -z "$seed" ]]; then
    seed="$(( (RANDOM % 100) + 1 ))"
  fi
  # the afon env is that of the site (--env <env>): the config read, and used by every afon command, is
  # $AFON_HOME/config-<env>
  export AFON_ENV="$env"
fi

source "$AFON_ROOT/scripts/python/python-source.sh"

# Generates the patients of the cohort $1 into the directory $2.
generate() {
  echo "Generating $patients synthetic '$1' patients for site '$site' (seed $seed)..."
  python "$SCRIPT_DIR/synthetic_ehr.py" \
    --patients "$patients" \
    --site "$site" \
    --cohort "$1" \
    --seed "$seed" \
    --output "$2"
}

if is_project_site "$site"; then
  for each in $catalogs; do
    each_cohort="${cohort:-$(cohort_of_catalog "$each")}"
    if [[ -z "$each_cohort" ]]; then
      echo "No cohort known for catalog '$each' of project stack '$env': give it with --cohort" >&2
      exit 1
    fi
    generate "$each_cohort" "$output/$site/$each"
    site_dir="$(cd "$output/$site/$each" && pwd)"
    echo "Importing parquet files from $site_dir into the staging namespace of catalog '$each' of project stack '$env' via SparkTestImporter..."
    afon manage-project-stack run "$env" spark-test-importer "$cloud" "$each" staging any "$site_dir"
    echo "The tables are in staging, no project can read them: release each with 'afon-cli.sh manage-project-stack run $env manage-data release $each <table>' (see README.md)"
  done
else
  generate "$cohort" "$output/$site"
  site_dir="$(cd "$output/$site" && pwd)"
  echo "Importing parquet files from $site_dir into cloud/catalog '$cloud' env '$env' via SparkTestImporter..."
  afon spark-test-importer "$cloud" "$cloud" synthetic_ehr any "$site_dir"
fi
