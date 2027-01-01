# Cadenza Call Recorder — Android Kit v2.0 (Clear Two-Way Voice)

Complete, clean native Kotlin Android project with automatic call recording and real-time voice boost so the **other person's voice comes through clear and loud** even when you speak in a normal voice.

## What's New in v2.0
- **Real-Time VoiceBoost Engine (`VoiceBoostRecorder.kt`)**:
  - Explicitly turns **OFF** Android's built-in `AcousticEchoCanceler` and `NoiseSuppressor` (which erase the other caller's voice from the speaker).
  - Applies a **110 Hz high-pass filter**, **speech clarity presence boost**, and **adaptive two-way AGC (up to +26 dB boost)** — lifts quiet remote voices loudly while ducking your close microphone voice so nothing distorts.
  - Soft `tanh` peak limiter prevents clipping.
- **Persistent 100% Volume Speakerphone**: Sets call speaker volume to max and re-asserts speakerphone at 900 ms and 2000 ms after call answer (skipped when Bluetooth headset is active).
- **Other Voice Boost Selector**: `MAX (+26 dB)`, `HIGH (+20 dB)`, or `NORMAL (+12 dB)`.
- **Audio Source Selector**: `Auto`, `Unprocessed`, `Speaker Mode (VOICE_RECOGNITION)`, `Direct Line (VOICE_CALL)`, or `Raw Mic`.
- **Playback Loudness Enhancer**: +8 dB clarity lift when playing recordings inside Cadenza.
- **Auto Call Audio Helper + Permissions + Play / Share / Delete**.

## Build Your APK (No Android Studio Needed)
1. **Delete** the old `cadenza-android-kit` folder in your GitHub repo so there are no leftover old files.
2. Upload this fresh `cadenza-android-kit` folder.
3. Make sure your workflow file runs `gradle assembleDebug --no-daemon` inside the folder and uploads `app/build/outputs/apk/debug/app-debug.apk`.
4. Open the **Actions** tab → run **Build Cadenza Android APK** → download the new APK artifact.
5. **Important**: Uninstall the old Cadenza app from your phone before installing v2.0 (debug signing keys change per build).
6. After installing v2.0:
   - Grant **Phone, Mic & Notification** permissions.
   - Turn ON **Cadenza Call Audio Helper** (if Android shows *Restricted setting*, go to Phone Settings → Apps → Cadenza → ⋮ → *Allow restricted settings* first).
   - Keep **Auto speakerphone & 100% call volume** ON and **Other Voice Boost** on **MAX (+26 dB)**.
