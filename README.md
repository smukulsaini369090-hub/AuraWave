<div align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="AuraWave icon" width="136" height="136" />
  <h1>AuraWave</h1>
  <p><strong>Free, ad-free Android music player with a studio-grade 32-bit float adaptive audio engine.</strong></p>
  <p>
    <a href="https://github.com/smukulsaini369090-hub/AuraWave/actions/workflows/ci.yml"><img src="https://github.com/smukulsaini369090-hub/AuraWave/actions/workflows/ci.yml/badge.svg" alt="CI Status" /></a>
    <a href="https://github.com/smukulsaini369090-hub/AuraWave/releases"><img src="https://img.shields.io/github/v/release/smukulsaini369090-hub/AuraWave?style=flat-square&color=0ea5e9" alt="Latest Release" /></a>
    <a href="https://github.com/smukulsaini369090-hub/AuraWave/blob/main/LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-22c55e?style=flat-square" alt="GPL-3.0 License" /></a>
    <img src="https://img.shields.io/badge/Android-7%2B%20%7C%20Universal%204--ABI-1e293b?style=flat-square" alt="Android Universal 4-ABI" />
    <img src="https://img.shields.io/badge/APK-~15.3%20MB-6366f1?style=flat-square" alt="APK Size ~15.3 MB" />
  </p>
  <p>Created &amp; maintained by <a href="https://github.com/smukulsaini369090-hub"><strong>Mukul Saini (@smukulsaini369090-hub)</strong></a></p>
</div>

---

## Verified Engineering Highlights (`v1.3.0`)

AuraWave **Zero-Touch Autopilot** removes every in-app test dashboard, telemetry readout, and manual sound-tier toggle so the entire player runs cleanly and automatically from the first play:

| Subsystem | What It Does | Verified Result |
| :--- | :--- | :--- |
| **Zero-Touch Autopilot (`Auto` / `Pure Direct`)** | Boots directly into `Auto` mode across phone speakers, BT soundbars, BT/wired headphones, USB-C DACs, TVs, and cars — with a single 1-tap `Pure Direct` audiophile bypass | Clean Now Playing badge (`Auto` / `Pure Direct`), `0 Hz` UI telemetry polling, `0` debug log spam in release builds |
| **Continuous BS.1770-4 Adaptive Engine** | Pure-Kotlin K-weighted Short-Term LUFS + `48-tap 4×` polyphase FIR True Peak dynamically adapts quiet, balanced, and hot masters with `-55 LUFS` silence gating and route-exact ceilings (`-1.0 dBTP` BT / `-0.3 dBTP` wired) | `M=-23.04 / S=-23.04 LUFS` on `-23.0 LUFS` ref; `+3.05 dB` inter-sample peak detection; zero heap allocs in `queueInput()` |
| **Automatic Per-Device Routing & AutoEQ** | LRU-32 per-device memory restores saved Room EQ / AutoEQ curves automatically on reconnect, plus optional non-blocking exact-match AutoEQ lookup strictly for verified Bluetooth headphones (never guesses on generic names or soundbars) | `Aavante Bar 1800v2`, `Car Multimedia`, and `BT Audio` strictly rejected from fuzzy matching |
| **Optional Room Calibration & Headphone EQ** | Consumer-friendly `Tune Room (4s)` sweep and SAF `Import Headphone EQ (.txt)` live neatly in **Settings → Player & Audio → Sound** (zero startup mic prompt, zero storage permissions) | `0.30 dB` flat-room error; live Pixel 10a + `Aavante Bar 1800v2`: `0` clipped samples (`GOOD`) |
| **Concert Hall, BS2B & Zero-Bypass Pipeline** | 8-ch/4-ch Hadamard FDN Concert Hall + headphone-only Mid/Side BS2B crossfeed + bundled `libopus` with fixed Media3 `1.12` sink path | `37.7 dB` dry-bass isolation, `0.000 dB` mono error, `Underruns=0`, `Flags=0x000` |
| **Privacy & Footprint** | ₹0 / free, zero ads, zero telemetry, permanently signed Universal 4-ABI release APK | `< 16 MB` (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) |

---

## Installation & Upgrade Note

1. Download **`AuraWave-v1.3.0-universal.apk`** (and optional `SHA256SUMS.txt`) from [Releases](https://github.com/smukulsaini369090-hub/AuraWave/releases).
2. Install on Android 7+ (phone, tablet, TV, or Android Auto).
3. **Upgrade notice:** AuraWave `v1.2.0+` uses a **permanent private RSA-4096 release keystore**, so `v1.3.0` installs cleanly in-place over `v1.2.0` / `v1.2.1` with zero data loss. (If upgrading from an old debug-signed `v1.0.0` / `v1.1.0` build, uninstall once first.)

---

## Build From Source

Requires **JDK 25 (Temurin)**, **Android SDK 37.2**, **NDK `30.0.16248370`**, and **CMake `4.1.2`**.

### Windows PowerShell 5.1
```powershell
.\gradlew.bat :androidApp:testFossDebugUnitTest :androidApp:assembleFossRelease --build-cache --parallel
adb install -r androidApp\build\outputs\apk\foss\release\androidApp-foss-release.apk
```

### Linux / macOS
```bash
chmod +x gradlew
./gradlew :androidApp:testFossDebugUnitTest :androidApp:assembleFossRelease --build-cache --parallel
```

> Release signing reads `AURAWAVE_KEYSTORE_PATH`, `AURAWAVE_KEYSTORE_PASSWORD`, `AURAWAVE_KEY_ALIAS`, and `AURAWAVE_KEY_PASSWORD` (or an untracked local `keystore.properties`). Without them, builds fall back safely to debug signing with a Gradle warning so PRs and forks always compile.

---

## Roadmap

See [docs/ROADMAP_V1_3.md](docs/ROADMAP_V1_3.md) for the planned `v1.3.0+` design blueprint (True 24/32-bit Float `AudioSink` for USB-C DACs/LDAC and 3-point spatial room calibration + EqualizerAPO `.txt` export).

---

## License & Credits

Licensed under **GNU GPL-3.0** ([LICENSE](LICENSE)). Built upon the open-source [Metrolist](https://github.com/MetrolistGroup/Metrolist) project (and its [InnerTune](https://github.com/z-huang/InnerTune) roots), engineered with a custom 32-bit float adaptive DSP, BS.1770-4 LUFS/FIR, AutoEQ precision importer, and on-device Room Calibration engine by **Mukul Saini**.

> Not affiliated with, endorsed by, or sponsored by Google LLC or YouTube.
