#pragma once

#include "AutonomousSongMaster.hpp"
#include "Biquad64.hpp"
#include "DspParams.hpp"
#include "DynamicDeEsser.hpp"
#include "DynamicLoudness.hpp"
#include "DynamicResonanceTamer.hpp"
#include "ExcursionGuard.hpp"
#include "HarmonicBass.hpp"
#include "KWeightedLufs.hpp"
#include "LayerMixer.hpp"
#include "MidSideMatrix.hpp"
#include "MultibandDrc.hpp"
#include "RoomCorrectionBus.hpp"
#include "TestSignalGenerator.hpp"
#include "TransientShaper.hpp"
#include "TruePeakLimiter.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>

namespace soundbrain::dsp {

/**
 * SoundBrain Phase 2 Psychoacoustic Mastering Bus (C++20).
 * Invariants:
 *  - Zero heap allocations inside processBlock().
 *  - Zero locks / mutexes / JNI calls.
 *  - 64-bit double DF2T internal math across EQ, LR4 crossovers, shelves, and True-Peak limiter.
 *  - 10 ms one-pole smoothing on all gain/mode/module transitions.
 *  - Bit-exact neutral / bypass path (null residual < -120 dBFS, literally 0.0 in bypass).
 *
 * Signal flow:
 *  Preamp + Auto-Headroom -> HarmonicBass (detects full 30-75 Hz before subsonic cut)
 *  -> ExcursionGuard (32-55 Hz LR4) -> 3-Band EQ -> DynamicLoudness (ISO 226)
 *  -> DynamicResonanceTamer (300 Hz / 3.2 kHz) -> DynamicDeEsser (mid-weighted 6.5 kHz)
 *  -> MultibandDrc (4-band LR4 120/800/4500 Hz) -> TransientShaper
 *  -> MidSideMatrix (Mono < 120 Hz, width 250 Hz-8 kHz, corr >= +0.2)
 *  -> LayerMixer (Matched-GD LR4 180 Hz + M/S + complementary transient/harmonic 4-layer mix)
 *  -> RoomCorrectionBus (<= 24 Biquad64 + pffft PartitionedConvolver)
 *  -> 4x Polyphase FIR True-Peak Lookahead Brickwall Limiter
 */
class SoundBrainDspCore {
public:
    static constexpr size_t kFftSize = 2048;
    static constexpr size_t kFftHopSize = 1536; // ~31.25 Hz @ 48 kHz (cuts steady-state CPU)
    static constexpr size_t kSpectrumBins = 32;
    static constexpr double kBypassFadeMs = 20.0;
    static constexpr double kAutoMorphTauSec = 0.45; // ~98% settled in 1.8 s, imperceptible continuous morph
    static constexpr double kPostLockUpdateHz = 4.0;
    static constexpr double kPostSeedMaxSlewDbPerSec = 0.4;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        preampSmoother_.prepare(sampleRate_, 10.0);
        preampSmoother_.snap(1.0);
        bassDbSmoother_.prepare(sampleRate_, 10.0);
        bassDbSmoother_.snap(0.0);
        vocalDbSmoother_.prepare(sampleRate_, 10.0);
        vocalDbSmoother_.snap(0.0);
        airDbSmoother_.prepare(sampleRate_, 10.0);
        airDbSmoother_.snap(0.0);

        bypassFadeStep_ = 1.0 / std::max(1.0, sampleRate_ * (kBypassFadeMs * 0.001));
        bypassPhase_ = 1.0;
        bypassTarget_ = 1.0;
        wetStatesClean_ = false;
        hasActiveParams_ = false;

        harmonicBass_.prepare(sampleRate_);
        excursionGuard_.prepare(sampleRate_);
        bassShelf_.reset();
        vocalPresence_.reset();
        airShelf_.reset();
        bassShelf_.setIdentity();
        vocalPresence_.setIdentity();
        airShelf_.setIdentity();
        appliedBassDb_ = 0.0;
        appliedVocalDb_ = 0.0;
        appliedAirDb_ = 0.0;

        dynamicLoudness_.prepare(sampleRate_);
        resonanceTamer_.prepare(sampleRate_);
        deEsser_.prepare(sampleRate_);
        multibandDrc_.prepare(sampleRate_);
        transientShaper_.prepare(sampleRate_);
        midSide_.prepare(sampleRate_);
        layerMixer_.prepare(sampleRate_);
        roomCorrection_.prepare(sampleRate_);
        lufs_.prepare(sampleRate_);
        limiter_.prepare(sampleRate_);
        limiter_.setCeilingDbtp(ceilingDbtpForMode(OutputCeilingMode::BluetoothShield));
        testGen_.prepare(sampleRate_);
        autoMaster_.prepare(sampleRate_);
        autoMorphInitialized_ = false;
        autoMorphParams_ = DspParamsSnapshot::forPreset(MasteringPreset::Auto);
        postLockHopFrames_ = std::max<size_t>(1, static_cast<size_t>(std::llround(sampleRate_ / kPostLockUpdateHz)));
        resetPostLockAccumulators();

