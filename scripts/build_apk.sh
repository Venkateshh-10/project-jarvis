#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
BUILD_TYPE="${1:-debug}"
SDK_DIR="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"

export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
if [ -z "${JAVA_HOME:-}" ] && [ -d "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
fi

if [ ! -f "$ROOT_DIR/android/app/src/main/jniLibs/arm64-v8a/libjarvis_core.so" ]; then
  echo "libjarvis_core.so missing; building Rust core first..."
  "$ROOT_DIR/scripts/build_rust_android.sh"
fi

TASK="assembleDebug"
OUT_GLOB="app/build/outputs/apk/debug/*.apk"
if [ "$BUILD_TYPE" = "release" ]; then
  TASK="assembleRelease"
  OUT_GLOB="app/build/outputs/apk/release/*.apk"
fi

cd "$ROOT_DIR/android"
if [ -x "./gradlew" ]; then
  ./gradlew "$TASK" testDebugUnitTest --stacktrace
else
  gradle "$TASK" testDebugUnitTest --stacktrace
fi

echo "=== APK Outputs & SHA-256 Checksums ==="
for apk in $OUT_GLOB; do
  if [ -f "$apk" ]; then
    ls -lh "$apk"
    shasum -a 256 "$apk"
  fi
done
