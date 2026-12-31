#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <array>
#include <cmath>

namespace soundbrain::dsp {

/**
 * 4-Band 64-bit DF2T Linkwitz-Riley 4th-order (LR4) Multiband Dynamics Processor.
 * Crossovers: 120 Hz, 800 Hz, 4500 Hz in phase-coherent binary tree topology:
 *   L_mid = AP2(4500) * LP4(800) * X  -> split at 120 Hz -> B0 (Sub), B1 (Low-Mid)
 *   H_mid = AP2(120)  * HP4(800) * X  -> split at 4500 Hz -> B2 (Vocal), B3 (Air)
 * Algebraic sum identity: B0 + B1 + B2 + B3 == AP2(120) * AP2(800) * AP2(4500) * X
 * -> magnitude ripple strictly < 1e-10 dB across 20 Hz - 20 kHz (far below +-0.05 dB gate).
 *
 * Per-band stereo-linked RMS/Peak soft-knee compressor with 10 ms smoothed amount.
 * Reports per-band gain reduction in dB (<= 0.0f) via bandGrDb().
 */
class MultibandDrc {
public:
    static constexpr size_t kNumBands = 4;
    static constexpr double kButterworthQ = 0.70710678118654752440;
    static constexpr double kXover1Hz = 120.0;
    static constexpr double kXover2Hz = 800.0;
    static constexpr double kXover3Hz = 4500.0;
    // Musical per-band auto-makeup weights (Sub, Low-Mid, Vocal, Air).
    static constexpr std::array<double, kNumBands> kMakeupWeights = {0.45, 0.65, 0.70, 0.55};
    static constexpr double kMakeupRecoverySec = 0.450;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        amountSmoother_.prepare(sampleRate_, 10.0);
        amountSmoother_.snap(0.0);

        // Configure phase-coherent LR4 binary tree crossover.
        midLp1_.configure(Biquad64::Type::LowPass, sampleRate_, kXover2Hz, kButterworthQ, 0.0);
        midLp2_.configure(Biquad64::Type::LowPass, sampleRate_, kXover2Hz, kButterworthQ, 0.0);
        midHp1_.configure(Biquad64::Type::HighPass, sampleRate_, kXover2Hz, kButterworthQ, 0.0);
        midHp2_.configure(Biquad64::Type::HighPass, sampleRate_, kXover2Hz, kButterworthQ, 0.0);

        // Allpass alignment on complementary paths guarantees exact unity magnitude sum.
        apHighForLowPath_.configure(Biquad64::Type::AllPass, sampleRate_, kXover3Hz, kButterworthQ, 0.0);
        apLowForHighPath_.configure(Biquad64::Type::AllPass, sampleRate_, kXover1Hz, kButterworthQ, 0.0);

        lowLp1_.configure(Biquad64::Type::LowPass, sampleRate_, kXover1Hz, kButterworthQ, 0.0);
        lowLp2_.configure(Biquad64::Type::LowPass, sampleRate_, kXover1Hz, kButterworthQ, 0.0);
        lowHp1_.configure(Biquad64::Type::HighPass, sampleRate_, kXover1Hz, kButterworthQ, 0.0);
        lowHp2_.configure(Biquad64::Type::HighPass, sampleRate_, kXover1Hz, kButterworthQ, 0.0);

        highLp1_.configure(Biquad64::Type::LowPass, sampleRate_, kXover3Hz, kButterworthQ, 0.0);
        highLp2_.configure(Biquad64::Type::LowPass, sampleRate_, kXover3Hz, kButterworthQ, 0.0);
        highHp1_.configure(Biquad64::Type::HighPass, sampleRate_, kXover3Hz, kButterworthQ, 0.0);
        highHp2_.configure(Biquad64::Type::HighPass, sampleRate_, kXover3Hz, kButterworthQ, 0.0);

        // Ballistics per band: {attackMs, releaseMs, rmsMs, peakBlend}
        constexpr std::array<double, kNumBands> atkMs = {25.0, 15.0, 8.0, 4.0};
        constexpr std::array<double, kNumBands> relMs = {160.0, 120.0, 95.0, 75.0};
        constexpr std::array<double, kNumBands> rmsMs = {45.0, 30.0, 20.0, 12.0};
        constexpr std::array<double, kNumBands> peakMix = {0.30, 0.35, 0.45, 0.55};

