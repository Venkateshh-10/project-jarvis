<div align="center">
  <img src="docs/assets/jarvis-hero.svg" alt="Project JARVIS — personal intelligence and native execution" width="100%" />
  <h1>Project JARVIS</h1>
  <p><strong>A local-first, voice-driven personal Android agent backed by Rust and Kotlin.</strong></p>
</div>

<div align="center">
  <code>ANDROID ARM64</code> &nbsp; <code>RUST + KOTLIN</code> &nbsp; <code>LOCAL-FIRST</code> &nbsp; <code>OWNER-CONTROLLED</code>
  <p>
    <a href="docs/ARCHITECTURE.md">Architecture</a> ·
    <a href="docs/SETUP_AND_BUILD.md">Setup</a> ·
    <a href="docs/FEATURE_MATRIX.md">Capabilities</a> ·
    <a href="docs/BENCHMARKS.md">Benchmarks</a> ·
    <a href="docs/SECURITY.md">Security</a>
  </p>
</div>

## Purpose

JARVIS is a personal automation engine designed to interpret instructions, select the fastest permitted execution path, act across compatible Android apps, and verify the outcome. Routine commands favor deterministic native execution; model-assisted reasoning is available for more complex requests.

> [!IMPORTANT]
> **Active development.** Performance and functionality evidence from the Android emulator is not proof of universal app compatibility or real-device performance. The Redmi Note 14 Pro+ 5G and HyperOS acceptance suite remains a separate milestone. Consult the [feature readiness matrix](docs/FEATURE_MATRIX.md) and [benchmark report](docs/BENCHMARKS.md) for the current verified scope.

## Architecture at a glance

![Agent execution model: input, intelligence selection, owner authorization, Android execution, and outcome verification](docs/assets/jarvis-agent-flow.svg)

The architecture separates interpretation from execution, authorization and verification. Read the [full architecture](docs/ARCHITECTURE.md) for data flow and cancellation states.

## Build and performance evidence

| Area | Evidence |
| --- | --- |
| Deterministic execution | Rust routing and Android native capability adapters |
| Offline inference and voice | Emulator test results and model configuration in the benchmark report |
| Responsiveness | Measured routing, first routine action and cancellation latency; device testing remains separate |
| Universal app use | General-purpose agent loop under development; app-specific compatibility requires testing |

[See measured results and limitations →](docs/BENCHMARKS.md)

## Highlights

- **Hybrid Rust + Kotlin Native Core** — Deterministic command engine, authorization kernel, workflow DAG engine, priority/parallel scheduler, idempotency ledger, MCP tool router, and redaction live in Rust (`rust/crates/*`), bridged via JNI (`libjarvis_core.so`) to a native Kotlin + Jetpack Compose Android app.
- **Universal Execution Engine** — Dynamically selects the fastest permitted backend:
  1. Native Android SDK & system APIs
  2. Intents, deep links, app shortcuts, shares & ContentProviders
  3. Authorized service APIs, AppFunctions & MCP
  4. Accessibility semantic UI-tree interaction
  5. Screen OCR / vision / coordinate fallback (consent-gated)
  6. Shizuku elevated operations (when owner-authorized)
  7. Authenticated ADB (development/approved operations only)
- **Cascading Intelligence (Never Waste an LLM Call)** —
  - **Level 0 (Rust Deterministic):** English-first command grammar and alias resolution, fuzzy matching, cached workflows — zero LLM calls.
  - **Level 1 (Lightweight Local ML):** Intent/entity extraction, embeddings, OCR, offline STT/VAD adapters.
  - **Level 2 (Local LLM):** Lazy-loaded, resource-budgeted adapter for quantized Gemma/Qwen/Phi runtimes (LiteRT-LM / ONNX Runtime / llama.cpp).
  - **Level 3 (Cloud Gateway):** Optional opt-in OpenAI-compatible provider with redaction, cost caps, timeouts, and failover.
- **Independent Authorization Kernel** — Separate from any LLM. Enforces capability profiles, per-app policies, risk tiers, scoped expiring tokens, prompt-injection fencing, duplicate-action suppression, and an out-of-band Emergency Stop.
- **Teach Once, Run Forever** — Parameterized workflow graphs with preconditions, postconditions, checkpoints, simulation/dry-run mode, drift repair suggestions, versioning, and rollback.
- **On-Device Developer Command Centre** — Live accessibility-tree inspector, screen/event monitor, capability registry with real availability, interactive tool tester with schema validation, workflow debugger, latency profiler (`p50`/`p95`/`p99`), model benchmark console, permission & Shizuku diagnostics, redacted logs, build metadata, and feature readiness matrix.
- **Thermal, Battery & Crash Resilience** — Adaptive `Performance`, `Balanced`, and `Battery` modes, checkpointed workflow recovery, encrypted backup envelopes, and schema-versioned local SQLite storage with FTS5.

## Repository Layout

| Path | Description |
| --- | --- |
| `rust/crates/jarvis-core` | Shared types, capability profiles, receipts, redaction, device metadata |
| `rust/crates/jarvis-policy` | Independent authorization kernel, risk tiers, tokens, prompt-injection fence, emergency stop |
| `rust/crates/jarvis-router` | Level 0 deterministic grammar (English-first), fuzzy matching, cascading router |
| `rust/crates/jarvis-workflow` | Workflow DAG engine, preconditions/postconditions, simulation, checkpoints, repair & versioning |
| `rust/crates/jarvis-scheduler` | Priority queue, parallel DAG scheduler, conflict detection, circuit breaker, idempotency |
| `rust/crates/jarvis-memory` | Local memory store schema, FTS5 search, aliases, routines, migration & encrypted backup format |
| `rust/crates/jarvis-mcp` | Typed Tool Registry (JSON schema), MCP JSON-RPC 2.0 server/client, plugin permission manifests |
| `rust/crates/jarvis-ffi` | Minimal-overhead JNI C-ABI bridge (`libjarvis_core.so`) |
| `android/` | Native Kotlin + Jetpack Compose Android application (`com.jarvis.agent`) |
| `workflows/` | Sample offline JSON workflow definitions |
| `scripts/` | Build, signing, and environment verification scripts |
| `docs/` | Architecture, research audit, security model, HyperOS guide, licenses, and feature matrix |

## Quick Start

```bash
# 1. Verify toolchain & connected devices
./scripts/verify_env.sh

# 2. Run Rust core unit tests & compile libjarvis_core.so (arm64-v8a)
./scripts/build_rust_android.sh

# 3. Build Android debug APK + SHA-256 checksum
./scripts/build_apk.sh debug
```

See [docs/SETUP_AND_BUILD.md](docs/SETUP_AND_BUILD.md) for signing, installation, upgrade, backup, and troubleshooting instructions.

## Documentation

- [Architecture & Data Flow](docs/ARCHITECTURE.md)
- [Reference Project Audit (incl. Rattle)](docs/RESEARCH.md)
- [Feature Readiness Matrix](docs/FEATURE_MATRIX.md)
- [Security & Authorization Kernel](docs/SECURITY.md)
- [Hardware Target & HyperOS Guide](docs/HARDWARE_AND_HYPEROS.md)
- [Source & Dependency License Inventory](docs/LICENSES.md)
- [Setup, Build & Deployment](docs/SETUP_AND_BUILD.md)
- [Sample Offline Workflows](docs/SAMPLE_WORKFLOWS.md)

## License

Apache License 2.0. See [LICENSE](LICENSE) and [docs/LICENSES.md](docs/LICENSES.md) for third-party license boundaries (notably, GPL-3.0 reference repositories were studied conceptually only and no code was copied).
