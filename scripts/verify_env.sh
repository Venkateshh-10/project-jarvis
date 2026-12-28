#!/usr/bin/env bash
set -euo pipefail

export PATH="$HOME/.cargo/bin:$PATH"
SDK_DIR="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"

echo "=== Project Jarvis Environment Audit ==="
echo "Host: $(uname -srm)"
for tool in git gh java javac gradle rustc cargo rustup android; do
  if command -v "$tool" >/dev/null 2>&1; then
    echo "  [OK] $tool: $(command -v "$tool")"
  else
    echo "  [MISSING] $tool"
  fi
done

echo "Android SDK: $SDK_DIR"
[ -d "$SDK_DIR/platforms" ] && echo "  Platforms: $(ls "$SDK_DIR/platforms" | tr '\n' ' ')"
[ -d "$SDK_DIR/build-tools" ] && echo "  Build Tools: $(ls "$SDK_DIR/build-tools" | tr '\n' ' ')"
[ -d "$SDK_DIR/ndk" ] && echo "  NDK: $(ls "$SDK_DIR/ndk" | tr '\n' ' ')"

if command -v rustup >/dev/null 2>&1; then
  echo "Rust Targets: $(rustup target list --installed | tr '\n' ' ')"
fi

ADB="$SDK_DIR/platform-tools/adb"
if [ -x "$ADB" ]; then
  echo "Connected ADB Devices:"
  "$ADB" devices -l
fi
