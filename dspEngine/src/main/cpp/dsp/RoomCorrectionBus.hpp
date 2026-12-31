#pragma once

#include "Biquad64.hpp"
#include "PartitionedConvolver.hpp"
#include "RoomFirSolver.hpp"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>

namespace soundbrain::dsp {

/**
 * Hybrid Room & AutoEQ Correction Bus (C++20, zero RT allocs, zero RT locks):
 *  - Stage A: up to 24 64-bit DF2T Biquad64 bands (0=PK, 1=LS, 2=HS) + preamp [-18, 0] dB.
 *  - Stage B: PartitionedConvolver (pffft, up to 8,192 taps, 0-sample latency).
 *  - Triple-buffered immutable parameter slot handoff (off-thread writer never touches RT slot).
 *  - 20 ms raised-cosine crossfade on enabled toggle, profile swap, or mode gating.
 *  - Automatically recomputes all biquads and resamples stored raw IR on prepare(newSampleRate).
 */
class RoomCorrectionBus {
public:
    static constexpr size_t kMaxBands = 24;
    static constexpr int kNumSlots = 3;
    static constexpr double kFadeMs = 20.0;
    static constexpr float kMinPreampDb = -18.0f;
    static constexpr float kMaxPreampDb = 0.0f;

    void prepare(double sampleRate) {
        std::lock_guard<std::mutex> lock(writerMutex_);
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        fadeStep_ = 1.0 / std::max(1.0, sampleRate_ * (kFadeMs * 0.001));
        convolver_.prepare(sampleRate_);

        // Recompute all Stage A biquads for the new sample rate from stored raw config.
        ConfigSlot slot{};
        buildSlotLocked(rawConfig_, slot);
        rtActiveBank_.applyConfig(slot, true);
        rtFadeBank_.resetStates();
        eqFadePhase_ = 1.0;
        eqFadeActive_ = false;
        rtPendingDisable_ = false;
        modePhase_ = 0.0;
        modeMix_ = 0.0;
        readySlot_.store(-1, std::memory_order_release);
        rtActiveSlotIdx_.store(0, std::memory_order_release);
        slots_[0] = slot;
        rtStatesClean_.store(true, std::memory_order_release);
    }

    void resetStates() noexcept {
        rtActiveBank_.resetStates();
        rtFadeBank_.resetStates();
        convolver_.resetStates();
        eqFadePhase_ = 1.0;
        eqFadeActive_ = false;
        rtStatesClean_.store(true, std::memory_order_release);
    }

    /**
     * Off-thread update from JNI / solver / tests. Validates & clamps all inputs safely.
     */
    void setCorrection(
        bool enabled,
        float preampDb,
        const int32_t* bandTypes,
        const float* bandFreqs,
        const float* bandGains,
        const float* bandQs,
        int32_t bandCount,
        const float* firL,
        const float* firR,
        int32_t firLength,
        int32_t firSampleRate
    ) {
        std::lock_guard<std::mutex> lock(writerMutex_);
        StoredConfig next{};
        next.enabled = enabled;
        next.preampDb = std::clamp(std::isfinite(preampDb) ? preampDb : 0.0f, kMinPreampDb, kMaxPreampDb);

        const int32_t safeBands = (bandTypes && bandFreqs && bandGains && bandQs)
                                      ? std::clamp<int32_t>(bandCount, 0, static_cast<int32_t>(kMaxBands))
                                      : 0;
        next.bandCount = safeBands;
        for (int32_t i = 0; i < safeBands; ++i) {
            const int32_t t = std::clamp<int32_t>(bandTypes[i], 0, 2);
            const float fc = std::isfinite(bandFreqs[i]) ? std::clamp(bandFreqs[i], 20.0f, 24000.0f) : 1000.0f;
            const float g = std::isfinite(bandGains[i]) ? std::clamp(bandGains[i], -18.0f, 18.0f) : 0.0f;
            const float q = std::isfinite(bandQs[i]) ? std::clamp(bandQs[i], 0.1f, 20.0f) : 1.0f;
            next.bands[static_cast<size_t>(i)] = RoomEqBand{t, fc, g, q};
        }

        const int32_t safeFirLen = (firL && firLength > 0)
                                       ? std::clamp<int32_t>(firLength, 0, static_cast<int32_t>(PartitionedConvolver::kMaxTaps))
                                       : 0;
        const double safeFirRate = (firSampleRate >= 8000 && firSampleRate <= 192000)
                                       ? static_cast<double>(firSampleRate)
                                       : sampleRate_;
        if (safeFirLen > 0) {
            next.firL.assign(firL, firL + safeFirLen);
            if (firR != nullptr) {
                next.firR.assign(firR, firR + safeFirLen);
            }
            next.firSampleRate = safeFirRate;
        }
        next.hasFir = (safeFirLen > 0);
        rawConfig_ = next;

        if (next.enabled) {
            convolver_.loadImpulseResponse(
                next.hasFir ? next.firL.data() : nullptr,
                (next.hasFir && !next.firR.empty()) ? next.firR.data() : nullptr,
                next.hasFir ? next.firL.size() : 0,
                next.firSampleRate
            );
            firSynced_ = true;
        } else {
            firSynced_ = false;
        }

        const int target = acquireFreeSlotLocked();
        buildSlotLocked(rawConfig_, slots_[target]);
        readySlot_.store(target, std::memory_order_release);
    }

