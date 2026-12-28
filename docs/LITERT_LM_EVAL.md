# Google LiteRT-LM Evaluation vs. `llama.cpp`

Date: 2026-12-28 | Host: macOS ARM64 | Target: Android 15 (`arm64-v8a`, Gradle 8.11.1 / AGP / D8)

## Measured Evaluation Result
- **Artifact checked:** `com.google.ai.edge.litertlm:litertlm-android:0.21.0` (Apache-2.0, `9,777,517 bytes` AAR, live on Google Maven `HTTP/2 200`, depends on `litert-ynnpack:2.5.0` CPU + `litert-gpu:2.5.0`).
- **Integration test result:** **BUILD FAILED at `:app:mergeExtDexDebug`:**
  ```text
  ERROR: litertlm-android-0.21.0-runtime.jar: D8: java.lang.IllegalArgumentException: Unsupported class file major version 69
  ```
  (`0.21.0` ships JDK 25 bytecode — major version 69 — incompatible with our current Gradle 8.11.1 / D8 dexer without upgrading the Android toolchain.)
- **Decision (Directive #8 — no unnecessary dependencies):** Excluded `litertlm-android:0.21.0` from the production APK to avoid destabilizing AGP/Gradle and inflating binary size without measured speedup on emulator. Kept **`LocalLlmBackendSelector.kt`** active in `Memory & AI` to probe runtime availability honestly (`llama.cpp`, `LiteRT-LM` classpath + `.litertlm` weights, Vulkan, NNAPI Android 15 deprecation).

## Comparison Table (Current Verified Baseline)

| Criterion | `llama.cpp` `b13742` (ACTIVE) | `LiteRT-LM 0.21.0` (EVALUATED) |
| --- | --- | --- |
| License | MIT | Apache-2.0 |
| Android ARM64 build | Verified (`libjarvis_llama.so`, 7.0 MB, 16 KB aligned) | Blocked on D8 (`class file major version 69`) |
| Measured throughput (emulator CPU `4t`) | **`45.71 tok/s`** (`Qwen2.5-0.5B-Instruct Q4_K_M`) | Not measured (dexer rejected artifact) |
| Mid-prefill cancel latency | **`14 ms`** (`ggml_abort_callback`) | Unknown until AGP upgrade |
| Multimodal VLM screen understanding | Not bundled (ML Kit OCR bounding-box grounding active) | `.litertlm` multimodal weights require AGP/D8 upgrade + physical NPU/GPU validation |
| Next action | Keep as production backend | Re-evaluate after AGP/D8 JDK-25 upgrade on physical Redmi Note 14 Pro+ 5G (Adreno/Hexagon probe) |
