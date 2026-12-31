#pragma once

#include "Biquad64.hpp"
#include "pffft.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <vector>

#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace soundbrain::dsp {

/**
 * Zero-latency uniformly partitioned real-FFT overlap-save stereo convolver using pffft.
 *
 * Layout:
 *  - Block size B = 256, FFT size N = 512, max partitions P = 32 (up to 8,192 taps).
 *  - Partition p = 0 (first 256 taps): direct time-domain FIR (NEON on arm64) with reversed kernel
 *    for sequential loads and 0.00 ms latency across any callback frame count.
 *  - Partitions p = 1..31 (taps 256..8191): pffft real-FFT overlap-save Frequency-Domain Delay Line.
 *  - Triple-buffered immutable IR slots: caller never overwrites a slot RT is reading or crossfading.
 *  - 20 ms raised-cosine crossfade on mid-stream IR swaps or clears.
 *  - Zero heap allocations and zero locks inside processStereo() / processBlock().
 */
class PartitionedConvolver {
public:
    static constexpr size_t kBlockSize = 256;
    static constexpr size_t kFftSize = 512;
    static constexpr size_t kMaxPartitions = 32;
    static constexpr size_t kMaxTaps = kBlockSize * kMaxPartitions; // 8,192 taps
    static constexpr int kNumSlots = 3;
    static constexpr double kFadeMs = 20.0;
    static constexpr int kResampleHalfTaps = 16;

    PartitionedConvolver() noexcept = default;

    ~PartitionedConvolver() {
        releasePools();
    }

    PartitionedConvolver(const PartitionedConvolver&) = delete;
    PartitionedConvolver& operator=(const PartitionedConvolver&) = delete;
    PartitionedConvolver(PartitionedConvolver&&) = delete;
    PartitionedConvolver& operator=(PartitionedConvolver&&) = delete;

    /**
     * Allocates aligned pffft pools once (safe to call again on sample-rate changes).
     * Automatically resamples any previously loaded raw IR to the new sample rate.
     */
    void prepare(double sampleRate) {
        std::lock_guard<std::mutex> lock(writerMutex_);
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        fadeStep_ = 1.0 / std::max(1.0, sampleRate_ * (kFadeMs * 0.001));

        if (!poolsAllocated_) {
            allocatePools();
        }

        // Rebuild currently stored raw IR (if any) for the new sample rate.
        if (!rawIrL_.empty()) {
            buildAndPublishLocked(rawIrL_.data(), rawIrR_.empty() ? nullptr : rawIrR_.data(),
                                  rawIrL_.size(), rawIrSampleRate_, true);
        } else {
            resetDelayLines();
        }
    }

    /**
     * Clears transient audio history/FDL buffers without discarding loaded IR spectra.
     * Safe to invoke from RT flush/bypass-settled paths (zero allocs, zero locks).
     */
    void resetStates() noexcept {
        if (!poolsAllocated_) return;
        resetDelayLines();
        rtStatesDirty_.store(false, std::memory_order_release);
    }

    /**
     * Off-thread IR load with optional windowed-sinc resampling if srcRate != sampleRate_.
     * If firR == nullptr while firL != nullptr, mirrors firL into R (mono IR).
     */
    void loadImpulseResponse(const float* firL, const float* firR, size_t len, double srcRate) {
        std::lock_guard<std::mutex> lock(writerMutex_);
        if (!poolsAllocated_) {
            allocatePools();
        }

        if (firL == nullptr || len == 0) {
            rawIrL_.clear();
            rawIrR_.clear();
            rawIrSampleRate_ = sampleRate_;
            publishEmptyLocked();
            return;
        }

        const size_t clampedLen = std::min(len, kMaxTaps);
        const double safeSrcRate = (std::isfinite(srcRate) && srcRate >= 8000.0) ? srcRate : sampleRate_;
        rawIrL_.assign(firL, firL + clampedLen);
        for (float& v : rawIrL_) {
            if (!std::isfinite(v)) v = 0.0f;
        }
        if (firR != nullptr) {
            rawIrR_.assign(firR, firR + clampedLen);
            for (float& v : rawIrR_) {
                if (!std::isfinite(v)) v = 0.0f;
            }
        } else {
            rawIrR_.clear();
        }
        rawIrSampleRate_ = safeSrcRate;

        buildAndPublishLocked(rawIrL_.data(), rawIrR_.empty() ? nullptr : rawIrR_.data(),
                              rawIrL_.size(), rawIrSampleRate_, false);
    }

