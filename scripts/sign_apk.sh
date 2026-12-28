#!/usr/bin/env bash
set -euo pipefail

APK_IN="${1:-}"
if [ -z "$APK_IN" ] || [ ! -f "$APK_IN" ]; then
  echo "Usage: KEYSTORE_PATH=... KEYSTORE_PASS=... KEY_ALIAS=... KEY_PASS=... $0 <unsigned.apk>"
  exit 1
fi

: "${KEYSTORE_PATH:?Set KEYSTORE_PATH}"
: "${KEYSTORE_PASS:?Set KEYSTORE_PASS}"
: "${KEY_ALIAS:?Set KEY_ALIAS}"
: "${KEY_PASS:?Set KEY_PASS}"

SDK_DIR="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
BT_DIR="$(find "$SDK_DIR/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
APK_OUT="${APK_IN%.apk}-signed.apk"

"$BT_DIR/apksigner" sign \
  --ks "$KEYSTORE_PATH" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --ks-key-alias "$KEY_ALIAS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$APK_OUT" \
  "$APK_IN"

"$BT_DIR/apksigner" verify --verbose "$APK_OUT"
shasum -a 256 "$APK_OUT"
echo "Signed APK written to: $APK_OUT"