        buildHannWindow();
        fftRing_.fill(0.0f);
        inFftRing_.fill(0.0f);
        inRawSpectrumDb_.fill(-120.0f);
        fftWrite_ = 0;
        fftSamplesSinceUpdate_ = 0;
        inFftWrite_ = 0;
        inFftActiveRun_ = 0;
        inFftSamplesSinceUpdate_ = 0;
        spectrumDb_.fill(-90.0f);
        activeParams_ = DspParamsSnapshot{};
        liveParams_ = DspParamsSnapshot{};
        cachedCeilingMode_ = OutputCeilingMode::BluetoothShield;
        wasPeakLimiting_ = false;
        lastAppliedHeadroomDb_ = 0.0;
    }

    void resetStates() noexcept {
        resetWetStates();
        lufs_.reset();
        testGen_.reset();
        fftRing_.fill(0.0f);
        inFftRing_.fill(0.0f);
        fftWrite_ = 0;
        fftSamplesSinceUpdate_ = 0;
        inFftWrite_ = 0;
        inFftActiveRun_ = 0;
        inFftSamplesSinceUpdate_ = 0;
        resetPostLockAccumulators();
    }

    /**
     * Processes interleaved stereo float32 buffer in-place.
     * Returns a lightweight TelemetrySnapshot updated for the block (zero allocation).
     */
    TelemetrySnapshot processBlock(
        float* interleavedStereo,
        size_t numFrames,
        const DspParamsSnapshot& rawParams,
        uint32_t xrunCount = 0,
        bool ringUnderrun = false
    ) noexcept {
        DspParamsSnapshot params = rawParams;
        params.sanitize();

        const bool isAutoMode =
            !params.bypass &&
            params.presetId == static_cast<int32_t>(MasteringPreset::Auto);
        const bool activeTestGen = params.testSignalMode != TestSignalMode::Off;
        const double testGainLinear = dbToLinear(params.testSignalGainDb);

        bool resetInFft = false;
        if (isAutoMode) {
            resetInFft = autoMaster_.syncContext(
                params.deviceClassId,
                params.volumeFraction,
                params.trackEpoch,
                params.ceilingMode
            );
            if (resetInFft) {
                inFftRing_.fill(0.0f);
                inFftWrite_ = 0;
                inFftActiveRun_ = 0;
                inFftSamplesSinceUpdate_ = 0;
                resetPostLockAccumulators();
                if (!autoMorphInitialized_) {
                    autoMorphParams_ = autoMaster_.currentTarget();
                    autoMorphInitialized_ = true;
                }
            }
        }

        // Pre-DSP analysis pass on dry input samples (zero alloc):
        //  - Stage 1 (initial 3.0 s active audio): ~31 Hz FFT + block stats until seed locks.
        //  - Stage 2 (post-seed-lock): ~4 Hz rolling FFT + block stats for chorus-aware tracking.
        if (isAutoMode && !activeTestGen && numFrames > 0) {
            double drySumSq = 0.0;
            double drySumLL = 0.0;
            double drySumRR = 0.0;
            double drySumLR = 0.0;
            double dryPeak = 0.0;
            for (size_t i = 0; i < numFrames; ++i) {
                double dl = interleavedStereo[i * 2];
                double dr = interleavedStereo[i * 2 + 1];
                if (!std::isfinite(dl)) dl = 0.0;
                if (!std::isfinite(dr)) dr = 0.0;
                const double p = std::max(std::fabs(dl), std::fabs(dr));
                if (p > dryPeak) dryPeak = p;
                drySumSq += 0.5 * (dl * dl + dr * dr);
                drySumLL += dl * dl;
                drySumRR += dr * dr;
                drySumLR += dl * dr;
                inFftRing_[inFftWrite_] = static_cast<float>(0.5 * (dl + dr));
                inFftWrite_ = (inFftWrite_ + 1) & (kFftSize - 1);
            }

            if (!autoMaster_.isSeedLocked()) {
                const bool activeBlock =
                    autoMaster_.observeBlockStats(drySumSq, drySumLL, drySumRR, drySumLR, dryPeak, numFrames);
                if (activeBlock) {
                    inFftActiveRun_ += numFrames;
                    inFftSamplesSinceUpdate_ += numFrames;
                    if (inFftActiveRun_ >= kFftSize && inFftSamplesSinceUpdate_ >= kFftHopSize) {
                        inFftSamplesSinceUpdate_ = 0;
                        computeInputSpectrumPowerDb();
                        autoMaster_.observeSpectrumDb(inRawSpectrumDb_);
                    }
                } else {
                    // Ignore silence cleanly so silent gaps never pollute the 3.0 s spectrum average.
                    inFftActiveRun_ = 0;
                    inFftSamplesSinceUpdate_ = 0;
                }
            } else if (autoMaster_.wantsPostLockUpdate()) {
                const double blockRms = std::sqrt(std::max(0.0, drySumSq / static_cast<double>(numFrames)));
                if (blockRms >= AutonomousSongMaster::kSilenceRmsLinear) {
                    postLockActiveSumSq_ += drySumSq;
                    postLockActiveSumLL_ += drySumLL;
                    postLockActiveSumRR_ += drySumRR;
                    postLockActiveSumLR_ += drySumLR;
                    if (dryPeak > postLockActivePeak_) postLockActivePeak_ = dryPeak;
                    postLockActiveFrames_ += numFrames;
                    inFftActiveRun_ += numFrames;
                    if (postLockActiveFrames_ >= postLockHopFrames_) {
                        if (inFftActiveRun_ >= kFftSize) {
                            computeInputSpectrumPowerDb();
                            autoMaster_.observeRollingSpectrumDb(inRawSpectrumDb_, postLockActiveFrames_);
                        }
                        (void)autoMaster_.observeRollingBlockStats(
                            postLockActiveSumSq_,
                            postLockActiveSumLL_,
                            postLockActiveSumRR_,
                            postLockActiveSumLR_,
                            postLockActivePeak_,
                            postLockActiveFrames_
                        );
                        postLockActiveSumSq_ = 0.0;
                        postLockActiveSumLL_ = 0.0;
                        postLockActiveSumRR_ = 0.0;
                        postLockActiveSumLR_ = 0.0;
                        postLockActivePeak_ = 0.0;
                        postLockActiveFrames_ = 0;
                    }
                } else {
                    inFftActiveRun_ = 0;
                }
            }
        }

        if (isAutoMode) {
            advanceAutoMorph(autoMaster_.currentTarget(), numFrames);
            params = autoMorphParams_;
        }

        syncCoefficientsIfNeeded(params);
        liveParams_ = params;

        // Use frozen last-active params while fading out to bypass so we never snap
        // wet EQ/MidSide/Limiter to dry mid-fade (eliminates 72-frame lookahead clicks).
        const DspParamsSnapshot& wetParams = activeParams_;

        double inputPeakLinear = 0.0;
        double outputPeakLinear = 0.0;
        const bool targetEqNeutral = wetParams.isEqNeutral();
        const bool phase2Neutral = wetParams.isPhase2Neutral();
        const bool pureFlatSafetyActive =
            !wetParams.bypass &&
            wetParams.presetId == static_cast<int32_t>(MasteringPreset::PureFlat);
        const bool layerAllowed =
            !wetParams.bypass &&
            wetParams.presetId != static_cast<int32_t>(MasteringPreset::PureDirect) &&
            wetParams.presetId != static_cast<int32_t>(MasteringPreset::PureFlat);
        const bool layerActive = !layerMixer_.isIdle(layerAllowed);
        const bool roomAllowed =
            !wetParams.bypass &&
            wetParams.presetId != static_cast<int32_t>(MasteringPreset::PureDirect) &&
            wetParams.presetId != static_cast<int32_t>(MasteringPreset::PureFlat);
        const bool roomActive = !roomCorrection_.isIdle(roomAllowed);
        const bool isNeutral = targetEqNeutral && phase2Neutral && !layerActive && !roomActive &&
                               std::fabs(wetParams.preampDb) < 1e-4f && !wetParams.autoHeadroom;

        limiter_.clearBlockMeters();
        multibandDrc_.clearBlockMeters();

        for (size_t i = 0; i < numFrames; ++i) {
            double dryL = interleavedStereo[i * 2];
            double dryR = interleavedStereo[i * 2 + 1];

            if (!std::isfinite(dryL)) dryL = 0.0;
            if (!std::isfinite(dryR)) dryR = 0.0;

            if (activeTestGen) {
                const double g = testGen_.nextSample(params.testSignalMode, testGainLinear);
                dryL = g;
                dryR = g;
            }

            const double inAbs = std::max(std::fabs(dryL), std::fabs(dryR));
            if (inAbs > inputPeakLinear) inputPeakLinear = inAbs;

            // Smooth 20 ms raised-cosine bypass fade: exact 0.0 & 1.0 with zero slope at endpoints.
            if (bypassPhase_ < bypassTarget_) {
                bypassPhase_ = std::min(bypassTarget_, bypassPhase_ + bypassFadeStep_);
            } else if (bypassPhase_ > bypassTarget_) {
                bypassPhase_ = std::max(bypassTarget_, bypassPhase_ - bypassFadeStep_);
            }
            const double mix = (bypassPhase_ <= 0.0)
                                   ? 0.0
                                   : ((bypassPhase_ >= 1.0)
                                          ? 1.0
                                          : (0.5 - 0.5 * std::cos(kPi * bypassPhase_)));

            // Fast exact bypass: literal 0.0 error once 20 ms crossfade settles.
            if (params.bypass && mix <= 0.0) {
                if (!wetStatesClean_) {
                    resetWetStates();
                    wetStatesClean_ = true;
                }
                lufs_.processStereo(dryL, dryR);
                midSide_.observeOutputCorrelation(dryL, dryR);
                interleavedStereo[i * 2] = static_cast<float>(dryL);
                interleavedStereo[i * 2 + 1] = static_cast<float>(dryR);
                if (inAbs > outputPeakLinear) outputPeakLinear = inAbs;
                pushFftSample(static_cast<float>(0.5 * (dryL + dryR)));
                continue;
            }

            double wetL = dryL;
            double wetR = dryR;

            const double gain = preampSmoother_.next();
            if (!isNeutral || std::fabs(gain - 1.0) > 1e-9) {
                wetL *= gain;
                wetR *= gain;
            }

            // Phase 2 Psychoacoustic Mastering Bus (skipped cleanly when settled neutral).
            if (!harmonicBass_.isIdle()) {
                harmonicBass_.processStereo(wetL, wetR);
            }

            if (!excursionGuard_.isIdle()) {
                excursionGuard_.processStereo(wetL, wetR);
            }

            // Smoothed 3-band EQ prevents instantaneous coefficient jumps across preset changes.
            const double bDb = bassDbSmoother_.next();
            const double vDb = vocalDbSmoother_.next();
            const double aDb = airDbSmoother_.next();
            const bool eqActive = !targetEqNeutral ||
                                  std::fabs(bDb) > 1e-4 || std::fabs(appliedBassDb_) > 1e-4 ||
                                  std::fabs(vDb) > 1e-4 || std::fabs(appliedVocalDb_) > 1e-4 ||
                                  std::fabs(aDb) > 1e-4 || std::fabs(appliedAirDb_) > 1e-4;
            if (eqActive) {
                if (std::fabs(bDb - appliedBassDb_) > 0.02 || (std::fabs(bDb) < 1e-4 && appliedBassDb_ != 0.0)) {
                    appliedBassDb_ = (std::fabs(bDb) < 1e-4) ? 0.0 : bDb;
                    bassShelf_.configure(Biquad64::Type::LowShelf, sampleRate_, 90.0, 0.707, appliedBassDb_);
                }
                if (std::fabs(vDb - appliedVocalDb_) > 0.02 || (std::fabs(vDb) < 1e-4 && appliedVocalDb_ != 0.0)) {
                    appliedVocalDb_ = (std::fabs(vDb) < 1e-4) ? 0.0 : vDb;
                    vocalPresence_.configure(Biquad64::Type::Peaking, sampleRate_, 2800.0, 0.90, appliedVocalDb_);
                }
                if (std::fabs(aDb - appliedAirDb_) > 0.02 || (std::fabs(aDb) < 1e-4 && appliedAirDb_ != 0.0)) {
                    appliedAirDb_ = (std::fabs(aDb) < 1e-4) ? 0.0 : aDb;
                    airShelf_.configure(Biquad64::Type::HighShelf, sampleRate_, 10500.0, 0.707, appliedAirDb_);
                }
                bassShelf_.processStereo(wetL, wetR);
                vocalPresence_.processStereo(wetL, wetR);
                airShelf_.processStereo(wetL, wetR);
            }

            if (!dynamicLoudness_.isIdle()) {
                dynamicLoudness_.processStereo(wetL, wetR);
            }

            if (!resonanceTamer_.isIdle()) {
                resonanceTamer_.processStereo(wetL, wetR);
            }

            if (!deEsser_.isIdle()) {
                deEsser_.processStereo(wetL, wetR);
            }

            if (!multibandDrc_.isIdle()) {
                multibandDrc_.processStereo(wetL, wetR);
            }

            if (!transientShaper_.isIdle()) {
                transientShaper_.processStereo(wetL, wetR);
            }

            if (!phase2Neutral || pureFlatSafetyActive) {
                midSide_.processStereo(wetL, wetR);
            }

            if (layerAllowed || !layerMixer_.isIdle(false)) {
                layerMixer_.processStereo(wetL, wetR, layerAllowed);
            }

            if (roomAllowed || !roomCorrection_.isIdle(false)) {
                roomCorrection_.processStereo(wetL, wetR, roomAllowed);
            }

            // Run limiter whenever mastering/PureFlat safety is active or signal approaches ceiling.
            const double wetAbs = std::max(std::fabs(wetL), std::fabs(wetR));
            if (!isNeutral || pureFlatSafetyActive || wetAbs > limiter_.ceilingLinear() * 0.99 || wasPeakLimiting_) {
                wasPeakLimiting_ = true;
                limiter_.processStereo(wetL, wetR);
                if (isNeutral && wetAbs < limiter_.ceilingLinear() * 0.95 &&
                    limiter_.lastGainReductionDb() > -1e-4) {
                    wasPeakLimiting_ = false;
                }
            }

            double finalL = (mix >= 1.0) ? wetL : (dryL + (wetL - dryL) * mix);
            double finalR = (mix >= 1.0) ? wetR : (dryR + (wetR - dryR) * mix);
            if (!std::isfinite(finalL)) finalL = 0.0;
            if (!std::isfinite(finalR)) finalR = 0.0;

            lufs_.processStereo(finalL, finalR);
            midSide_.observeOutputCorrelation(finalL, finalR);
            const double outAbs = std::max(std::fabs(finalL), std::fabs(finalR));
            if (outAbs > outputPeakLinear) outputPeakLinear = outAbs;

            interleavedStereo[i * 2] = static_cast<float>(finalL);
            interleavedStereo[i * 2 + 1] = static_cast<float>(finalR);
            pushFftSample(static_cast<float>(0.5 * (finalL + finalR)));
        }

        multibandDrc_.finalizeBlockMeters();

        if (fftSamplesSinceUpdate_ >= kFftHopSize) {
            fftSamplesSinceUpdate_ = 0;
            computeSpectrumDb();
        }

        const bool fullyBypassed = params.bypass && bypassPhase_ <= 0.0;

        TelemetrySnapshot snap{};
        snap.inputPeakDb = linearToDb(inputPeakLinear);
        const double reportedTp =
            fullyBypassed
                ? linearToDb(outputPeakLinear)
                : std::max(static_cast<double>(linearToDb(outputPeakLinear)), limiter_.lastTruePeakDbtp());
        snap.outputTruePeakDbtp = static_cast<float>(reportedTp);
        snap.gainReductionDb = static_cast<float>(limiter_.lastGainReductionDb());
        snap.momentaryLufs = static_cast<float>(lufs_.momentaryLufs());
        snap.shortTermLufs = static_cast<float>(lufs_.shortTermLufs());
        snap.appliedHeadroomDb = static_cast<float>(lastAppliedHeadroomDb_);
        snap.xrunCount = xrunCount;
        snap.sampleRate = static_cast<uint32_t>(sampleRate_);
        snap.bufferFrames = static_cast<uint32_t>(numFrames);
        snap.bypassActive = params.bypass;
        snap.ringUnderrun = ringUnderrun;
        snap.bandGrDb = fullyBypassed ? std::array<float, 4>{} : multibandDrc_.bandGrDb();
        snap.phaseCorrelation = midSide_.phaseCorrelation();
        snap.dynamicLoudnessActive = !params.bypass && dynamicLoudness_.isActive();
        snap.spectrumDb = spectrumDb_;
        return snap;
    }