    void clearImpulseResponse() {
        std::lock_guard<std::mutex> lock(writerMutex_);
        rawIrL_.clear();
        rawIrR_.clear();
        rawIrSampleRate_ = sampleRate_;
        if (poolsAllocated_) {
            publishEmptyLocked();
        }
    }

    /**
     * Returns true if any IR is active, fading, or queued for swap (RT-safe, lock-free).
     */
    bool hasIr() const noexcept {
        if (!poolsAllocated_) return false;
        const int active = rtActiveSlot_.load(std::memory_order_acquire);
        const int fadeFrom = rtFadeFromSlot_.load(std::memory_order_acquire);
        const int pending = readySlot_.load(std::memory_order_acquire);
        if (pending >= 0) return true;
        if (fadeFrom >= 0) return true;
        return slots_[active].numTaps > 0;
    }

    int32_t activeTapCount() const noexcept {
        const int active = rtActiveSlot_.load(std::memory_order_acquire);
        return slots_[active].numTaps;
    }

    /**
     * Processes one stereo sample pair in-place (zero heap allocs, zero locks, 0-sample latency).
     */
    inline void processStereo(double& left, double& right) noexcept {
        if (!poolsAllocated_) return;

        // Check for a newly published immutable IR slot.
        const int pending = readySlot_.exchange(-1, std::memory_order_acq_rel);
        if (pending >= 0) {
            const int prevActive = rtActiveSlot_.load(std::memory_order_relaxed);
            if (slots_[prevActive].numTaps == 0 && slots_[pending].numTaps == 0) {
                rtActiveSlot_.store(pending, std::memory_order_release);
                rtFadeFromSlot_.store(-1, std::memory_order_release);
                fadePhase_ = 1.0;
            } else {
                if (slots_[prevActive].numTaps == 0 && rtFadeFromSlot_.load(std::memory_order_relaxed) < 0) {
                    resetDelayLines();
                }
                rtFadeFromSlot_.store(prevActive, std::memory_order_release);
                rtActiveSlot_.store(pending, std::memory_order_release);
                fadePhase_ = 0.0;
            }
        }

        const int activeIdx = rtActiveSlot_.load(std::memory_order_relaxed);
        const int fadeIdx = rtFadeFromSlot_.load(std::memory_order_relaxed);
        const IrSlot& active = slots_[activeIdx];

        if (active.numTaps == 0 && fadeIdx < 0) {
            if (rtStatesDirty_.load(std::memory_order_relaxed)) {
                resetDelayLines();
                rtStatesDirty_.store(false, std::memory_order_release);
            }
            return;
        }

        rtStatesDirty_.store(true, std::memory_order_relaxed);

        const float xL = static_cast<float>(left);
        const float xR = static_cast<float>(right);

        histL_[kBlockSize + blockPos_] = xL;
        histR_[kBlockSize + blockPos_] = xR;

        // Compute active slot sample (0-latency direct head p=0 + precomputed FDL tail p>=1).
        float outActiveL = xL;
        float outActiveR = xR;
        if (active.numTaps > 0) {
            outActiveL = dotHead(active.h0RevL, histL_ + blockPos_ + 1) + tailActiveL_[blockPos_];
            outActiveR = dotHead(active.h0RevR, histR_ + blockPos_ + 1) + tailActiveR_[blockPos_];
        }

        if (fadeIdx >= 0) {
            const IrSlot& oldSlot = slots_[fadeIdx];
            float outOldL = xL;
            float outOldR = xR;
            if (oldSlot.numTaps > 0) {
                outOldL = dotHead(oldSlot.h0RevL, histL_ + blockPos_ + 1) + tailFadeL_[blockPos_];
                outOldR = dotHead(oldSlot.h0RevR, histR_ + blockPos_ + 1) + tailFadeR_[blockPos_];
            }

            fadePhase_ = std::min(1.0, fadePhase_ + fadeStep_);
            const float mix = static_cast<float>(
                (fadePhase_ >= 1.0) ? 1.0 : (0.5 - 0.5 * std::cos(kPi * fadePhase_))
            );
            left = static_cast<double>(outOldL + (outActiveL - outOldL) * mix);
            right = static_cast<double>(outOldR + (outActiveR - outOldR) * mix);

            if (fadePhase_ >= 1.0) {
                rtFadeFromSlot_.store(-1, std::memory_order_release);
            }
        } else {
            left = static_cast<double>(outActiveL);
            right = static_cast<double>(outActiveR);
        }

        ++blockPos_;
        if (blockPos_ == kBlockSize) {
            advanceBlock();
        }
    }

