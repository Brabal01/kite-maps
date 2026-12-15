#!/bin/bash
# Downloads the pinned llama.cpp b13331 XCFramework for the Fast iOS build (V2 A1 Part 2).
# The zip is verified byte-for-byte (size + SHA-256) before anything is extracted, then only
# the ios-arm64 slice's dynamic framework is kept, at Frameworks/llama.xcframework. The large
# model weights are never part of the app bundle; they are downloaded on device by user opt-in.
set -euo pipefail
cd "$(dirname "$0")/../.."
ROOT=$PWD

EXPECTED_SHA256="68d2625f8d13e1ed2f4e81202e165f13563b06fd049dec0bb22f4b413655bd68"
EXPECTED_SIZE="80169465"
ZIP_URL="https://github.com/ggml-org/llama.cpp/releases/download/b13331/llama-b13331-xcframework.zip"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

echo "Downloading pinned llama.cpp b13331 XCFramework..."
curl -L --fail --show-error -o "$TMP/llama-b13331-xcframework.zip" "$ZIP_URL"

ACTUAL_SIZE="$(stat -f%z "$TMP/llama-b13331-xcframework.zip")"
if [ "$ACTUAL_SIZE" != "$EXPECTED_SIZE" ]; then
  echo "ERROR: llama XCFramework zip size $ACTUAL_SIZE does not match pinned $EXPECTED_SIZE" >&2
  exit 1
fi

ACTUAL_SHA256="$(shasum -a 256 "$TMP/llama-b13331-xcframework.zip" | awk '{print $1}')"
if [ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]; then
  echo "ERROR: llama XCFramework zip SHA-256 $ACTUAL_SHA256 does not match pinned $EXPECTED_SHA256" >&2
  exit 1
fi
echo "Verified pinned llama.cpp b13331 zip (size $EXPECTED_SIZE, SHA-256 $EXPECTED_SHA256)."

unzip -q "$TMP/llama-b13331-xcframework.zip" -d "$TMP/extracted"

mkdir -p "$ROOT/Frameworks"
rm -rf "$ROOT/Frameworks/llama.xcframework"
cp -R "$TMP/extracted/build-apple/llama.xcframework" "$ROOT/Frameworks/llama.xcframework"

test -f "$ROOT/Frameworks/llama.xcframework/ios-arm64/llama.framework/llama" || {
  echo "ERROR: Frameworks/llama.xcframework/ios-arm64/llama.framework/llama is missing" >&2
  exit 1
}
echo "Installed Frameworks/llama.xcframework (ios-arm64 slice verified)."
# The trap removes the temp directory, including the downloaded zip.
