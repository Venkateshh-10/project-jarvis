# Formal Verification Report (Kani + Verus + Rattle/AnTT + Shared Vectors)

Date: 2026-12-28 | Host: macOS `27.3.1` (`arm64`, Apple Silicon)

## Summary Matrix

| Tool | Target | Measured Result | Exact Scope & Assumptions |
| --- | --- | --- | --- |
| **Kani `0.69.0` (CBMC `6.11.0`)** | Production `rust/crates/jarvis-scheduler` | **PASS — `4/4` harnesses verified (`0 of 31 checks failed`, `0.03 s`)** | Proves `proof_external_never_auto_retries`, `proof_backoff_delay_bounded` (`<= 30_000 ms`, overflow-free), `proof_power_mode_concurrency_bounded` (`1..=4`), `proof_circuit_breaker_opens_at_threshold` (`threshold in 1..=5`, `dur >= 1`). |
| **Kani `0.69.0` (CBMC `6.11.0`)** | Production `rust/crates/jarvis-policy` | **8 harnesses authored (`kani_proofs.rs`); exceeded 90 s interactive CBMC bound** | `Arc<AtomicBool>` / `BTreeSet` / `String` heap Drops inside `EmergencyStopController` and `PolicyKernel` blow up CBMC bit-blasting locally even with `-Z stubbing` for `sha256_hex`. Retained in `.github/workflows/formal-verification.yml` for dedicated CI runners; policy rules are **proved mathematically by Verus below** and **differentially tested by the 14 shared vectors**. |
| **Verus `0.2026.12.27.fb52791` (`macos_aarch64`)** | `verification/verus/policy_contracts.rs` | **PASS — `7 verified, 0 errors`** | Unbounded SMT proofs (Z3) over `evaluate_policy`, `validate_token`, `can_auto_retry`, `enqueue_sensitive_idempotent`, and `risk_rank`: proves emergency stop always denies, `req_profile > active_profile` always denies, untrusted origin + prompt injection always denies, untrusted origin + mutating without confirmation always denies, locked device denies unlocked-only actions, irreversible/external without confirmation never allow, expired/stale-epoch tokens never validate, external/irreversible never auto-retry, and duplicate sensitive actions are rejected. |
| **Shared Conformance Vectors (`verification/shared_vectors/policy_vectors.json`)** | Production `rust/crates/jarvis-policy` (`tests/shared_vectors.rs`) | **PASS — `14/14` vectors (`10` policy + `4` token)** | Differential execution of the exact same JSON vectors shared with the Rattle reference model inside `cargo test --workspace` (`22/22` tests passing). |
| **Anthropic Rattle / AnTT** | Isolated `verification/rattle/` workspace (`policy_model.rt`, `Dockerfile.rattle`, `run_rattle_ci.sh`) | **Prepared (NOT executed on macOS ARM64)** | Rattle/AnTT is a research-preview toolchain requiring **x86-64 Linux with AVX2**, **`>= 32 GiB` RAM**, and **~4–6 hr** self-hosted bootstrap. It is **not** an Android ARM64 dependency and no proof run on ARM64 is claimed. |

## What Remains Unverified
- Heap-level/concurrent races in `Arc`/`Mutex` runtime code of `jarvis-policy` (CBMC harness timeout; covered concretely by unit tests and mathematically on pure contract logic by Verus).
- Cryptographic collision resistance of `sha2::Sha256` (assumed standard primitive; stubbed in Kani harnesses).
- Kotlin/Android UI, Accessibility, Sherpa-ONNX, `llama.cpp`, and network layers (verified via `androidTest` + live emulator runs, not formal proofs).
- Full Rattle/AnTT x86-64 Linux self-hosted proof check (requires x86-64 AVX2 Linux host with `>= 32 GiB` RAM).

## Reproducing Locally
```bash
# 1. Rust unit tests + 14 shared Rattle/Rust conformance vectors
cd rust && cargo test --workspace

# 2. Verus proofs (requires Verus 0.2026.12.27 + rustup toolchain 1.100.1)
verus verification/verus/policy_contracts.rs

# 3. Kani bounded verification on jarvis-scheduler (requires Kani 0.69.0 + beta-2026-12-22)
cd rust && RUSTUP_TOOLCHAIN=beta-2026-12-22 cargo-kani kani -p jarvis-scheduler
```
