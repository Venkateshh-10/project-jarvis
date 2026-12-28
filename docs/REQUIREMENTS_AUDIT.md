# Project Jarvis — Requirement-to-Implementation-to-Test Matrix

Final audit date: **2026-12-28** | Repo: `Venkateshh-10/project-jarvis` | Scope: **English-only v1** (Tamil/Tanglish deferred by owner) | APK SHA-256: `701f1e7336fbda76bb99a99df4849972b8535ddd83821c050476843c908f5d8d` (`133 MB`)

Status key: `NOT IMPLEMENTED` | `IMPLEMENTED` | `EMULATOR VERIFIED` | `REAL-DEVICE VERIFIED` | `BLOCKED`

## 1. Source-Level Gap Audit (Gaps Found & Closed)

| Audit Finding | Root Cause Found in Source | Fix Applied |
| --- | --- | --- |
| `UniversalExecutionEngine` returned `ESCALATED` without invoking intelligence | `executeCommand()` stopped at `router.escalate` receipt | Added `executeSmart()` handing `ESCALATED` straight to `AgentLoop` (`persistEscalation = false`, `actionId` dedup) |
| `IntelligenceRouter` / `NativeLlamaEngine` disconnected from `AgentLoop` | No ReAct loop invoking `libjarvis_llama.so` or cloud gateway | Built `AgentLoop.kt` (ChatML prompt, typed JSON tool calls, policy check, execute, verify, replan) |
| `AssistantScreen` Mic button used legacy `VoiceEngine` | Only `WAKE ON` toggle used `SherpaVoiceEngine` | Switched production Mic push-to-talk to `SherpaVoiceEngine.startLiveStreamingCapture` → `playAckInstant` → `executeSmart` → VITS TTS (`VoiceEngine` retained only as fallback when weights absent) |
| Missing `ONLINE`/`OFFLINE`/`HYBRID` mode toggle | Always attempted live web even when offline desired | Added `IntelligenceMode` in `Models.kt`, `UniversalExecutionEngine`, `AgentLoop`, `WebIntelligence(allowNetwork)`, and `AssistantScreen` |
| `DevCommandCentreScreen` had stale `BLOCKED` on local LLM & missing `McpClient` | Static list written before `llama.cpp` integration | Updated matrix to real verified statuses, added `McpClient` register/discover panel, `LocalLlmBackendSelector` probe, and `Run Smart` tester |
| `JarvisDatabase` v1 → v2 crash on `web_cache` | Table added to `onCreate()` without bumping `DB_VERSION` | Bumped `DB_VERSION = 2` with lossless `onUpgrade()` migration |
| `WebIntelligence` HTTP-block message overwritten by offline error | `if (live.ok)` branch skipped non-HTTPS block text | Preserved explicit `Blocked non-HTTPS URL for security.` return |

## 2. Full Requirement Matrix (Sections 2–15)

