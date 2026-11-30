#!/usr/bin/env bash
set -euo pipefail

# Generates a synthetic FHIR R4 EHR dataset (diabetic retinopathy, aortic
# stenosis, or both) for one of the two sites (London or The North West),
# writing typed parquet files via scripts/data/generate_synthetic_dr_as_ehr.py.
#
# Runs in the common python env (scripts/python).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AFON_ROOT="${AFON_ROOT:-$(cd "$SCRIPT_DIR/../.." && pwd)}"

SITES=(london north-west)
COHORTS=(diabetic_retinopathy aortic_stenosis both)

usage() {
  echo "Usage: $0 --site <site> [--cohort <cohort>] [--patients <n>] [--seed <n>] [--output <dir>] [--help|-h]"
  echo "  --site      Site to generate for: london (\"London\") or north-west (\"The North West\") (required)"
  echo "  --cohort    Dataset to generate: diabetic_retinopathy (or dr), aortic_stenosis (or as), or both (default both)"
  echo "  --patients  Number of patients to generate (default 800)"
  echo "  --seed      Random seed for reproducibility (default (RANDOM % 100) + 1)"
  echo "  --output    Output root directory (default $AFON_ROOT/target/synthetic-dr-as-ehr); parquet files are written to <output>/<site>"
}

normalize_site() {
  local raw
  raw="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
  case "$raw" in
    london) echo "london" ;;
    "the north west"|"north west"|north-west|north_west|northwest) echo "north-west" ;;
    *) return 1 ;;
  esac
}

normalize_cohort() {
  local raw
  raw="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')"
  case "$raw" in
    dr|diabetic_retinopathy|diabetic-retinopathy) echo "diabetic_retinopathy" ;;
    as|aortic_stenosis|aortic-stenosis) echo "aortic_stenosis" ;;
    both) echo "both" ;;
    *) return 1 ;;
  esac
}

patients=800
seed="$(( (RANDOM % 100) + 1 ))"
output="$AFON_ROOT/target/synthetic-dr-as-ehr"
site=
cohort="both"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --site) site="$2"; shift 2 ;;
    --cohort) cohort="$2"; shift 2 ;;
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

if ! site="$(normalize_site "$site")"; then
  echo "Invalid --site '$site'. Choices: ${SITES[*]} (or \"London\", \"The North West\")" >&2
  exit 1
fi

if ! cohort="$(normalize_cohort "$cohort")"; then
  echo "Invalid --cohort '$cohort'. Choices: ${COHORTS[*]} (or dr, as)" >&2
  exit 1
fi

export AFON_ROOT
source "$AFON_ROOT/scripts/python/python-source.sh"

site_output="$output/$site"
echo "Generating $patients synthetic '$cohort' patients for site '$site' (seed $seed)..."
python "$SCRIPT_DIR/generate_synthetic_dr_as_ehr.py" \
  --patients "$patients" \
  --site "$site" \
  --cohort "$cohort" \
  --seed "$seed" \
  --output "$site_output"
