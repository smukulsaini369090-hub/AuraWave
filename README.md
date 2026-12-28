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

## Verified Engineering Highlights (`v1.2.0`)

Every figure below is verified by automated JVM unit tests (`testFossDebugUnitTest`) and live Pixel 10a + Bluetooth soundbar testing:

| Subsystem | What It Does | Verified Result |
| :--- | :--- | :--- |
| **Crystal Mode v2** (`Light` / `Studio` / `Extreme`) | 32-bit float LR4+AP2 phase-coherent M/S vocal core, `-55 LUFS` gated upward maximizer, dynamic de-esser/de-harsher, and zero-clip lookahead limiter (`-1.0 dBTP` BT / `-0.3 dBTP` wired) | `0.011 dB` neutral 3-band sum error; `+3.64 / +6.51 / +10.34 dB` clean lift on `-16 dBFS` music; `+12 dBFS` stress capped cleanly below ceiling |
| **ITU-R BS.1770-4 Loudness & True Peak** | Pure-Kotlin bilinear K-weighting (`400 ms` Momentary / `3.0 s` Short-Term LUFS, `-55 LUFS` silence gate) + normative `48-tap 4×` polyphase FIR True Peak (zero JNI, zero audio-thread allocs) | `M=-23.04 / S=-23.04 LUFS` on `-23.0 LUFS` ref (`0.04 LU` error); detects `+3.05 dB` inter-sample peak on `fs/4 +45°`; `+3.9 KB` APK delta |
| **AutoEQ Parametric Importer** | Per-device EqualizerAPO / AutoEQ `.txt` import (`<= 64 KB`, `PK`/`LSC`/`HSC`, top-10 `|gain|` cap, auto negative headroom preamp, double-precision DF1 biquads) via SAF — **zero storage permissions** | `fc(1 kHz) = -0.00 dB`, `1oct(500 Hz) = -5.37 dB`; stored per device in LRU-32 memory |
| **4-Second Room Calibration** | On-device logarithmic sine sweep (`40 Hz–16 kHz`), BT-latency-safe sync chirp + `850 ms` drain settle, Farina inverse deconvolution, `1/3`-octave smoothing, peak-cut-biased 8-band solver (`±1/3`-oct null skip `< -10 dB`) | `0.30 dB` flat-room error; live Pixel 10a + `Aavante Bar 1800v2`: `SNR 46.5 dB`, `664.0 ms` latency lock, `0` clipped samples (`GOOD`) |
| **Concert Hall & BS2B Crossfeed** | 8-ch/4-ch Hadamard FDN Concert Hall (dry bass crossover, bypassed on TVs/soundbars/USB DAC) + Mid/Side BS2B crossfeed (strictly headphones/TWS only) | `37.7 dB` dry-bass isolation (8-ch), `0.000 dB` mono error (BS2B) |
| **Zero-Bypass Codec Pipeline** | Bundled native `libopus` + fixed Media3 `1.12` sink path so OPUS, AAC, FLAC, and MP3 all pass through the full DSP chain | Live `OPUS • 158k` (`48 kHz`): `Underruns=0`, `Flags=0x000` |
| **Privacy & Footprint** | ₹0 / free, zero ads, zero telemetry, on-demand `RECORD_AUDIO` only when starting calibration (zero startup mic prompt) | `~15.3 MB` Universal 4-ABI (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) |

---

## Installation & Upgrade Note

1. Download **`AuraWave-v1.2.0-universal.apk`** (and optional `SHA256SUMS.txt`) from [Releases](https://github.com/smukulsaini369090-hub/AuraWave/releases).
2. Install on Android 7+ (phone, tablet, TV, or Android Auto).
3. **One-time signing upgrade notice:** Starting with `v1.2.0`, AuraWave uses a **permanent private RSA-4096 release keystore**. If you previously installed a debug-signed pre-release (`v1.0.0` / `v1.1.0`), Android requires a **one-time uninstall** before installing `v1.2.0`. All future updates from `v1.2.0` onward will install cleanly in-place.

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
