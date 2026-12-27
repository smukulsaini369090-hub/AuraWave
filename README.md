<div align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="AuraWave icon" width="136" height="136" />
  <h1>AuraWave</h1>
  <p><strong>Stream &amp; enjoy any song in MP3 (audio) and MP4 (video) — 100% Free &amp; Ad-Free.</strong></p>
  <p>
    <a href="https://github.com/smukulsaini369090-hub/AuraWave/releases"><img src="https://img.shields.io/badge/Releases-Download%20APK-0ea5e9?style=for-the-badge" alt="Download AuraWave APK" /></a>
    <a href="https://github.com/smukulsaini369090-hub/AuraWave/blob/main/LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-22c55e?style=for-the-badge" alt="GPL-3.0 License" /></a>
    <img src="https://img.shields.io/badge/Android-7%2B%20%7C%20Universal%204--ABI-1e293b?style=for-the-badge" alt="Android Universal 4-ABI" />
  </p>
  <p>Created &amp; maintained by <a href="https://github.com/smukulsaini369090-hub"><strong>Mukul Saini (@smukulsaini369090-hub)</strong></a></p>
</div>

---

## Why AuraWave?

AuraWave is built for people who just want **crystal-clear music on every speaker** — without paying for subscriptions, dealing with ads, or fiddling with complex equalizer sliders.

- **One-Tap Crystal Clarity:** Tap the **`Crystal`** button right on the Now Playing screen to bring voices and lyrics forward clearly, tame harsh sounds, and keep volume balanced smoothly from quiet acoustic songs to loud tracks.
- **Hadamard Concert Hall Mode:** Adds natural auditorium depth with tight, punchy bass (never muddy or echoey). Turns off automatically on TVs and soundbars so sound never doubles up.
- **Smart Headphone Crossfeed (Mid/Side BS2B):** Gently relaxes ear fatigue on verified headphones and TWS earbuds, and switches off automatically on speakers, cars, and Concert Hall mode.
- **Smart Car, Soundbar & Speaker Protection:** Automatically tunes sound for Android Auto / car stereos, soundbars, TVs, wired headsets, Bluetooth audio, USB DACs, and phone speakers (protecting small speakers from crackle at 90–100% volume).
- **Remembers Your Devices:** Saves your preferred audio setting separately for up to 32 connected devices (car, earbuds, speaker, soundbar).
- **Instant USB DAC Detach Pause:** Immediately pauses playback when you unplug a USB audio adapter so music never blasts unexpectedly from your phone speaker.
- **Full 32-Bit Float Audio Pipeline:** Equalizer, loudness normalization, Concert Hall, Crystal Clarity, and BS2B all run in clean 32-bit float precision with 16-bit fallback and zero audio clicks.
- **Zero Extra Permissions & Compact Universal APK:** Installs cleanly as **`com.mukulsaini.aurawave`** under **17 MB** across `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.

---

## Download & Install

1. Open [Releases](https://github.com/smukulsaini369090-hub/AuraWave/releases) and download the latest universal APK.
2. Install directly on any Android 7+ phone, tablet, TV, or Android Auto head unit.
3. Press play — smart sound tuning works automatically from the very first song.

---

## Build from Source

```powershell
# Optional in local.properties (no mirror URLs are bundled by default):
# LOSSLESS_REGISTRY_URL=https://your-registry.example/mirrors.json

.\gradlew.bat :androidApp:testFossDebugUnitTest :androidApp:assembleFossRelease --build-cache --parallel
adb install -r androidApp\build\outputs\apk\foss\release\androidApp-foss-release.apk
```

---

## License & Credits

Licensed under **GNU GPL-3.0**. Built upon the open-source [Metrolist](https://github.com/MetrolistGroup/Metrolist) foundation with a custom 32-bit float adaptive audio mastering engine by **Mukul Saini**.

> Not affiliated with, endorsed by, or sponsored by Google LLC or YouTube.