    double sampleRate() const noexcept { return sampleRate_; }
    double currentCeilingDbtp() const noexcept { return 20.0 * std::log10(limiter_.ceilingLinear()); }
    const TruePeakLimiter& limiter() const noexcept { return limiter_; }
    const DynamicDeEsser& deEsser() const noexcept { return deEsser_; }
    const DynamicResonanceTamer& resonanceTamer() const noexcept { return resonanceTamer_; }
    const DspParamsSnapshot& liveParamsSnapshot() const noexcept { return liveParams_; }
    const AutonomousSongMaster& autonomousMaster() const noexcept { return autoMaster_; }
    LayerMixer& layerMixer() noexcept { return layerMixer_; }
    const LayerMixer& layerMixer() const noexcept { return layerMixer_; }
    RoomCorrectionBus& roomCorrection() noexcept { return roomCorrection_; }
    const RoomCorrectionBus& roomCorrection() const noexcept { return roomCorrection_; }

private:
    static inline double dbToLinear(double db) noexcept {
        return std::pow(10.0, db / 20.0);
    }

    static inline float linearToDb(double lin) noexcept {
        return (lin <= 1e-6) ? -120.0f : static_cast<float>(20.0 * std::log10(lin));
    }

    void resetWetStates() noexcept {
        harmonicBass_.reset();
        excursionGuard_.reset();
        bassShelf_.reset();
        vocalPresence_.reset();
        airShelf_.reset();
        bassShelf_.setIdentity();
        vocalPresence_.setIdentity();
        airShelf_.setIdentity();
        bassDbSmoother_.snap(0.0);
        vocalDbSmoother_.snap(0.0);
        airDbSmoother_.snap(0.0);
        appliedBassDb_ = 0.0;
        appliedVocalDb_ = 0.0;
        appliedAirDb_ = 0.0;
        preampSmoother_.snap(1.0);
        dynamicLoudness_.reset();
        resonanceTamer_.reset();
        deEsser_.reset();
        multibandDrc_.reset();
        transientShaper_.reset();
        midSide_.reset();
        layerMixer_.reset();
        roomCorrection_.resetStates();
        limiter_.reset();
        wasPeakLimiting_ = false;
    }

