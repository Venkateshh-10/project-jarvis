#!/usr/bin/env bash
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$ROOT_DIR/android/app/libs"
OUT="$ROOT_DIR/android/app/libs/sherpa-onnx-2.0.4.aar"
if [ ! -f "$OUT" ]; then
  curl -sL -o "$OUT" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
fi
ls -lh "$OUT"
shasum -a 256 "$OUT"
