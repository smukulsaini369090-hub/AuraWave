#pragma once

#include "Biquad64.hpp"
#include <array>
#include <cmath>
#include <cstddef>

namespace soundbrain::dsp {

/**
 * Sample-rate-independent ITU-R BS.1770-4 K-weighted loudness meter (64-bit double internal).
 * Computes momentary (400 ms) and short-term (3.0 s) loudness with zero heap allocations.
 */
class KWeightedLufs {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;

        // Exact analytical ITU-R BS.1770-4 bilinear transform coefficients for any sample rate.
        // Stage 1: Acoustic head high-shelf filter (+4 dB @ ~1681.97 Hz, Q = 0.707175).
        {
            constexpr double f0 = 1681.974450955533;
            constexpr double G = 3.999843853973347;
            constexpr double Q = 0.7071752369554196;
            const double K = std::tan(kPi * f0 / sampleRate_);
            const double Vh = std::pow(10.0, G / 20.0);
            const double Vb = std::pow(Vh, 0.4996667741545416);
            const double a0 = 1.0 + K / Q + K * K;
            stage1_.setRawCoefficients(
                (Vh + Vb * K / Q + K * K) / a0,
                2.0 * (K * K - Vh) / a0,
                (Vh - Vb * K / Q + K * K) / a0,
                2.0 * (K * K - 1.0) / a0,
                (1.0 - K / Q + K * K) / a0
            );
        }

        // Stage 2: RLB high-pass weighting filter (~38.135 Hz, Q = 0.500327).
        {
            constexpr double f0 = 38.13547087602444;
            constexpr double Q = 0.5003270373238773;
            const double K = std::tan(kPi * f0 / sampleRate_);
            const double a0 = 1.0 + K / Q + K * K;
            stage2_.setRawCoefficients(
                1.0 / a0,
                -2.0 / a0,
                1.0 / a0,
                2.0 * (K * K - 1.0) / a0,
                (1.0 - K / Q + K * K) / a0
            );
        }

        blockFrames_ = static_cast<size_t>(std::max(1.0, std::round(sampleRate_ * 0.100))); // 100 ms blocks
        reset();
    }

    void reset() noexcept {
        stage1_.reset();
        stage2_.reset();
        blocks_.fill(0.0);
        blockIdx_ = 0;
        blockCount_ = 0;
        accumFrames_ = 0;
        accumEnergy_ = 0.0;
        momentaryLufs_ = -70.0;
        shortTermLufs_ = -70.0;
    }

    inline void processStereo(double left, double right) noexcept {
        double kl = left;
        double kr = right;
        stage1_.processStereo(kl, kr);
        stage2_.processStereo(kl, kr);
        accumEnergy_ += kl * kl + kr * kr;
        ++accumFrames_;

        if (accumFrames_ >= blockFrames_) {
            const double meanSq = accumEnergy_ / static_cast<double>(accumFrames_);
            accumEnergy_ = 0.0;
            accumFrames_ = 0;

            blocks_[blockIdx_] = meanSq;
            blockIdx_ = (blockIdx_ + 1) % kShortTermBlocks;
            if (blockCount_ < kShortTermBlocks) ++blockCount_;

            const size_t momCount = std::min(blockCount_, kMomentaryBlocks);
            double momSum = 0.0;
            for (size_t i = 0; i < momCount; ++i) {
                const size_t idx = (blockIdx_ + kShortTermBlocks - 1 - i) % kShortTermBlocks;
                momSum += blocks_[idx];
            }
            const double momMean = momSum / static_cast<double>(momCount);
            momentaryLufs_ = energyToLufs(momMean);

            double stSum = 0.0;
            for (size_t i = 0; i < blockCount_; ++i) {
                stSum += blocks_[i];
            }
            const double stMean = stSum / static_cast<double>(blockCount_);
            shortTermLufs_ = energyToLufs(stMean);
        }
    }

    double momentaryLufs() const noexcept { return momentaryLufs_; }
    double shortTermLufs() const noexcept { return shortTermLufs_; }

private:
    static constexpr size_t kMomentaryBlocks = 4;   // 4 x 100 ms = 400 ms
    static constexpr size_t kShortTermBlocks = 30;  // 30 x 100 ms = 3.0 s

    static inline double energyToLufs(double meanSqSum) noexcept {
        if (meanSqSum <= 1e-12) return -70.0;
        return std::max(-70.0, -0.691 + 10.0 * std::log10(meanSqSum));
    }

    double sampleRate_ = 48000.0;
    Biquad64 stage1_{};
    Biquad64 stage2_{};
    std::array<double, kShortTermBlocks> blocks_{};
    size_t blockIdx_ = 0;
    size_t blockCount_ = 0;
    size_t blockFrames_ = 4800;
    size_t accumFrames_ = 0;
    double accumEnergy_ = 0.0;
    double momentaryLufs_ = -70.0;
    double shortTermLufs_ = -70.0;
};

} // namespace soundbrain::dsp
