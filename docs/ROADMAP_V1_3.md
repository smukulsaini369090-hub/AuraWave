# AuraWave `v1.3.0+` Technical Blueprint (Design Only)

> Status: **Blueprint / Not Yet Implemented.** Preserves `v1.2.0` scope cleanly while capturing exact repository entry points, contracts, and tradeoffs for the next milestone.

---

## 1. True 24-Bit / 32-Bit Float Output for USB-C DACs & LDAC

### Problem Statement (Verified on Disk)
In Media3 `1.12.0-rc02`, `DefaultAudioSink.configure()` bypasses the entire `AudioProcessorChain` whenever `enableFloatOutput == true` and the decoder emits `PCM_FLOAT` / `24-bit` / `32-bit` (e.g., bundled `LibopusAudioRenderer` and Hi-Res FLAC). AuraWave `v1.2.0` fixes this safely via `.setEnableFloatOutput(false)` at `androidApp/src/main/kotlin/com/metrolist/android/playback/SilenceSkippingSupport.kt:291`, keeping 100% of DSP active at the cost of converting processed float buffers down to `PCM_16BIT` before the final `AudioTrack`.

### Target Architecture (Option 1 — Recommended Leanest Design)
- **File target:** `androidApp/src/main/kotlin/com/metrolist/android/playback/SilenceSkippingSupport.kt` + new `FloatOutputAudioSinkAdapter.kt` (thin wrapper around `DefaultAudioSink`).
- **Route-aware rule:**
  - `USB_DAC` / `WIRED` (when `Pure Direct` is ON and `Crystal` / `Hall` / `BS2B` / `EQ` are all bypassed): allow native float/24-bit/32-bit passthrough (`MIXER_BEHAVIOR_BIT_PERFECT` on Android 14+).
  - **DSP-active routes (e.g., `LDAC` / `USB_DAC` / `WIRED` with `Crystal` or `EQ` ON):** Run the full `AudioProcessorChain` in `C.ENCODING_PCM_FLOAT`, **never** using `DefaultAudioSink`'s float-bypass branch; instead encode/hand off processed `PCM_FLOAT` directly to an `AudioTrack` configured with `AudioFormat.ENCODING_PCM_FLOAT` (API 21+) or `ENCODING_PCM_24BIT_PACKED` (API 31+) via a minimal custom `PcmFloatSink` tail stage (or upstream Media3 `DefaultAudioSink` fix once merged in Media3 `1.13+`).
- **Key contracts & safety invariants:**
  - Fallback instantly to `PCM_16BIT` if `AudioTrack` throws `IllegalArgumentException` or `STATE_UNINITIALIZED` on OEM HALs.
  - Zero allocations in `queueInput()`; preserve sample-accurate `getCurrentPositionUs()` for gapless/Automix sync.
  - Test gate: deterministic `AudioTrack`-mock + Pixel 10a `dumpsys media.audio_flinger` verifying `Processing format: 0x5` + `Track format: 0x5 (AUDIO_FORMAT_PCM_FLOAT)` + `0` underruns.

---

## 2. Multi-Point Room Calibration (3-Spot Spatial Averaging) + EqualizerAPO `.txt` Export

### Problem Statement
A single phone-mic position measures localized comb-filtering dips caused by nearby reflections/furniture. Averaging 3 slightly spaced listening positions (`Left / Center / Right`, ~`30–40 cm` apart) keeps real modal room booms intact while smoothing seat-specific spikes so EQ corrections sound balanced across the whole sofa/desk.

### Target Architecture
- **Pure-KMP engine extension (`shared/src/commonMain/kotlin/com/metrolist/shared/audio/RoomCalibrationEngine.kt`):**
  - Add `analyzeMultiPoint(recordings: List<FloatArray>, deviceKey: String, micSource: String, sampleRate: Int): RoomCalibrationResult`.
  - Per sweep: run existing sync-chirp latency lock, Farina deconvolution, `[-12 ms, +250 ms]` Tukey window, `32,768`-pt FFT, and `1/3`-octave smoothing.
  - **Power-average (never naive dB-average) the 3 linear magnitude spectra:** `avgPower[k] = (|H1|^2 + |H2|^2 + |H3|^2) / 3`, then convert to dB and normalize to median `[200 Hz, 2.5 kHz]`.
  - Feed `avgDb` into the existing conservative 8-band solver (`solveConservativeRoomEq`, preserving `±1/3`-oct deep-null skip `< -10 dB`).
- **Controller & UI (`RoomCalibrationController.kt` + `RoomCalibrationSheet.kt`):**
  - Minimal step indicator (`Spot 1 of 3 — Center` → `Spot 2 of 3 — Left` → `Spot 3 of 3 — Right`) with single-spot quick mode preserved as default so casual users still finish in 6 seconds.
- **1-Tap EqualizerAPO `.txt` Export:**
  - Add pure-KMP `SavedDeviceEqProfile.toEqualizerApoText(): String` in `AutoEqParametricParser.kt` (emitting standard `Preamp:` + `Filter N: ON PK Fc ... Hz Gain ... dB Q ...` lines).
  - Wire Android SAF `ActivityResultContracts.CreateDocument("text/plain")` alongside `LocalAutoEqProfilePicker` in `AcousticPrecisionLocals.kt` + `MetrolistApp.kt` (zero storage permissions).
  - Test gate: round-trip `profile -> toEqualizerApoText() -> AutoEqParametricParser.parse()` matching every `(Fc, Gain, Q)` within `0.01`.
