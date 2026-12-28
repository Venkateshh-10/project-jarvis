#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LLAMA_DIR="${LLAMA_CPP_DIR:-/Users/venkatesh/.gemini/antigravity/scratch/jarvis-deps/llama.cpp}"
SDK_DIR="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
NDK_DIR="${ANDROID_NDK_HOME:-$(find "$SDK_DIR/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)}"
BUILD_DIR="${ROOT_DIR}/build-llama-arm64"

if [ ! -d "$LLAMA_DIR" ]; then
  echo "Cloning llama.cpp..."
  mkdir -p "$(dirname "$LLAMA_DIR")"
  git clone --depth 1 https://github.com/ggml-org/llama.cpp.git "$LLAMA_DIR"
fi

echo "=== Configuring llama.cpp + jarvis_llama JNI (arm64-v8a, API 28, 16KB aligned) ==="
cmake -S "$ROOT_DIR/android/app/src/main/cpp" -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_CPP_DIR="$LLAMA_DIR" \
  -DGGML_CPU_KLEIDIAI=OFF

cmake --build "$BUILD_DIR" --target jarvis_llama -j "$(sysctl -n hw.ncpu)"

OUT_DIR="$ROOT_DIR/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
cp "$BUILD_DIR/libjarvis_llama.so" "$OUT_DIR/libjarvis_llama.so"
ls -lh "$OUT_DIR/libjarvis_llama.so"
shasum -a 256 "$OUT_DIR/libjarvis_llama.so"
