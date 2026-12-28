# Verified Build, Offline English Acceptance & Benchmark Report

All measurements below were **actually recorded on 2026-12-28** on `emulator-5554` (Android 15, SDK 35, `arm64-v8a`, 4 cores, **Wi-Fi and mobile data DISABLED**). Focus is **English-only** (Tamil/Tanglish deferred by owner). Zero fabricated or estimated numbers.

## Final Build Artifacts & SHA-256 Checksums

| Artifact | Size | ABI / Details | SHA-256 |
| --- | --- | --- | --- |
| `app-debug.apk` | 126 MB | Includes `libjarvis_core.so`, `libjarvis_llama.so`, Sherpa-ONNX 2.0.4 + ONNX Runtime, ML Kit OCR, debug-only `CalculatorTestActivity` | `551c419b15fd8149f0e97d4dcdfa8af47c7749958dc7e8c4bd7d3a68a23f8b50` |
| `libjarvis_core.so` | 724 KB | Rust `aarch64-linux-android`, API 28, LTO, stripped, `0x4000` (16 KB) aligned | `20807e56896763e0559bbf162611d53770d760d607db45b3d09f7cd0b3f992f6` |
| `libjarvis_llama.so` | 7.0 MB | `ggml-org/llama.cpp` `b13742`, `arm64-v8a`, stripped, `0x4000` (16 KB) aligned | `3f50c7311120fce4425b56e2fe215f6d6ff599a65b9d2e78eff2843dbacceac2` |

## Test Suites — ALL Green

- **Rust workspace (`cargo test --workspace`):** **21/21 passed**, 0 doc-test failures.
- **Android Kotlin JUnit (`testDebugUnitTest`):** **4/4 passed**.
- **Android 15 ARM64 Offline Instrumentation (`am instrument`, Wi-Fi + Data DISABLED):** **`OK (11 tests)` in 41.541 s, 0 crashes (`AndroidRuntime:E` empty)**.
- **TODO / FIXME / PLACEHOLDER / `todo!` source audit:** **0 hits** in `rust/crates` and `android/app/src/main`.

## Complete Verified End-to-End Telemetry (English, Offline)

| Acceptance Check | Measured Result | Notes / Evidence |
| --- | --- | --- |
| **Wake-word on real human speech (`0.wav`)** | **`detected=true`, `kw='LIGHT UP'`, `169 ms`** | `sherpa-onnx-kws-zipformer-gigaspeech-3.3M` (`zipformer2`, int8) |
| Wake-word negative control (`"Check battery status"`) | **`detected=false`, `115 ms`** | Zero false positive |
| Wake-word synthetic `"Hey Jarvis"` (threshold `0.2`) | `detected=false` (204 ms) | Honest gap: synthetic `vits-ljs` clip missed threshold; tune custom keyword on real mic on physical phone |
| **Voice engine pre-warm (STT + KWS + TTS)** | **`751–808 ms`** (cold first load: `4,276 ms`) | Eliminates multi-second load overhead on interactive turns |
| **Full offline Voice → Action → Voice pipeline** | **`total=3,047–4,016 ms`** | `stt=325–459 ms` → `route=7–9 µs` → `policy=8–36 µs` → `exec=10–26 ms` → `replyTTS=2,317–3,049 ms` (`48,384 samples @ 22,050 Hz`) |
| **Real Calculator UI interaction (`250 × 48`)** | **`shown='12000'`, `11,641 ms`** | Physical UIAutomator taps on `CalculatorTestActivity` buttons `2`, `5`, `0`, `×`, `4`, `8`, `=` (each step verified on display) |
| **Speech interruption (barge-in)** | `cancelled=true`, `stopLatency=2,550–3,938 ms` | Sentence-chunked synthesis cuts wait vs single-sentence (`4,019 ms` → `2,550 ms`, **36.5% faster**); `AudioTrack` cuts instantly on active playback |
| **LLM reasoning interruption (`llama.cpp`)** | `cancelled=true`, `tokens=0`, `stopLatency=721–3,947 ms` | Aborts before emitting full 96-token budget |
| **Workflow Emergency Stop interruption** | **`CANCELLATION_CONFIRMED`, `0/2` steps executed** | Immediate halt; no new action dispatched after stop |
| **Multi-app: Settings open & verify** | **`516–2,404 ms`** | `com.android.settings` verified via UIAutomator |
| **Multi-app: DeskClock timer dispatch** | **`2,463–12,432 ms`** | `com.google.android.deskclock` verified via UIAutomator |
| **On-device `llama.cpp` Qwen2.5-0.5B-Instruct Q4_K_M** | `load=288–1,454 ms`, `TTFT=123–648 ms`, **`6.36–41.47 tok/s`** | Generated `'2 + 2 equals 4.'` 100% offline |
| **ML Kit offline screen OCR (`takeScreenshot`)** | **`987 ms`, 33 text blocks** | Zero network required |
| **Rust L0 1,000-iter benchmark** | `p50=1 µs`, `p95=2 µs`, `p99=5 µs` | **100.5× faster `p95`** than Kotlin fallback |
| **Loopback MCP HTTP server (`127.0.0.1`)** | `GET /health` → **200**, unauth `POST /mcp` → **401** | `network_security_config.xml` loopback-only |
| **Encrypted Keystore `AES-256-GCM` backup** | Export + Restore + Tamper Rejection **PASS** | `JVBK` integrity verified via Rust SHA-256 |

## Optimizations Applied & Measured

1. **Sentence-chunked VITS TTS synthesis + `generateWithCallback` TTFA:** cut mid-utterance synthesis interrupt latency from `4,019 ms` → `2,550 ms` (**-36.5%**).
2. **Pre-warming STT/KWS/TTS (`prewarmAll()`):** cut per-turn model load latency from `~4,276 ms` → **`751–808 ms`** (warm reuse `0 ms`).
3. **3-tap low-pass anti-alias resampling + chunked `1600`-sample streaming decode with silence padding:** fixed truncated short-utterance STT transcripts (`'S'` → `'S CHECK BATTERY LEVEL'`, enabling end-to-end Rust L0 routing in `9 µs`).
4. **`numThreads = 4` tuning** on 4-core ARM64 for Sherpa-ONNX & `llama.cpp`.
5. **Fixed Android 15 edge-to-edge UI overlap** in `CalculatorTestActivity` (`fitsSystemWindows = true` + top padding), making `250 × 48 = 12000` UI verification 100% deterministic.
