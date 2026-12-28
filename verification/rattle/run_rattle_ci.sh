#!/usr/bin/env bash
set -euo pipefail
ARCH="$(uname -m)"
if [ "$ARCH" != "x86_64" ]; then
  echo "SKIP: Anthropic Rattle/AnTT requires x86_64 Linux with AVX2 (current host: $ARCH)."
  exit 0
fi
if [ ! -d /opt/rattle ]; then
  git clone --depth 1 https://github.com/anthropics/rattle.git /opt/rattle
fi
cd /opt/rattle/antt
cargo build --release -p antt -p antt-core
echo "AnTT built cleanly. See verification/rattle/README.md to run full 4-6h Rattle bootstrap on >=32 GiB RAM."