    void resetPostLockAccumulators() noexcept {
        postLockActiveFrames_ = 0;
        postLockActiveSumSq_ = 0.0;
        postLockActiveSumLL_ = 0.0;
        postLockActiveSumRR_ = 0.0;
        postLockActiveSumLR_ = 0.0;
        postLockActivePeak_ = 0.0;
    }

    void syncCoefficientsIfNeeded(const DspParamsSnapshot& params) noexcept {
        if (params.ceilingMode != cachedCeilingMode_) {
            cachedCeilingMode_ = params.ceilingMode;
            limiter_.setCeilingDbtp(ceilingDbtpForMode(params.ceilingMode));
        }

        if (params.bypass) {
            bypassTarget_ = 0.0;
            if (!hasActiveParams_) {
                activeParams_ = params;
            }
            // Keep activeParams_ frozen while fading out so wet path stays continuous.
            return;
        }

        const bool wakingFromBypass = wetStatesClean_ || bypassPhase_ <= 0.0;
        bypassTarget_ = 1.0;
        wetStatesClean_ = false;
        hasActiveParams_ = true;
        activeParams_ = params;

        const double maxBoostDb =
            params.autoHeadroom
                ? std::max(0.0, static_cast<double>(std::max({params.bassShelfDb, params.vocalTiltDb, params.airShelfDb})))
                : 0.0;
        lastAppliedHeadroomDb_ = -maxBoostDb;
        const double totalGainDb = static_cast<double>(params.preampDb) - maxBoostDb;

        if (wakingFromBypass) {
            // Output mix is exactly 0.0 here, so snapping EQ/preamp avoids morphing silently.
            bassDbSmoother_.snap(params.bassShelfDb);
            vocalDbSmoother_.snap(params.vocalTiltDb);
            airDbSmoother_.snap(params.airShelfDb);
            appliedBassDb_ = params.bassShelfDb;
            appliedVocalDb_ = params.vocalTiltDb;
            appliedAirDb_ = params.airShelfDb;
            bassShelf_.configure(Biquad64::Type::LowShelf, sampleRate_, 90.0, 0.707, appliedBassDb_);
            vocalPresence_.configure(Biquad64::Type::Peaking, sampleRate_, 2800.0, 0.90, appliedVocalDb_);
            airShelf_.configure(Biquad64::Type::HighShelf, sampleRate_, 10500.0, 0.707, appliedAirDb_);
            preampSmoother_.snap(dbToLinear(totalGainDb));
        } else {
            bassDbSmoother_.setTarget(params.bassShelfDb);
            vocalDbSmoother_.setTarget(params.vocalTiltDb);
            airDbSmoother_.setTarget(params.airShelfDb);
            preampSmoother_.setTarget(dbToLinear(totalGainDb));
        }

        excursionGuard_.setTargetCutoffHz(params.excursionGuardHz);
        harmonicBass_.setTargetAmount(params.harmonicBassAmount);
        multibandDrc_.setTargetAmount(params.multibandDrcAmount);
        transientShaper_.setTargets(params.transientAttack, params.transientSustain);
        midSide_.setTargetWidth(params.stereoWidth);
        dynamicLoudness_.setTargetAmount(params.dynamicLoudnessAmount);

        const auto preset = static_cast<MasteringPreset>(params.presetId);
        const auto devClass = static_cast<DeviceAcousticClass>(std::clamp(params.deviceClassId, 0, 6));

        float mudScale = 0.0f;
        float glareScale = 0.0f;
        float deEssScale = 0.0f;
        switch (preset) {
            case MasteringPreset::Auto: {
                const float resScale = (devClass == DeviceAcousticClass::WiredDacAux) ? 0.55f : 1.0f;
                mudScale = resScale;
                glareScale = resScale;
                switch (devClass) {
                    case DeviceAcousticClass::TwsEarbudsIem:
                    case DeviceAcousticClass::PhoneSpeaker:
                    case DeviceAcousticClass::CarAudio:
                        deEssScale = 1.0f;
                        break;
                    case DeviceAcousticClass::OverEarHeadphones:
                    case DeviceAcousticClass::WiredDacAux:
                        deEssScale = 0.70f;
                        break;
                    case DeviceAcousticClass::BluetoothSoundbarHome:
                    case DeviceAcousticClass::GenericBluetoothFallback:
                    default:
                        deEssScale = 0.85f;
                        break;
                }
                break;
            }
            case MasteringPreset::CrystalClarity:
            case MasteringPreset::StudioClarity:
                mudScale = 1.0f;
                glareScale = 1.0f;
                deEssScale = 1.0f;
                break;
            case MasteringPreset::DeepBass:
            case MasteringPreset::ConcertHall:
                mudScale = 0.65f;
                glareScale = 0.0f;
                deEssScale = 0.0f;
                break;
            case MasteringPreset::PureDirect:
            case MasteringPreset::PureFlat:
            case MasteringPreset::Custom:
            default:
                break;
        }
        resonanceTamer_.setScales(mudScale, glareScale);
        deEsser_.setScale(deEssScale);
    }

