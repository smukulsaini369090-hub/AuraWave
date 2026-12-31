#pragma once

#include "DspParams.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace soundbrain::dsp {

/**
 * Universal Autonomous Song-Adaptive Mastering Engine (header-only C++20).
 * Invariants:
 *  - Zero heap allocations, zero mutexes, zero device-brand hardcoding.
 *  - Silence-aware 3.0 s active-audio seed using 2048-pt FFT Parseval band energies
 *    (32 log-spaced bins, 20 Hz - 20 kHz), block peak/RMS crest factor, and stereo L/R correlation.
 *  - Stage 2 continuous chorus-aware rolling tracking (tau = 10.0 s, silence-gated < -45 dBFS)
 *    run at ~4 Hz post-lock: if |rolling.crest - anchored.crest| >= 2.5 dB or
 *    |rolling.bassRatio - anchored.bassRatio| >= 0.08 persists >= 2.0 s active audio,
 *    re-centers anchoredDescriptors_ and re-synthesizes currentTarget_ with Chorus Punch Guard
 *    clamping preampDb within [seedPreampDb_ - 0.6, seedPreampDb_ + 0.6] dB.
 *  - Per-track hysteresis lock: resets cleanly on trackEpoch change or deviceClassId change;
 *    volume updates apply when |delta volumeFraction| >= 0.10.
 *  - Output ceiling: WiredDacAux -> WiredDac (-0.3 dBTP); all others -> BluetoothShield (-1.5 dBTP)
 *    unless caller explicitly requested BluetoothAggressive (-2.0 dBTP). PhoneSpeaker uses
 *    BluetoothShield (-1.5 dBTP) to keep micro-drivers safely clamped without adding enum modes.
 */
class AutonomousSongMaster {
public:
    static constexpr double kAnalysisDurationSec = 3.0;
    static constexpr double kRollingTauSec = 10.0;
    static constexpr double kSectionShiftHoldSec = 2.0;
    static constexpr double kCrestShiftThresholdDb = 2.5;
    static constexpr double kBassRatioShiftThreshold = 0.08;
    static constexpr float kChorusPunchGuardDb = 0.6f;
    static constexpr double kSilenceRmsLinear = 0.00562341325; // -45 dBFS
    static constexpr float kVolumeHysteresis = 0.10f;
    static constexpr size_t kSpectrumBins = 32;

    struct DeviceEnvelope {
        float excursionGuardHz = 36.0f;
        float harmonicBass = 0.15f;
        float vocalTiltDb = 1.0f;
        float airShelfDb = 0.5f;
        float multibandDrc = 0.30f;
        float transientAttack = 0.10f;
        float transientSustain = 0.0f;
        float stereoWidth = 1.08f;
        float baseIsoLoudness = 0.15f;
        OutputCeilingMode ceilingMode = OutputCeilingMode::BluetoothShield;
    };

    struct SongDescriptors {
        float bassRatio = 0.31f;       // 20-173 Hz / broadband
        float vocalMaskRatio = 0.43f;  // 215-2866 Hz / (low + mid + high)
        float brightnessRatio = 0.33f; // 3.56-13 kHz / (mid + high)
        float crestFactorDb = 12.0f;   // peakDb - rmsDb
        float stereoCorr = 0.60f;      // Pearson L/R correlation [-1, +1]
    };

