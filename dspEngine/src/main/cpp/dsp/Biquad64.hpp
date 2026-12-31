#pragma once

#include <algorithm>
#include <cmath>

namespace soundbrain::dsp {

constexpr double kPi = 3.1415926535897932384626433832795;

/**
 * 64-bit double-precision Transposed Direct Form II (DF2T) stereo biquad.
 * Denormal-safe and zero-allocation; ideal for low-frequency filters with zero quantization drift.
 */
class Biquad64 {
public:
    enum class Type {
        LowShelf,
        HighShelf,
        Peaking,
        HighPass,
        LowPass,
        AllPass,
    };

    void reset() noexcept {
        z1L_ = z2L_ = z1R_ = z2R_ = 0.0;
    }

    void setIdentity() noexcept {
        b0_ = 1.0; b1_ = 0.0; b2_ = 0.0;
        a1_ = 0.0; a2_ = 0.0;
    }

    void configure(Type type, double sampleRate, double freqHz, double q, double gainDb) noexcept {
        const double sr = std::max(8000.0, sampleRate);
        const double fc = std::clamp(freqHz, 10.0, sr * 0.48);
        const double safeQ = std::clamp(q, 0.1, 20.0);

        if ((type == Type::LowShelf || type == Type::HighShelf || type == Type::Peaking) &&
            std::fabs(gainDb) < 1e-4) {
            setIdentity();
            return;
        }

        const double w0 = 2.0 * kPi * fc / sr;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double A = std::pow(10.0, gainDb / 40.0);
        const double alpha = sinW0 / (2.0 * safeQ);

        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a0 = 1.0, a1 = 0.0, a2 = 0.0;

        switch (type) {
            case Type::LowShelf: {
                const double sqrtA2Alpha = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) - (A - 1.0) * cosW0 + sqrtA2Alpha);
                b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) - (A - 1.0) * cosW0 - sqrtA2Alpha);
                a0 = (A + 1.0) + (A - 1.0) * cosW0 + sqrtA2Alpha;
                a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW0);
                a2 = (A + 1.0) + (A - 1.0) * cosW0 - sqrtA2Alpha;
                break;
            }
            case Type::HighShelf: {
                const double sqrtA2Alpha = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + sqrtA2Alpha);
                b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - sqrtA2Alpha);
                a0 = (A + 1.0) - (A - 1.0) * cosW0 + sqrtA2Alpha;
                a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
                a2 = (A + 1.0) - (A - 1.0) * cosW0 - sqrtA2Alpha;
                break;
            }
            case Type::Peaking: {
                b0 = 1.0 + alpha * A;
                b1 = -2.0 * cosW0;
                b2 = 1.0 - alpha * A;
                a0 = 1.0 + alpha / A;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha / A;
                break;
            }
            case Type::HighPass: {
                b0 = (1.0 + cosW0) * 0.5;
                b1 = -(1.0 + cosW0);
                b2 = (1.0 + cosW0) * 0.5;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
            case Type::LowPass: {
                b0 = (1.0 - cosW0) * 0.5;
                b1 = 1.0 - cosW0;
                b2 = (1.0 - cosW0) * 0.5;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
            case Type::AllPass: {
                b0 = 1.0 - alpha;
                b1 = -2.0 * cosW0;
                b2 = 1.0 + alpha;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
        }

        const double invA0 = 1.0 / a0;
        b0_ = b0 * invA0;
        b1_ = b1 * invA0;
        b2_ = b2 * invA0;
        a1_ = a1 * invA0;
        a2_ = a2 * invA0;
    }

    inline void processStereo(double& left, double& right) noexcept {
        const double outL = b0_ * left + z1L_;
        z1L_ = b1_ * left - a1_ * outL + z2L_;
        z2L_ = b2_ * left - a2_ * outL;

        const double outR = b0_ * right + z1R_;
        z1R_ = b1_ * right - a1_ * outR + z2R_;
        z2R_ = b2_ * right - a2_ * outR;

        // Kill subnormal tails without branching on normal audio ranges.
        if (std::fabs(z1L_) < 1e-24) z1L_ = 0.0;
        if (std::fabs(z2L_) < 1e-24) z2L_ = 0.0;
        if (std::fabs(z1R_) < 1e-24) z1R_ = 0.0;
        if (std::fabs(z2R_) < 1e-24) z2R_ = 0.0;

        left = outL;
        right = outR;
    }

    inline double processMonoLeft(double x) noexcept {
        const double out = b0_ * x + z1L_;
        z1L_ = b1_ * x - a1_ * out + z2L_;
        z2L_ = b2_ * x - a2_ * out;
        if (std::fabs(z1L_) < 1e-24) z1L_ = 0.0;
        if (std::fabs(z2L_) < 1e-24) z2L_ = 0.0;
        return out;
    }

    void setRawCoefficients(double b0, double b1, double b2, double a1, double a2) noexcept {
        b0_ = b0; b1_ = b1; b2_ = b2;
        a1_ = a1; a2_ = a2;
    }

private:
    double b0_ = 1.0, b1_ = 0.0, b2_ = 0.0;
    double a1_ = 0.0, a2_ = 0.0;
    double z1L_ = 0.0, z2L_ = 0.0;
    double z1R_ = 0.0, z2R_ = 0.0;
};

} // namespace soundbrain::dsp
