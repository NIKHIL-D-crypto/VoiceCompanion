# Baseline record

Phase 0 task: record exactly what was built, so any installed APK can be traced to its source.

| Item | Value |
|---|---|
| Baseline source | `VoiceCompanion-repaired.zip` as first built. Tag it `v0.1-baseline` in Git before applying Step 1. |
| Package ID | `com.example.voicecompanion` |
| Baseline version | versionCode 1, versionName 1.0 |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |
| Java / Kotlin | 17 / 2.0.21 |
| Android Gradle Plugin / Gradle | 8.9.2 / 8.11.1 (installed by the workflow) |
| Compose BOM | 2025.02.00 |
| Workflow | `.github/workflows/android-build.yml`, artifact `voice-companion-debug-apk` |
| Build type | Debug APK (not a signed release) |

## Known limits at baseline

- The reply is a placeholder; there is no AI model.
- Offline speech has not been verified on the target phone.
- Chat history is lost when the app is closed or the screen rotates.
- No way to stop speech or cancel listening.

## Step log

| Step | Version | Change |
|---|---|---|
| 1 | 0.1.1 (code 2) | Manifest declares speech/TTS services for Android 11+. Specific speech error messages. Stop controls. Voice check. |
| 2 | 0.1.2 (code 3) | Input switch (Standard / On-device) and language switch for offline testing. Voice check also reports the default recognition service, Malayalam voices, and installed on-device speech languages. |
