#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace soundbrain::dsp {

enum class OutputCeilingMode : int32_t {
    WiredDac = 0,            // -0.3 dBTP
    BluetoothShield = 1,     // -1.5 dBTP (default for Bluetooth A2DP/SBC)
    BluetoothAggressive = 2, // -2.0 dBTP (1-tap extra armor for hot masters over SBC)
};

enum class TestSignalMode : int32_t {
    Off = 0,
    Sine1kHz = 1,
    PinkNoise = 2,
    BassSweep30To200 = 3,
};

enum class MasteringPreset : int32_t {
    Auto = 0,
    CrystalClarity = 1,
    PureDirect = 2,
    ConcertHall = 3,
    StudioClarity = 4,
    DeepBass = 5,
    PureFlat = 6,
    Custom = 7,
};

enum class DeviceAcousticClass : int32_t {
    BluetoothSoundbarHome = 0,
    TwsEarbudsIem = 1,
    OverEarHeadphones = 2,
    CarAudio = 3,
    WiredDacAux = 4,
    PhoneSpeaker = 5,
    GenericBluetoothFallback = 6,
};

inline OutputCeilingMode ceilingModeForDevice(DeviceAcousticClass deviceClass) noexcept {
    return (deviceClass == DeviceAcousticClass::WiredDacAux)
               ? OutputCeilingMode::WiredDac
               : OutputCeilingMode::BluetoothShield;
}

inline double ceilingDbtpForMode(OutputCeilingMode mode) noexcept {
    switch (mode) {
        case OutputCeilingMode::WiredDac:
            return -0.3;
        case OutputCeilingMode::BluetoothAggressive:
            return -2.0;
        case OutputCeilingMode::BluetoothShield:
        default:
            return -1.5;
    }
}

struct DspParamsSnapshot {
    // Phase 1 core params
    bool bypass = false;
    bool autoHeadroom = true;
    float preampDb = 0.0f;          // [-12.0, +6.0]
    float bassShelfDb = 0.0f;       // [-6.0, +6.0] @ 90 Hz
    float vocalTiltDb = 0.0f;       // [-6.0, +6.0] @ 2.8 kHz presence
    float airShelfDb = 0.0f;        // [-6.0, +6.0] @ 10.5 kHz air
    OutputCeilingMode ceilingMode = OutputCeilingMode::BluetoothShield;
    TestSignalMode testSignalMode = TestSignalMode::Off;
    float testSignalGainDb = -3.0f; // [-36.0, +3.0]

    // Phase 2 psychoacoustic mastering params
    int32_t presetId = static_cast<int32_t>(MasteringPreset::Auto);
    float excursionGuardHz = 42.0f;     // 0 = off, else [32.0, 55.0] Hz LR4 HPF
    float harmonicBassAmount = 0.25f;   // [0.0, 1.0] (max blend capped <= -9 dB)
    float multibandDrcAmount = 0.35f;   // [0.0, 1.0]
    float transientAttack = 0.10f;      // [-1.0, +1.0]
    float transientSustain = 0.0f;      // [-1.0, +1.0]
    float stereoWidth = 1.18f;          // [0.0, 2.0] (neutral = 1.0)
    float dynamicLoudnessAmount = 0.15f;// [0.0, 1.0] ISO 226 equal-loudness contour

    // Universal autonomous playback context (updated via nativeUpdatePlaybackContext)
    int32_t deviceClassId = static_cast<int32_t>(DeviceAcousticClass::GenericBluetoothFallback);
    float volumeFraction = 0.7f;        // [0.0, 1.0] system music volume ratio
    int32_t trackEpoch = 0;             // monotonic per-track counter