    void buildHannWindow() noexcept {
        for (size_t i = 0; i < kFftSize; ++i) {
            hann_[i] = 0.5f * (1.0f - std::cos(static_cast<float>(2.0 * kPi * i / (kFftSize - 1))));
        }
    }

    inline void pushFftSample(float mono) noexcept {
        fftRing_[fftWrite_] = mono;
        fftWrite_ = (fftWrite_ + 1) & (kFftSize - 1);
        ++fftSamplesSinceUpdate_;
    }

    void runRadix2Fft(const std::array<float, kFftSize>& ring, size_t writePos) noexcept {
        for (size_t i = 0; i < kFftSize; ++i) {
            const size_t src = (writePos + i) & (kFftSize - 1);
            fftRe_[i] = ring[src] * hann_[i];
            fftIm_[i] = 0.0f;
        }

        for (size_t i = 1, j = 0; i < kFftSize; ++i) {
            size_t bit = kFftSize >> 1;
            for (; j & bit; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                std::swap(fftRe_[i], fftRe_[j]);
                std::swap(fftIm_[i], fftIm_[j]);
            }
        }

        for (size_t len = 2; len <= kFftSize; len <<= 1) {
            const float ang = static_cast<float>(-2.0 * kPi / static_cast<double>(len));
            const float wLenRe = std::cos(ang);
            const float wLenIm = std::sin(ang);
            for (size_t i = 0; i < kFftSize; i += len) {
                float wRe = 1.0f;
                float wIm = 0.0f;
                const size_t half = len >> 1;
                for (size_t j = 0; j < half; ++j) {
                    const float uRe = fftRe_[i + j];
                    const float uIm = fftIm_[i + j];
                    const float vRe = fftRe_[i + j + half] * wRe - fftIm_[i + j + half] * wIm;
                    const float vIm = fftRe_[i + j + half] * wIm + fftIm_[i + j + half] * wRe;
                    fftRe_[i + j] = uRe + vRe;
                    fftIm_[i + j] = uIm + vIm;
                    fftRe_[i + j + half] = uRe - vRe;
                    fftIm_[i + j + half] = uIm - vIm;
                    const float nextWRe = wRe * wLenRe - wIm * wLenIm;
                    wIm = wRe * wLenIm + wIm * wLenRe;
                    wRe = nextWRe;
                }
            }
        }
    }

