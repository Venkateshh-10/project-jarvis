# Requirement-to-Implementation Feature Matrix (English Scope)

**Language scope:** English-only focus (Tamil/Tanglish deferred by owner).
Status taxonomy (**no fake success**):
- **Emulator verified (offline)** — Verified live on `emulator-5554` (Android 15 `arm64-v8a`, Wi-Fi + mobile data disabled).
- **Implemented** — Real code compiled and packaged; awaits runtime permission or physical hardware.
- **Pending physical device** — Requires your Redmi Note 14 Pro+ 5G (or optional cloud credentials).

| Master Spec Requirement | Status | Concrete Evidence / Pending Item |
| --- | --- | --- |
| Rust workspace (8 crates, JNI, 16 KB aligned) | Emulator verified (offline) | 21/21 unit tests; `libjarvis_core.so` (724 KB, `0x4000`) |
| Real in-process on-device LLM (`llama.cpp`) | Emulator verified (offline) | `libjarvis_llama.so` (7.0 MB, `0x4000`), **Qwen2.5-0.5B-Instruct Q4_K_M**: `6.36–41.47 tok/s`, TTFT `123–648 ms` |
| Model downloader & SHA-256 verifier | Implemented | `ModelManager.kt` resumable HTTP, `StatFs` check, SHA-256 verify, Load/Unload UI |
| Offline streaming STT (Sherpa-ONNX Zipformer EN 20M) | Emulator verified (offline) | `325–591 ms` on real human `0.wav` and spoken command |
| Offline wake word (Sherpa-ONNX KWS `zipformer2` 3.3M) | Emulator verified (offline) | **Real human speech `LIGHT UP`: `detected=true` in `169 ms`**, negative control **`detected=false` (`115 ms`)**. Synthetic `"Hey Jarvis"` missed threshold `0.2` — real-mic tuning pending on physical phone |
| Offline neural TTS (Sherpa-ONNX `vits-ljs`) | Emulator verified (offline) | `48,384 samples @ 22,050 Hz`, sentence-chunked callback streaming |
| **Complete Voice → Action → Voice pipeline** | Emulator verified (offline) | **`total=3,047–4,016 ms`** offline (`stt=459ms → route=9µs → policy=36µs → exec=10ms → tts=3,049ms`) |
| **Real Calculator UI interaction (`250 × 48`)** | Emulator verified (offline) | `CalculatorTestActivity` (debug-only): physical taps `2, 5, 0, ×, 4, 8, =` → **`12000`** |
| **Speech, LLM & Workflow interruptions** | Emulator verified (offline) | TTS `cancelled=true` (`2,550–3,938 ms`), LLM `cancelled=true` (`721–3,947 ms`), Workflow `CANCELLATION_CONFIRMED` (`0/2` steps) |
| Offline ML Kit Screen OCR | Emulator verified (offline) | `takeScreenshot` → ML Kit OCR: `987 ms`, 33 blocks |
| Pre-LLM prompt-injection fence & Policy Kernel | Emulator verified (offline) | Blocked untrusted override pre-LLM in `10 ms` |
| Encrypted Keystore backup export, restore & tamper check | Emulator verified (offline) | `AES-256-GCM` `JVBK` round-trip + tamper rejection PASS |
| Loopback MCP server (`127.0.0.1:47890`, 39 tools) | Emulator verified (offline) | HTTP 200 `/health`, HTTP 401 unauth `/mcp` |
| Parallel Workflow DAG + checkpoint resume | Emulator verified (offline) | `run-f3b3d3c8` (3/3 steps) + resume test PASS |
| Sandboxed Plugin Registry (SHA-256 + approve/revoke) | Emulator verified (offline) | `pluginRegistryEnforcesIntegrityAndApproval` PASS |
| Android `VirtualDisplay` manager | Emulator verified (offline) | Create/inspect/release PASS (3rd-party app launch needs Shizuku) |
| Multi-app navigation: Settings & DeskClock Timer | Emulator verified (offline) | Settings `516–2,404 ms`, DeskClock `2,463–12,432 ms` |
| 36 Native Android adapters & surfaces (IME, QS Tile, Widget, HUD, Boot) | Implemented | Compiled & packaged; runtime-gated permissions need grant on phone |
| Tamil / Tanglish support | Deferred | Explicitly deferred by owner (English-only focus) |
| Opt-in Level 3 Cloud Gateway | Implemented | Disabled by default; HTTPS + Keystore + Rust redaction + budget; optional user credentials |
| Shizuku elevated ops & virtual display app launch | Implemented | `dev.rikka.shizuku:api` wired; requires Shizuku authorized on physical phone |
| Physical Redmi Note 14 Pro+ 5G & HyperOS validation | Pending physical device | Real SoC/RAM/IR/NFC/USB-OTG/BLE, HyperOS autostart, real mic wake word, battery drain, thermal soak, Google/Xiaomi Calculator UI |
