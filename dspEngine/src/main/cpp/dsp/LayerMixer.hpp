#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <cmath>

namespace soundbrain::dsp {

/**
 * Tier-0 Zero-ML Matched-Group-Delay 4-Layer Mixer (C++20, 0 RT allocs, 0 locks):
 *  - Bass (< 180 Hz): Complementary LR4 @ 180 Hz (low + high == AP2(180 Hz) exact identity).
 *  - Ambience (>= 180 Hz Side): s = 0.5 * (highL - highR).
 *  - Drums vs Vocals (>= 180 Hz Mid): complementary transient/harmonic partition on
 *    m = 0.5 * (highL + highR) using a 2.0 ms RMS detector, asymmetric fast follower
 *    (25 ms release), and 45 ms slow sustain follower:
 *      tMask = smoothStep(1.15, 2.60, fastEnv / (slowEnv + 1e-6)) in [0, 1]
 *      mDrums = tMask * m, mVocals = (1 - tMask) * m  ==>  mDrums + mVocals === m.
 *  - Neutral (all |gainDb| < 1e-4) and fade settled => bit-exact zero-CPU bypass (0 ms latency).
 *  - Engaged => 10 ms one-pole linear gain smoothers + 20 ms raised-cosine engage/disengage crossfade.
 *  - Hard-bypassed when modeAllowed == false (PureDirect / PureFlat).
 */
class LayerMixer {
public:
    static constexpr double kCrossoverHz = 180.0;
    static constexpr double kButterworthQ = 0.70710678118654752440;
    static constexpr float kMinGainDb = -12.0f;
    static constexpr float kMaxGainDb = 6.0f;
    static constexpr float kNeutralEpsDb = 1e-4f;

    static constexpr double kGainSmoothMs = 10.0;
    static constexpr double kFadeMs = 20.0;
    static constexpr double kFastRmsTauMs = 2.0;
    static constexpr double kFastReleaseTauMs = 25.0;
    static constexpr double kSlowTauMs = 45.0;
    static constexpr double kMaskLow = 1.15;
    static constexpr double kMaskHigh = 2.60;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        fadeStep_ = 1.0 / std::max(1.0, sampleRate_ * (kFadeMs * 0.001));

        alphaFastRms_ = 1.0 - std::exp(-1.0 / (sampleRate_ * (kFastRmsTauMs * 0.001)));
        alphaFastRelease_ = 1.0 - std::exp(-1.0 / (sampleRate_ * (kFastReleaseTauMs * 0.001)));
        alphaSlow_ = 1.0 - std::exp(-1.0 / (sampleRate_ * (kSlowTauMs * 0.001)));

        vocalsGainSmoother_.prepare(sampleRate_, kGainSmoothMs);
        bassGainSmoother_.prepare(sampleRate_, kGainSmoothMs);
        drumsGainSmoother_.prepare(sampleRate_, kGainSmoothMs);
        ambienceGainSmoother_.prepare(sampleRate_, kGainSmoothMs);

        lp1_.configure(Biquad64::Type::LowPass, sampleRate_, kCrossoverHz, kButterworthQ, 0.0);
        lp2_.configure(Biquad64::Type::LowPass, sampleRate_, kCrossoverHz, kButterworthQ, 0.0);
        hp1_.configure(Biquad64::Type::HighPass, sampleRate_, kCrossoverHz, kButterworthQ, 0.0);
        hp2_.configure(Biquad64::Type::HighPass, sampleRate_, kCrossoverHz, kButterworthQ, 0.0);

        reset();
    }

    /**
     * Resets filter delay lines, envelope detectors, and fade state while preserving
     * the user's configured target layer gains (so seek/flush keeps the mix intact).
     */
    void reset() noexcept {
        lp1_.reset();
        lp2_.reset();
        hp1_.reset();
        hp2_.reset();
        instSq_ = 0.0;
        fastEnv_ = 0.0;
        slowEnv_ = 0.0;
        fadePhase_ = 0.0;
        vocalsGainSmoother_.snap(1.0);
        bassGainSmoother_.snap(1.0);
        drumsGainSmoother_.snap(1.0);
        ambienceGainSmoother_.snap(1.0);
        statesClean_ = true;
    }

    void setGainsDb(float vocalsDb, float bassDb, float drumsDb, float ambienceDb) noexcept {
        targetVocalsDb_ = sanitizeDb(vocalsDb);
        targetBassDb_ = sanitizeDb(bassDb);
        targetDrumsDb_ = sanitizeDb(drumsDb);
        targetAmbienceDb_ = sanitizeDb(ambienceDb);
    }

    bool hasActiveTargets() const noexcept {
        return std::fabs(targetVocalsDb_) >= kNeutralEpsDb ||
               std::fabs(targetBassDb_) >= kNeutralEpsDb ||
               std::fabs(targetDrumsDb_) >= kNeutralEpsDb ||
               std::fabs(targetAmbienceDb_) >= kNeutralEpsDb;
    }

    bool isIdle(bool modeAllowed) const noexcept {
        if (fadePhase_ > 0.0) return false;
        if (!modeAllowed) return true;
        return !hasActiveTargets();
    }