    void computeInputSpectrumPowerDb() noexcept {
        runRadix2Fft(inFftRing_, inFftWrite_);
        constexpr size_t halfBins = kFftSize / 2;
        constexpr double kMinHz = 20.0;
        constexpr double kMaxHz = 20000.0;
        const double binHz = sampleRate_ / static_cast<double>(kFftSize);
        for (size_t b = 0; b < kSpectrumBins; ++b) {
            const double t0 = static_cast<double>(b) / static_cast<double>(kSpectrumBins);
            const double t1 = static_cast<double>(b + 1) / static_cast<double>(kSpectrumBins);
            const double f0 = kMinHz * std::pow(kMaxHz / kMinHz, t0);
            const double f1 = kMinHz * std::pow(kMaxHz / kMinHz, t1);
            size_t k0 = static_cast<size_t>(std::ceil(f0 / binHz));
            size_t k1 = static_cast<size_t>(std::floor(f1 / binHz));
            if (k0 < 1) k0 = 1;
            if (k1 >= halfBins) k1 = halfBins - 1;
            double bandPower = 0.0;
            if (k0 <= k1) {
                for (size_t k = k0; k <= k1; ++k) {
                    const double re = fftRe_[k];
                    const double im = fftIm_[k];
                    bandPower += re * re + im * im;
                }
            } else {
                const double fc = std::sqrt(f0 * f1);
                const size_t kc = std::clamp<size_t>(
                    static_cast<size_t>(std::llround(fc / binHz)),
                    size_t{1},
                    halfBins - 1
                );
                const double re = fftRe_[kc];
                const double im = fftIm_[kc];
                bandPower = re * re + im * im;
            }
            inRawSpectrumDb_[b] = (bandPower <= 1e-12)
                                      ? -120.0f
                                      : static_cast<float>(std::max(-120.0, 10.0 * std::log10(bandPower)));
        }
    }

