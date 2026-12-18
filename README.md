# Voice Companion — Android prototype

A voice-first Android companion that works offline for a small set of everyday tasks. Version **0.4.0**.

## What it can do now (no internet needed)

Type a message or tap **Talk** and say it. The app understands these commands, and tells you honestly when it can't do something:

| Area | Examples |
|---|---|
| Time and date | "what time is it", "what's the date" |
| Maths | "what is 12 times 5", "20 percent of 150", "(2 + 3) × 4" |
| Notes | "take a note buy milk", "read my notes", "read note 2", "how many notes do I have", "delete note 2", "delete my notes" (deleting always asks you to confirm) |
| One timer | "set a timer for 5 minutes", "how much time is left", "cancel the timer" |
| Voice settings | "mute", "unmute", "speak faster", "speak slower", "speak at normal speed" |
| Unit conversion | "convert 5 km to miles", "how many cm in 3 inches", "70 fahrenheit in celsius" (length, weight, volume, temperature; cooking measures are US ones) |
| Dates | "what day is tomorrow", "what day will it be in 10 days", "how many days until Christmas", "how many days until December 25" |
| Chance | "flip a coin", "roll a die", "roll a 20 sided die", "pick a number between 1 and 10" |
| Help | "help" |

If a detail is missing ("set a timer"), it asks for it. Anything else gets a clear "I can't do that yet" and changes nothing.

## Other features

- Kotlin + Jetpack Compose interface with conversation bubbles
- Tap-to-talk speech recognition and text-to-speech playback, with Stop, Replay and Stop voice
- **Voice check**: shows what speech input and output this phone supports (used for offline testing)
- Speech input switch (Standard or on-device) and language switch, for offline testing
- Notes and voice settings are stored privately on the phone. Nothing is sent anywhere.
- The timer uses Android's alarm system and shows a notification when it ends (permissions: exact alarms and notifications)
- GitHub Actions workflow that builds a debug APK and runs the unit tests

## Important: AI is not connected yet

This is a rule-based command engine, not an AI model. No online AI provider, API key, custom model, long-term memory, or language model is included yet. The app declares no `INTERNET` permission.

Speech recognition availability and offline support depend on the Android device and installed speech services, and have not yet been verified on the target phone. The app requests microphone permission only when Talk is pressed.

## Known limits (0.3.0)

- The timer rings even if the app is closed or the phone is asleep, using a notification (allow notifications when asked). It is lost if the phone restarts or the app is force-stopped. If notifications are off, it only rings while the app is open.
- The chat history is cleared when the app is closed (it now survives rotating the screen). Notes are kept.
- The Language switch changes speech input only. Replies are English text, spoken in the phone's default voice.
- Only one timer at a time. Notes can be read and deleted but not edited.

## Build an APK using GitHub Actions

1. Create a new GitHub repository.
2. Upload the contents of this project folder to the repository root.
3. Make sure the default branch is named `main`.
4. Open the repository's **Actions** tab.
5. Select **Build Android APK** and run the workflow, or push a commit to `main`.
6. Open the completed workflow run and download the `voice-companion-debug-apk` artifact.

The workflow creates a debug APK. It is for testing, not a signed Play Store release. After the APK is uploaded it runs the unit tests (`app/src/test`); if a test fails the run turns red and a `unit-test-report` artifact is attached.

## Code layout

- `app/src/main/java/com/example/voicecompanion/engine/` — the command engine. Plain Kotlin with no Android code, so it is unit-tested on a normal JVM.
- `MainActivity.kt` — the screen, speech input and speech output.
- `AndroidServices.kt` — phone storage for notes and settings, and the timer.
- `VoiceCheck.kt` — the speech diagnostics.

## Package details

- Application ID: `com.example.voicecompanion`
- Minimum Android version: Android 8.0 (API 26)
- Target / compile SDK: 35
- Java: 17

## Next development milestones

1. Verify offline speech on the target phone (Voice check, airplane mode) and record the results.
2. Keep extending the command engine: reminders, editing notes, more preferences.
3. Train and evaluate the project's own small model for understanding requests.
4. Add chat history and local memory with Room.
5. Add online AI through a secure backend (never put provider API keys in the APK).
6. Improve speech handling, interruption, and voice settings.
