# Requirement-to-Implementation Feature Matrix (English Scope)

**Language scope:** English-only focus (Tamil/Tanglish deferred by owner).

| Requirement / Target | Status | Measured Evidence |
| --- | --- | --- |
| `HEY JARVIS` wake word (multi-accent EN, pos/neg) | Emulator verified (offline) | **`▁HE Y ▁JA R VI S :2.0 #0.10`: `5/6` TP** (`Aman`, `Daniel`, `Samantha`), **`0/5` FP**, **`20–21 ms`**, real human `0.wav` `LIGHT UP` **`62 ms`** |
| Routine routing (`p95 < 10 ms`) | Emulator verified (offline) | **`p50=1µs`, `p95=2µs`, `p99=3µs`** (1,000 iter) |
| First routine action (`p95 < 500 ms`) | Emulator verified (offline) | **`p50=2ms`, `p95=5ms`, `p99=9ms`** (25 warm runs) |
| Spoken acknowledgment (`< 500 ms`) | Emulator verified (offline) | **Pre-warmed ack cache: `0 ms`**, **dynamic uncached `vits-ljs` `4t`: `323 ms`** |
| Emergency stop (`< 100 ms` silence + dispatch halt) | Emulator verified (offline) | **`53 ms` total (`silenceCall=0ms`, `CANCELLATION_CONFIRMED`)** |
| `llama.cpp` mid-prefill abort (`ggml_abort_callback`) | Emulator verified (offline) | **`cancelled=true` in `14 ms`** (down from `3,947 ms`) |
| `llama.cpp` Qwen2.5-0.5B-Instruct Q4_K_M (`4t`) | Emulator verified (offline) | **`45.71 tok/s`**, TTFT **`99 ms`**, load **`199 ms`**, clean unload (`552 MB → 9 MB`) |
| Offline Streaming STT (`Zipformer EN 20M`, `2t`) | Emulator verified (offline) | **`52–86 ms`** (3.6× faster than `4t`) |
| Offline Neural TTS (`vits-ljs`, `4t`, chunked) | Emulator verified (offline) | **`323 ms`** dynamic short phrase; sentence-chunked interrupt |
| UI automation without fixed sleeps (`250 × 48 = 12000`) | Emulator verified (offline) | **`p50=3,971 ms` / `min=2,784 ms`** (down from `11,641 ms`) |
| ML Kit offline OCR (`takeScreenshot`) | Emulator verified (offline) | `987 ms`, 33 text blocks |
| Pre-LLM prompt-injection fence & Policy Kernel | Emulator verified (offline) | Blocked untrusted override pre-LLM in `10 ms` |
| Keystore `AES-256-GCM` backup export/restore/tamper | Emulator verified (offline) | Round-trip + tamper rejection PASS |
| Loopback MCP server (`127.0.0.1:47890`) | Emulator verified (offline) | HTTP `200 /health`, HTTP `401` unauth `/mcp` |
| Parallel Workflow DAG + checkpoint resume | Emulator verified (offline) | `run-f3b3d3c8` + resume test PASS |
| Plugin Registry (SHA-256 + approve/revoke) | Emulator verified (offline) | PASS |
| `VirtualDisplay` manager | Emulator verified (offline) | Create/release PASS |
| `AgentLoop` (ReAct + `SubgoalTracker` + `ToolSchemaRegistry` + balanced JSON parser) | Emulator verified (in-app + test) | **`0.5B` default: 5/5 (41.1 s, +532 MB RSS)** vs `1.5B` 5/5 (115.6 s, +1,102 MB RSS); rejects hallucinated args & premature `done:true`; passes unseen 2-step & 3-step goals |
| Live Web Intelligence (weather, news, research, citations) | Emulator verified (in-app + test) | Open-Meteo (`2,055–2,070 ms`), Google News RSS (`1,102–1,878 ms`, 4 clickable sources), Wikipedia/DDG (`3,862 ms`, 2 sources); non-HTTPS blocked; web prompt-injection fenced |
| Web SQLite Cache (`DB_VERSION = 2` migration) & Offline Fallback | Emulator verified (in-app + offline) | `v1 → v2` upgrade lossless; `2–5 ms` lookup (`21 ms` offline UI tap with Wi-Fi + data off) |
| Hands-Free `JarvisVoiceService` (`HEY JARVIS` + STT + Agent + TTS) | Emulator verified (in-app + test) | Live `WAKE ON` foreground `microphone` service toggle + `ACTION_STOP` halt + unseen voice weather E2E (`stt=81 ms`, `total=4,185 ms`) |
| `AssistantScreen` live trace chips & Emergency Stop | Emulator verified (in-app) | Live `[OBSERVE]/[PLAN]/[ACT]/[VERIFY]/[ANSWER]` chips, clickable `↗` sources, auto-scroll newest receipt, unified STOP halting voice/service/LLM/engine |
| `McpClient` (authenticated JSON-RPC 2.0 client) | Implemented & compiled | HTTPS / loopback-only, Keystore bearer auth, Rust `redact` + `untrusted_mcp_peer` injection fence, wired into `AgentLoop` (`mcp.call`) |
| OCR visual-grounding fallback (`ui.ocr_tap`) | Implemented & compiled | ML Kit line bounding boxes (`ScreenOcrEngine`) + `JarvisAccessibilityService.ocrAndTap()` + automatic fallback on semantic tap miss in `AgentLoop` |
| Multi-source concurrent `WebIntelligence` + streaming | Emulator verified (in-app + test) | Parallel DDG JSON/HTML + Wikipedia (`3,862 ms → 1,389 ms`, **2.8× faster**), `streamAnswer()` Flow, Open-Meteo (`426 ms` cold, `6 ms` cache) |
| Formal verification — Verus (`policy_contracts.rs`) | Machine-checked PASS | Verus `0.2026.12.27.fb52791` (`macos_aarch64`): **`7 verified, 0 errors`** |
| Formal verification — Kani (`jarvis-scheduler` / `jarvis-policy`) | Partial PASS (`scheduler` 4/4) | Kani `0.69.0` (`CBMC 6.11.0`): `jarvis-scheduler` **`4/4` (`0/31` checks failed, `0.03 s`)**; `jarvis-policy` 8 harnesses authored (exceeded 90 s local CBMC bound on `Arc`/`BTreeSet`; retained in CI). See `docs/FORMAL_VERIFICATION.md` |
| Formal verification — Rattle / AnTT workspace | Isolated workspace + vectors PASS | `verification/rattle/` (`policy_model.rt`, `Dockerfile.rattle`, x86-64 CI) + **14/14 shared conformance vectors PASS** against production Rust |
| Google LiteRT-LM `0.21.0` evaluation | Evaluated & excluded | D8 rejected JDK 25 bytecode (`class file major version 69`); `LocalLlmBackendSelector` probes backends honestly, `llama.cpp` remains active (`docs/LITERT_LM_EVAL.md`) |
| Dynamic `AppResolver` (no hardcoded packages + fuzzy match + DocumentsUI fallback) | Emulator verified (in-app + test) | `dynamicAppResolverWorksWithoutHardcodedPackages` PASS: `files` → `com.google.android.documentsui`, typo `calender` → `com.google.android.calendar`, arbitrary labels & `null` for missing apps |
| AndroidWorld & Custom Multi-App benchmarks (zero ADB fallback) | **10/10 PASS each** | `agent/execute` live RPC: AndroidWorld **`10/10 (21,882 ms)`**, Custom **`10/10 (25,388 ms)`**; full 116-task API 33 run pending API 33 AVD + 20 benchmark APKs |
| JARVIS LIVE black-and-silver UI (`01 HOME`, `02 FIRST-TIME SETUP`, `03 SETTINGS`, `Advanced tools`) | Emulator verified (screenshots) | Pure OLED `#000000` Home (concentric silver mic orb, gear icon, truthful status), one-time Setup (`VoiceModelProvisioner` HTTP 200 + SHA-256 resumable provisioning), Settings (`Offline intelligence • Ready`, all engineering tools under `Advanced tools`), `#000000` splash & black-and-silver launcher icon |
| Persistent overlay-first orb & pill (`FloatingHudService`, `FloatingPillView`, `SkydiveSessionController`) | Emulator verified (visual + test) | `52 dp` metallic-silver edge mic orb (mic OFF, 0 idle redraws) ↔ bottom-anchored dark pill with green dot & 18-bar white/silver waveform (`77 ms` tap-to-listen, `126 ms` first action, **persistent `"Done • Listening..."` with NO timeout**, `0 ms` 2nd-tap & spoken `"stop"`, works across Home/Settings/Calculator) |
| Physical Redmi Note 14 Pro+ 5G (Android 16 / HyperOS 3) | Pending physical device | No physical phone connected yet (`adb devices -l` empty); ready for real-device validation |
| Optional Level 3 Cloud Gateway | Implemented | Disabled by default; requires owner endpoint/key |
| Shizuku third-party VirtualDisplay app launch | Implemented | Requires Shizuku authorized on device |
| Tamil / Tanglish | Deferred | Explicitly deferred by owner |
