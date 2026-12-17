#!/usr/bin/env bash
#
# Builds the Spark image that the Spark cluster and Spark Connect run, with the versions of Spark, Scala and Iceberg of
# the root pom, and the tag that docker-images.yaml gives the image at those.  It builds afon-spark-additional first, as
# the image has its jar.
#
# usage: scripts/docker/spark-connect/build.sh [--push] [--platform <platform>]
#   --push    pushes the built image.  Then pin its digest: afon-cli.sh docker-image --pin spark
#   --platform
#             linux/amd64 (default) or linux/arm64
#
set -euo pipefail

usage() {
  awk 'NR > 2 && !/^#/ { exit } NR > 2 { sub(/^# ?/, ""); print }' "$0"
}

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AFON_ROOT="$(cd "$DIR/../../.." && pwd)"
IMAGES_FILE="$AFON_ROOT/afon-cdk/src/main/resources/docker-images.yaml"

PLATFORM=linux/amd64
PUSH=false

while [ $# -gt 0 ]; do
  case "$1" in
    --push) PUSH=true ;;
    --platform) PLATFORM="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage >&2; exit 1 ;;
  esac
  shift
done

cd "$AFON_ROOT"

# A property of the root pom
property() {
  mvn help:evaluate -Dexpression="$1" -q -DforceStdout -N \
    || { echo "Cannot read $1 with mvn" >&2; exit 1; }
}
SPARK_VERSION="$(property spark.version)"
SPARK_COMPAT_VERSION="$(property spark.compat.version)"
SCALA_COMPAT_VERSION="$(property scala.compat.version)"
ICEBERG_VERSION="$(property iceberg.version)"
HADOOP_VERSION="$(property hadoop.version)"
AWS_SDK_VERSION="$(property aws.java.sdk.version)"

# The <key> of the spark image in docker-images.yaml
of_spark_image() {
  awk -v key="$1:" '/^  [^ #]/ { spark = ($1 == "spark:") } spark && $1 == key { print $2; exit }' "$IMAGES_FILE"
}
NAME="$(of_spark_image image)"
TAG="$(of_spark_image tag)"
TAG="${TAG//'${spark.version}'/$SPARK_VERSION}"
[ -n "$NAME" ] && [ -n "$TAG" ] || { echo "No image and tag of spark in $IMAGES_FILE" >&2; exit 1; }
IMAGE="$NAME:$TAG"

mvn -B -ntp -q -Pnt -pl afon-spark-additional -am clean package

# The context is a dir with just the jar, so that no jar of an earlier build gets into the image
CONTEXT="$(mktemp -d)"
trap 'rm -rf "$CONTEXT"' EXIT
cp afon-spark-additional/target/afon-spark-additional-*.jar "$CONTEXT/"

echo "Building $IMAGE, with Spark $SPARK_VERSION and Iceberg $ICEBERG_VERSION, for $PLATFORM"
docker build --platform "$PLATFORM" -t "$IMAGE" \
  --build-arg "SPARK_VERSION=$SPARK_VERSION" \
  --build-arg "SPARK_COMPAT_VERSION=$SPARK_COMPAT_VERSION" \
  --build-arg "SCALA_VERSION=$SCALA_COMPAT_VERSION" \
  --build-arg "ICEBERG_VERSION=$ICEBERG_VERSION" \
  --build-arg "HADOOP_VERSION=$HADOOP_VERSION" \
  --build-arg "AWS_SDK_VERSION=$AWS_SDK_VERSION" \
  -f "$DIR/Dockerfile" "$CONTEXT"

if $PUSH; then
  docker push "$IMAGE"
  echo "Now pin its digest: afon-cli.sh docker-image --pin spark"
fi
