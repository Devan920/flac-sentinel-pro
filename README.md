![FLAC Sentinel Pro](docs/images/hero_banner.png)

<p align="center">
  <a href="https://github.com/Devan920/flac-sentinel-pro/releases/latest">
    <img src="https://img.shields.io/github/v/release/Devan920/flac-sentinel-pro?style=for-the-badge&color=1ED760&labelColor=06080C&label=Download%20Latest%20Release" alt="Download Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-14%2B%20(API%2034%E2%80%9335)-52E5FF?style=for-the-badge&labelColor=06080C" alt="Android 14+" />
  <img src="https://img.shields.io/badge/Native%20Audio-C%2B%2B17%20NDK%20%2B%20Oboe%20Exclusive-1ED760?style=for-the-badge&labelColor=06080C" alt="C++17 NDK Audio" />
  <img src="https://img.shields.io/badge/Release%20APK-14.68%20MB%20Signed-00E676?style=for-the-badge&labelColor=06080C" alt="14.68 MB Signed APK" />
</p>

<h1 align="center">FLAC Sentinel Pro</h1>

<p align="center">
  <strong>Bit-Perfect Lossless Audio Player & Forensic Audio Auditor for Android</strong><br/>
  Zero OS Mixer Resampling • Direct USB-C DAC Telemetry • Native C++17 STFT Spectrogram & MD5/CRC Integrity Verification
</p>

---

![Features](docs/images/feature_showcase.png)

## Direct Download & Installation

Grab the latest signed production build (**[`v1.0.0`](https://github.com/Devan920/flac-sentinel-pro/releases/latest)**, compiled with R8 optimization and native `-O3 -DNDEBUG` CMake flags):

- **[Download FLAC Sentinel Pro Latest Release APK](https://github.com/Devan920/flac-sentinel-pro/releases/latest)**
- Built-in **OTA Self-Updater** inside **Settings** checks [`Devan920/flac-sentinel-pro` Releases](https://github.com/Devan920/flac-sentinel-pro/releases/latest) directly over HTTPS and streams verified `.apk` updates on-device.

---

## Key Capabilities

### Bit-Perfect Audio Engine (C++17 NDK)
- **Tiered Hardware Routing:** Supports **USB UAC2 Exclusive**, **Android 14+ Bit-Perfect HAL (`MIXER_BEHAVIOR_BIT_PERFECT`)**, and **Google Oboe (`SharingMode::Exclusive`)** fallback (`16-bit`, `24-bit`, and `32-bit` Q31 PCM with zero Android mixer resampling).
- **Zero-Allocation Real-Time Audio Path:** Lock-free `4 MB` Single-Producer Single-Consumer (`SPSC`) ring buffer (`1,048,576` `int32_t` samples) with zero Java or C++ heap allocations inside real-time audio callbacks.
- **USB DAC Safe Startup Attenuation:** Applies `-30 dB` (`25%`) startup protection via USB Feature Unit or software gain ramp before streaming begins to protect sensitive IEMs and headphones.

### Forensic Lossless Verification & STFT Spectrogram
- **Authentic vs. Upscaled Detection:** Computes full `libFLAC` STREAMINFO MD5 hashes, checks frame CRCs, measures ultrasonic frequency roll-off and slope via `KissFFT`, and flags `VERIFIED_LOSSLESS`, `LOSSY_TRANSCODE_SUSPECT`, `FAKE_HIRES_UPSAMPLE`, `MD5_MISMATCH`, and `CRC_ERROR`.
- **Interactive Spectrogram Inspector:** Generates 2D row-major `float32` dBFS STFT spectrogram matrices (`generateSpectrogramFd`) alongside loudness and dynamic-range telemetry (Integrated LUFS, True Peak dBTP, and Dynamic Range score).
- **Rich Metadata & CUE Support:** Native `TagLib` tag parsing, `Chromaprint` audio fingerprinting, CUE sheet validation, SAF folder traversal cached in Room SQLite (`WAL` mode), and Media3 session integration.

---

<p align="center">
  <img src="docs/images/app_icon.png" width="96" alt="FLAC Sentinel Pro Icon" /><br/>
  <sub><strong>Adaptive App Icon</strong> — Obsidian titanium frame with lossless sentinel waveform</sub>
</p>

## Tech Stack

| Layer | Technologies |
| :--- | :--- |
| **UI & Architecture** | Kotlin `2.0.21`, Jetpack Compose (`BOM 2024.12.01`), Material 3, Navigation Compose `2.8.5`, Coil `2.7.0` |
| **Playback & Media** | Google Oboe `1.9.3`, Android 14+ Bit-Perfect Audio HAL, USB Host UAC2, Media3 `1.5.1` (`media3-session`) |
| **Native DSP & Forensics** | C++17 NDK (`28.2.13676358`), `libFLAC 1.4.3`, `KissFFT 131.2.0`, `TagLib v1.13.1`, `Chromaprint v1.6.2` (`-O3 -DNDEBUG`) |
| **Storage & Networking** | Room `2.7.1` + Bundled SQLite `2.5.1` (WAL), Storage Access Framework (`DocumentFile`), OkHttp `4.12.0`, Kotlinx Serialization |

---

## Building from Source

```powershell
# Run JVM unit tests
.\gradlew.bat :app:testDebugUnitTest --no-daemon --console=plain

# Build signed Release APK (uses local release-keystore.jks + keystore.properties)
.\gradlew.bat :app:assembleRelease --no-daemon --console=plain

# Build and auto-deploy over ADB (Debug or Release)
.\auto_deploy.ps1 -Release
```

> Release keystores (`*.jks`, `*.keystore`, `keystore.properties`) and local SDK configs (`local.properties`) are strictly excluded via [.gitignore](.gitignore).
