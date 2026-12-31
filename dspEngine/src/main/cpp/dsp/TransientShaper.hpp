#pragma once

#include "DspParams.hpp"
#include <algorithm>
#include <cmath>

namespace soundbrain::dsp {

/**
 * Dual-envelope fast/slow stereo-linked Transient & Sustain micro-detail shaper.
 *  - attack in [-1.0, +1.0]: emphasizes or softens leading edges (up to +-9 dB).
 *  - sustain in [-1.0, +1.0]: expands or tightens body/decay tails (up to +-8 dB).
 *  - 10 ms one-pole parameter smoothing + micro gain smoothing (0.5 ms).
 *  - Zero harmonic distortion on steady tones; bit-exact bypass when neutral.
 */
class TransientShaper {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        attackSmoother_.prepare(sampleRate_, 10.0);
        sustainSmoother_.prepare(sampleRate_, 10.0);
        attackSmoother_.snap(0.0);
        sustainSmoother_.snap(0.0);

        fastAtkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.001));
        fastRelCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.020));
        slowAtkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.025));
        slowRelCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.180));
        gainSmoothCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.0005));
        reset();
    }

    void reset() noexcept {
        fastEnv_ = 0.0;
        slowEnv_ = 0.0;
        currentGain_ = 1.0;
    }

    void setTargets(float attack, float sustain) noexcept {
        const double a = std::clamp(std::isfinite(attack) ? static_cast<double>(attack) : 0.0, -1.0, 1.0);
        const double s = std::clamp(std::isfinite(sustain) ? static_cast<double>(sustain) : 0.0, -1.0, 1.0);
        active_ = (std::fabs(a) > 1e-4) || (std::fabs(s) > 1e-4);
        attackSmoother_.setTarget(a);
        sustainSmoother_.setTarget(s);
    }

    bool isIdle() const noexcept {
        return !active_ &&
               std::fabs(attackSmoother_.value()) <= 1e-6 &&
               std::fabs(sustainSmoother_.value()) <= 1e-6;
    }

    inline void processStereo(double& left, double& right) noexcept {
        const double att = attackSmoother_.next();
        const double sus = sustainSmoother_.next();
        if (!active_ && std::fabs(att) <= 1e-6 && std::fabs(sus) <= 1e-6) {
            return;
        }

        const double envIn = std::max(std::fabs(left), std::fabs(right));

        const double fc = (envIn > fastEnv_) ? fastAtkCoeff_ : fastRelCoeff_;
        fastEnv_ = fc * fastEnv_ + (1.0 - fc) * envIn;
        if (fastEnv_ < 1e-18) fastEnv_ = 0.0;

        const double sc = (envIn > slowEnv_) ? slowAtkCoeff_ : slowRelCoeff_;
        slowEnv_ = sc * slowEnv_ + (1.0 - sc) * envIn;
        if (slowEnv_ < 1e-18) slowEnv_ = 0.0;

        const double attEnv = (fastEnv_ > slowEnv_ && fastEnv_ > 1e-6)
                                  ? std::clamp((fastEnv_ - slowEnv_) / (fastEnv_ + 1e-5), 0.0, 1.0)
                                  : 0.0;

        double susEnv = 0.0;
        if (slowEnv_ > fastEnv_ && slowEnv_ > 0.0005) {
            const double gate = std::clamp((slowEnv_ - 0.0005) / 0.005, 0.0, 1.0);
            susEnv = gate * std::clamp((slowEnv_ - fastEnv_) / (slowEnv_ + 1e-5), 0.0, 1.0);
        }

        const double gainDb = std::clamp(att * attEnv * 9.0 + sus * susEnv * 8.0, -12.0, 12.0);
        const double targetGain = std::pow(10.0, gainDb / 20.0);
        currentGain_ = gainSmoothCoeff_ * currentGain_ + (1.0 - gainSmoothCoeff_) * targetGain;

        left *= currentGain_;
        right *= currentGain_;
    }

private:
    double sampleRate_ = 48000.0;
    bool active_ = false;
    OnePoleSmoother attackSmoother_{};
    OnePoleSmoother sustainSmoother_{};

    double fastAtkCoeff_ = 0.98;
    double fastRelCoeff_ = 0.999;
    double slowAtkCoeff_ = 0.999;
    double slowRelCoeff_ = 0.9998;
    double gainSmoothCoeff_ = 0.96;

    double fastEnv_ = 0.0;
    double slowEnv_ = 0.0;
    double currentGain_ = 1.0;
};

} // namespace soundbrain::dsp
