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
| 3 | 0.2.0 (code 4) | Offline command engine (Phase 2): time, date, simple maths, notes (read, delete with confirmation), one timer, voice mute and speed. Asks for missing details and never reports a task done unless it was. Placeholder reply removed. Chat survives screen rotation. Unit tests added and run in CI. |
| 4 | 0.3.0 (code 5) | Command engine grows: read, count and delete single notes (deleting asks first), unit conversion, date maths (tomorrow, in N days, days until a date or holiday), coin, dice and random numbers. 79 unit tests. |
| 5 | 0.4.0 (code 6) | Reliable timer: uses Android's alarm system and a notification, so it rings when the app is closed or the phone is asleep. Adds the permissions USE_EXACT_ALARM (and SCHEDULE_EXACT_ALARM up to Android 12) and POST_NOTIFICATIONS. |

## Known limits at 0.3.0

- Offline speech has still not been verified on the target phone. Run Voice check and the airplane-mode test, then record the results.
- The timer survives closing the app and sleep, but not a phone restart or a force-stop. Without notification permission it only rings while the app is open. Unverified on a real phone.
- Chat history is lost when the app is closed. It now survives screen rotation. Notes and voice settings are saved.
- The Language switch affects speech input only; replies and the spoken voice stay in the phone's default language.
- One timer at a time. Notes can be read and deleted (one or all, with confirmation) but not edited.
- The new Android parts (`MainActivity.kt` changes, `AndroidServices.kt`) were checked without the Android SDK. Confirm the GitHub Actions build is green and try each command on the phone.