    static constexpr DeviceEnvelope envelopeForDevice(DeviceAcousticClass cls) noexcept {
        switch (cls) {
            case DeviceAcousticClass::BluetoothSoundbarHome:
                return {42.0f, 0.28f, 1.4f, 0.8f, 0.35f, 0.10f, 0.0f, 1.18f, 0.15f, OutputCeilingMode::BluetoothShield};
            case DeviceAcousticClass::TwsEarbudsIem:
                return {28.0f, 0.08f, 0.8f, 0.4f, 0.30f, 0.08f, 0.0f, 1.04f, 0.15f, OutputCeilingMode::BluetoothShield};
            case DeviceAcousticClass::OverEarHeadphones:
                return {24.0f, 0.00f, 0.6f, 0.6f, 0.25f, 0.08f, 0.0f, 1.15f, 0.15f, OutputCeilingMode::BluetoothShield};
            case DeviceAcousticClass::CarAudio:
                return {46.0f, 0.22f, 2.4f, 0.6f, 0.55f, 0.12f, 0.0f, 1.06f, 0.15f, OutputCeilingMode::BluetoothShield};
            case DeviceAcousticClass::WiredDacAux:
                return {0.0f, 0.00f, 0.3f, 0.3f, 0.15f, 0.05f, 0.0f, 1.05f, 0.10f, OutputCeilingMode::WiredDac};
            case DeviceAcousticClass::PhoneSpeaker:
                // Uses BluetoothShield (-1.5 dBTP) as a conservative micro-driver peak clamp.
                return {105.0f, 0.55f, 2.2f, 0.6f, 0.55f, 0.12f, 0.0f, 1.00f, 0.20f, OutputCeilingMode::BluetoothShield};
            case DeviceAcousticClass::GenericBluetoothFallback:
            default:
                return {36.0f, 0.15f, 1.0f, 0.5f, 0.30f, 0.08f, 0.0f, 1.08f, 0.15f, OutputCeilingMode::BluetoothShield};
        }
    }

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        requiredActiveFrames_ = static_cast<uint64_t>(std::llround(sampleRate_ * kAnalysisDurationSec));
        requiredShiftHoldFrames_ = static_cast<uint64_t>(std::llround(sampleRate_ * kSectionShiftHoldSec));
        initialized_ = false;
        resetAccumulators();
        resetRollingState();
        locked_ = false;
        postSeedSectionShift_ = false;
        hasSeedPreamp_ = false;
        seedPreampDb_ = 0.0f;
        sectionShiftCount_ = 0;
        lastDeviceClass_ = DeviceAcousticClass::GenericBluetoothFallback;
        lastTrackEpoch_ = 0;
        lastVolumeFraction_ = 0.7f;
        lastCeilingOverride_ = OutputCeilingMode::BluetoothShield;
        lastDescriptors_ = SongDescriptors{};
        anchoredDescriptors_ = SongDescriptors{};
        rollingDescriptors_ = SongDescriptors{};
        currentTarget_ = buildBaselineSnapshot(lastDeviceClass_, lastVolumeFraction_, lastTrackEpoch_, OutputCeilingMode::BluetoothShield);
    }

    void resetForNewContext(
        DeviceAcousticClass deviceClass,
        float volumeFraction,
        int32_t trackEpoch,
        OutputCeilingMode requestedCeiling
    ) noexcept {
        lastDeviceClass_ = deviceClass;
        lastVolumeFraction_ = std::clamp(std::isfinite(volumeFraction) ? volumeFraction : 0.7f, 0.0f, 1.0f);
        lastTrackEpoch_ = std::max(0, trackEpoch);
        lastCeilingOverride_ = requestedCeiling;
        resetAccumulators();
        resetRollingState();
        locked_ = false;
        postSeedSectionShift_ = false;
        hasSeedPreamp_ = false;
        seedPreampDb_ = 0.0f;
        sectionShiftCount_ = 0;
        lastDescriptors_ = SongDescriptors{};
        anchoredDescriptors_ = SongDescriptors{};
        rollingDescriptors_ = SongDescriptors{};
        currentTarget_ = buildBaselineSnapshot(deviceClass, lastVolumeFraction_, lastTrackEpoch_, requestedCeiling);
        initialized_ = true;
    }

    /**
     * Synchronizes track/device/volume context. Returns true when a brand-new context
     * triggered a clean baseline reset (so caller can reset input FFT ring if desired).
     */
    bool syncContext(
        int32_t deviceClassId,
        float volumeFraction,
        int32_t trackEpoch,
        OutputCeilingMode requestedCeiling
    ) noexcept {
        const auto cls = static_cast<DeviceAcousticClass>(std::clamp(deviceClassId, 0, 6));
        const float vol = std::clamp(std::isfinite(volumeFraction) ? volumeFraction : 0.7f, 0.0f, 1.0f);
        const int32_t epoch = std::max(0, trackEpoch);

        if (!initialized_ || cls != lastDeviceClass_ || epoch != lastTrackEpoch_) {
            resetForNewContext(cls, vol, epoch, requestedCeiling);
            return true;
        }

        if (requestedCeiling != lastCeilingOverride_) {
            lastCeilingOverride_ = requestedCeiling;
            currentTarget_.ceilingMode = resolveCeiling(cls, requestedCeiling);
        }

        if (std::fabs(vol - lastVolumeFraction_) >= kVolumeHysteresis) {
            lastVolumeFraction_ = vol;
            if (locked_) {
                currentTarget_ = synthesizeSnapshot(cls, anchoredDescriptors_, vol, epoch, requestedCeiling);
                // Explicit user volume change establishes a new listening-level preamp anchor.
                seedPreampDb_ = currentTarget_.preampDb;
                hasSeedPreamp_ = true;
                postSeedSectionShift_ = false;
                shiftActiveFrames_ = 0;
            } else {
                currentTarget_ = buildBaselineSnapshot(cls, vol, epoch, requestedCeiling);
            }
        }
        return false;
    }

    /**
     * Observes block stats computed on pre-DSP dry samples (ignoring silence < -45 dBFS).
     * Returns true when this block is active audio.
     */
    bool observeBlockStats(
        double sumSq,
        double sumLL,
        double sumRR,
        double sumLR,
        double blockPeak,
        size_t numFrames
    ) noexcept {
        if (locked_ || numFrames == 0) {
            return false;
        }
        const double meanSq = sumSq / static_cast<double>(numFrames);
        const double blockRms = std::sqrt(std::max(0.0, meanSq));
        if (blockRms < kSilenceRmsLinear) {
            return false;
        }

        const double rmsDb = 20.0 * std::log10(std::max(blockRms, 1e-9));
        if (blockPeak > windowPeak_) {
            windowPeak_ = blockPeak;
        }
        windowSumSq_ += sumSq;
        windowFrames_ += numFrames;
        accumSumLL_ += sumLL;
        accumSumRR_ += sumRR;
        accumSumLR_ += sumLR;
        accumActiveFrames_ += static_cast<uint64_t>(numFrames);

        // Compute crest factor over ~400 ms active windows so short 5 ms callbacks don't
        // under-report dynamic range (avoids sine half-cycle bias).
        const size_t targetWindow = std::max<size_t>(1, static_cast<size_t>(std::llround(sampleRate_ * 0.40)));
        if (windowFrames_ >= targetWindow) {
            const double winRms = std::sqrt(std::max(0.0, windowSumSq_ / static_cast<double>(windowFrames_)));
            if (winRms >= kSilenceRmsLinear) {
                const double winRmsDb = 20.0 * std::log10(std::max(winRms, 1e-9));
                const double winPeakDb = 20.0 * std::log10(std::max(windowPeak_, 1e-9));
                const double winCrest = std::clamp(winPeakDb - winRmsDb, 0.0, 30.0);
                const double w = static_cast<double>(windowFrames_);
                accumCrestDbWeighted_ += winCrest * w;
                accumCrestFrames_ += windowFrames_;
            }
            windowPeak_ = 0.0;
            windowSumSq_ = 0.0;
            windowFrames_ = 0;
        }
        (void)rmsDb;

        if (accumActiveFrames_ >= requiredActiveFrames_ && spectrumFrames_ > 0) {
            finalizeAndLock();
        }
        return true;
    }

    /**
     * Convenience wrapper computing block stats from interleaved stereo floats.
     */
    bool observeAudioBlock(const float* interleavedStereo, size_t numFrames) noexcept {
        if (locked_ || interleavedStereo == nullptr || numFrames == 0) {
            return false;
        }
        double sumSq = 0.0;
        double sumLL = 0.0;
        double sumRR = 0.0;
        double sumLR = 0.0;
        double blockPeak = 0.0;

        for (size_t i = 0; i < numFrames; ++i) {
            double l = interleavedStereo[i * 2];
            double r = interleavedStereo[i * 2 + 1];
            if (!std::isfinite(l)) l = 0.0;
            if (!std::isfinite(r)) r = 0.0;
            const double p = std::max(std::fabs(l), std::fabs(r));
            if (p > blockPeak) blockPeak = p;
            sumSq += 0.5 * (l * l + r * r);
            sumLL += l * l;
            sumRR += r * r;
            sumLR += l * r;
        }
        return observeBlockStats(sumSq, sumLL, sumRR, sumLR, blockPeak, numFrames);
    }

    /**
     * Observes one unsmoothed 32-bin log-spaced Parseval power spectrum frame (20 Hz - 20 kHz)
     * strictly during the initial 3.0 s active-audio analysis window.
     */
    void observeSpectrumDb(const std::array<float, kSpectrumBins>& rawSpectrumDb) noexcept {
        if (locked_) {
            return;
        }

        double bassR = 0.0;
        double vocalR = 0.0;
        double brightR = 0.0;
        if (!computeSpectralRatios(rawSpectrumDb, bassR, vocalR, brightR)) {
            return;
        }

        accumBassRatio_ += bassR;
        accumVocalMaskRatio_ += vocalR;
        accumBrightnessRatio_ += brightR;
        ++spectrumFrames_;

        if (accumActiveFrames_ >= requiredActiveFrames_) {
            finalizeAndLock();
        }
    }

    /**
     * Stage 2 continuous rolling spectrum update (called at ~4 Hz post-seed-lock).
     * Exponentially smooths spectral ratios with tau = 10.0 s using active frame duration.
     */
    void observeRollingSpectrumDb(
        const std::array<float, kSpectrumBins>& rawSpectrumDb,
        size_t activeFrames = 0
    ) noexcept {
        if (!locked_) {
            return;
        }

        double bassR = 0.0;
        double vocalR = 0.0;
        double brightR = 0.0;
        if (!computeSpectralRatios(rawSpectrumDb, bassR, vocalR, brightR)) {
            return;
        }

        size_t dtFrames = activeFrames;
        if (dtFrames == 0) {
            dtFrames = (rollingPendingSpecFrames_ > 0)
                           ? rollingPendingSpecFrames_
                           : static_cast<size_t>(std::llround(sampleRate_ * 0.25));
        }
        rollingPendingSpecFrames_ = 0;

        const double dtSec = std::clamp(static_cast<double>(dtFrames) / sampleRate_, 0.05, 1.0);
        const double alpha = 1.0 - std::exp(-dtSec / kRollingTauSec);
        rollingDescriptors_.bassRatio =
            static_cast<float>(std::clamp(rollingDescriptors_.bassRatio + alpha * (bassR - rollingDescriptors_.bassRatio), 0.0, 1.0));
        rollingDescriptors_.vocalMaskRatio =
            static_cast<float>(std::clamp(rollingDescriptors_.vocalMaskRatio + alpha * (vocalR - rollingDescriptors_.vocalMaskRatio), 0.0, 1.0));
        rollingDescriptors_.brightnessRatio =
            static_cast<float>(std::clamp(rollingDescriptors_.brightnessRatio + alpha * (brightR - rollingDescriptors_.brightnessRatio), 0.0, 1.0));
    }

    /**
     * Stage 2 continuous rolling block statistics (called at ~4 Hz post-seed-lock).
     * Silence-gated (< -45 dBFS ignored). Re-centers anchoredDescriptors_ and currentTarget_
     * when |rolling.crestFactorDb - anchored.crestFactorDb| >= 2.5 dB or
     * |rolling.bassRatio - anchored.bassRatio| >= 0.08 persists >= 2.0 s active audio.
     */
    bool observeRollingBlockStats(
        double sumSq,
        double sumLL,
        double sumRR,
        double sumLR,
        double blockPeak,
        size_t numFrames
    ) noexcept {
        if (!locked_ || numFrames == 0) {
            return false;
        }
        const double meanSq = sumSq / static_cast<double>(numFrames);
        const double blockRms = std::sqrt(std::max(0.0, meanSq));
        if (blockRms < kSilenceRmsLinear) {
            return false;
        }

        rollingPendingSpecFrames_ += numFrames;
        if (blockPeak > rollWinPeak_) {
            rollWinPeak_ = blockPeak;
        }
        rollWinSumSq_ += sumSq;
        rollWinSumLL_ += sumLL;
        rollWinSumRR_ += sumRR;
        rollWinSumLR_ += sumLR;
        rollWinFrames_ += numFrames;

        const size_t targetWindow = std::max<size_t>(1, static_cast<size_t>(std::llround(sampleRate_ * 0.20)));
        if (rollWinFrames_ >= targetWindow) {
            const double winRms = std::sqrt(std::max(0.0, rollWinSumSq_ / static_cast<double>(rollWinFrames_)));
            if (winRms >= kSilenceRmsLinear) {
                const double dtSec = static_cast<double>(rollWinFrames_) / sampleRate_;
                const double alpha = 1.0 - std::exp(-dtSec / kRollingTauSec);
                const double winRmsDb = 20.0 * std::log10(std::max(winRms, 1e-9));
                const double winPeakDb = 20.0 * std::log10(std::max(rollWinPeak_, 1e-9));
                const double winCrest = std::clamp(winPeakDb - winRmsDb, 0.0, 30.0);
                rollingDescriptors_.crestFactorDb = static_cast<float>(
                    std::clamp(rollingDescriptors_.crestFactorDb + alpha * (winCrest - rollingDescriptors_.crestFactorDb), 0.0, 30.0)
                );

                const double denom = std::sqrt(rollWinSumLL_ * rollWinSumRR_);
                if (denom > 1e-12) {
                    const double instCorr = std::clamp(rollWinSumLR_ / denom, -1.0, 1.0);
                    rollingDescriptors_.stereoCorr = static_cast<float>(
                        std::clamp(rollingDescriptors_.stereoCorr + alpha * (instCorr - rollingDescriptors_.stereoCorr), -1.0, 1.0)
                    );
                }

                evaluateSectionShift(static_cast<uint64_t>(rollWinFrames_));
            }
            rollWinPeak_ = 0.0;
            rollWinSumSq_ = 0.0;
            rollWinSumLL_ = 0.0;
            rollWinSumRR_ = 0.0;
            rollWinSumLR_ = 0.0;
            rollWinFrames_ = 0;
        }
        return true;
    }

    bool isLocked() const noexcept { return locked_; }
    bool isSeedLocked() const noexcept { return locked_; }
    bool wantsPostLockUpdate() const noexcept { return locked_; }
    bool isPostSeedSectionShift() const noexcept { return postSeedSectionShift_; }
    float seedPreampDb() const noexcept { return seedPreampDb_; }
    uint32_t sectionShiftCount() const noexcept { return sectionShiftCount_; }
    bool isInitialized() const noexcept { return initialized_; }
    uint64_t activeFramesAccumulated() const noexcept { return accumActiveFrames_; }
    const SongDescriptors& lastDescriptors() const noexcept { return lastDescriptors_; }
    const SongDescriptors& anchoredDescriptors() const noexcept { return anchoredDescriptors_; }
    const SongDescriptors& rollingDescriptors() const noexcept { return rollingDescriptors_; }
    const DspParamsSnapshot& currentTarget() const noexcept { return currentTarget_; }

    static float computeIsoLoudnessForVolume(float baseIso, float volumeFraction) noexcept {
        const float vol = std::clamp(std::isfinite(volumeFraction) ? volumeFraction : 0.7f, 0.0f, 1.0f);
        if (vol < 0.35f) {
            const float t = (0.35f - vol) / 0.35f;
            return std::clamp(0.30f + 0.55f * t, 0.30f, 0.85f);
        }
        if (vol < 0.55f) {
            const float t = (vol - 0.35f) / 0.20f;
            return std::clamp(0.30f + (baseIso - 0.30f) * t, 0.0f, 1.0f);
        }
        return std::clamp(baseIso, 0.0f, 1.0f);
    }

    static OutputCeilingMode resolveCeiling(
        DeviceAcousticClass cls,
        OutputCeilingMode requestedCeiling
    ) noexcept {
        if (cls == DeviceAcousticClass::WiredDacAux) {
            return OutputCeilingMode::WiredDac;
        }
        return (requestedCeiling == OutputCeilingMode::BluetoothAggressive)
                   ? OutputCeilingMode::BluetoothAggressive
                   : OutputCeilingMode::BluetoothShield;
    }

    static DspParamsSnapshot buildBaselineSnapshot(
        DeviceAcousticClass cls,
        float volumeFraction,
        int32_t trackEpoch,
        OutputCeilingMode requestedCeiling
    ) noexcept {
        const DeviceEnvelope env = envelopeForDevice(cls);
        const float iso = computeIsoLoudnessForVolume(env.baseIsoLoudness, volumeFraction);

        DspParamsSnapshot p{};
        p.bypass = false;
        p.autoHeadroom = false;
        p.presetId = static_cast<int32_t>(MasteringPreset::Auto);
        p.deviceClassId = static_cast<int32_t>(cls);
        p.volumeFraction = volumeFraction;
        p.trackEpoch = trackEpoch;
        p.ceilingMode = resolveCeiling(cls, requestedCeiling);

        p.bassShelfDb = 0.0f;
        p.vocalTiltDb = env.vocalTiltDb;
        p.airShelfDb = env.airShelfDb;
        p.excursionGuardHz = env.excursionGuardHz;
        p.harmonicBassAmount = env.harmonicBass;
        p.multibandDrcAmount = env.multibandDrc;
        p.transientAttack = env.transientAttack;
        p.transientSustain = env.transientSustain;
        p.stereoWidth = env.stereoWidth;
        p.dynamicLoudnessAmount = iso;
        p.preampDb = computeLoudnessMatchedPreamp(p, cls);
        p.sanitize();
        return p;
    }

    static DspParamsSnapshot synthesizeSnapshot(
        DeviceAcousticClass cls,
        const SongDescriptors& d,
        float volumeFraction,
        int32_t trackEpoch,
        OutputCeilingMode requestedCeiling
    ) noexcept {
        const DeviceEnvelope env = envelopeForDevice(cls);

        const double bassRatio = std::clamp(static_cast<double>(d.bassRatio), 0.0, 1.0);
        const double vocalMask = std::clamp(static_cast<double>(d.vocalMaskRatio), 0.0, 1.0);
        const double brightRatio = std::clamp(static_cast<double>(d.brightnessRatio), 0.0, 1.0);
        const double crestDb = std::clamp(static_cast<double>(d.crestFactorDb), 0.0, 30.0);
        const double corr = std::clamp(static_cast<double>(d.stereoCorr), -1.0, 1.0);

        const double bassExcess = std::clamp((bassRatio - 0.36) / 0.24, 0.0, 1.0);
        const double compressed = std::clamp((13.0 - crestDb) / 5.5, 0.0, 1.0);
        const double hotBass = bassExcess * compressed;
        const double bassDeficit = std::clamp((0.25 - bassRatio) / 0.20, 0.0, 1.0);

        const double vocalMasked = std::clamp((0.38 - vocalMask) / 0.24, 0.0, 1.0);
        const double vocalProminent = std::clamp((vocalMask - 0.56) / 0.26, 0.0, 1.0);

        const double darkDeficit = std::clamp((0.22 - brightRatio) / 0.16, 0.0, 1.0);
        const double brightMix = smoothStep(0.30, 0.44, brightRatio);
        const double extraBright = std::clamp((brightRatio - 0.44) / 0.26, 0.0, 1.0);

        const double isDynamic = std::clamp((crestDb - 13.0) / 7.0, 0.0, 1.0);
        const double isLoud = std::clamp((10.5 - crestDb) / 4.5, 0.0, 1.0);

        const double narrowStereo = std::clamp((corr - 0.72) / 0.26, 0.0, 1.0);
        const double wideStereo = std::clamp((0.35 - corr) / 0.35, 0.0, 1.0);

        const bool isWired = (cls == DeviceAcousticClass::WiredDacAux);
        const bool isPhone = (cls == DeviceAcousticClass::PhoneSpeaker);

        double exc = env.excursionGuardHz;
        double hb = env.harmonicBass;
        double bass = 0.0;
        double vocal = env.vocalTiltDb;
        double air = env.airShelfDb;
        double drc = env.multibandDrc;
        double att = env.transientAttack;
        double sus = env.transientSustain;
        double width = env.stereoWidth;

        // 1. Hot sub-heavy tracks: tighten excursion guard (+4..+6 Hz), tighten DRC (+0.15),
        // and cut bass slightly (-0.8..-1.5 dB) instead of stacking boost.
        if (hotBass > 0.01) {
            if (exc > 0.0) {
                exc += 4.0 + 2.0 * hotBass;
            }
            drc += 0.15 * hotBass;
            bass -= (0.8 + 0.7 * hotBass);
            hb *= (1.0 - 0.45 * hotBass);
        } else if (bassDeficit > 0.0) {
            if (isPhone) {
                // On phone micro-drivers, add gentle upper-bass harmonic perception rather than sub shelf.
                bass += 0.25 * bassDeficit;
                hb += 0.12 * bassDeficit;
            } else {
                const double scale = isWired ? 0.35 : 1.0;
                bass += 1.2 * bassDeficit * scale;
            }
        }

        // 2. Vocal masking balance.
        vocal += 0.9 * vocalMasked * (isWired ? 0.5 : 1.0);
        if (vocalProminent > 0.0) {
            vocal -= 0.4 * vocalProminent;
            sus += 0.10 * vocalProminent;
        }

        // 3. Brightness / sibilance guard: strictly negative (-0.5..-1.5 dB) on bright tracks.
        const double brightTargetAir = -0.5 - 1.0 * extraBright;
        const double warmAir = env.airShelfDb + (isWired ? 0.2 : 0.45) * darkDeficit;
        air = warmAir * (1.0 - brightMix) + brightTargetAir * brightMix;

        // 4. Dynamic range preservation vs loud compressed mix taming.
        if (isDynamic > 0.0) {
            drc -= (isWired ? 0.08 : 0.14) * isDynamic;
            att -= 0.05 * isDynamic;
            sus += 0.12 * isDynamic;
        }
        if (isLoud > 0.0) {
            drc += 0.10 * isLoud;
            att -= 0.08 * isLoud;
        }

        // 5. Correlation-safe stereo width adaptation.
        if (!isPhone) {
            width += 0.12 * narrowStereo;
            width -= 0.12 * wideStereo;
        }

        // Clamp strictly within safe per-device envelopes.
        const double maxExc = isPhone ? 130.0 : 55.0;
        if (exc > 0.0) {
            exc = std::clamp(exc, 20.0, maxExc);
        }
        hb = std::clamp(hb, 0.0, isPhone ? 0.72 : 0.45);
        bass = std::clamp(bass, -2.5, 2.0);
        vocal = std::clamp(vocal, 0.0, 3.2);
        air = std::clamp(air, -1.8, 1.5);
        drc = std::clamp(drc, 0.08, 0.82);
        att = std::clamp(att, -0.25, 0.30);
        sus = std::clamp(sus, -0.20, 0.30);
        width = isPhone ? 1.0 : std::clamp(width, 1.0, 1.32);

        const float iso = computeIsoLoudnessForVolume(env.baseIsoLoudness, volumeFraction);

        DspParamsSnapshot p{};
        p.bypass = false;
        p.autoHeadroom = false;
        p.presetId = static_cast<int32_t>(MasteringPreset::Auto);
        p.deviceClassId = static_cast<int32_t>(cls);
        p.volumeFraction = volumeFraction;
        p.trackEpoch = trackEpoch;
        p.ceilingMode = resolveCeiling(cls, requestedCeiling);

        p.excursionGuardHz = static_cast<float>(exc);
        p.harmonicBassAmount = static_cast<float>(hb);
        p.bassShelfDb = static_cast<float>(bass);
        p.vocalTiltDb = static_cast<float>(vocal);
        p.airShelfDb = static_cast<float>(air);
        p.multibandDrcAmount = static_cast<float>(drc);
        p.transientAttack = static_cast<float>(att);
        p.transientSustain = static_cast<float>(sus);
        p.stereoWidth = static_cast<float>(width);
        p.dynamicLoudnessAmount = iso;
        p.preampDb = computeLoudnessMatchedPreamp(p, cls, &d);
        p.sanitize();
        return p;
    }