    static DspParamsSnapshot forPreset(MasteringPreset preset) noexcept {
        DspParamsSnapshot p{};
        p.presetId = static_cast<int32_t>(preset);
        switch (preset) {
            case MasteringPreset::Auto:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 0.80f;
                p.bassShelfDb = 0.0f;
                p.vocalTiltDb = 1.6f;
                p.airShelfDb = 0.8f;
                p.excursionGuardHz = 42.0f;
                p.harmonicBassAmount = 0.25f;
                p.multibandDrcAmount = 0.35f;
                p.transientAttack = 0.10f;
                p.transientSustain = 0.0f;
                p.stereoWidth = 1.18f;
                p.dynamicLoudnessAmount = 0.15f;
                break;
            case MasteringPreset::CrystalClarity:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 0.80f;
                p.bassShelfDb = 0.0f;
                p.vocalTiltDb = 2.2f;
                p.airShelfDb = 1.2f;
                p.excursionGuardHz = 42.0f;
                p.harmonicBassAmount = 0.25f;
                p.multibandDrcAmount = 0.35f;
                p.transientAttack = 0.15f;
                p.transientSustain = -0.05f;
                p.stereoWidth = 1.20f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::PureDirect:
                p.bypass = true;
                p.autoHeadroom = false;
                p.preampDb = 0.0f;
                p.bassShelfDb = 0.0f;
                p.vocalTiltDb = 0.0f;
                p.airShelfDb = 0.0f;
                p.excursionGuardHz = 0.0f;
                p.harmonicBassAmount = 0.0f;
                p.multibandDrcAmount = 0.0f;
                p.transientAttack = 0.0f;
                p.transientSustain = 0.0f;
                p.stereoWidth = 1.00f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::ConcertHall:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 0.85f;
                p.bassShelfDb = 1.8f;
                p.vocalTiltDb = -1.2f;
                p.airShelfDb = 1.8f;
                p.excursionGuardHz = 42.0f;
                p.harmonicBassAmount = 0.15f;
                p.multibandDrcAmount = 0.25f;
                p.transientAttack = -0.15f;
                p.transientSustain = 0.55f;
                p.stereoWidth = 1.55f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::StudioClarity:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 0.45f;
                p.bassShelfDb = -1.8f;
                p.vocalTiltDb = 3.5f;
                p.airShelfDb = 1.5f;
                p.excursionGuardHz = 50.0f;
                p.harmonicBassAmount = 0.0f;
                p.multibandDrcAmount = 0.45f;
                p.transientAttack = 0.20f;
                p.transientSustain = -0.15f;
                p.stereoWidth = 1.00f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::DeepBass:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 1.25f;
                p.bassShelfDb = 3.5f;
                p.vocalTiltDb = -0.5f;
                p.airShelfDb = 0.5f;
                p.excursionGuardHz = 36.0f;
                p.harmonicBassAmount = 0.65f;
                p.multibandDrcAmount = 0.40f;
                p.transientAttack = 0.35f;
                p.transientSustain = 0.10f;
                p.stereoWidth = 1.12f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::PureFlat:
                p.bypass = false;
                p.autoHeadroom = false;
                p.preampDb = 0.0f;
                p.bassShelfDb = 0.0f;
                p.vocalTiltDb = 0.0f;
                p.airShelfDb = 0.0f;
                p.excursionGuardHz = 0.0f;
                p.harmonicBassAmount = 0.0f;
                p.multibandDrcAmount = 0.0f;
                p.transientAttack = 0.0f;
                p.transientSustain = 0.0f;
                p.stereoWidth = 1.00f;
                p.dynamicLoudnessAmount = 0.0f;
                break;
            case MasteringPreset::Custom:
            default:
                break;
        }
        p.sanitize();
        return p;
    }

    void sanitize() noexcept {
        preampDb = std::clamp(std::isfinite(preampDb) ? preampDb : 0.0f, -12.0f, 6.0f);
        bassShelfDb = std::clamp(std::isfinite(bassShelfDb) ? bassShelfDb : 0.0f, -6.0f, 6.0f);
        vocalTiltDb = std::clamp(std::isfinite(vocalTiltDb) ? vocalTiltDb : 0.0f, -6.0f, 6.0f);
        airShelfDb = std::clamp(std::isfinite(airShelfDb) ? airShelfDb : 0.0f, -6.0f, 6.0f);
        testSignalGainDb = std::clamp(std::isfinite(testSignalGainDb) ? testSignalGainDb : -3.0f, -36.0f, 3.0f);

        presetId = std::clamp(presetId, 0, 7);
        deviceClassId = std::clamp(deviceClassId, 0, 6);
        volumeFraction = std::clamp(std::isfinite(volumeFraction) ? volumeFraction : 0.7f, 0.0f, 1.0f);
        trackEpoch = std::max(0, trackEpoch);
        if (!std::isfinite(excursionGuardHz) || excursionGuardHz <= 0.0f) {
            excursionGuardHz = 0.0f;
        } else if (presetId == static_cast<int32_t>(MasteringPreset::Auto)) {
            const float maxAutoHz =
                (deviceClassId == static_cast<int32_t>(DeviceAcousticClass::PhoneSpeaker)) ? 130.0f : 55.0f;
            excursionGuardHz = std::clamp(excursionGuardHz, 20.0f, maxAutoHz);
        } else {
            excursionGuardHz = std::clamp(excursionGuardHz, 32.0f, 55.0f);
        }
        harmonicBassAmount = std::clamp(std::isfinite(harmonicBassAmount) ? harmonicBassAmount : 0.0f, 0.0f, 1.0f);
        multibandDrcAmount = std::clamp(std::isfinite(multibandDrcAmount) ? multibandDrcAmount : 0.0f, 0.0f, 1.0f);
        transientAttack = std::clamp(std::isfinite(transientAttack) ? transientAttack : 0.0f, -1.0f, 1.0f);
        transientSustain = std::clamp(std::isfinite(transientSustain) ? transientSustain : 0.0f, -1.0f, 1.0f);
        stereoWidth = std::clamp(std::isfinite(stereoWidth) ? stereoWidth : 1.0f, 0.0f, 2.0f);
        dynamicLoudnessAmount = std::clamp(std::isfinite(dynamicLoudnessAmount) ? dynamicLoudnessAmount : 0.0f, 0.0f, 1.0f);
    }