    void clear() {
        std::lock_guard<std::mutex> lock(writerMutex_);
        rawConfig_ = StoredConfig{};
        firSynced_ = true;
        convolver_.clearImpulseResponse();

        const int target = acquireFreeSlotLocked();
        buildSlotLocked(rawConfig_, slots_[target]);
        readySlot_.store(target, std::memory_order_release);
    }

    bool isIdle(bool modeAllowed) const noexcept {
        if (readySlot_.load(std::memory_order_acquire) >= 0) return false;
        if (eqFadeActive_) return false;
        if (modePhase_ > 0.0) return false;
        if (!modeAllowed) return true;
        return !rtActiveBank_.enabled || (!rtActiveBank_.hasWork && !convolver_.hasIr());
    }

    const PartitionedConvolver& convolver() const noexcept { return convolver_; }

    /**
     * Real-time stereo processing (zero heap allocs, zero locks).
     * Inserted strictly AFTER MidSideMatrix and BEFORE TruePeakLimiter.
     */
    inline void processStereo(double& left, double& right, bool modeAllowed) noexcept {
        // Consume any newly staged immutable config slot atomically.
        const int pending = readySlot_.exchange(-1, std::memory_order_acq_rel);
        if (pending >= 0) {
            const ConfigSlot& incoming = slots_[pending];
            if (!incoming.enabled) {
                if (rtActiveBank_.enabled && modePhase_ > 0.0) {
                    // Freeze active wet filters/IR while fading smoothly down to dry over 20 ms.
                    rtPendingDisable_ = true;
                } else {
                    rtActiveBank_.applyConfig(incoming, true);
                    rtFadeBank_.resetStates();
                    eqFadeActive_ = false;
                    eqFadePhase_ = 1.0;
                    rtPendingDisable_ = false;
                }
            } else {
                const int prevIdx = rtActiveSlotIdx_.load(std::memory_order_relaxed);
                rtFadeSlotIdx_.store(prevIdx, std::memory_order_release);
                rtActiveSlotIdx_.store(pending, std::memory_order_release);

                rtFadeBank_ = rtActiveBank_;
                const bool waking = !rtActiveBank_.hasWork || modePhase_ <= 0.0;
                rtActiveBank_.applyConfig(incoming, waking);
                rtPendingDisable_ = false;
                if (waking) {
                    eqFadeActive_ = false;
                    eqFadePhase_ = 1.0;
                } else {
                    eqFadeActive_ = true;
                    eqFadePhase_ = 0.0;
                }
            }
        }

        const bool convHasIr = convolver_.hasIr();
        const bool activeDesired = rtActiveBank_.enabled && !rtPendingDisable_ &&
                                   (rtActiveBank_.hasWork || eqFadeActive_ || convHasIr);
        const bool wantWet = modeAllowed && activeDesired;
        const double targetMode = wantWet ? 1.0 : 0.0;

        if (!wantWet && modePhase_ <= 0.0) {
            if (rtPendingDisable_) {
                rtActiveBank_.enabled = false;
                rtActiveBank_.hasWork = false;
                rtActiveBank_.bandCount = 0;
                rtPendingDisable_ = false;
            }
            if (!rtStatesClean_.load(std::memory_order_relaxed)) {
                resetStates();
            }
            return;
        }

        // First wake from fully bypassed idle state: clear stale states before ramp up.
        if (wantWet && modePhase_ <= 0.0 && !rtStatesClean_.load(std::memory_order_relaxed)) {
            rtActiveBank_.resetStates();
            rtFadeBank_.resetStates();
        }
        rtStatesClean_.store(false, std::memory_order_relaxed);

        // Smooth 20 ms raised-cosine envelope on enable/disable/mode gating.
        if (modePhase_ < targetMode) {
            modePhase_ = std::min(targetMode, modePhase_ + fadeStep_);
        } else if (modePhase_ > targetMode) {
            modePhase_ = std::max(targetMode, modePhase_ - fadeStep_);
        }
        modeMix_ = (modePhase_ <= 0.0)
                       ? 0.0
                       : ((modePhase_ >= 1.0)
                              ? 1.0
                              : (0.5 - 0.5 * std::cos(kPi * modePhase_)));

        const double dryL = left;
        const double dryR = right;
        double wetL = dryL;
        double wetR = dryR;

        // Stage A: Preamp + up to 24 Biquad64 DF2T bands (crossfaded over 20 ms on swaps).
        if (eqFadeActive_) {
            double oldL = dryL;
            double oldR = dryR;
            rtFadeBank_.process(oldL, oldR);
            rtActiveBank_.process(wetL, wetR);

            eqFadePhase_ = std::min(1.0, eqFadePhase_ + fadeStep_);
            const double eqMix = (eqFadePhase_ >= 1.0)
                                     ? 1.0
                                     : (0.5 - 0.5 * std::cos(kPi * eqFadePhase_));
            wetL = oldL + (wetL - oldL) * eqMix;
            wetR = oldR + (wetR - oldR) * eqMix;
            if (eqFadePhase_ >= 1.0) {
                eqFadeActive_ = false;
                rtFadeSlotIdx_.store(-1, std::memory_order_release);
            }
        } else if (rtActiveBank_.enabled) {
            rtActiveBank_.process(wetL, wetR);
        }

        // Stage B: pffft partitioned FIR convolver (stays live during 20 ms fade-out).
        if (rtActiveBank_.enabled && convHasIr) {
            convolver_.processStereo(wetL, wetR);
        }

        left = (modeMix_ >= 1.0) ? wetL : (dryL + (wetL - dryL) * modeMix_);
        right = (modeMix_ >= 1.0) ? wetR : (dryR + (wetR - dryR) * modeMix_);

        if (!wantWet && modePhase_ <= 0.0 && rtPendingDisable_) {
            rtActiveBank_.enabled = false;
            rtActiveBank_.hasWork = false;
            rtActiveBank_.bandCount = 0;
            rtPendingDisable_ = false;
            resetStates();
        }
    }

private:
    struct StoredConfig {
        bool enabled = false;
        float preampDb = 0.0f;
        int32_t bandCount = 0;
        std::array<RoomEqBand, kMaxBands> bands{};
        bool hasFir = false;
        std::vector<float> firL{};
        std::vector<float> firR{};
        double firSampleRate = 48000.0;
    };