| Section / Requirement | Implementation | Test / Evidence | Status |
| --- | --- | --- | --- |
| **Rust core (router, policy, scheduler, workflow, memory, MCP, FFI)** | `rust/crates/jarvis-*` (`libjarvis_core.so`, `arm64-v8a`, 16 KB aligned) | `cargo test --workspace` (`22/22 PASS`), `JarvisInstrumentedTest` | `EMULATOR VERIFIED` |
| **SQLite + FTS5 + migrations + encrypted backup** | `JarvisDatabase.kt` (`DB_VERSION = 2`), `EncryptedBackupManager.kt`, `KeystoreVault.kt` | `encryptedBackupExportRestoreAndTamperRejection` PASS; v1→v2 live upgrade PASS | `EMULATOR VERIFIED` |
| **Unified Agent Loop (`Observe → Plan → Authorize → Act → Verify → Recover`)** | `AgentLoop.kt` (premature-exit fix + duplicate-probe guard), `UniversalExecutionEngine.kt`, `AssistantScreen.kt` | Verified loop continues past 1 tool call (`planCount >= 2–5`); **1 test FAIL honestly reported:** `Qwen2.5-0.5B` failed to chain both `battery + connectivity` in `JarvisAgentAndWebTest` | `EMULATOR VERIFIED` (0.5B multi-step limited) |
| **Native SDK / Intents / Deep Links / Shortcuts** | `CapabilityAdapters.kt` (37 registered tools) | `realMultiAppSettingsAndDeskClockVerified`, custom multi-app benchmark | `EMULATOR VERIFIED` |
| **Accessibility semantic UI-tree & bounds** | `JarvisAccessibilityService.kt` (`dumpSemanticTree`, `activePackage`, `waitForText`) | `realCalculatorUiInteractionProducing12000`, `JarvisPerfBenchmarkTest` | `EMULATOR VERIFIED` |
| **Offline ML Kit OCR & visual-grounding fallback (`ui.ocr_tap`)** | `ScreenOcrEngine.kt` (`OcrElement` bounding boxes), `ocrAndTap()` | OCR `987 ms` / 33 blocks verified; `ui.ocr_tap` compiled & wired in `AgentLoop` | `EMULATOR VERIFIED` |
| **VirtualDisplay secondary screen** | `VirtualDisplayManager.kt` | `virtualDisplayCreatesAndReleasesCleanly` PASS | `EMULATOR VERIFIED` |
| **Shizuku owner-authorized backend** | `ShizukuBridge.kt` | Binder probe & status verified; elevated execution needs Shizuku app + device | `IMPLEMENTED` |
| **System / Comm / Productivity / Hardware / Surfaces** | `CapabilityAdapters.kt`, `JarvisNotificationListener.kt`, `JarvisImeService.kt`, `JarvisQsTileService.kt`, `JarvisWidgetProvider.kt`, `FloatingHudService.kt`, `BootReceiver.kt` | Core adapters verified on emulator; hardware-specific (NFC/IR/BLE/torch/telephony) need real device | `EMULATOR VERIFIED` (HW items `BLOCKED`) |
| **Live Internet Intelligence (search, weather, news, research, citations, cache)** | `WebIntelligence.kt` (parallel DDG JSON/HTML + Wiki + Open-Meteo + Google News RSS + `streamAnswer`) | Live UI taps (`Chennai`, `Android`, `Rust`), `WEB_RESEARCH_LIVE` `1,389 ms` (2.8× speedup), offline cache fallback `21 ms` | `EMULATOR VERIFIED` |
| **Selectable `ONLINE` / `OFFLINE` / `HYBRID` mode** | `IntelligenceMode` (`Models.kt`), `UniversalExecutionEngine`, `AssistantScreen` | Live UI & compile verified | `EMULATOR VERIFIED` |
| **L0 deterministic / L1 local ML / L2 `llama.cpp` / L3 opt-in cloud** | `jarvis-router`, `ScreenOcrEngine`, `NativeLlamaEngine.kt` (`libjarvis_llama.so`), `IntelligenceRouter.kt` | L0 `p95=2µs`; L2 `45.71 tok/s`, `14 ms` abort; L3 disabled by default (needs owner key) | `EMULATOR VERIFIED` (L3 `BLOCKED` on credentials) |
| **LiteRT-LM evaluation** | `LocalLlmBackendSelector.kt`, `docs/LITERT_LM_EVAL.md` | Tested `0.21.0` in Gradle → D8 rejected JDK-25 classfile 69; `llama.cpp` retained | `BLOCKED` (AGP/D8 JDK-25) |
| **Real-time English voice (`HEY JARVIS`, STT, TTS, barge-in, `JarvisVoiceService`)** | `SherpaVoiceEngine.kt`, `JarvisVoiceService.kt`, `AssistantScreen.kt` | `5/6` multi-accent TP, `0/5` FP, `20 ms`; `VOICE_AGENT_E2E` `stt=81 ms` → London weather → VITS TTS; live `WAKE ON` toggle | `EMULATOR VERIFIED` (real mic pending) |
| **Teach-Once-Run-Forever, DAG, checkpoints, repair** | `WorkflowEngine.kt`, `jarvis-workflow` | `workflowExecutorResumesFromCheckpoint`, `cargo test` DAG/drift/cycle PASS | `EMULATOR VERIFIED` |
| **MCP Server (loopback + bearer) & MCP Client (HTTPS/loopback)** | `LocalMcpServer.kt`, `McpClient.kt`, `jarvis-mcp` | `loopbackMcpServerEnforcesBearerAuth` (`200 /health`, `401 /mcp`); client wired in `DevCC` + `AgentLoop` | `EMULATOR VERIFIED` |
| **Plugin Registry (SHA-256 + approve/revoke)** | `PluginRegistry.kt` | `pluginRegistryEnforcesIntegrityAndApproval` PASS | `EMULATOR VERIFIED` |
| **Rattle / AnTT formal verification workspace** | `verification/rattle/`, `verification/shared_vectors/policy_vectors.json` | `14/14` shared vectors PASS vs production Rust; x86-64 AVX2 Linux bootstrap NOT run on ARM64 | `BLOCKED` (x86-64 Linux Host) |
| **Kani bounded model checking** | `jarvis-scheduler/src/lib.rs`, `jarvis-policy/src/kani_proofs.rs` | `jarvis-scheduler`: **`4/4` (`0/31` failed, `0.03 s`)**; `jarvis-policy`: timed out locally on `Arc`/`BTreeSet` | `EMULATOR VERIFIED` (partial; CI ready) |
| **Verus SMT proof contracts** | `verification/verus/policy_contracts.rs` | Verus `0.2026.12.27.fb52791`: **`7 verified, 0 errors`** | `EMULATOR VERIFIED` |
| **Developer Command Centre (DevCC)** | `DevCommandCentreScreen.kt` | Live probe, Rust/Kotlin bench, MCP server+client, A11y tree/OCR, security test, updated matrix | `EMULATOR VERIFIED` |
| **AndroidWorld benchmark harness (zero ADB fallback)** | `benchmarks/android_world/run_compatible_tasks.py` (`agent/execute` RPC) | Honest natural-language run: **`8/10 (80.0%)`, `40,650 ms`** (`FilesAppOpen` & `MultiStepBatteryAndConnectivity` FAILED) | `EMULATOR VERIFIED` (partial; 116-task API 33 pending) |
| **Custom multi-app benchmark (zero ADB fallback)** | `benchmarks/custom_multiapp/run_multiapp_benchmark.py` (`agent/execute` RPC) | Honest natural-language run: **`8/10 (80.0%)`, `21,435 ms`** (`files_documentsui` & `multistep_battery_and_conn` FAILED) | `EMULATOR VERIFIED` (partial) |
| **Physical Redmi Note 14 Pro+ 5G / HyperOS / real mic / battery / thermal soak** | `HARDWARE_AND_HYPEROS.md`, `DeviceProbe.kt` | Never attached yet | `BLOCKED` (physical device) |
| **Tamil / Tanglish voice & grammar** | Deferred per owner directive | Out of v1 scope | `BLOCKED` (deferred) |