    void advanceAutoMorph(const DspParamsSnapshot& target, size_t numFrames) noexcept {
        if (!autoMorphInitialized_) {
            autoMorphParams_ = target;
            autoMorphInitialized_ = true;
            return;
        }
        const double dtSec = (numFrames > 0) ? (static_cast<double>(numFrames) / sampleRate_) : 0.0;
        const double alpha = (dtSec > 0.0) ? (1.0 - std::exp(-dtSec / kAutoMorphTauSec)) : 0.0;
        const bool slewLimited = autoMaster_.isPostSeedSectionShift();

        auto stepFloat = [alpha](float& cur, float tgt) noexcept {
            cur = static_cast<float>(cur + alpha * (static_cast<double>(tgt) - static_cast<double>(cur)));
            if (std::fabs(tgt - cur) < 1e-4f) cur = tgt;
        };
        auto stepCapped = [slewLimited, alpha, dtSec](float& cur, float tgt, double maxRatePerSec) noexcept {
            const double delta = static_cast<double>(tgt) - static_cast<double>(cur);
            if (!slewLimited) {
                cur = static_cast<float>(static_cast<double>(cur) + alpha * delta);
            } else {
                const double maxStep = maxRatePerSec * dtSec;
                const double capped = std::clamp(delta, -maxStep, maxStep);
                cur = static_cast<float>(static_cast<double>(cur) + capped);
            }
            if (std::fabs(tgt - cur) < 1e-4f) cur = tgt;
        };

        autoMorphParams_.bypass = false;
        autoMorphParams_.autoHeadroom = false;
        autoMorphParams_.presetId = static_cast<int32_t>(MasteringPreset::Auto);
        autoMorphParams_.ceilingMode = target.ceilingMode;
        autoMorphParams_.testSignalMode = target.testSignalMode;
        autoMorphParams_.testSignalGainDb = target.testSignalGainDb;
        autoMorphParams_.deviceClassId = target.deviceClassId;
        autoMorphParams_.volumeFraction = target.volumeFraction;
        autoMorphParams_.trackEpoch = target.trackEpoch;

        // Post-seed chorus re-centers strictly cap dB slew <= 0.4 dB/s and scale non-dB params proportionally.
        stepCapped(autoMorphParams_.preampDb, target.preampDb, kPostSeedMaxSlewDbPerSec);
        stepCapped(autoMorphParams_.bassShelfDb, target.bassShelfDb, kPostSeedMaxSlewDbPerSec);
        stepCapped(autoMorphParams_.vocalTiltDb, target.vocalTiltDb, kPostSeedMaxSlewDbPerSec);
        stepCapped(autoMorphParams_.airShelfDb, target.airShelfDb, kPostSeedMaxSlewDbPerSec);
        stepCapped(autoMorphParams_.excursionGuardHz, target.excursionGuardHz, 2.5);
        stepCapped(autoMorphParams_.harmonicBassAmount, target.harmonicBassAmount, 0.06);
        stepCapped(autoMorphParams_.multibandDrcAmount, target.multibandDrcAmount, 0.06);
        stepCapped(autoMorphParams_.transientAttack, target.transientAttack, 0.06);
        stepCapped(autoMorphParams_.transientSustain, target.transientSustain, 0.06);
        stepCapped(autoMorphParams_.stereoWidth, target.stereoWidth, 0.06);
        stepFloat(autoMorphParams_.dynamicLoudnessAmount, target.dynamicLoudnessAmount);
        autoMorphParams_.sanitize();
    }