    /**
     * Convenience block wrapper for double stereo planes (zero allocs, zero locks).
     */
    void processBlock(double* left, double* right, size_t frames) noexcept {
        if (!hasIr()) return;
        for (size_t i = 0; i < frames; ++i) {
            processStereo(left[i], right[i]);
        }
    }

private:
    struct IrSlot {
        int32_t numTaps = 0;
        int32_t numPartitions = 0;
        bool monoMirrored = true;
        float* h0RevL = nullptr;
        float* h0RevR = nullptr;
        float* spectraL = nullptr; // kMaxPartitions * kFftSize floats (partitions 1..P-1 used)
        float* spectraR = nullptr;
    };

    static inline float* allocFloats(size_t count) noexcept {
        void* ptr = pffft_aligned_malloc(count * sizeof(float));
        if (ptr) {
            std::memset(ptr, 0, count * sizeof(float));
        }
        return static_cast<float*>(ptr);
    }

    void allocatePools() noexcept {
        fftSetup_ = pffft_new_setup(static_cast<int>(kFftSize), PFFFT_REAL);
        rtWork_ = allocFloats(kFftSize);
        offWork_ = allocFloats(kFftSize);
        offPad_ = allocFloats(kFftSize);
        accumL_ = allocFloats(kFftSize);
        accumR_ = allocFloats(kFftSize);
        timeOut_ = allocFloats(kFftSize);

        histL_ = allocFloats(kFftSize);
        histR_ = allocFloats(kFftSize);
        fdlL_ = allocFloats(kMaxPartitions * kFftSize);
        fdlR_ = allocFloats(kMaxPartitions * kFftSize);

        tailActiveL_ = allocFloats(kBlockSize);
        tailActiveR_ = allocFloats(kBlockSize);
        tailFadeL_ = allocFloats(kBlockSize);
        tailFadeR_ = allocFloats(kBlockSize);

        for (auto& s : slots_) {
            s.numTaps = 0;
            s.numPartitions = 0;
            s.monoMirrored = true;
            s.h0RevL = allocFloats(kBlockSize);
            s.h0RevR = allocFloats(kBlockSize);
            s.spectraL = allocFloats(kMaxPartitions * kFftSize);
            s.spectraR = allocFloats(kMaxPartitions * kFftSize);
        }

        poolsAllocated_ = (fftSetup_ != nullptr && rtWork_ != nullptr && offWork_ != nullptr &&
                           offPad_ != nullptr && accumL_ != nullptr && accumR_ != nullptr &&
                           timeOut_ != nullptr && histL_ != nullptr && histR_ != nullptr &&
                           fdlL_ != nullptr && fdlR_ != nullptr &&
                           tailActiveL_ != nullptr && tailActiveR_ != nullptr &&
                           tailFadeL_ != nullptr && tailFadeR_ != nullptr);
    }