private:
    static inline double smoothStep(double edge0, double edge1, double x) noexcept {
        const double t = std::clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    static float computeLoudnessMatchedPreamp(
        const DspParamsSnapshot& p,
        DeviceAcousticClass cls,
        const SongDescriptors* desc = nullptr
    ) noexcept {
        // Approximate BS.1770-4 K-weighted perceptual gain shift so processed Auto output stays
        // loudness-matched within |LUFS Delta| <= 0.8 LUFS against Pure Direct reference.
        const double bassW = desc ? std::clamp(0.06 + 0.26 * static_cast<double>(desc->bassRatio), 0.06, 0.28) : 0.16;
        const double vocalW = desc ? std::clamp(0.24 + 0.16 * static_cast<double>(desc->vocalMaskRatio), 0.24, 0.38) : 0.34;
        const double airW = desc ? std::clamp(0.14 + 0.42 * static_cast<double>(desc->brightnessRatio), 0.14, 0.46) : 0.18;
        const double excBaseLoss =
            (cls == DeviceAcousticClass::PhoneSpeaker)
                ? (desc ? (0.20 + 1.15 * static_cast<double>(desc->bassRatio)) : 0.35)
                : ((p.excursionGuardHz > 0.0f)
                       ? (0.012 * (static_cast<double>(p.excursionGuardHz) - 42.0) +
                          (desc ? 0.55 * std::max(0.0, static_cast<double>(desc->bassRatio) - 0.32) : 0.0))
                       : -0.20);
        const double drcComp = 2.35 * (static_cast<double>(p.multibandDrcAmount) - 0.30);
        const double wiredComp = (cls == DeviceAcousticClass::WiredDacAux) ? -0.45 : 0.0;
        const double isoTerm = (p.dynamicLoudnessAmount > 0.25f)
                                   ? (6.10 * (static_cast<double>(p.dynamicLoudnessAmount) - 0.25))
                                   : 0.0;
        const double eqDelta =
            bassW * static_cast<double>(p.bassShelfDb) +
            vocalW * (static_cast<double>(p.vocalTiltDb) - 1.6) +
            airW * (static_cast<double>(p.airShelfDb) - 0.8) +
            0.20 * (static_cast<double>(p.harmonicBassAmount) - 0.25);
        // Accurate Nyquist-cutoff 4x True-Peak limiting preserves bright/sibilant HF energy
        // instead of over-ducking it, so compensate excess brightness gently to hold LUFS parity.
        const double brightComp =
            desc ? (1.65 * std::max(0.0, static_cast<double>(desc->brightnessRatio) - 0.20)) : 0.0;

        const double preamp = 0.84 + excBaseLoss + drcComp + wiredComp - eqDelta - isoTerm - brightComp;
        return static_cast<float>(std::clamp(preamp, -3.0, 2.2));
    }

    static bool computeSpectralRatios(
        const std::array<float, kSpectrumBins>& rawSpectrumDb,
        double& bassR,
        double& vocalR,
        double& brightR
    ) noexcept {
        double eBass = 0.0;
        double eMid = 0.0;
        double eAir = 0.0;
        double eTotal = 0.0;

        for (size_t b = 0; b < kSpectrumBins; ++b) {
            const double db = std::isfinite(rawSpectrumDb[b]) ? static_cast<double>(rawSpectrumDb[b]) : -120.0;
            const double p = (db <= -115.0) ? 0.0 : std::pow(10.0, db * 0.1);
            eTotal += p;
            if (b <= 9) {
                eBass += p;        // 20 - 173 Hz
            } else if (b >= 11 && b <= 22) {
                eMid += p;         // 215 - 2866 Hz
            } else if (b >= 24 && b <= 29) {
                eAir += p;         // 3557 - 12988 Hz
            }
        }

        if (eTotal <= 1e-12) {
            return false;
        }

        bassR = eBass / eTotal;
        vocalR = eMid / std::max(1e-12, eBass + eMid + eAir);
        brightR = eAir / std::max(1e-12, eMid + eAir);
        return true;
    }

    void resetRollingState() noexcept {
        rollWinPeak_ = 0.0;
        rollWinSumSq_ = 0.0;
        rollWinSumLL_ = 0.0;
        rollWinSumRR_ = 0.0;
        rollWinSumLR_ = 0.0;
        rollWinFrames_ = 0;
        rollingPendingSpecFrames_ = 0;
        shiftActiveFrames_ = 0;
    }

    void evaluateSectionShift(uint64_t activeFrames) noexcept {
        const double dCrest = std::fabs(
            static_cast<double>(rollingDescriptors_.crestFactorDb) -
            static_cast<double>(anchoredDescriptors_.crestFactorDb)
        );
        const double dBass = std::fabs(
            static_cast<double>(rollingDescriptors_.bassRatio) -
            static_cast<double>(anchoredDescriptors_.bassRatio)
        );

        if (dCrest >= kCrestShiftThresholdDb || dBass >= kBassRatioShiftThreshold) {
            shiftActiveFrames_ += activeFrames;
            if (shiftActiveFrames_ >= requiredShiftHoldFrames_) {
                anchoredDescriptors_ = rollingDescriptors_;
                lastDescriptors_ = anchoredDescriptors_;
                DspParamsSnapshot next = synthesizeSnapshot(
                    lastDeviceClass_,
                    anchoredDescriptors_,
                    lastVolumeFraction_,
                    lastTrackEpoch_,
                    lastCeilingOverride_
                );
                // Chorus Punch Guard: preserve verse-to-chorus lift by capping preamp shift to +-0.6 dB vs seed.
                if (hasSeedPreamp_) {
                    next.preampDb = std::clamp(
                        next.preampDb,
                        seedPreampDb_ - kChorusPunchGuardDb,
                        seedPreampDb_ + kChorusPunchGuardDb
                    );
                }
                next.sanitize();
                currentTarget_ = next;
                shiftActiveFrames_ = 0;
                postSeedSectionShift_ = true;
                ++sectionShiftCount_;
            }
        } else {
            shiftActiveFrames_ = 0;
        }
    }

    void resetAccumulators() noexcept {
        accumActiveFrames_ = 0;
        accumCrestFrames_ = 0;
        accumCrestDbWeighted_ = 0.0;
        windowPeak_ = 0.0;
        windowSumSq_ = 0.0;
        windowFrames_ = 0;
        accumSumLL_ = 0.0;
        accumSumRR_ = 0.0;
        accumSumLR_ = 0.0;
        accumBassRatio_ = 0.0;
        accumVocalMaskRatio_ = 0.0;
        accumBrightnessRatio_ = 0.0;
        spectrumFrames_ = 0;
    }

    void finalizeAndLock() noexcept {
        // Fold any trailing active crest window >= 100 ms before locking.
        if (windowFrames_ >= static_cast<size_t>(std::max(1.0, sampleRate_ * 0.10))) {
            const double winRms = std::sqrt(std::max(0.0, windowSumSq_ / static_cast<double>(windowFrames_)));
            if (winRms >= kSilenceRmsLinear) {
                const double winRmsDb = 20.0 * std::log10(std::max(winRms, 1e-9));
                const double winPeakDb = 20.0 * std::log10(std::max(windowPeak_, 1e-9));
                const double winCrest = std::clamp(winPeakDb - winRmsDb, 0.0, 30.0);
                const double w = static_cast<double>(windowFrames_);
                accumCrestDbWeighted_ += winCrest * w;
                accumCrestFrames_ += windowFrames_;
            }
        }
        SongDescriptors d{};
        const double invSpec = 1.0 / static_cast<double>(std::max<size_t>(1, spectrumFrames_));
        d.bassRatio = static_cast<float>(std::clamp(accumBassRatio_ * invSpec, 0.0, 1.0));
        d.vocalMaskRatio = static_cast<float>(std::clamp(accumVocalMaskRatio_ * invSpec, 0.0, 1.0));
        d.brightnessRatio = static_cast<float>(std::clamp(accumBrightnessRatio_ * invSpec, 0.0, 1.0));
        d.crestFactorDb = (accumCrestFrames_ > 0)
                              ? static_cast<float>(accumCrestDbWeighted_ / static_cast<double>(accumCrestFrames_))
                              : 12.0f;
        const double denom = std::sqrt(accumSumLL_ * accumSumRR_);
        d.stereoCorr = (denom > 1e-12)
                           ? static_cast<float>(std::clamp(accumSumLR_ / denom, -1.0, 1.0))
                           : 1.0f;

        lastDescriptors_ = d;
        anchoredDescriptors_ = d;
        rollingDescriptors_ = d;
        resetRollingState();
        locked_ = true;
        postSeedSectionShift_ = false;
        currentTarget_ = synthesizeSnapshot(
            lastDeviceClass_,
            anchoredDescriptors_,
            lastVolumeFraction_,
            lastTrackEpoch_,
            lastCeilingOverride_
        );
        seedPreampDb_ = currentTarget_.preampDb;
        hasSeedPreamp_ = true;
    }

    double sampleRate_ = 48000.0;
    uint64_t requiredActiveFrames_ = 144000;
    uint64_t requiredShiftHoldFrames_ = 96000;
    bool initialized_ = false;
    bool locked_ = false;
    bool postSeedSectionShift_ = false;
    bool hasSeedPreamp_ = false;
    float seedPreampDb_ = 0.0f;
    uint32_t sectionShiftCount_ = 0;

    DeviceAcousticClass lastDeviceClass_ = DeviceAcousticClass::GenericBluetoothFallback;
    int32_t lastTrackEpoch_ = 0;
    float lastVolumeFraction_ = 0.7f;
    OutputCeilingMode lastCeilingOverride_ = OutputCeilingMode::BluetoothShield;

    uint64_t accumActiveFrames_ = 0;
    size_t accumCrestFrames_ = 0;
    double accumCrestDbWeighted_ = 0.0;
    double windowPeak_ = 0.0;
    double windowSumSq_ = 0.0;
    size_t windowFrames_ = 0;
    double accumSumLL_ = 0.0;
    double accumSumRR_ = 0.0;
    double accumSumLR_ = 0.0;
    double accumBassRatio_ = 0.0;
    double accumVocalMaskRatio_ = 0.0;
    double accumBrightnessRatio_ = 0.0;
    size_t spectrumFrames_ = 0;

    double rollWinPeak_ = 0.0;
    double rollWinSumSq_ = 0.0;
    double rollWinSumLL_ = 0.0;
    double rollWinSumRR_ = 0.0;
    double rollWinSumLR_ = 0.0;
    size_t rollWinFrames_ = 0;
    size_t rollingPendingSpecFrames_ = 0;
    uint64_t shiftActiveFrames_ = 0;

    SongDescriptors lastDescriptors_{};
    SongDescriptors anchoredDescriptors_{};
    SongDescriptors rollingDescriptors_{};
    DspParamsSnapshot currentTarget_{};
};

} // namespace soundbrain::dsp