    struct BiquadCoeffs {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
    };

    struct ConfigSlot {
        bool enabled = false;
        bool hasWork = false;
        float preampDb = 0.0f;
        double preampLinear = 1.0;
        int32_t bandCount = 0;
        std::array<BiquadCoeffs, kMaxBands> coeffs{};
    };

    struct EqRuntimeBank {
        bool enabled = false;
        bool hasWork = false;
        double preampLinear = 1.0;
        int32_t bandCount = 0;
        std::array<Biquad64, kMaxBands> filters{};

        void resetStates() noexcept {
            for (auto& f : filters) f.reset();
        }

        void applyConfig(const ConfigSlot& slot, bool resetFilterStates) noexcept {
            enabled = slot.enabled;
            hasWork = slot.hasWork;
            preampLinear = slot.preampLinear;
            bandCount = slot.bandCount;
            for (int32_t i = 0; i < bandCount; ++i) {
                const auto& c = slot.coeffs[static_cast<size_t>(i)];
                filters[static_cast<size_t>(i)].setRawCoefficients(c.b0, c.b1, c.b2, c.a1, c.a2);
                if (resetFilterStates) {
                    filters[static_cast<size_t>(i)].reset();
                }
            }
            for (size_t i = static_cast<size_t>(bandCount); i < kMaxBands; ++i) {
                filters[i].setIdentity();
                if (resetFilterStates) {
                    filters[i].reset();
                }
            }
        }