    void releasePools() noexcept {
        for (auto& s : slots_) {
            pffft_aligned_free(s.h0RevL); s.h0RevL = nullptr;
            pffft_aligned_free(s.h0RevR); s.h0RevR = nullptr;
            pffft_aligned_free(s.spectraL); s.spectraL = nullptr;
            pffft_aligned_free(s.spectraR); s.spectraR = nullptr;
        }
        pffft_aligned_free(tailActiveL_); tailActiveL_ = nullptr;
        pffft_aligned_free(tailActiveR_); tailActiveR_ = nullptr;
        pffft_aligned_free(tailFadeL_); tailFadeL_ = nullptr;
        pffft_aligned_free(tailFadeR_); tailFadeR_ = nullptr;
        pffft_aligned_free(fdlL_); fdlL_ = nullptr;
        pffft_aligned_free(fdlR_); fdlR_ = nullptr;
        pffft_aligned_free(histL_); histL_ = nullptr;
        pffft_aligned_free(histR_); histR_ = nullptr;
        pffft_aligned_free(timeOut_); timeOut_ = nullptr;
        pffft_aligned_free(accumL_); accumL_ = nullptr;
        pffft_aligned_free(accumR_); accumR_ = nullptr;
        pffft_aligned_free(offPad_); offPad_ = nullptr;
        pffft_aligned_free(offWork_); offWork_ = nullptr;
        pffft_aligned_free(rtWork_); rtWork_ = nullptr;
        if (fftSetup_) {
            pffft_destroy_setup(fftSetup_);
            fftSetup_ = nullptr;
        }
        poolsAllocated_ = false;
    }

    void resetDelayLines() noexcept {
        if (histL_) std::memset(histL_, 0, kFftSize * sizeof(float));
        if (histR_) std::memset(histR_, 0, kFftSize * sizeof(float));
        if (fdlL_) std::memset(fdlL_, 0, kMaxPartitions * kFftSize * sizeof(float));
        if (fdlR_) std::memset(fdlR_, 0, kMaxPartitions * kFftSize * sizeof(float));
        if (tailActiveL_) std::memset(tailActiveL_, 0, kBlockSize * sizeof(float));
        if (tailActiveR_) std::memset(tailActiveR_, 0, kBlockSize * sizeof(float));
        if (tailFadeL_) std::memset(tailFadeL_, 0, kBlockSize * sizeof(float));
        if (tailFadeR_) std::memset(tailFadeR_, 0, kBlockSize * sizeof(float));
        blockPos_ = 0;
        fdlHead_ = 0;
    }

    static inline float dotHead(const float* hRev, const float* x) noexcept {
#if defined(__ARM_NEON) && defined(__aarch64__)
        float32x4_t acc0 = vdupq_n_f32(0.0f);
        float32x4_t acc1 = vdupq_n_f32(0.0f);
        for (size_t j = 0; j < kBlockSize; j += 8) {
            acc0 = vfmaq_f32(acc0, vld1q_f32(hRev + j), vld1q_f32(x + j));
            acc1 = vfmaq_f32(acc1, vld1q_f32(hRev + j + 4), vld1q_f32(x + j + 4));
        }
        return vaddvq_f32(vaddq_f32(acc0, acc1));
#else
        float sum = 0.0f;
        for (size_t j = 0; j < kBlockSize; ++j) {
            sum += hRev[j] * x[j];
        }
        return sum;
#endif
    }

