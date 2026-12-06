# FLAC Sentinel Pro — Workspace Rules

## Automatic Build & ADB Auto-Deploy Workflow
- Whenever Kotlin, Jetpack Compose, C++ NDK DSP/audio, Gradle, or Manifest code changes are completed, automatically run:
  1. `.\gradlew.bat :app:assembleDebug`
  2. `.\auto_deploy.ps1` (builds if needed, locates any connected USB or Wireless ADB Android device via `adb devices`, installs `app/build/outputs/apk/debug/app-debug.apk`, and relaunches `com.flacsentinel.pro/.MainActivity`).
- Report whether a physical or emulator ADB target received the live deploy or whether no device was attached.

## Audio Engine & NDK Safety Invariants
- Never allocate on the Java heap or C++ heap inside Oboe (`onAudioReady`) or USB UAC2 (`usbStreamingLoop`) real-time callbacks.
- Preserve the full track-switch teardown lifecycle (`BitPerfectPlayerEngine.cpp`): atomic stop -> `isSwitchingTrack` barrier -> close/stop active Oboe/USB stream -> join `decoderThread_` -> zero-fill SPSC ring wipe & frame alignment -> fresh `FLAC__StreamDecoder` + `lseek(0)` -> clock/volume re-lock.
- Keep USB DAC safe startup attenuation enabled (default 25% / -30 dB via Feature Unit or software gain ramp fallback) before streaming URBs begin.