        for (size_t b = 0; b < kNumBands; ++b) {
            attackCoeff_[b] = std::exp(-1.0 / (sampleRate_ * atkMs[b] * 0.001));
            releaseCoeff_[b] = std::exp(-1.0 / (sampleRate_ * relMs[b] * 0.001));
            rmsCoeff_[b] = std::exp(-1.0 / (sampleRate_ * rmsMs[b] * 0.001));
            peakBlend_[b] = peakMix[b];
        }
        makeupCoeff_ = std::exp(-1.0 / (sampleRate_ * kMakeupRecoverySec));

        reset();
    }

    void reset() noexcept {
        midLp1_.reset(); midLp2_.reset();
        midHp1_.reset(); midHp2_.reset();
        apHighForLowPath_.reset();
        apLowForHighPath_.reset();
        lowLp1_.reset(); lowLp2_.reset();
        lowHp1_.reset(); lowHp2_.reset();
        highLp1_.reset(); highLp2_.reset();
        highHp1_.reset(); highHp2_.reset();
        rmsSq_.fill(0.0);
        envGainDb_.fill(0.0);
        autoMakeupDb_.fill(0.0);
        blockMinGrDb_.fill(0.0);
        lastBandGrDb_.fill(0.0f);
        lastBandMakeupDb_.fill(0.0f);
    }

    void setTargetAmount(float amount) noexcept {
        const double clamped = std::clamp(
            std::isfinite(amount) ? static_cast<double>(amount) : 0.0,
            0.0,
            1.0
        );
        active_ = clamped > 1e-4;
        amountSmoother_.setTarget(clamped);
    }

    void clearBlockMeters() noexcept {
        blockMinGrDb_.fill(0.0);
    }

    bool isIdle() const noexcept {
        return !active_ && amountSmoother_.value() <= 1e-6;
    }

    std::array<float, kNumBands> bandGrDb() const noexcept {
        return lastBandGrDb_;
    }

    std::array<float, kNumBands> bandAutoMakeupDb() const noexcept {
        return lastBandMakeupDb_;
    }

    void finalizeBlockMeters() noexcept {
        for (size_t b = 0; b < kNumBands; ++b) {
            lastBandGrDb_[b] = static_cast<float>(blockMinGrDb_[b]);
            lastBandMakeupDb_[b] = static_cast<float>(autoMakeupDb_[b]);
        }
    }

