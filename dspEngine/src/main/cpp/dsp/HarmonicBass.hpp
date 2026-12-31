#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

namespace soundbrain::dsp {

/**
 * 2x oversampled Chebyshev/tanh 2nd+3rd missing-fundamental harmonic bass synthesizer.
 *  - Detector band-pass: 30-75 Hz (LR4 HPF @ 30 Hz + LR4 LPF @ 75 Hz) on mono sum.
 *  - Slow RMS level-adaptive drive (tau = 150 ms on 30-75 Hz detector):
 *    ~3.0 on quiet acoustic bass (-30 dBFS), 2.2 nominal (-18 dBFS), pulling back to
 *    1.25..1.48 on hot -6 LUFS / 0 dBFS 808s to keep bass tight and un-muddied.
 *  - Nonlinear generator (2x oversampled): zero-centered tanh^2 (2nd) + tanh^3 (3rd) harmonics
 *    with 1-pole DC blocker and 2x anti-alias 4th-order Butterworth LPF @ 180 Hz.
 *  - Phase-gentle injection filter: LR4 HPF @ 75 Hz + LR4 LPF @ 175 Hz + BT2 LPF @ 200 Hz
 *    (Q = 0.70710678 on all 3 LPF biquads; eliminates legacy Q = 2.56 BW8 kick-zone ringing).
 *  - Blend strictly capped <= -9.0 dB (linear 0.354813389).
 *  - Upper bleed > 250 Hz strictly < -40 dB relative to input across 44.1 / 48 / 96 kHz.
 */
class HarmonicBass {
public:
    static constexpr double kButterworthQ = 0.70710678118654752440;
    static constexpr double kMaxBlendLinear = 0.35481338923357547; // -9.0 dB exact
    static constexpr double kInjLpLr4Hz = 175.0;
    static constexpr double kInjLpBt2Hz = 200.0;
    static constexpr double kDetRmsTauSec = 0.150;
    static constexpr double kNominalDrive = 2.20;
    static constexpr double kMinDrive = 1.25;
    static constexpr double kMaxDrive = 3.00;
    static constexpr double kNominalDetDb = -18.0;
    static constexpr double kDriveSlopePerDb = 0.0625;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        const double osRate = sampleRate_ * 2.0;

        amountSmoother_.prepare(sampleRate_, 10.0);
        amountSmoother_.snap(0.0);

        // Detector: 30-75 Hz band-pass (LR4 each side) + 150 ms RMS tracker.
        detHp1_.configure(Biquad64::Type::HighPass, sampleRate_, 30.0, kButterworthQ, 0.0);
        detHp2_.configure(Biquad64::Type::HighPass, sampleRate_, 30.0, kButterworthQ, 0.0);
        detLp1_.configure(Biquad64::Type::LowPass, sampleRate_, 75.0, kButterworthQ, 0.0);
        detLp2_.configure(Biquad64::Type::LowPass, sampleRate_, 75.0, kButterworthQ, 0.0);
        detRmsCoeff_ = std::exp(-1.0 / (sampleRate_ * kDetRmsTauSec));

        // 2x oversampled anti-alias 4th-order Butterworth LPF @ 180 Hz.
        aaLp1_.configure(Biquad64::Type::LowPass, osRate, 180.0, kButterworthQ, 0.0);
        aaLp2_.configure(Biquad64::Type::LowPass, osRate, 180.0, kButterworthQ, 0.0);

        // 2x DC blocker (~25 Hz).
        dcCoeff_ = std::exp(-2.0 * kPi * 25.0 / osRate);

        // Output injection: 75 Hz LR4 HPF + phase-gentle LR4 @ 175 Hz + BT2 @ 200 Hz LPF
        // (max Q = 0.7071 across all stages).
        injHp1_.configure(Biquad64::Type::HighPass, sampleRate_, 75.0, kButterworthQ, 0.0);
        injHp2_.configure(Biquad64::Type::HighPass, sampleRate_, 75.0, kButterworthQ, 0.0);
        injLp_[0].configure(Biquad64::Type::LowPass, sampleRate_, kInjLpLr4Hz, kButterworthQ, 0.0);
        injLp_[1].configure(Biquad64::Type::LowPass, sampleRate_, kInjLpLr4Hz, kButterworthQ, 0.0);
        injLp_[2].configure(Biquad64::Type::LowPass, sampleRate_, kInjLpBt2Hz, kButterworthQ, 0.0);

        reset();
    }

