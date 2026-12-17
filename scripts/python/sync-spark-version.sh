#!/usr/bin/env bash
# Pins the pyspark-client of scripts/python/pyproject.toml to the spark.version of the root pom, and locks it in uv.lock.
# Run it after changing spark.version.  It needs the source tree, mvn and uv, and network access to PyPI.
#
# usage: python/sync-spark-version.sh
set -euo pipefail

usage() {
  awk 'NR > 1 && !/^#/ { exit } NR > 1 { sub(/^# ?/, ""); print }' "${BASH_SOURCE[0]}"
}

case "${1:-}" in
  "") ;;
  -h|--help) usage; exit 0 ;;
  *) echo "Unknown argument: $1" >&2; usage >&2; exit 1 ;;
esac

AFON_ROOT="${AFON_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
PYPROJECT="$AFON_ROOT/scripts/python/pyproject.toml"

if [ ! -f "$AFON_ROOT/pom.xml" ]; then
  echo "No pom.xml in $AFON_ROOT: this runs from the source tree only" >&2
  exit 1
fi

SPARK_VERSION="$(cd "$AFON_ROOT" && mvn help:evaluate -Dexpression=spark.version -q -DforceStdout -N)" \
  || { echo "Cannot read spark.version with mvn" >&2; exit 1; }
if [[ ! "$SPARK_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "spark.version is not a release version: '$SPARK_VERSION'" >&2
  exit 1
fi
if ! grep -q '"pyspark-client==[^"]*"' "$PYPROJECT"; then
  echo "No pinned pyspark-client in $PYPROJECT" >&2
  exit 1
fi

# Through a temp file, as 'sed -i' differs between macOS and Linux
TEMP="$(mktemp)"
trap 'rm -f "$TEMP"' EXIT
sed "s/\"pyspark-client==[^\"]*\"/\"pyspark-client==$SPARK_VERSION\"/" "$PYPROJECT" > "$TEMP"
cat "$TEMP" > "$PYPROJECT"

(cd "$AFON_ROOT/scripts/python" && uv lock)
echo "pyspark-client is pinned to Spark $SPARK_VERSION"
