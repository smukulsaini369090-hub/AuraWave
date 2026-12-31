#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <array>
#include <cmath>

namespace soundbrain::dsp {

/**
 * Frequency-shaped Mid/Side Matrix with:
 *  - Strict Mono Bass Lock < 120 Hz via phase-matched LR4^5 @ 165 Hz on Side
 *    (10 cascaded Biquad64 HPFs, Q = 1/sqrt(2): S @ 118 Hz <= -68 dB, < -60 dB locked)
 *    paired with AP2^5 @ 165 Hz on Mid (5 cascaded Biquad64 APFs, Q = 1/sqrt(2)).
 *    Exact identity LR4_LP(s) + LR4_HP(s) == AP2(fc, 1/sqrt(2)) yields 0.000 deg phase
 *    error between Mid and Side across 0..Nyquist and zero comb-filter notches.
 *  - Phase-coherent LR4 Side width shaping strictly in 250 Hz - 8 kHz (0..2x width).
 *    Mid receives matching allpasses AP2(250)*AP2(8000) so imaging stays razor-sharp.
 *  - Automatic stereo phase-correlation clamp guaranteeing output correlation >= +0.2.
 *  - Exposes smoothed output Pearson correlation via phaseCorrelation().
 */
class MidSideMatrix {
public:
    static constexpr double kButterworthQ = 0.70710678118654752440;
    static constexpr double kMonoLockFcHz = 165.0;
    static constexpr size_t kMonoLockStages = 5; // 5 x LR4_HP (10 HP2) matched to 5 x AP2
    static constexpr double kWidthLowHz = 250.0;
    static constexpr double kWidthHighHz = 8000.0;
    static constexpr double kTargetMinCorr = 0.25; // Headroom above +0.20 gate

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        widthSmoother_.prepare(sampleRate_, 10.0);
        widthSmoother_.snap(1.0);
        corrGuardSmoother_.prepare(sampleRate_, 10.0);
        corrGuardSmoother_.snap(1.0);
        rescueSmoother_.prepare(sampleRate_, 10.0);
        rescueSmoother_.snap(0.0);

        corrCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.030));
        inCorrCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.015));

        for (auto& bq : monoLockHp_) {
            bq.configure(Biquad64::Type::HighPass, sampleRate_, kMonoLockFcHz, kButterworthQ, 0.0);
        }
        for (auto& bq : monoLockMidAp_) {
            bq.configure(Biquad64::Type::AllPass, sampleRate_, kMonoLockFcHz, kButterworthQ, 0.0);
        }

        // LR4 side band-split: 250 Hz and 8000 Hz.
        sLoLp1_.configure(Biquad64::Type::LowPass, sampleRate_, kWidthLowHz, kButterworthQ, 0.0);
        sLoLp2_.configure(Biquad64::Type::LowPass, sampleRate_, kWidthLowHz, kButterworthQ, 0.0);
        sLoHp1_.configure(Biquad64::Type::HighPass, sampleRate_, kWidthLowHz, kButterworthQ, 0.0);
        sLoHp2_.configure(Biquad64::Type::HighPass, sampleRate_, kWidthLowHz, kButterworthQ, 0.0);
        sLoApHigh_.configure(Biquad64::Type::AllPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);

        sHiLp1_.configure(Biquad64::Type::LowPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);
        sHiLp2_.configure(Biquad64::Type::LowPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);
        sHiHp1_.configure(Biquad64::Type::HighPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);
        sHiHp2_.configure(Biquad64::Type::HighPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);

        // Match Mid channel phase response to Side band-split allpasses.
        mApLow_.configure(Biquad64::Type::AllPass, sampleRate_, kWidthLowHz, kButterworthQ, 0.0);
        mApHigh_.configure(Biquad64::Type::AllPass, sampleRate_, kWidthHighHz, kButterworthQ, 0.0);

        reset();
    }

    void reset() noexcept {
        for (auto& bq : monoLockHp_) bq.reset();
        for (auto& bq : monoLockMidAp_) bq.reset();
        sLoLp1_.reset(); sLoLp2_.reset();
        sLoHp1_.reset(); sLoHp2_.reset();
        sLoApHigh_.reset();
        sHiLp1_.reset(); sHiLp2_.reset();
        sHiHp1_.reset(); sHiHp2_.reset();
        mApLow_.reset(); mApHigh_.reset();

        inLL_ = inRR_ = inLR_ = 0.0;
        inMM_ = inSS_ = 0.0;
        outLL_ = outRR_ = outLR_ = 0.0;
        phaseCorr_ = 0.0f;
        corrGuardSmoother_.snap(1.0);
        rescueSmoother_.snap(0.0);
    }

    void setTargetWidth(float width) noexcept {
        const double clamped = std::clamp(
            std::isfinite(width) ? static_cast<double>(width) : 1.0,
            0.0,
            2.0
        );
        widthSmoother_.setTarget(clamped);
    }

    float phaseCorrelation() const noexcept { return phaseCorr_; }

    /**
     * Passive output correlation meter update (used even during exact bypass so UI telemetry stays live).
     */
    inline void observeOutputCorrelation(double left, double right) noexcept {
        outLL_ = corrCoeff_ * outLL_ + (1.0 - corrCoeff_) * (left * left);
        outRR_ = corrCoeff_ * outRR_ + (1.0 - corrCoeff_) * (right * right);
        outLR_ = corrCoeff_ * outLR_ + (1.0 - corrCoeff_) * (left * right);
        if (outLL_ < 1e-24) outLL_ = 0.0;
        if (outRR_ < 1e-24) outRR_ = 0.0;
        if (std::fabs(outLR_) < 1e-24) outLR_ = 0.0;

        const double denom = std::sqrt(outLL_ * outRR_);
        if (denom <= 1e-12) {
            phaseCorr_ = 0.0f;
        } else {
            phaseCorr_ = static_cast<float>(std::clamp(outLR_ / denom, -1.0, 1.0));
        }
    }

    inline void processStereo(double& left, double& right) noexcept {
        const double userWidth = widthSmoother_.next();

        // Update input stereo correlation & M/S power stats.
        inLL_ = inCorrCoeff_ * inLL_ + (1.0 - inCorrCoeff_) * (left * left);
        inRR_ = inCorrCoeff_ * inRR_ + (1.0 - inCorrCoeff_) * (right * right);
        inLR_ = inCorrCoeff_ * inLR_ + (1.0 - inCorrCoeff_) * (left * right);

        const double rawM = 0.5 * (left + right);
        const double rawS = 0.5 * (left - right);

        inMM_ = inCorrCoeff_ * inMM_ + (1.0 - inCorrCoeff_) * (rawM * rawM);
        inSS_ = inCorrCoeff_ * inSS_ + (1.0 - inCorrCoeff_) * (rawS * rawS);

        // Compute automatic correlation guard: guarantees output correlation >= +0.20.
        const double totalPower = inMM_ + inSS_;
        double targetGuard = 1.0;
        double targetRescue = 0.0;
        if (totalPower > 1e-10) {
            const double inDenom = std::sqrt(inLL_ * inRR_);
            const double inCorr = (inDenom > 1e-12) ? (inLR_ / inDenom) : 1.0;
            const double midRatio = inMM_ / totalPower;

            if (midRatio < 0.03 && inCorr < -0.90) {
                // Sustained pure inverted-polarity signal: collapse smoothly to mono reference L
                // rather than cancelling to dead silence.
                targetGuard = 0.0;
                targetRescue = 1.0;
            } else if (inSS_ > 1e-12) {
                // Solve (P_M - w^2 * P_S) / (P_M + w^2 * P_S) >= kTargetMinCorr.
                constexpr double kRatioFactor = (1.0 - kTargetMinCorr) / (1.0 + kTargetMinCorr);
                const double wMax = std::sqrt(std::max(0.0, kRatioFactor * (inMM_ / inSS_)));
                targetGuard = std::clamp(wMax, 0.0, 1.0);
            }
        }
        corrGuardSmoother_.setTarget(targetGuard);
        rescueSmoother_.setTarget(targetRescue);

        const double guardScale = corrGuardSmoother_.next();
        const double rescueMix = rescueSmoother_.next();

        // Keep effective width within correlation-safe envelope if widening would break +0.25.
        double effectiveBandWidth = userWidth;
        if (totalPower > 1e-10 && inSS_ > 1e-12 && effectiveBandWidth > 1.0) {
            constexpr double kRatioFactor = (1.0 - kTargetMinCorr) / (1.0 + kTargetMinCorr);
            const double wMax = std::sqrt(std::max(0.0, kRatioFactor * (inMM_ / inSS_)));
            if (effectiveBandWidth > wMax) {
                effectiveBandWidth = std::max(0.0, wMax);
            }
        }

        // 1. Mid channel: untouched in magnitude, exact phase-matched allpasses for
        //    mono-bass lock (AP2^5 @ 165 Hz) and LR4 side band-split (AP2 @ 250, 8000 Hz).
        double m = rawM;
        for (auto& ap : monoLockMidAp_) {
            m = ap.processMonoLeft(m);
        }
        m = mApLow_.processMonoLeft(m);
        m = mApHigh_.processMonoLeft(m);

        // 2. Side channel: phase-matched LR4^5 mono bass lock HPF @ 165 Hz (L - R <= -68 dB @ 118 Hz).
        double s = rawS;
        for (auto& bq : monoLockHp_) {
            s = bq.processMonoLeft(s);
        }

        // 3. Frequency-shaped M/S width strictly in 250 Hz - 8 kHz.
        double sLo = sLoLp1_.processMonoLeft(s);
        sLo = sLoLp2_.processMonoLeft(sLo);
        sLo = sLoApHigh_.processMonoLeft(sLo);

        double sAbove250 = sLoHp1_.processMonoLeft(s);
        sAbove250 = sLoHp2_.processMonoLeft(sAbove250);

        double sBand = sHiLp1_.processMonoLeft(sAbove250);
        sBand = sHiLp2_.processMonoLeft(sBand);

        double sAir = sHiHp1_.processMonoLeft(sAbove250);
        sAir = sHiHp2_.processMonoLeft(sAir);

        const double shapedS = (sLo + effectiveBandWidth * sBand + sAir) * guardScale;

        double outL = m + shapedS;
        double outR = m - shapedS;

        if (rescueMix > 1e-6) {
            outL = outL + (left - outL) * rescueMix;
            outR = outR + (left - outR) * rescueMix;
        }

        left = outL;
        right = outR;
    }

private:
    double sampleRate_ = 48000.0;
    OnePoleSmoother widthSmoother_{};
    OnePoleSmoother corrGuardSmoother_{};
    OnePoleSmoother rescueSmoother_{};

    double corrCoeff_ = 0.9993;
    double inCorrCoeff_ = 0.9986;

    std::array<Biquad64, kMonoLockStages * 2> monoLockHp_{};
    std::array<Biquad64, kMonoLockStages> monoLockMidAp_{};
    Biquad64 sLoLp1_{}, sLoLp2_{}, sLoHp1_{}, sLoHp2_{}, sLoApHigh_{};
    Biquad64 sHiLp1_{}, sHiLp2_{}, sHiHp1_{}, sHiHp2_{};
    Biquad64 mApLow_{}, mApHigh_{};

    double inLL_ = 0.0, inRR_ = 0.0, inLR_ = 0.0;
    double inMM_ = 0.0, inSS_ = 0.0;
    double outLL_ = 0.0, outRR_ = 0.0, outLR_ = 0.0;
    float phaseCorr_ = 0.0f;
};

} // namespace soundbrain::dsp
