# Architecture & Data Flow — Project Jarvis

Project Jarvis separates **interpretation** (AI/ML) from **authorization, execution, verification, and recording** (deterministic Rust core + native Android adapters).

## High-Level Layered Architecture

```mermaid
flowchart TD
    User["Owner (Voice / Text / Widget / QS Tile / IME / Hardware Key)"] --> Surfaces["Native Interaction Surfaces (Kotlin)"]
    Surfaces --> Voice["Real-Time Voice Engine (Offline STT / VAD / Barge-in / TTS)"]
    Surfaces --> Runtime["JarvisRuntime Coordinator (Kotlin)"]
    Voice --> Runtime

    Runtime --> Bridge["JNI Bridge (libjarvis_core.so)"]
    Bridge --> L0["Level 0: Rust Deterministic Router (EN / Tamil / Tanglish)"]
    L0 -->|Miss| L1["Level 1: Lightweight Local ML (Intent / OCR / Embeddings)"]
    L1 -->|Complex / Low Conf| L2["Level 2: Local LLM Adapter (LiteRT-LM / ONNX / llama.cpp)"]
    L2 -->|Opt-in Escalation| L3["Level 3: Cloud Gateway (Redacted OpenAI-Compatible API)"]

    L0 -->|Typed ActionProposal| Policy["Independent Authorization Kernel (jarvis-policy)"]
    L1 -->|Typed ActionProposal| Policy
    L2 -->|Untrusted ActionProposal| Policy
    L3 -->|Untrusted ActionProposal| Policy

    Policy -->|"Emergency Stop / Risk Tier / Prompt-Injection Fence"| Decision{"Authorized?"}
    Decision -->|Needs Approval| Prompt["Owner Confirmation Sheet / Lock-Screen Check"]
    Decision -->|Denied| ReceiptDenied["ActionReceipt (Denied + Reason)"]
    Decision -->|Allowed + Scoped Token| Sched["Priority DAG Scheduler (jarvis-scheduler)"]

    Sched --> Engine["Universal Execution Engine (Kotlin)"]
    Engine --> B1["1. Native Android SDK & System APIs"]
    Engine --> B2["2. Intents, Deep Links, Shortcuts & ContentProviders"]
    Engine --> B3["3. AppFunctions & Authenticated MCP (jarvis-mcp)"]
    Engine --> B4["4. Accessibility Semantic UI Tree"]
    Engine --> B5["5. Screen OCR / Vision Fallback (Consent-Gated)"]
    Engine --> B6["6. Shizuku Elevated Ops (Owner-Authorized)"]
    Engine --> B7["7. Authenticated ADB (Dev Mode Only)"]

    B1 & B2 & B3 & B4 & B5 & B6 & B7 --> Verify["Postcondition Verifier & Idempotency Ledger"]
    Verify --> Store["SQLite + FTS5 + Encrypted Keystore Vault"]
    Verify --> Audit["Redacted Local Audit Log & Telemetry"]
    Audit --> DevCC["On-Device Developer Command Centre"]
```

## Intelligence Routing Cascade

```mermaid
flowchart LR
    Input["Recognized Command / Event"] --> L0{"Level 0 Grammar & Cached Workflow"}
    L0 -->|Match| Exec["Zero-LLM Native Execution (<100ms target)"]
    L0 -->|No Match| L1{"Level 1 Local ML Classifier"}
    L1 -->|High Confidence| Policy["Policy Kernel -> Execute"]
    L1 -->|Ambiguous| L2{"Level 2 Local LLM (Lazy-Loaded)"}
    L2 -->|Solved within Budget| Policy
    L2 -->|Needs Reasoning + Cloud Allowed| L3["Level 3 Cloud (Redacted Context)"]
    L3 --> Policy
```

## Cancellation & Emergency Stop State Machine

The Emergency Stop runs independently of any LLM or cloud call.

```mermaid
stateDiagram-v2
    [*] --> Running
    Running --> Completed : All steps verified
    Running --> CancellationRequested : Stop signal / voice / hardware trigger
    CancellationRequested --> CancellationConfirmed : Epoch bumped & active dispatcher halted; no further dispatch
    CancellationRequested --> CancellationUnconfirmed : In-flight external OS/app action has not yet returned
    CancellationUnconfirmed --> CancellationConfirmed : In-flight call settled (receipt records committed vs skipped)
    Completed --> [*]
    CancellationConfirmed --> [*]
```

## Rust ↔ Kotlin Boundary Design

- **Minimize JNI crossings**: Batch routing, policy check, idempotency reservation, and workflow step transitions into compact JSON payloads across a single JNI boundary (`JarvisNativeBridge`).
- **Isolated failure domains**: Any panic inside Rust is caught with `std::panic::catch_unwind` before crossing the C-ABI boundary so a core error never crashes the host Android process.
- **Measurable hot path**: Every command records stage timings (`stt_ms`, `route_ms`, `policy_ms`, `plan_ms`, `exec_ms`, `verify_ms`) so the Developer Command Centre can compare Rust-backed vs Kotlin-only routing directly on device.
- **No dynamic shell for models**: Models emit typed `ActionProposal` structs validated against JSON schemas in `jarvis-mcp` and checked by `jarvis-policy` before dispatch.

## Data Persistence & Migrations

- **Transactional SQLite (Android built-in SQLite + FTS5)** with explicit `schema_version` migrations (`v1` initial schema with `memory_entries`, `memory_fts`, `workflows`, `workflow_versions`, `workflow_checkpoints`, `idempotency_ledger`, `audit_log`, `device_app_map`, `latency_samples`, `capability_policies`).
- **Android Keystore (`AES-256-GCM`)** wraps secrets (API tokens, backup encryption keys, MCP bearer tokens) via `KeystoreVault`.
- **Encrypted Backup Envelope (`JVBK` format)** stores schema version, salt/IV, ciphertext, and SHA-256 integrity checksum for safe upgrades and restores.
