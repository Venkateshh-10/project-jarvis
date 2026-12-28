# Isolated Rattle / AnTT Formal Verification Workspace

This workspace is intentionally **isolated** from the Android ARM64 build.

## Platform Constraints (Honest Status)
- **Anthropic Rattle / AnTT** (`https://github.com/anthropics/rattle`) is a research-preview toolchain requiring **x86-64 Linux with AVX2**, **`>= 32 GiB` RAM**, and **~4–6 hours** for the full self-hosted compiler bootstrap (`./bootstrap.sh`).
- Building the standalone **AnTT proof checker** takes ~15 minutes and ~9 GiB RAM on x86-64 Linux.
- **macOS ARM64 (Apple Silicon) and Android ARM64 are NOT supported natively by Rattle/AnTT.**

## What IS Verified Locally Today
- **Shared Conformance Vectors (`verification/shared_vectors/policy_vectors.json`)**: 10 policy decision vectors + 4 token expiry/epoch vectors covering all 6 critical properties:
  1. Restricted actions require valid owner authorization.
  2. Expired approval tokens cannot be reused.
  3. Cancellation (Emergency Stop & epoch bump) prevents new action dispatch.
  4. Workflows cannot exceed their permission/profile scope.
  5. Duplicate sensitive actions are rejected (plus `jarvis-scheduler` Kani proof).
  6. Untrusted screen, web, notification, and MCP content cannot grant privileges.
- Production Rust differential conformance runs in CI and locally via `cargo test -p jarvis-policy --test shared_vectors`.
- Native ARM64 machine-checked proofs run directly on this machine via **Kani 0.69.0** (bounded model checking on production `jarvis-policy` & `jarvis-scheduler`) and **Verus** (`verification/verus/policy_contracts.rs`).

## Running on x86-64 Linux (AVX2)
```bash
docker build -f Dockerfile.rattle -t jarvis-rattle-check .
docker run --rm jarvis-rattle-check
```
Or via GitHub Actions `workflow_dispatch` on `.github/workflows/formal-verification.yml`.
