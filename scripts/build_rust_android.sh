#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
NDK_DIR="${ANDROID_NDK_HOME:-$(find "$SDK_DIR/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)}"

export PATH="$HOME/.cargo/bin:$PATH"

echo "=== Rust Core Unit Tests ==="
(cd "$ROOT_DIR/rust" && cargo test --workspace)

if [ -z "$NDK_DIR" ] || [ ! -d "$NDK_DIR" ]; then
  echo "ERROR: Android NDK not found under $SDK_DIR/ndk"
  exit 1
fi

HOST_TAG="$(ls "$NDK_DIR/toolchains/llvm/prebuilt" | head -n 1)"
TC_BIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
API_LEVEL=28

LINKER_ARM64="$TC_BIN/aarch64-linux-android${API_LEVEL}-clang"
AR_ARM64="$TC_BIN/llvm-ar"

if [ ! -x "$LINKER_ARM64" ]; then
  echo "ERROR: Expected NDK linker missing: $LINKER_ARM64"
  exit 1
fi

echo "=== Cross-compiling libjarvis_core.so (aarch64-linux-android, API $API_LEVEL, 16KB aligned) ==="
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER_ARM64"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$AR_ARM64"
export CC_aarch64_linux_android="$LINKER_ARM64"
export AR_aarch64_linux_android="$AR_ARM64"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

(cd "$ROOT_DIR/rust" && cargo build -p jarvis-ffi --release --target aarch64-linux-android)

OUT_DIR="$ROOT_DIR/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
cp "$ROOT_DIR/rust/target/aarch64-linux-android/release/libjarvis_core.so" "$OUT_DIR/libjarvis_core.so"
ls -lh "$OUT_DIR/libjarvis_core.so"
shasum -a 256 "$OUT_DIR/libjarvis_core.so"
