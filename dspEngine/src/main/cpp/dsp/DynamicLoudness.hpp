#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <cmath>

namespace soundbrain::dsp {

/**
 * Volume-linked ISO 226 equal-loudness contour compensation.
 * Dynamically tracks smoothed RMS listening level and applies gentle low-shelf (85 Hz)
 * and high-shelf (8.5 kHz) compensation proportional to both amount [0..1] and level deficit
 * below reference (-6 dBFS). Bypasses cleanly when amount == 0.
 */
class DynamicLoudness {
public:
    static constexpr double kLowShelfHz = 85.0;
    static constexpr double kHighShelfHz = 8500.0;
    static constexpr double kShelfQ = 0.65;
    static constexpr double kMaxLowBoostDb = 6.5;
    static constexpr double kMaxHighBoostDb = 3.2;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        amountSmoother_.prepare(sampleRate_, 10.0);
        amountSmoother_.snap(0.0);
        lowDbSmoother_.prepare(sampleRate_, 10.0);
        highDbSmoother_.prepare(sampleRate_, 10.0);
        lowDbSmoother_.snap(0.0);
        highDbSmoother_.snap(0.0);
        rmsCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.250));
        lowShelf_.setIdentity();
        highShelf_.setIdentity();
        appliedLowDb_ = 0.0;
        appliedHighDb_ = 0.0;
        reset();
    }

    void reset() noexcept {
        lowShelf_.reset();
        highShelf_.reset();
        rmsSq_ = 0.0;
        updateCounter_ = 0;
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

    bool isActive() const noexcept { return active_; }

    bool isIdle() const noexcept {
        return !active_ &&
               amountSmoother_.value() <= 1e-6 &&
               std::fabs(lowDbSmoother_.value()) <= 1e-4 &&
               std::fabs(highDbSmoother_.value()) <= 1e-4;
    }

    inline void processStereo(double& left, double& right) noexcept {
        const double amt = amountSmoother_.next();
        if (!active_ && amt <= 1e-6 &&
            std::fabs(lowDbSmoother_.value()) <= 1e-4 &&
            std::fabs(highDbSmoother_.value()) <= 1e-4) {
            return;
        }

        const double sq = 0.5 * (left * left + right * right);
        rmsSq_ = rmsCoeff_ * rmsSq_ + (1.0 - rmsCoeff_) * sq;
        if (rmsSq_ < 1e-24) rmsSq_ = 0.0;

        // Recompute target contour periodically (every 32 samples) to save log10/pow CPU.
        if ((updateCounter_++ & 31U) == 0U) {
            double deficit = 0.0;
            if (amt > 1e-6 && rmsSq_ > 1e-11) {
                const double levelDb = 10.0 * std::log10(rmsSq_);
                // Quiet signals (< -6 dBFS) receive increasing ISO 226 bass + air contour;
                // dead-silent floor (< -55 dBFS) tapers down gently so noise is never boosted.
                const double rawDeficit = std::clamp((-6.0 - levelDb) / 32.0, 0.15, 1.0);
                const double floorGate = std::clamp((levelDb + 58.0) / 10.0, 0.0, 1.0);
                deficit = rawDeficit * floorGate;
            }
            lowDbSmoother_.setTarget(amt * deficit * kMaxLowBoostDb);
            highDbSmoother_.setTarget(amt * deficit * kMaxHighBoostDb);
        }

        const double lowDb = lowDbSmoother_.next();
        const double highDb = highDbSmoother_.next();

        if (std::fabs(lowDb - appliedLowDb_) > 0.02 || std::fabs(highDb - appliedHighDb_) > 0.02) {
            appliedLowDb_ = lowDb;
            appliedHighDb_ = highDb;
            lowShelf_.configure(Biquad64::Type::LowShelf, sampleRate_, kLowShelfHz, kShelfQ, appliedLowDb_);
            highShelf_.configure(Biquad64::Type::HighShelf, sampleRate_, kHighShelfHz, kShelfQ, appliedHighDb_);
        }

        lowShelf_.processStereo(left, right);
        highShelf_.processStereo(left, right);
    }

private:
    double sampleRate_ = 48000.0;
    bool active_ = false;
    OnePoleSmoother amountSmoother_{};
    OnePoleSmoother lowDbSmoother_{};
    OnePoleSmoother highDbSmoother_{};

    double rmsCoeff_ = 0.9999;
    double rmsSq_ = 0.0;
    double appliedLowDb_ = 0.0;
    double appliedHighDb_ = 0.0;
    uint32_t updateCounter_ = 0;

    Biquad64 lowShelf_{};
    Biquad64 highShelf_{};
};

} // namespace soundbrain::dsp