    void computeSpectrumDb() noexcept {
        // Zero-alloc iterative Radix-2 Cooley-Tukey FFT on pre-allocated scratch buffers.
        runRadix2Fft(fftRing_, fftWrite_);

        constexpr size_t halfBins = kFftSize / 2;
        constexpr float norm = 4.0f / static_cast<float>(kFftSize); // Hann coherent gain compensation
        constexpr double kMinHz = 20.0;
        constexpr double kMaxHz = 20000.0;
        const double binHz = sampleRate_ / static_cast<double>(kFftSize);
        for (size_t b = 0; b < kSpectrumBins; ++b) {
            const double t0 = static_cast<double>(b) / static_cast<double>(kSpectrumBins);
            const double t1 = static_cast<double>(b + 1) / static_cast<double>(kSpectrumBins);
            const double f0 = kMinHz * std::pow(kMaxHz / kMinHz, t0);
            const double f1 = kMinHz * std::pow(kMaxHz / kMinHz, t1);
            size_t k0 = static_cast<size_t>(std::ceil(f0 / binHz));
            size_t k1 = static_cast<size_t>(std::floor(f1 / binHz));
            if (k0 < 1) k0 = 1;
            if (k1 >= halfBins) k1 = halfBins - 1;
            float maxMag = 0.0f;
            if (k0 <= k1) {
                for (size_t k = k0; k <= k1; ++k) {
                    const float mag = std::sqrt(fftRe_[k] * fftRe_[k] + fftIm_[k] * fftIm_[k]) * norm;
                    if (mag > maxMag) maxMag = mag;
                }
            } else {
                const double fc = std::sqrt(f0 * f1);
                const size_t kc = std::clamp<size_t>(
                    static_cast<size_t>(std::llround(fc / binHz)),
                    size_t{1},
                    halfBins - 1
                );
                maxMag = std::sqrt(fftRe_[kc] * fftRe_[kc] + fftIm_[kc] * fftIm_[kc]) * norm;
            }
            const float db = (maxMag <= 1e-5f) ? -90.0f : std::max(-90.0f, 20.0f * std::log10(maxMag));
            spectrumDb_[b] = spectrumDb_[b] * 0.55f + db * 0.45f;
        }
    }

    double sampleRate_ = 48000.0;
    DspParamsSnapshot activeParams_{};
    DspParamsSnapshot liveParams_{};
    DspParamsSnapshot autoMorphParams_{};
    bool autoMorphInitialized_ = false;
    OutputCeilingMode cachedCeilingMode_ = OutputCeilingMode::BluetoothShield;
    bool hasActiveParams_ = false;
    bool wetStatesClean_ = false;
    bool wasPeakLimiting_ = false;
    double lastAppliedHeadroomDb_ = 0.0;
    double bypassFadeStep_ = 1.0 / 960.0;
    double bypassPhase_ = 1.0;
    double bypassTarget_ = 1.0;
    double appliedBassDb_ = 0.0;
    double appliedVocalDb_ = 0.0;
    double appliedAirDb_ = 0.0;

    OnePoleSmoother preampSmoother_{};
    OnePoleSmoother bassDbSmoother_{};
    OnePoleSmoother vocalDbSmoother_{};
    OnePoleSmoother airDbSmoother_{};
    HarmonicBass harmonicBass_{};
    ExcursionGuard excursionGuard_{};
    Biquad64 bassShelf_{};
    Biquad64 vocalPresence_{};
    Biquad64 airShelf_{};
    DynamicLoudness dynamicLoudness_{};
    DynamicResonanceTamer resonanceTamer_{};
    DynamicDeEsser deEsser_{};
    MultibandDrc multibandDrc_{};
    TransientShaper transientShaper_{};
    MidSideMatrix midSide_{};
    LayerMixer layerMixer_{};
    RoomCorrectionBus roomCorrection_{};
    KWeightedLufs lufs_{};
    TruePeakLimiter limiter_{};
    TestSignalGenerator testGen_{};
    AutonomousSongMaster autoMaster_{};

    alignas(64) std::array<float, kFftSize> hann_{};
    alignas(64) std::array<float, kFftSize> fftRing_{};
    alignas(64) std::array<float, kFftSize> inFftRing_{};
    alignas(64) std::array<float, kFftSize> fftRe_{};
    alignas(64) std::array<float, kFftSize> fftIm_{};
    std::array<float, kSpectrumBins> inRawSpectrumDb_{};
    std::array<float, kSpectrumBins> spectrumDb_{};
    size_t fftWrite_ = 0;
    size_t fftSamplesSinceUpdate_ = 0;
    size_t inFftWrite_ = 0;
    size_t inFftActiveRun_ = 0;
    size_t inFftSamplesSinceUpdate_ = 0;
    size_t postLockHopFrames_ = 12000;
    size_t postLockActiveFrames_ = 0;
    double postLockActiveSumSq_ = 0.0;
    double postLockActiveSumLL_ = 0.0;
    double postLockActiveSumRR_ = 0.0;
    double postLockActiveSumLR_ = 0.0;
    double postLockActivePeak_ = 0.0;
};

} // namespace soundbrain::dsp