        inline void process(double& left, double& right) noexcept {
            if (!enabled) return;
            if (std::fabs(preampLinear - 1.0) > 1e-9) {
                left *= preampLinear;
                right *= preampLinear;
            }
            for (int32_t i = 0; i < bandCount; ++i) {
                filters[static_cast<size_t>(i)].processStereo(left, right);
            }
        }
    };

    static BiquadCoeffs computeCoeffs(const RoomEqBand& band, double sampleRate) noexcept {
        BiquadCoeffs out{};
        if (std::fabs(band.gainDb) < 1e-4f) return out;
        const double sr = std::max(8000.0, sampleRate);
        const double fc = std::clamp(static_cast<double>(band.freqHz), 10.0, sr * 0.48);
        const double safeQ = std::clamp(static_cast<double>(band.q), 0.1, 20.0);
        const double w0 = 2.0 * kPi * fc / sr;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double A = std::pow(10.0, static_cast<double>(band.gainDb) / 40.0);
        const double alpha = sinW0 / (2.0 * safeQ);

        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a0 = 1.0, a1 = 0.0, a2 = 0.0;
        switch (band.type) {
            case 1: {
                const double s = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) - (A - 1.0) * cosW0 + s);
                b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) - (A - 1.0) * cosW0 - s);
                a0 = (A + 1.0) + (A - 1.0) * cosW0 + s;
                a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW0);
                a2 = (A + 1.0) + (A - 1.0) * cosW0 - s;
                break;
            }
            case 2: {
                const double s = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + s);
                b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - s);
                a0 = (A + 1.0) - (A - 1.0) * cosW0 + s;
                a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
                a2 = (A + 1.0) - (A - 1.0) * cosW0 - s;
                break;
            }
            case 0:
            default: {
                b0 = 1.0 + alpha * A;
                b1 = -2.0 * cosW0;
                b2 = 1.0 - alpha * A;
                a0 = 1.0 + alpha / A;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha / A;
                break;
            }
        }
        const double invA0 = 1.0 / a0;
        out.b0 = b0 * invA0;
        out.b1 = b1 * invA0;
        out.b2 = b2 * invA0;
        out.a1 = a1 * invA0;
        out.a2 = a2 * invA0;
        return out;
    }

    void buildSlotLocked(const StoredConfig& cfg, ConfigSlot& slot) const noexcept {
        slot = ConfigSlot{};
        slot.enabled = cfg.enabled;
        slot.preampDb = cfg.preampDb;
        slot.preampLinear = std::pow(10.0, static_cast<double>(cfg.preampDb) / 20.0);
        slot.bandCount = cfg.bandCount;
        for (int32_t i = 0; i < cfg.bandCount; ++i) {
            slot.coeffs[static_cast<size_t>(i)] = computeCoeffs(cfg.bands[static_cast<size_t>(i)], sampleRate_);
        }
        slot.hasWork = cfg.enabled && (cfg.bandCount > 0 || cfg.hasFir || std::fabs(cfg.preampDb) > 1e-4f);
    }

    int acquireFreeSlotLocked() noexcept {
        const int reclaimed = readySlot_.exchange(-1, std::memory_order_acq_rel);
        if (reclaimed >= 0) return reclaimed;
        const int active = rtActiveSlotIdx_.load(std::memory_order_acquire);
        const int fade = rtFadeSlotIdx_.load(std::memory_order_acquire);
        for (int s = 0; s < kNumSlots; ++s) {
            if (s != active && s != fade) return s;
        }
        return 0;
    }

    std::mutex writerMutex_{}; // Strictly off-thread (setCorrection/clear/prepare).
    StoredConfig rawConfig_{};
    double sampleRate_ = 48000.0;
    double fadeStep_ = 1.0 / 960.0;
    double eqFadePhase_ = 1.0;
    bool eqFadeActive_ = false;
    bool rtPendingDisable_ = false;
    bool firSynced_ = true;
    double modePhase_ = 0.0;
    double modeMix_ = 0.0;

    std::array<ConfigSlot, kNumSlots> slots_{};
    alignas(64) std::atomic<int> rtActiveSlotIdx_{0};
    alignas(64) std::atomic<int> rtFadeSlotIdx_{-1};
    alignas(64) std::atomic<int> readySlot_{-1};
    alignas(64) std::atomic<bool> rtStatesClean_{true};

    EqRuntimeBank rtActiveBank_{};
    EqRuntimeBank rtFadeBank_{};
    PartitionedConvolver convolver_{};
};

} // namespace soundbrain::dsp
