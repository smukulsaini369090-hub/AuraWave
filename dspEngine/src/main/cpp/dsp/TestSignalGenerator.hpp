#pragma once

#include "DspParams.hpp"
#include <array>
#include <cmath>
#include <cstdint>

namespace soundbrain::dsp {

/**
 * Built-in zero-allocation C++ test signal generator for instant hardware verification:
 * - 1 kHz pure sine wave
 * - Voss-McCartney pink noise (deterministic xorshift64 PRNG)
 * - 30-200 Hz continuous 4-second logarithmic bass sweep (exposes cabinet rattle & F3 roll-off)
 */
class TestSignalGenerator {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        sweepDurationFrames_ = sampleRate_ * 4.0;
        reset();
    }

    void reset() noexcept {
        sinePhase_ = 0.0;
        sweepFrame_ = 0.0;
        rngState_ = 0x9E3779B97F4A7C15ULL;
        pinkRows_.fill(0.0);
        pinkRunningSum_ = 0.0;
        pinkCounter_ = 0;
    }

    inline double nextSample(TestSignalMode mode, double gainLinear) noexcept {
        constexpr double twoPi = 6.283185307179586476925286766559;
        double s = 0.0;
        switch (mode) {
            case TestSignalMode::Sine1kHz: {
                s = std::sin(sinePhase_);
                sinePhase_ += twoPi * 1000.0 / sampleRate_;
                if (sinePhase_ >= twoPi) sinePhase_ -= twoPi;
                break;
            }
            case TestSignalMode::PinkNoise: {
                s = nextPink() * 0.25; // Keep pink crest comfortable around -12 dBFS RMS
                break;
            }
            case TestSignalMode::BassSweep30To200: {
                constexpr double f0 = 30.0;
                constexpr double f1 = 200.0;
                const double t = sweepFrame_ / sweepDurationFrames_;
                const double k = std::log(f1 / f0);
                const double phase = twoPi * f0 * (sweepDurationFrames_ / sampleRate_) *
                                     ((std::exp(k * t) - 1.0) / k);
                // Short 25 ms fade-in/out window prevents clicks when sweep loops.
                double env = 1.0;
                if (t < 0.01) env = t / 0.01;
                else if (t > 0.99) env = (1.0 - t) / 0.01;
                s = std::sin(phase) * env;
                sweepFrame_ += 1.0;
                if (sweepFrame_ >= sweepDurationFrames_) sweepFrame_ = 0.0;
                break;
            }
            case TestSignalMode::Off:
            default:
                return 0.0;
        }
        return s * gainLinear;
    }

private:
    inline double nextWhite() noexcept {
        uint64_t x = rngState_;
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        rngState_ = x;
        return static_cast<double>(static_cast<int64_t>(x >> 11)) * (1.0 / 9007199254740992.0) * 2.0 - 1.0;
    }

    inline double nextPink() noexcept {
        const uint32_t c = ++pinkCounter_;
        if (c != 0) {
            const int tz = __builtin_ctz(c) & 7;
            pinkRunningSum_ -= pinkRows_[tz];
            const double newVal = nextWhite();
            pinkRows_[tz] = newVal;
            pinkRunningSum_ += newVal;
        }
        const double white = nextWhite();
        return (pinkRunningSum_ + white) * (1.0 / 9.0);
    }

    double sampleRate_ = 48000.0;
    double sinePhase_ = 0.0;
    double sweepFrame_ = 0.0;
    double sweepDurationFrames_ = 192000.0;
    uint64_t rngState_ = 0x9E3779B97F4A7C15ULL;
    std::array<double, 8> pinkRows_{};
    double pinkRunningSum_ = 0.0;
    uint32_t pinkCounter_ = 0;
};

} // namespace soundbrain::dsp