    /**
     * Splits stereo into 4 phase-coherent LR4 bands, applies per-band soft-knee compression
     * scaled by smoothed amount (exact 0 dB gain when amount == 0), and sums cleanly.
     */
    inline void processStereo(double& left, double& right) noexcept {
        const double amt = amountSmoother_.next();

        // 1. Mid split at 800 Hz.
        double loL = left, loR = right;
        midLp1_.processStereo(loL, loR);
        midLp2_.processStereo(loL, loR);

        double hiL = left, hiR = right;
        midHp1_.processStereo(hiL, hiR);
        midHp2_.processStereo(hiL, hiR);

        // 2. Allpass phase alignment.
        apHighForLowPath_.processStereo(loL, loR);
        apLowForHighPath_.processStereo(hiL, hiR);

        // 3. Split low half at 120 Hz -> B0 (Sub), B1 (Low-Mid).
        double b0L = loL, b0R = loR;
        lowLp1_.processStereo(b0L, b0R);
        lowLp2_.processStereo(b0L, b0R);

        double b1L = loL, b1R = loR;
        lowHp1_.processStereo(b1L, b1R);
        lowHp2_.processStereo(b1L, b1R);

        // 4. Split high half at 4500 Hz -> B2 (Vocal), B3 (Air).
        double b2L = hiL, b2R = hiR;
        highLp1_.processStereo(b2L, b2R);
        highLp2_.processStereo(b2L, b2R);

        double b3L = hiL, b3R = hiR;
        highHp1_.processStereo(b3L, b3R);
        highHp2_.processStereo(b3L, b3R);

        // Neutral compression: exact unity sum through phase-aligned LR4 crossover.
        if (amt <= 1e-6) {
            left = b0L + b1L + b2L + b3L;
            right = b0R + b1R + b2R + b3R;
            envGainDb_.fill(0.0);
            autoMakeupDb_.fill(0.0);
            return;
        }

        // 5. Per-band stereo-linked RMS/peak soft-knee compression with weighted auto-makeup.
        // Musical per-band weights {0.45, 0.65, 0.70, 0.55} with slower 450 ms recovery keep
        // sub/808 drops punchy and avoid chasing the downstream TruePeakLimiter.
        // Mastering thresholds (+5 dB vs legacy 0.98-makeup curves) keep normal -10..-14 LUFS
        // tracks musical instead of losing 1.5-3.5 LUFS of loudness on loud mixes.
        compressBand(0, b0L, b0R, amt, -14.0 - 6.0 * amt, 1.0 + 2.8 * amt);
        compressBand(1, b1L, b1R, amt, -15.0 - 6.0 * amt, 1.0 + 2.5 * amt);
        compressBand(2, b2L, b2R, amt, -16.0 - 7.0 * amt, 1.0 + 2.6 * amt);
        compressBand(3, b3L, b3R, amt, -18.0 - 7.0 * amt, 1.0 + 3.0 * amt);

        left = b0L + b1L + b2L + b3L;
        right = b0R + b1R + b2R + b3R;
    }

private:
    inline void compressBand(
        size_t band,
        double& left,
        double& right,
        double amt,
        double thresholdDb,
        double ratio
    ) noexcept {
        constexpr double kneeDb = 6.0;
        constexpr double halfKnee = kneeDb * 0.5;

        const double sq = 0.5 * (left * left + right * right);
        rmsSq_[band] = rmsCoeff_[band] * rmsSq_[band] + (1.0 - rmsCoeff_[band]) * sq;
        if (rmsSq_[band] < 1e-24) rmsSq_[band] = 0.0;

        const double rmsLevel = std::sqrt(rmsSq_[band]);
        const double peakLevel = std::max(std::fabs(left), std::fabs(right));
        const double detLevel = (1.0 - peakBlend_[band]) * rmsLevel + peakBlend_[band] * peakLevel;

        double targetGrDb = 0.0;
        if (detLevel > 1e-6 && ratio > 1.001) {
            const double levelDb = 20.0 * std::log10(detLevel);
            const double overshoot = levelDb - thresholdDb;
            const double slope = 1.0 - (1.0 / ratio);
            if (overshoot >= halfKnee) {
                targetGrDb = -slope * overshoot;
            } else if (overshoot > -halfKnee) {
                const double x = overshoot + halfKnee;
                targetGrDb = -slope * (x * x) / (2.0 * kneeDb);
            }
            // Gentle cap avoids crushing extreme inputs before the True-Peak limiter.
            targetGrDb = std::max(targetGrDb, -14.0 * amt);
        }

        const double c = (targetGrDb < envGainDb_[band]) ? attackCoeff_[band] : releaseCoeff_[band];
        envGainDb_[band] = c * envGainDb_[band] + (1.0 - c) * targetGrDb;
        if (std::fabs(envGainDb_[band]) < 1e-6) envGainDb_[band] = 0.0;

        if (envGainDb_[band] < blockMinGrDb_[band]) {
            blockMinGrDb_[band] = envGainDb_[band];
        }

        const double targetMakeupDb = std::clamp(-kMakeupWeights[band] * envGainDb_[band], 0.0, 12.0);
        autoMakeupDb_[band] = makeupCoeff_ * autoMakeupDb_[band] + (1.0 - makeupCoeff_) * targetMakeupDb;
        if (autoMakeupDb_[band] < 1e-6) autoMakeupDb_[band] = 0.0;

        const double totalGain = std::pow(10.0, (envGainDb_[band] + autoMakeupDb_[band]) / 20.0);
        left *= totalGain;
        right *= totalGain;
    }

    double sampleRate_ = 48000.0;
    bool active_ = false;
    OnePoleSmoother amountSmoother_{};

    Biquad64 midLp1_{}, midLp2_{}, midHp1_{}, midHp2_{};
    Biquad64 apHighForLowPath_{}, apLowForHighPath_{};
    Biquad64 lowLp1_{}, lowLp2_{}, lowHp1_{}, lowHp2_{};
    Biquad64 highLp1_{}, highLp2_{}, highHp1_{}, highHp2_{};

    std::array<double, kNumBands> attackCoeff_{};
    std::array<double, kNumBands> releaseCoeff_{};
    std::array<double, kNumBands> rmsCoeff_{};
    std::array<double, kNumBands> peakBlend_{};
    std::array<double, kNumBands> rmsSq_{};
    std::array<double, kNumBands> envGainDb_{};
    std::array<double, kNumBands> autoMakeupDb_{};
    std::array<double, kNumBands> blockMinGrDb_{};
    std::array<float, kNumBands> lastBandGrDb_{};
    std::array<float, kNumBands> lastBandMakeupDb_{};
    double makeupCoeff_ = 0.9999;
};

} // namespace soundbrain::dsp
