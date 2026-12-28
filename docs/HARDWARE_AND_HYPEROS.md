# Target Device & HyperOS Compatibility Guide

## Primary Target: Redmi Note 14 Pro+ 5G (12 GB RAM / 512 GB Storage)

> **Verification status:** No physical Redmi Note 14 Pro+ 5G was attached over `adb` during initial development. The specifications below are **published manufacturer reference values only** — Project Jarvis queries the actual device at runtime (`DeviceProbe`) and displays measured values in the Developer Command Centre.

| Property | Published Reference Spec | Runtime Verification Field |
| --- | --- | --- |
| SoC | Qualcomm Snapdragon 7s Gen 3 (4 nm) | `Build.SOC_MODEL` / `/proc/cpuinfo` |
| CPU Topology | 1× Cortex-A720 @ 2.5 GHz + 3× A720 @ 2.4 GHz + 4× A520 @ 1.8 GHz (`arm64-v8a`) | `Build.SUPPORTED_ABIS`, `Runtime.availableProcessors()` |
| GPU | Qualcomm Adreno | EGL / GLES renderer query (runtime) |
| NPU | Qualcomm AI Engine (verify QNN/LiteRT delegate availability at runtime) | `DeviceProbe` backend probe |
| RAM / Storage | 12 GB / 512 GB (check usable free RAM & storage) | `ActivityManager.MemoryInfo`, `StatFs` |
| Battery & Cooling | 6,200 mAh (India) / 5,110 mAh (Global), 5000 mm² VC | `BatteryManager`, `PowerManager.getThermalHeadroom()` |
| OS / Skin | Android + Xiaomi HyperOS | `Build.VERSION.RELEASE`, `ro.miui.ui.version.name`, `ro.mi.os.version.name` |

## HyperOS-Specific Background & Permission Checklist

Xiaomi HyperOS applies aggressive OEM power and overlay policies beyond stock Android. The Developer Command Centre's **HyperOS Diagnostics** panel detects whether MIUI/HyperOS is present and guides the owner through legitimate manual settings (no bypasses):

1. **Autostart**: Settings → Apps → Manage apps → Project Jarvis → Enable *Autostart*.
2. **Battery Saver Policy**: Set to *No restrictions* so foreground voice/accessibility services are not silently killed.
3. **Recents App Lock**: Open Recents → long-press Project Jarvis → tap the Lock icon.
4. **Display pop-up windows while running in background**: Required for launching activities from voice/tile triggers when permitted by Android.
5. **Accessibility Service**: Settings → Additional settings → Accessibility → Downloaded apps → Project Jarvis. (Note: HyperOS periodically prompts after app updates or reboots if battery optimization kills the service.)
6. **Notification Access**: Settings → Notifications & Control centre → Notification access → Project Jarvis.
7. **Restricted Settings (sideloaded APKs on Android 13+)**: App Info → three dots → *Allow restricted settings* before enabling Accessibility/Notification Listener.
8. **Optional Shizuku**: Start via Wireless Debugging or PC ADB; grant Project Jarvis permission explicitly inside Shizuku.

## Adaptive Power & Thermal Profiles

| Mode | Trigger / Use Case | Local LLM | OCR / CV | Background Polling | Max Parallel Tasks |
| --- | --- | --- | --- | --- | --- |
| `Performance` | Plugged in or owner-selected | Keep warm (budgeted) | Full rate | Event-driven + fast checks | 4 |
| `Balanced` | Default daily mode | Lazy load, unload after 3 min idle | On demand | Event-driven only | 2 |
| `Battery` | Low battery (<20%) or thermal ≥ `SEVERE` | Disabled (L0/L1 only) | Minimal / on explicit ask | Event-driven, deferred jobs paused | 1 |