    inline void computeTailForSlot(const IrSlot& slot, float* outTailL, float* outTailR) noexcept {
        if (slot.numPartitions <= 1) {
            std::memset(outTailL, 0, kBlockSize * sizeof(float));
            std::memset(outTailR, 0, kBlockSize * sizeof(float));
            return;
        }

        constexpr float invFftSize = 1.0f / static_cast<float>(kFftSize);
        std::memset(accumL_, 0, kFftSize * sizeof(float));
        std::memset(accumR_, 0, kFftSize * sizeof(float));

        const int32_t parts = slot.numPartitions;
        for (int32_t p = 1; p < parts; ++p) {
            // fdlHead_ holds the block that just completed (k); for next block (k+1),
            // partition p=1 multiplies X_k, partition p=2 multiplies X_{k-1}, etc.
            const size_t fdlIdx = (fdlHead_ + kMaxPartitions + 1U - static_cast<size_t>(p)) % kMaxPartitions;
            const float* xSpecL = fdlL_ + fdlIdx * kFftSize;
            const float* xSpecR = fdlR_ + fdlIdx * kFftSize;
            const float* hSpecL = slot.spectraL + static_cast<size_t>(p) * kFftSize;
            const float* hSpecR = slot.monoMirrored ? hSpecL : (slot.spectraR + static_cast<size_t>(p) * kFftSize);

            pffft_zconvolve_accumulate(fftSetup_, xSpecL, hSpecL, accumL_, invFftSize);
            pffft_zconvolve_accumulate(fftSetup_, xSpecR, hSpecR, accumR_, invFftSize);
        }

        pffft_transform(fftSetup_, accumL_, timeOut_, rtWork_, PFFFT_BACKWARD);
        std::memcpy(outTailL, timeOut_ + kBlockSize, kBlockSize * sizeof(float));

        pffft_transform(fftSetup_, accumR_, timeOut_, rtWork_, PFFFT_BACKWARD);
        std::memcpy(outTailR, timeOut_ + kBlockSize, kBlockSize * sizeof(float));
    }

    inline void advanceBlock() noexcept {
        const int activeIdx = rtActiveSlot_.load(std::memory_order_relaxed);
        const int fadeIdx = rtFadeFromSlot_.load(std::memory_order_relaxed);
        const bool needFdl = (slots_[activeIdx].numPartitions > 1) ||
                             (fadeIdx >= 0 && slots_[fadeIdx].numPartitions > 1);

        if (needFdl) {
            pffft_transform(fftSetup_, histL_, fdlL_ + fdlHead_ * kFftSize, rtWork_, PFFFT_FORWARD);
            pffft_transform(fftSetup_, histR_, fdlR_ + fdlHead_ * kFftSize, rtWork_, PFFFT_FORWARD);

            computeTailForSlot(slots_[activeIdx], tailActiveL_, tailActiveR_);
            if (fadeIdx >= 0) {
                computeTailForSlot(slots_[fadeIdx], tailFadeL_, tailFadeR_);
            }
            fdlHead_ = (fdlHead_ + 1U) % kMaxPartitions;
        } else {
            std::memset(tailActiveL_, 0, kBlockSize * sizeof(float));
            std::memset(tailActiveR_, 0, kBlockSize * sizeof(float));
            if (fadeIdx >= 0) {
                std::memset(tailFadeL_, 0, kBlockSize * sizeof(float));
                std::memset(tailFadeR_, 0, kBlockSize * sizeof(float));
            }
        }

        // Shift second half [kBlockSize..kFftSize-1] into overlap history [0..kBlockSize-1].
        std::memcpy(histL_, histL_ + kBlockSize, kBlockSize * sizeof(float));
        std::memcpy(histR_, histR_ + kBlockSize, kBlockSize * sizeof(float));
        blockPos_ = 0;
    }

    static double besselI0(double x) noexcept {
        double sum = 1.0;
        double term = 1.0;
        const double xHalfSq = 0.25 * x * x;
        for (int k = 1; k <= 24; ++k) {
            term *= xHalfSq / static_cast<double>(k * k);
            sum += term;
            if (term < 1e-13 * sum) break;
        }
        return sum;
    }

