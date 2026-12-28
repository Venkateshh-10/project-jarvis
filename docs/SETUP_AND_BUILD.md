# Setup, Build, Signing, Install & Troubleshooting

## Prerequisites

- **JDK 21** (OpenJDK 21+)
- **Rust toolchain** (`rustup`, `rustc`, `cargo`) with targets `aarch64-linux-android` (and optionally `x86_64-linux-android`)
- **Android SDK** (`platforms/android-35`, `build-tools/35.0.0`, `platform-tools`)
- **Android NDK** (`27.2.12479018` LTS recommended for 16 KB page-size alignment)
- **Gradle** (included wrapper or system Gradle 8.7+/9.x compatible with AGP 8.7.3)

## Build Commands

```bash
# Verify toolchain and connected devices
./scripts/verify_env.sh

# Run all Rust unit tests and cross-compile libjarvis_core.so (arm64-v8a)
./scripts/build_rust_android.sh

# Build debug APK and compute SHA-256 checksum
./scripts/build_apk.sh debug

# Build release APK (unsigned unless keystore env vars are provided)
./scripts/build_apk.sh release

# Sign release APK using environment-supplied keystore (never commit secrets!)
KEYSTORE_PATH=/path/to/jarvis-release.jks \
KEYSTORE_PASS=... \
KEY_ALIAS=jarvis \
KEY_PASS=... \
./scripts/sign_apk.sh android/app/build/outputs/apk/release/app-release-unsigned.apk
```

## Signing Security

Never commit `.jks`, `.keystore`, `signing.properties`, or passwords. `android/app/build.gradle.kts` reads signing credentials strictly from environment variables (`JARVIS_KEYSTORE_PATH`, `JARVIS_KEYSTORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`) or an untracked `keystore.properties` file.

## Install / Upgrade / Uninstall

```bash
# Install debug build (ask owner before installing on personal phone)
adb install -r android/app/build/outputs/apk/debug/app-debug.apk

# Safe upgrade preserves encrypted DB & schema migrations
adb install -r <new-signed-apk>

# Clean uninstall
adb uninstall com.jarvis.agent
```

## Encrypted Backup & Restore

Export from **Settings → Security & Backup** creates an AES-256-GCM encrypted `JVBK` envelope protected by a user passphrase (derived key) or Android Keystore key, with a SHA-256 integrity checksum. Restore verifies the magic header, schema version, and checksum before applying backwards-compatible migrations.

## Troubleshooting

- **`libjarvis_core.so` not found**: Run `./scripts/build_rust_android.sh` first so `android/app/src/main/jniLibs/arm64-v8a/libjarvis_core.so` exists. The app also includes a graceful Kotlin-only fallback router (flagged in Developer Command Centre) so diagnostic mode remains usable.
- **Accessibility / Notification Listener greyed out on Android 13+**: Open App Info → `⋮` → *Allow restricted settings*.
- **Service killed on Xiaomi HyperOS**: Follow the checklist in [HARDWARE_AND_HYPEROS.md](HARDWARE_AND_HYPEROS.md).
- **Local LLM unavailable**: No multi-GB model weights are bundled in the APK. Configure a local model file path or opt-in OpenAI-compatible cloud endpoint in **Models**.
