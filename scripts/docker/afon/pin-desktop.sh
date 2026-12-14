#!/usr/bin/env bash
#
# For a release, before the jar is built: builds and pushes the afon-desktop image of the release, unless it is
# published already, and writes its digest to docker-images.yaml, so that the jar pins the image of its own version.
# The file is changed in the checkout only, which is not committed.  Needs a 'docker login' that can push the image.
#
# usage: scripts/docker/afon/pin-desktop.sh <version>
#
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGES_FILE="$DIR/../../../afon-cdk/src/main/resources/docker-images.yaml"
DESKTOP_IMAGE="${DESKTOP_IMAGE:-emryshealth/afon-desktop}"
VERSION="${1:?usage: pin-desktop.sh <version>}"

if [[ "$VERSION" == *-SNAPSHOT* ]]; then
  echo "Only a release is pinned, not $VERSION" >&2
  exit 1
fi

# It skips the image if it is published already
"$DIR/build.sh" --push desktop

DIGEST="$(docker buildx imagetools inspect "$DESKTOP_IMAGE:$VERSION" --format '{{.Manifest.Digest}}')"
if [[ ! "$DIGEST" =~ ^sha256:[0-9a-f]{64}$ ]]; then
  echo "Cannot get the digest of $DESKTOP_IMAGE:$VERSION: '$DIGEST'" >&2
  exit 1
fi

# The 'unpinned' line of the afon-desktop entry becomes its digest
sed "/^  afon-desktop:/,/category:/s|^    unpinned:.*|    digest: $DIGEST|" "$IMAGES_FILE" > "$IMAGES_FILE.tmp"
mv "$IMAGES_FILE.tmp" "$IMAGES_FILE"
grep -q "^    digest: $DIGEST\$" "$IMAGES_FILE" \
  || { echo "Cannot write the digest of afon-desktop to $IMAGES_FILE" >&2; exit 1; }
echo "Pinned $DESKTOP_IMAGE:$VERSION to $DIGEST"
