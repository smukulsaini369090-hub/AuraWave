#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <cmath>

namespace soundbrain::dsp {

/**
 * Tunable 4th-order Linkwitz-Riley (24 dB/oct) subsonic Excursion Guard HPF.
 * Manual slider stays clamped to 32-55 Hz in DspParamsSnapshot::sanitize();
 * Auto mode permits 20-130 Hz (sub-sonic only on headphones/IEMs, buzz guard on phone speakers).
 * Implemented as two cascaded Q = 1/sqrt(2) 64-bit DF2T Butterworth high-pass biquads.
 * Click-free 10 ms one-pole smoothing on both frequency and wet/dry bypass mix.
 * Bit-exact neutral bypass when cutoffHz <= 0 Hz or bypassed.
 */
class ExcursionGuard {
public:
    static constexpr double kButterworthQ = 0.70710678118654752440;
    static constexpr double kMinHz = 20.0;
    static constexpr double kMaxHz = 130.0;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        mixSmoother_.prepare(sampleRate_, 10.0);
        freqSmoother_.prepare(sampleRate_, 10.0);
        mixSmoother_.snap(0.0);
        freqSmoother_.snap(42.0);
        configuredHz_ = 42.0;
        updateCoeffs(configuredHz_);
        reset();
    }

    void reset() noexcept {
        stage1_.reset();
        stage2_.reset();
    }

    void setTargetCutoffHz(float cutoffHz) noexcept {
        const bool enable = std::isfinite(cutoffHz) && cutoffHz > 0.0f;
        if (!enable) {
            enabled_ = false;
            mixSmoother_.setTarget(0.0);
            return;
        }
        const double clamped = std::clamp(static_cast<double>(cutoffHz), kMinHz, kMaxHz);
        if (!enabled_ && mixSmoother_.value() <= 1e-6) {
            // Snap frequency before fading in so we don't sweep from an old cutoff.
            freqSmoother_.snap(clamped);
            configuredHz_ = clamped;
            updateCoeffs(clamped);
            reset();
        }
        enabled_ = true;
        freqSmoother_.setTarget(clamped);
        mixSmoother_.setTarget(1.0);
    }

    void resetIfIdle() noexcept {
        if (!enabled_ && mixSmoother_.value() <= 1e-6) {
            reset();
        }
    }

    bool isIdle() const noexcept {
        return !enabled_ && mixSmoother_.value() <= 1e-7;
    }

    inline void processStereo(double& left, double& right) noexcept {
        const double mix = mixSmoother_.next();
        if (!enabled_ && mix <= 1e-7) {
            return;
        }

        const double targetHz = freqSmoother_.next();
        if (std::fabs(targetHz - configuredHz_) > 0.05) {
            configuredHz_ = targetHz;
            updateCoeffs(configuredHz_);
        }

        const double dryL = left;
        const double dryR = right;
        double wetL = dryL;
        double wetR = dryR;
        stage1_.processStereo(wetL, wetR);
        stage2_.processStereo(wetL, wetR);

        if (mix >= 1.0 - 1e-7) {
            left = wetL;
            right = wetR;
        } else {
            left = dryL + (wetL - dryL) * mix;
            right = dryR + (wetR - dryR) * mix;
        }
    }

private:
    void updateCoeffs(double hz) noexcept {
        stage1_.configure(Biquad64::Type::HighPass, sampleRate_, hz, kButterworthQ, 0.0);
        stage2_.configure(Biquad64::Type::HighPass, sampleRate_, hz, kButterworthQ, 0.0);
    }

    double sampleRate_ = 48000.0;
    double configuredHz_ = 42.0;
    bool enabled_ = false;
    OnePoleSmoother mixSmoother_{};
    OnePoleSmoother freqSmoother_{};
    Biquad64 stage1_{};
    Biquad64 stage2_{};
};

} // namespace soundbrain::dsp