    void reset() noexcept {
        detHp1_.reset();
        detHp2_.reset();
        detLp1_.reset();
        detLp2_.reset();
        aaLp1_.reset();
        aaLp2_.reset();
        injHp1_.reset();
        injHp2_.reset();
        for (auto& bq : injLp_) bq.reset();
        prevDet_ = 0.0;
        detRmsSq_ = 0.0;
        currentDrive_ = kNominalDrive;
        driveUpdateCounter_ = 0;
        dcPrevX_ = 0.0;
        dcPrevY_ = 0.0;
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

    bool isIdle() const noexcept {
        return !active_ && amountSmoother_.value() <= 1e-6;
    }

    double currentDrive() const noexcept {
        return currentDrive_;
    }

    /**
     * Synthesizes and blends missing-fundamental harmonics into stereo L/R in-place.
     * Pass injectOnly = true in verification tests to inspect the synthesized signal directly.
     */
    inline void processStereo(double& left, double& right, bool injectOnly = false) noexcept {
        const double amt = amountSmoother_.next();
        if (!active_ && amt <= 1e-6) {
            if (injectOnly) {
                left = 0.0;
                right = 0.0;
            }
            return;
        }

        // Mono sum detector strictly band-limited to 30-75 Hz.
        double det = 0.5 * (left + right);
        det = detHp1_.processMonoLeft(det);
        det = detHp2_.processMonoLeft(det);
        det = detLp1_.processMonoLeft(det);
        det = detLp2_.processMonoLeft(det);

        // Slow RMS level-adaptive drive (tau = 150 ms; log10 updated every 8 samples).
        detRmsSq_ = detRmsCoeff_ * detRmsSq_ + (1.0 - detRmsCoeff_) * (det * det);
        if (detRmsSq_ < 1e-24) detRmsSq_ = 0.0;
        if ((driveUpdateCounter_++ & 7U) == 0U) {
            const double detRms = std::sqrt(detRmsSq_);
            const double detDb = (detRms > 1e-6) ? (20.0 * std::log10(detRms)) : -120.0;
            currentDrive_ = std::clamp(
                kNominalDrive - kDriveSlopePerDb * (detDb - kNominalDetDb),
                kMinDrive,
                kMaxDrive
            );
        }

        // 2x linear midpoint upsampling (image at fs-75 Hz is > 100 dB down).
        const double u0 = 0.5 * (prevDet_ + det);
        const double u1 = det;
        prevDet_ = det;

        // Evaluate 2x oversampled Chebyshev/tanh 2nd+3rd harmonics + DC blocker + anti-alias LPF.
        (void)processOversampled(u0, currentDrive_);
        double harm = processOversampled(u1, currentDrive_);

        // 75-200 Hz phase-gentle injection band-pass guarantees > 250 Hz bleed < -40 dB.
        harm = injHp1_.processMonoLeft(harm);
        harm = injHp2_.processMonoLeft(harm);
        for (auto& bq : injLp_) {
            harm = bq.processMonoLeft(harm);
        }

        // Soft safety bound keeps synthesized stem <= 1.0 so final blend never exceeds -9.0 dB.
        if (harm > 1.0) harm = 1.0;
        else if (harm < -1.0) harm = -1.0;

        const double injected = harm * amt * kMaxBlendLinear;
        if (injectOnly) {
            left = injected;
            right = injected;
        } else {
            left += injected;
            right += injected;
        }
    }

private:
    inline double processOversampled(double u, double drive) noexcept {
        // Drive adaptively with tanh; zero-centered 2nd (s^2) + 3rd (s^3) terms avoid step DC thumps.
        const double s = std::tanh(u * drive);
        const double h2 = s * s;       // 2nd harmonic (plus envelope DC removed below)
        const double h3 = s * s * s;   // 3rd harmonic (odd, zero DC)
        const double raw = 0.68 * h2 + 0.32 * h3;

        // 1-pole DC blocker at 2x rate.
        double dc = raw - dcPrevX_ + dcCoeff_ * dcPrevY_;
        dcPrevX_ = raw;
        dcPrevY_ = dc;
        if (std::fabs(dcPrevY_) < 1e-24) dcPrevY_ = 0.0;

        // 4th-order Butterworth anti-alias LPF at 2x rate.
        dc = aaLp1_.processMonoLeft(dc);
        dc = aaLp2_.processMonoLeft(dc);
        return dc;
    }

    double sampleRate_ = 48000.0;
    bool active_ = false;
    OnePoleSmoother amountSmoother_{};

    Biquad64 detHp1_{}, detHp2_{}, detLp1_{}, detLp2_{};
    Biquad64 aaLp1_{}, aaLp2_{};
    Biquad64 injHp1_{}, injHp2_{};
    std::array<Biquad64, 3> injLp_{};

    double prevDet_ = 0.0;
    double detRmsCoeff_ = 0.99986;
    double detRmsSq_ = 0.0;
    double currentDrive_ = kNominalDrive;
    uint32_t driveUpdateCounter_ = 0;
    double dcCoeff_ = 0.998;
    double dcPrevX_ = 0.0;
    double dcPrevY_ = 0.0;
};

} // namespace soundbrain::dsp
