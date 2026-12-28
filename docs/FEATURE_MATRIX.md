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
| `AgentLoop` (ReAct: Observe → Plan → Authorize → Act → Verify) | Emulator verified (in-app + test) | Local `Qwen2.5-0.5B` (`llama.cpp-local`): freeform (`1,942 ms`, `29.3 tok/s`) & tool-call `device.battery_status` (`1,097 ms`, verified) — no bare `ESCALATED` |
| Live Web Intelligence (weather, news, research, citations) | Emulator verified (in-app + test) | Open-Meteo (`2,055–2,070 ms`), Google News RSS (`1,102–1,878 ms`, 4 clickable sources), Wikipedia/DDG (`3,862 ms`, 2 sources); non-HTTPS blocked; web prompt-injection fenced |
| Web SQLite Cache (`DB_VERSION = 2` migration) & Offline Fallback | Emulator verified (in-app + offline) | `v1 → v2` upgrade lossless; `2–5 ms` lookup (`21 ms` offline UI tap with Wi-Fi + data off) |
| Hands-Free `JarvisVoiceService` (`HEY JARVIS` + STT + Agent + TTS) | Emulator verified (in-app + test) | Live `WAKE ON` foreground `microphone` service toggle + `ACTION_STOP` halt + unseen voice weather E2E (`stt=81 ms`, `total=4,185 ms`) |
| `AssistantScreen` live trace chips & Emergency Stop | Emulator verified (in-app) | Live `[OBSERVE]/[PLAN]/[ACT]/[VERIFY]/[ANSWER]` chips, clickable `↗` sources, auto-scroll newest receipt, unified STOP halting voice/service/LLM/engine |
| Physical Redmi Note 14 Pro+ 5G / HyperOS / mic / battery / thermal soak | Pending physical device | Requires physical phone & real-mic tests |
| Optional Level 3 Cloud Gateway | Implemented | Disabled by default; requires owner endpoint/key |
| Shizuku third-party VirtualDisplay app launch | Implemented | Requires Shizuku authorized on device |
| Tamil / Tanglish | Deferred | Explicitly deferred by owner |
