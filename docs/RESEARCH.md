# Reference Project Audit

Before scaffolding Project Jarvis, the following repositories referenced in the engineering specification were queried directly via the GitHub API on **2026-12-28** to verify activity, license, architecture, and suitability.

> **Important:** README claims were never treated as proof of production readiness. No source code from GPL-3.0 or unlicensed repositories was copied into Project Jarvis.

| Repository | Language | License | Stars | Last Push (UTC) | Key Findings & Architectural Takeaways | Reuse Decision |
| --- | --- | --- | --- | --- | --- | --- |
| `zephyr7030/DroidBridge` | Rust + Kotlin | Apache-2.0 | 80 | 2026-12-27 | On-device MCP server for Android (Accessibility/Shizuku or root edition), second-screen/virtual display workflow execution, saved automations, `rust/` multi-crate workspace, explicit security policy covering token scoping, expiry, and log redaction. | **Architectural inspiration** (Rust + Kotlin + on-device MCP + virtual display + strict security boundary). Clean-room implementation in Project Jarvis. |
| `imoonkey/closepaw` | Kotlin | Apache-2.0 | 76 | 2026-06-05 | Native Jetpack Compose Android phone-use agent (`minSdk 31`, `targetSdk 36`), Shizuku-backed virtual display, floating **Smart Capsule** overlay with step indicators and pause/takeover/stop controls. | **Architectural inspiration** (floating overlay UX, pause/takeover/stop controls, Compose + Shizuku layering). Clean-room implementation. |
| `judejulius/jarvis` | Kotlin | **GPL-3.0** | 87 | 2026-12-21 | Hands-free Android voice assistant with offline STT and local/cloud LLM support; explicitly reviews sensitive sends (e.g., draft message for owner review before tapping Send). | **Conceptual reference only — NO code copied** (GPL-3.0 copyleft incompatible with Apache-2.0 core). |
| `droidrun/mobilerun-agents` | Python | MIT | 493 | 2026-12-26 | Local agent runtime supporting fast decision model, planner/executor split, and **macro replay with agent handoff** plus benchmark harnesses. | **Conceptual reference** for Level 0 cached workflow replay with LLM fallback on drift. |
| `bedda-tech/deft` | TypeScript | MIT | 18 | 2026-12-24 | React Native wrapper around on-device Whisper STT + accessibility tree + LLM. README transparently notes its demo used a cloud model while on-device Gemma 4 path was still maturing. | **Confirms caution**: benchmark real on-device inference before claiming parity; avoid JS/React Native overhead for our hot path. |
| `aellnxin/AutoGLM-Aura` | Kotlin | `NOASSERTION` (README badge says Apache-2.0) | 32 | 2026-01-09 | Native Android Open-AutoGLM client with Shizuku binder mode, virtual screen execution, and Turbo (single-model) vs Deep (Orchestrator+Worker) modes. | **Conceptual reference only** (unclear GitHub SPDX metadata; clean-room design). |
| `lukehuntley/byo-ai-assistant` | None detected | `NONE` | 0 | 2026-09-13 | Minimal/empty placeholder repository with no detected license or code. | **Do not use.** |
| `anthropics/rattle` | Rust | Apache-2.0 | 33,876 | 2026-12-17 | Research preview of a Rust-like dependently-typed formally verified language. Explicitly states: *"Research preview. Not maintained and not accepting contributions. Not security audited."* | **NOT a production dependency or Android ARM64 runtime.** Candidate only for separate future formal-verification experiments on isolated policy/state-machine specs. |

## Platform & Ecosystem Standards Studied

- **Android Accessibility Service** (`AccessibilityService` / `AccessibilityNodeInfo`): semantic UI tree inspection, global actions, node actions, event-driven updates (avoid polling).
- **Android AppFunctions / Intents / Shortcuts / ContentProviders**: preferred over simulated taps whenever a structured native path exists.
- **VoiceInteractionService**: optional default digital assistant role integration.
- **MediaProjection**: consent-gated screen capture required before OCR/vision fallback.
- **Shizuku**: owner-authorized Binder-level elevated execution without rooting the daily phone.
- **Android NDK / Rust cross-compilation (`aarch64-linux-android`)**: native performance with 16 KB page-size alignment for Android 15+.
- **Offline Voice & Mobile Inference Candidates**: Sherpa-ONNX / Whisper / Vosk (STT), Kokoro / Android native TTS (TTS), LiteRT-LM / ONNX Runtime / llama.cpp (local LLM). Abstracted behind pluggable runtime adapters so real-device benchmarks choose the fastest backend.
