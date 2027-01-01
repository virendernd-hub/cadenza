# Cadenza Call Recorder — Android Kit v2.4 (Second Person Only & Incoming Filter)

100% Free Forever. Zero API keys.

## What's New in v2.4
- **Second Person Only (`VOICE_DOWNLINK`) Mode**: Select **Audio Source → Second Person Only (VOICE_DOWNLINK)**. Never falls back to your own microphone!
  - *Honest Android Note:* Stock non-root Realme UI (Android 13–15) blocks direct `VOICE_DOWNLINK` (`CAPTURE_AUDIO_OUTPUT`) at the OS level. If blocked, Cadenza tells you honestly instead of secretly recording your mic.
- **Stereo Caller L/R Isolation on `Boost`**: Tap **Boost** on any stereo dual-channel recording to strip your own mic channel completely (**Left Channel Only** or **Right Channel Only**) and save a loud **CALLER** copy. (Mono/mixed files cannot separate one voice cleanly.)
- **Only Record Incoming Calls Toggle**: New switch skips dialed/outgoing calls when turned ON.

## Build Steps
1. Extract `cadenza-android-kit-v2.4-remote-only.zip`.
2. Delete old repo files in GitHub and upload ALL extracted files (including `.github/workflows/build-apk.yml`) directly to the **repo root**.
3. Run **Actions → Build Cadenza Android APK**, uninstall old Cadenza, and install v2.4.