    /**
     * Real-time stereo processing (zero allocations, zero locks).
     * Inserted strictly AFTER MidSideMatrix and BEFORE RoomCorrectionBus and TruePeakLimiter.
     */
    inline void processStereo(double& left, double& right, bool modeAllowed) noexcept {
        const bool wantWet = modeAllowed && hasActiveTargets();
        const double fadeTarget = wantWet ? 1.0 : 0.0;

        if (!wantWet && fadePhase_ <= 0.0) {
            if (!statesClean_) {
                reset();
            }
            return;
        }

        // Compute linear target gains (exact 1.0 when |db| < 1e-4).
        const double tgtV = wantWet ? dbToLinearOrUnity(targetVocalsDb_) : 1.0;
        const double tgtB = wantWet ? dbToLinearOrUnity(targetBassDb_) : 1.0;
        const double tgtD = wantWet ? dbToLinearOrUnity(targetDrumsDb_) : 1.0;
        const double tgtA = wantWet ? dbToLinearOrUnity(targetAmbienceDb_) : 1.0;

        // Waking from settled exact bypass: clear stale states and snap gain targets while mix == 0.0
        // so the 20 ms raised-cosine crossfade ramps cleanly without double-lag.
        if (wantWet && fadePhase_ <= 0.0) {
            if (!statesClean_) {
                reset();
            }
            vocalsGainSmoother_.snap(tgtV);
            bassGainSmoother_.snap(tgtB);
            drumsGainSmoother_.snap(tgtD);
            ambienceGainSmoother_.snap(tgtA);
        } else {
            vocalsGainSmoother_.setTarget(tgtV);
            bassGainSmoother_.setTarget(tgtB);
            drumsGainSmoother_.setTarget(tgtD);
            ambienceGainSmoother_.setTarget(tgtA);
        }
        statesClean_ = false;

        if (fadePhase_ < fadeTarget) {
            fadePhase_ = std::min(fadeTarget, fadePhase_ + fadeStep_);
        } else if (fadePhase_ > fadeTarget) {
            fadePhase_ = std::max(fadeTarget, fadePhase_ - fadeStep_);
        }
        const double mix = (fadePhase_ <= 0.0)
                               ? 0.0
                               : ((fadePhase_ >= 1.0)
                                      ? 1.0
                                      : (0.5 - 0.5 * std::cos(kPi * fadePhase_)));

        const double gVocals = vocalsGainSmoother_.next();
        const double gBass = bassGainSmoother_.next();
        const double gDrums = drumsGainSmoother_.next();
        const double gAmbience = ambienceGainSmoother_.next();

        const double dryL = left;
        const double dryR = right;

        // 1. Matched-group-delay complementary LR4 crossover @ 180 Hz (low + high == AP2(180 Hz)).
        double lowL = dryL;
        double lowR = dryR;
        lp1_.processStereo(lowL, lowR);
        lp2_.processStereo(lowL, lowR);

        double highL = dryL;
        double highR = dryR;
        hp1_.processStereo(highL, highR);
        hp2_.processStereo(highL, highR);

        // 2. High-band Mid/Side split: Ambience = Side (>= 180 Hz), m = Mid (>= 180 Hz).
        const double m = 0.5 * (highL + highR);
        const double s = 0.5 * (highL - highR);

        // 3. Complementary zero-artifact transient/harmonic partition on m (mDrums + mVocals === m).
        const double mSq = m * m;
        instSq_ += alphaFastRms_ * (mSq - instSq_);
        if (instSq_ < 1e-30) instSq_ = 0.0;
        const double instRms = std::sqrt(instSq_);

        if (instRms > fastEnv_) {
            fastEnv_ = instRms;
        } else {
            fastEnv_ += alphaFastRelease_ * (instRms - fastEnv_);
        }
        if (fastEnv_ < 1e-24) fastEnv_ = 0.0;

        slowEnv_ += alphaSlow_ * (instRms - slowEnv_);
        if (slowEnv_ < 1e-24) slowEnv_ = 0.0;

        const double ratio = fastEnv_ / (slowEnv_ + 1e-6);
        const double u = std::clamp((ratio - kMaskLow) / (kMaskHigh - kMaskLow), 0.0, 1.0);
        const double tMask = u * u * (3.0 - 2.0 * u);

        const double mDrums = tMask * m;
        const double mVocals = (1.0 - tMask) * m;

        // 4. Recombine layers cleanly.
        const double mOut = gVocals * mVocals + gDrums * mDrums;
        const double sOut = gAmbience * s;
        const double wetL = gBass * lowL + (mOut + sOut);
        const double wetR = gBass * lowR + (mOut - sOut);

        left = (mix >= 1.0) ? wetL : (dryL + (wetL - dryL) * mix);
        right = (mix >= 1.0) ? wetR : (dryR + (wetR - dryR) * mix);

        if (!wantWet && fadePhase_ <= 0.0) {
            reset();
        }
    }

private:
    static inline float sanitizeDb(float db) noexcept {
        return std::clamp(std::isfinite(db) ? db : 0.0f, kMinGainDb, kMaxGainDb);
    }

    static inline double dbToLinearOrUnity(float db) noexcept {
        return (std::fabs(db) < kNeutralEpsDb) ? 1.0 : std::pow(10.0, static_cast<double>(db) / 20.0);
    }

    double sampleRate_ = 48000.0;
    double fadeStep_ = 1.0 / 960.0;
    double fadePhase_ = 0.0;
    bool statesClean_ = true;

    double alphaFastRms_ = 0.01036;
    double alphaFastRelease_ = 0.000833;
    double alphaSlow_ = 0.000463;

    float targetVocalsDb_ = 0.0f;
    float targetBassDb_ = 0.0f;
    float targetDrumsDb_ = 0.0f;
    float targetAmbienceDb_ = 0.0f;

    OnePoleSmoother vocalsGainSmoother_{};
    OnePoleSmoother bassGainSmoother_{};
    OnePoleSmoother drumsGainSmoother_{};
    OnePoleSmoother ambienceGainSmoother_{};

    Biquad64 lp1_{}, lp2_{};
    Biquad64 hp1_{}, hp2_{};

    double instSq_ = 0.0;
    double fastEnv_ = 0.0;
    double slowEnv_ = 0.0;
};

} // namespace soundbrain::dsp
