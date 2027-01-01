# Cadenza Call Recorder — Android Kit v2.3 (Verified Final)

100% Free Forever. Zero API keys. Audited and hardened for **Realme (Android 13–15)** phones.

## Best Earpiece Quality (Zero Announcement, 100% Free)
**ODialer → Recents → Contact → History → Share → Cadenza**
- Official **ODialer** (free from Oppo/Realme on Google Play Store) records **both callers digitally on normal earpiece** with no announcement.
- Cadenza v2.3 catches single or multi-file shares (`EXTRA_STREAM` and `ClipData`, plus `audio/*` and `application/ogg` / `octet-stream`).
- **Smart Auto-Boost on Share** (ON by default): measures peak loudness right after import — already-loud ODialer calls stay clean untouched, while quiet calls automatically get a loud, crystal-clear `_boosted.m4a` copy!

## Direct Call Recording Fallback (Turbo VoiceBoost v2.3)
- **TURBO (+32 dB / 40x)** adaptive boost with smooth silence decay so quiet words never get suppressed mid-sentence.
- **Auto Silent-Source Fallback**: if Realme firmware outputs flat silence (`< -68 dB`) on one mic source, Cadenza automatically switches to the next source (`CAMCORDER`, `UNPROCESSED`, `MIC`).
- **Live Signal Check (6s)**: diagnostic mode shows live dB readings without hijacking speakerphone outside a real call.
- **One-Tap Permanent `Boost` Button**: creates a loud `_boosted.m4a` copy of any saved quiet recording (EOS crash bug fixed).

## Upload Directly to GitHub Root (3 Steps)
1. Extract `cadenza-android-kit-v2.3-verified.zip`.
2. Delete old files in your GitHub repo and upload ALL extracted contents (including `app/`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, and `.github/workflows/build-apk.yml`) directly to the **repo root**.
   - *Tip:* If Windows Explorer hides the `.github` folder, manually create `.github/workflows/build-apk.yml` in GitHub by copying `github-workflow/build-apk.yml`.
3. Open **Actions → Build Cadenza Android APK** (auto-detects project folder and installs Android SDK 35 licenses automatically), download `Cadenza-CallRecorder-APK-v2.3-Verified`, **uninstall the old Cadenza app**, and install v2.3.
