# AndroidWorld Benchmark Integration (`google-research/android_world`)

Reference: https://github.com/google-research/android_world (116 tasks, 20 apps).

## Environment Status (Honest)
- Upstream repository is cloned externally for reference (not vendored into Git).
- Full upstream 116-task AndroidWorld evaluation requires:
  - Pixel 6 AVD running **Android 13 (API 33)** (`AndroidWorldAvd`)
  - Launching with `emulator -avd AndroidWorldAvd -grpc 8554`
  - Installing the 20 upstream benchmark APKs (`python android_world/run.py --perform_emulator_setup=True`)
- This local machine currently has **`android-35` (`google_apis/arm64-v8a`)**.
- **`run_compatible_tasks.py`** runs a real **10-task compatible subset** directly on the live Android emulator, checking actual Android OS/UI state (`dumpsys`, `uiautomator dump`, real `CalculatorTestActivity` button taps producing `12000`) and measuring:
  - `success_rate`, `failed_tasks`, `total_latency_ms`, `action_count`, `model_calls`, `tokens_used`, `verification_accuracy`.
- **No claims of superiority over M3A, Skydive, or other leaderboard agents are made** until the full 116-task API 33 benchmark is run under identical conditions.

## Running
```bash
# Direct adb/UI state runner
python3 benchmarks/android_world/run_compatible_tasks.py --device emulator-5554

# Optional: route tasks through live Jarvis authenticated loopback MCP server
adb forward tcp:47890 tcp:47890
python3 benchmarks/android_world/run_compatible_tasks.py \
  --device emulator-5554 \
  --mcp-endpoint http://127.0.0.1:47890/mcp \
  --mcp-token "<TOKEN_FROM_DEVCC>"
```
