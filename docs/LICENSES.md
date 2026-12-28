# Source & Dependency License Inventory

Project Jarvis itself is licensed under **Apache License 2.0**.

## Rust Workspace Crates

| Crate | Purpose | License |
| --- | --- | --- |
| `serde` / `serde_derive` | Typed serialization | MIT OR Apache-2.0 |
| `serde_json` | JSON / JSON-RPC / Schema payloads | MIT OR Apache-2.0 |
| `thiserror` | Typed error definitions | MIT OR Apache-2.0 |
| `sha2` | Deterministic SHA-256 checksums & idempotency keys | MIT OR Apache-2.0 |
| `hex` | Hex encoding for digests | MIT OR Apache-2.0 |
| `jni` (in `jarvis-ffi` only) | Safe JNI bindings to Android Kotlin runtime | MIT OR Apache-2.0 |

## Android Application Dependencies

| Dependency | Purpose | License |
| --- | --- | --- |
| AndroidX Core KTX / Lifecycle / Activity Compose | Android platform integration | Apache-2.0 |
| Jetpack Compose BOM / Material 3 / Material Icons Extended | Native dark UI & Developer Command Centre | Apache-2.0 |
| AndroidX Navigation Compose | Screen navigation | Apache-2.0 |
| AndroidX WorkManager | Deferred/event-driven background work | Apache-2.0 |
| Kotlin Coroutines Android | Structured async concurrency | Apache-2.0 |
| Kotlinx Serialization JSON | Typed Kotlin serialization | Apache-2.0 |
| `dev.rikka.shizuku:api` / `provider` | Optional Shizuku binder integration | Apache-2.0 |
| `com.google.mlkit:text-recognition` | Bundled offline on-device OCR | Apache-2.0 |
| `k2-fsa/sherpa-onnx` v2.0.4 AAR | Offline streaming STT, KWS wake word, VITS TTS | Apache-2.0 |
| `ggml-org/llama.cpp` `b13742` (`libjarvis_llama.so`) | In-process GGUF LLM inference engine | MIT |
| `Qwen/Qwen2.5-0.5B-Instruct-GGUF` (downloaded separately) | Quantized local LLM weights | Apache-2.0 |
| `vits-ljs` / `sherpa-onnx` voice packs (downloaded separately) | Offline speech model weights | Open / Apache-2.0 |
| JUnit 4 / UIAutomator / AndroidX Test (test only) | Unit & instrumentation testing | EPL-1.0 / Apache-2.0 |

## Optional Runtime Integrations (Not Bundled as Weights)

- **Shizuku API** (Apache-2.0) — optional owner-authorized elevated operations.
- **LiteRT-LM / ONNX Runtime / llama.cpp** — pluggable local inference backends (model weights downloaded separately by owner, respecting each model's license such as Gemma/Qwen/Phi terms).
- **Sherpa-ONNX / Whisper / Vosk / Kokoro** — pluggable offline voice backends.

## Reference Repositories Studied (Zero Code Copied)

- `zephyr7030/DroidBridge` — Apache-2.0 (conceptual reference)
- `imoonkey/closepaw` — Apache-2.0 (conceptual reference)
- `judejulius/jarvis` — GPL-3.0 (conceptual reference ONLY; no code copied to avoid copyleft contamination)
- `droidrun/mobilerun-agents` — MIT (conceptual reference)
- `bedda-tech/deft` — MIT (conceptual reference)
- `aellnxin/AutoGLM-Aura` — unclear SPDX metadata (conceptual reference only)
- `anthropics/rattle` — Apache-2.0 (evaluated only; NOT included as a dependency)
