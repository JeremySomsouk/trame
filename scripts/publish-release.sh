#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -d "$HOME/.cargo/bin" ]]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

tag=${1:-}
if [[ ! $tag =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo 'Usage: ./scripts/publish-release.sh vX.Y.Z' >&2
  exit 2
fi
ver="${tag#v}"

rustup target add \
  aarch64-apple-darwin x86_64-apple-darwin \
  aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android

echo "Building macOS universal archive for $tag..."
mac_zip=$(./scripts/build-app.sh --release "$tag" | tail -n 1)

echo "Building Android & Android TV universal APK for $tag..."
and_apk=$(./scripts/build-android.sh --release "$tag" | tail -n 1)

if ! git rev-parse "$tag" >/dev/null 2>&1; then
  git tag -a "$tag" -m "Trame $ver"
fi

git push origin HEAD
git push origin "$tag"

if gh release view "$tag" >/dev/null 2>&1; then
  gh release upload "$tag" "$mac_zip" "$and_apk" --clobber
else
  gh release create "$tag" "$mac_zip" "$and_apk" \
    --verify-tag --title "Trame $ver" --generate-notes
fi

echo "Published $tag: $mac_zip and $and_apk"