    static std::vector<float> resampleIrSinc(
        const float* src, size_t srcLen, double srcRate, double dstRate
    ) {
        if (srcLen == 0) return {};
        if (std::fabs(srcRate - dstRate) < 1.0) {
            return std::vector<float>(src, src + std::min(srcLen, kMaxTaps));
        }

        const double ratio = srcRate / dstRate; // input step per output sample
        const double fc = 0.94 * std::min(1.0, dstRate / srcRate);
        const double ampScale = ratio * fc;
        constexpr double beta = 6.0;
        const double invI0Beta = 1.0 / besselI0(beta);
        const int half = 12;
        const double support = static_cast<double>(half) / std::min(1.0, dstRate / srcRate);
        const int iSupport = static_cast<int>(std::ceil(support));
        // Symmetric pre-shift prevents truncating the negative half of the sinc lobe at tap 0
        // (essential for minimum-phase IRs whose main peak sits right at n = 0).
        const double preShiftIn = support;
        const size_t dstLen = std::clamp<size_t>(
            static_cast<size_t>(std::ceil((static_cast<double>(srcLen) + 2.0 * preShiftIn) / ratio)),
            1, kMaxTaps
        );
        std::vector<float> out(dstLen, 0.0f);

        for (size_t m = 0; m < dstLen; ++m) {
            const double tIn = static_cast<double>(m) * ratio - preShiftIn;
            const int center = static_cast<int>(std::floor(tIn));
            const int nStart = std::max(0, center - iSupport);
            const int nEnd = std::min(static_cast<int>(srcLen) - 1, center + iSupport);
            double acc = 0.0;
            for (int n = nStart; n <= nEnd; ++n) {
                const double dx = tIn - static_cast<double>(n);
                if (std::fabs(dx) > support) continue;
                const double xNorm = dx / support;
                const double w = besselI0(beta * std::sqrt(std::max(0.0, 1.0 - xNorm * xNorm))) * invI0Beta;
                const double arg = kPi * fc * dx;
                const double sinc = (std::fabs(arg) < 1e-12) ? 1.0 : (std::sin(arg) / arg);
                acc += static_cast<double>(src[n]) * sinc * w;
            }
            out[m] = static_cast<float>(acc * ampScale);
        }
        return out;
    }

    int acquireFreeSlotLocked() noexcept {
        // Reclaim a superseded pending slot first if RT hasn't grabbed it yet.
        const int reclaimed = readySlot_.exchange(-1, std::memory_order_acq_rel);
        if (reclaimed >= 0) {
            return reclaimed;
        }
        const int active = rtActiveSlot_.load(std::memory_order_acquire);
        const int fade = rtFadeFromSlot_.load(std::memory_order_acquire);
        for (int s = 0; s < kNumSlots; ++s) {
            if (s != active && s != fade) return s;
        }
        return 0; // Unreachable with kNumSlots == 3 and readySlot_ == -1.
    }

    void publishEmptyLocked() noexcept {
        const int target = acquireFreeSlotLocked();
        IrSlot& slot = slots_[target];
        slot.numTaps = 0;
        slot.numPartitions = 0;
        slot.monoMirrored = true;
        std::memset(slot.h0RevL, 0, kBlockSize * sizeof(float));
        std::memset(slot.h0RevR, 0, kBlockSize * sizeof(float));
        readySlot_.store(target, std::memory_order_release);
    }