    bool isEqNeutral() const noexcept {
        return std::fabs(bassShelfDb) < 1e-4f &&
               std::fabs(vocalTiltDb) < 1e-4f &&
               std::fabs(airShelfDb) < 1e-4f;
    }

    bool isPhase2Neutral() const noexcept {
        return excursionGuardHz <= 0.0f &&
               harmonicBassAmount < 1e-4f &&
               multibandDrcAmount < 1e-4f &&
               std::fabs(transientAttack) < 1e-4f &&
               std::fabs(transientSustain) < 1e-4f &&
               std::fabs(stereoWidth - 1.0f) < 1e-4f &&
               dynamicLoudnessAmount < 1e-4f;
    }
};

/**
 * Lock-free atomic double-buffered parameter bank.
 * UI thread writes inactive slot and publishes index; audio thread loads atomically (0 locks).
 */
class AtomicParamsBank {
public:
    AtomicParamsBank() noexcept {
        slots_[0] = DspParamsSnapshot{};
        slots_[1] = DspParamsSnapshot{};
    }

    void write(DspParamsSnapshot next) noexcept {
        next.sanitize();
        const uint32_t current = activeSlot_.load(std::memory_order_relaxed);
        const uint32_t inactive = current ^ 1U;
        slots_[inactive] = next;
        activeSlot_.store(inactive, std::memory_order_release);
        version_.fetch_add(1U, std::memory_order_release);
    }

    DspParamsSnapshot read() const noexcept {
        const uint32_t idx = activeSlot_.load(std::memory_order_acquire);
        return slots_[idx];
    }

    uint32_t version() const noexcept {
        return version_.load(std::memory_order_acquire);
    }

private:
    std::array<DspParamsSnapshot, 2> slots_{};
    alignas(64) std::atomic<uint32_t> activeSlot_{0};
    alignas(64) std::atomic<uint32_t> version_{1};
};

/**
 * Click-free one-pole exponential parameter smoother (eliminates slider zipper noise).
 */
class OnePoleSmoother {
public:
    void prepare(double sampleRate, double timeMs) noexcept {
        const double sr = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        const double tau = std::max(0.0005, timeMs * 0.001);
        coeff_ = 1.0 - std::exp(-1.0 / (sr * tau));
    }

    void snap(double value) noexcept {
        current_ = value;
        target_ = value;
    }

    void setTarget(double target) noexcept {
        target_ = target;
    }

    double next() noexcept {
        current_ += coeff_ * (target_ - current_);
        if (std::fabs(target_ - current_) < 1e-9) {
            current_ = target_;
        }
        return current_;
    }

    double value() const noexcept { return current_; }

private:
    double current_ = 0.0;
    double target_ = 0.0;
    double coeff_ = 0.002;
};

struct TelemetrySnapshot {
    float inputPeakDb = -120.0f;
    float outputTruePeakDbtp = -120.0f;
    float gainReductionDb = 0.0f;
    float momentaryLufs = -70.0f;
    float shortTermLufs = -70.0f;
    float appliedHeadroomDb = 0.0f;
    uint32_t xrunCount = 0;
    uint32_t sampleRate = 48000;
    uint32_t bufferFrames = 0;
    bool bypassActive = false;
    bool ringUnderrun = false;
    std::array<float, 4> bandGrDb{};
    float phaseCorrelation = 0.0f;
    bool dynamicLoudnessActive = false;
    std::array<float, 32> spectrumDb{};
};

} // namespace soundbrain::dsp