    void populateChannelSlot(const std::vector<float>& ir, float* h0Rev, float* spectra) noexcept {
        std::memset(h0Rev, 0, kBlockSize * sizeof(float));
        const size_t headCount = std::min(ir.size(), kBlockSize);
        for (size_t r = 0; r < headCount; ++r) {
            // Reversed kernel enables sequential NEON loads in dotHead().
            h0Rev[kBlockSize - 1U - r] = ir[r];
        }

        const int32_t parts = static_cast<int32_t>((ir.size() + kBlockSize - 1U) / kBlockSize);
        for (int32_t p = 1; p < parts; ++p) {
            const size_t srcOff = static_cast<size_t>(p) * kBlockSize;
            const size_t copyCount = std::min(kBlockSize, ir.size() - srcOff);
            std::memset(offPad_, 0, kFftSize * sizeof(float));
            std::memcpy(offPad_, ir.data() + srcOff, copyCount * sizeof(float));
            pffft_transform(fftSetup_, offPad_, spectra + static_cast<size_t>(p) * kFftSize,
                            offWork_, PFFFT_FORWARD);
        }
    }

    void buildAndPublishLocked(const float* srcL, const float* srcR, size_t srcLen,
                               double srcRate, bool snapDirect) {
        const std::vector<float> irL = resampleIrSinc(srcL, srcLen, srcRate, sampleRate_);
        const bool mono = (srcR == nullptr);
        std::vector<float> irR;
        if (!mono) {
            irR = resampleIrSinc(srcR, srcLen, srcRate, sampleRate_);
        }

        const size_t finalLen = std::min(mono ? irL.size() : std::max(irL.size(), irR.size()), kMaxTaps);
        if (finalLen == 0) {
            publishEmptyLocked();
            return;
        }

        const int target = acquireFreeSlotLocked();
        IrSlot& slot = slots_[target];
        slot.numTaps = static_cast<int32_t>(finalLen);
        slot.numPartitions = static_cast<int32_t>((finalLen + kBlockSize - 1U) / kBlockSize);
        slot.monoMirrored = mono;

        populateChannelSlot(irL, slot.h0RevL, slot.spectraL);
        if (mono) {
            std::memcpy(slot.h0RevR, slot.h0RevL, kBlockSize * sizeof(float));
        } else {
            populateChannelSlot(irR, slot.h0RevR, slot.spectraR);
        }

        if (snapDirect) {
            // Only invoked from prepare() lifecycle thread while stream is stopped/reconfiguring.
            resetDelayLines();
            rtActiveSlot_.store(target, std::memory_order_release);
            rtFadeFromSlot_.store(-1, std::memory_order_release);
            readySlot_.store(-1, std::memory_order_release);
            fadePhase_ = 1.0;
        } else {
            readySlot_.store(target, std::memory_order_release);
        }
    }

    std::mutex writerMutex_{}; // Strictly off-thread (load/clear/prepare), never touched on RT path.
    std::vector<float> rawIrL_{};
    std::vector<float> rawIrR_{};
    double rawIrSampleRate_ = 48000.0;

    bool poolsAllocated_ = false;
    double sampleRate_ = 48000.0;
    double fadeStep_ = 1.0 / 960.0;
    double fadePhase_ = 1.0;

    PFFFT_Setup* fftSetup_ = nullptr;
    float* rtWork_ = nullptr;
    float* offWork_ = nullptr;
    float* offPad_ = nullptr;
    float* accumL_ = nullptr;
    float* accumR_ = nullptr;
    float* timeOut_ = nullptr;

    float* histL_ = nullptr;
    float* histR_ = nullptr;
    float* fdlL_ = nullptr;
    float* fdlR_ = nullptr;

    float* tailActiveL_ = nullptr;
    float* tailActiveR_ = nullptr;
    float* tailFadeL_ = nullptr;
    float* tailFadeR_ = nullptr;

    size_t blockPos_ = 0;
    size_t fdlHead_ = 0;

    std::array<IrSlot, kNumSlots> slots_{};
    alignas(64) std::atomic<int> rtActiveSlot_{0};
    alignas(64) std::atomic<int> rtFadeFromSlot_{-1};
    alignas(64) std::atomic<int> readySlot_{-1};
    alignas(64) std::atomic<bool> rtStatesDirty_{false};
};

} // namespace soundbrain::dsp
