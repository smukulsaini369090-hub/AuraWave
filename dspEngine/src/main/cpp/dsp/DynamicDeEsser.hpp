#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace soundbrain::dsp {

/**
 * Mid-weighted 5-8 kHz dynamic de-esser with wide-stereo cymbal veto.
 * Zero heap allocations, zero locks, 64-bit Biquad64 DF2T filtering.
 *
 * Topology:
 *  - Detector operates on M = 0.5*(L+R) and S = 0.5*(L-R):
 *      sibMid_  (6500 Hz, Q=1.1, constant 0 dB peak BPF)
 *      sibSide_ (6500 Hz, Q=1.1, constant 0 dB peak BPF)
 *      bodyMid_ (1100 Hz, Q=0.65, constant 0 dB peak BPF, ~300 Hz - 3 kHz)
 *  - Fast RMS follower on sibMid/sibSide (~2 ms atk / ~30 ms rel), slower on bodyMid
 *    (~25 ms atk / ~80 ms rel).
 *  - Wide-stereo cymbal veto: if sibSideRms >= 0.55 * sibMidRms (midDominance <= 0.645),
 *    detection vetoes smoothly to 0.0 so wide stereo hi-hats/cymbals stay untouched.
 *  - Single shared dynamic peaking bell (6500 Hz, Q=2.0) applies identical gain to L & R
 *    with exact identity bypass when grDb > -0.02 dB and coeff throttling >= 0.05 dB.
 */
class DynamicDeEsser {
public:
    static constexpr double kSibFreqHz = 6500.0;
    static constexpr double kSibDetectQ = 1.1;
    static constexpr double kBodyFreqHz = 1100.0;
    static constexpr double kBodyDetectQ = 0.65;
    static constexpr double kBellFreqHz = 6500.0;
    static constexpr double kBellQ = 2.0;

    static constexpr double kMaxReductionDb = 4.5;
    static constexpr double kThresholdRatioDb = 2.0;
    static constexpr double kSlopeDbPerDb = 0.85;
    static constexpr double kMinSibRmsLinear = 0.00177827941; // -55 dBFS
    static constexpr double kBypassThresholdDb = -0.02;
    static constexpr double kCoeffUpdateStepDb = 0.05;
    static constexpr double kVetoLowMidDom = 1.0 / 1.55; // sibSideRms == 0.55 * sibMidRms (~0.6452)
    static constexpr double kVetoHighMidDom = 0.82;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;
        configureBandPass(sibMid_, sampleRate_, kSibFreqHz, kSibDetectQ);
        configureBandPass(sibSide_, sampleRate_, kSibFreqHz, kSibDetectQ);
        configureBandPass(bodyMid_, sampleRate_, kBodyFreqHz, kBodyDetectQ);

        sibAtkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.002));
        sibRelCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.030));
        bodyAtkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.025));
        bodyRelCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.080));

        grAtkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.0015));
        grRelCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.045));

        scale_ = 0.0;
        reset();
    }

    void reset() noexcept {
        sibMid_.reset();
        sibSide_.reset();
        bodyMid_.reset();
        bell_.reset();
        bell_.setIdentity();
        sibMidSq_ = 0.0;
        sibSideSq_ = 0.0;
        bodyMidSq_ = 0.0;
        targetGrDb_ = 0.0;
        grDb_ = 0.0;
        appliedDb_ = 0.0;
        detCounter_ = 0;
        bellActive_ = false;
    }

    void setScale(float scale) noexcept {
        const double clamped = std::clamp(
            std::isfinite(scale) ? static_cast<double>(scale) : 0.0,
            0.0,
            1.0
        );
        scale_ = (clamped > 1e-4) ? clamped : 0.0;
        if (scale_ == 0.0) {
            targetGrDb_ = 0.0;
        }
    }

    bool isActive() const noexcept { return scale_ > 0.0; }

    bool isIdle() const noexcept {
        return scale_ <= 0.0 && grDb_ > kBypassThresholdDb && !bellActive_;
    }

    float lastGainReductionDb() const noexcept {
        return static_cast<float>(grDb_);
    }

    inline void processStereo(double& left, double& right) noexcept {
        if (isIdle()) {
            return;
        }

        if (scale_ > 0.0) {
            const double mid = 0.5 * (left + right);
            const double side = 0.5 * (left - right);

            const double sMid = sibMid_.processMonoLeft(mid);
            const double sSide = sibSide_.processMonoLeft(side);
            const double bMid = bodyMid_.processMonoLeft(mid);

            const double sMidSq = sMid * sMid;
            const double sSideSq = sSide * sSide;
            const double bMidSq = bMid * bMid;

            const double cSm = (sMidSq > sibMidSq_) ? sibAtkCoeff_ : sibRelCoeff_;
            sibMidSq_ = cSm * sibMidSq_ + (1.0 - cSm) * sMidSq;
            if (sibMidSq_ < 1e-24) sibMidSq_ = 0.0;

            const double cSs = (sSideSq > sibSideSq_) ? sibAtkCoeff_ : sibRelCoeff_;
            sibSideSq_ = cSs * sibSideSq_ + (1.0 - cSs) * sSideSq;
            if (sibSideSq_ < 1e-24) sibSideSq_ = 0.0;

            const double cBm = (bMidSq > bodyMidSq_) ? bodyAtkCoeff_ : bodyRelCoeff_;
            bodyMidSq_ = cBm * bodyMidSq_ + (1.0 - cBm) * bMidSq;
            if (bodyMidSq_ < 1e-24) bodyMidSq_ = 0.0;

            // Update nonlinear detector target every 4 samples (12 kHz @ 48 kHz; 18 steps per 1.5 ms atk).
            if ((detCounter_++ & 3U) == 0U) {
                const double sibMidRms = std::sqrt(sibMidSq_);
                if (sibMidRms < kMinSibRmsLinear) {
                    targetGrDb_ = 0.0;
                } else {
                    const double sibSideRms = std::sqrt(sibSideSq_);
                    const double bodyMidRms = std::sqrt(bodyMidSq_);
                    const double midDominance = sibMidRms / (sibMidRms + sibSideRms + 1e-12);
                    const double veto = smoothStep(kVetoLowMidDom, kVetoHighMidDom, midDominance);
                    if (veto <= 1e-4) {
                        targetGrDb_ = 0.0;
                    } else {
                        const double ratio = sibMidRms / (bodyMidRms + 1e-9);
                        const double ratioDb = 20.0 * std::log10(std::max(ratio, 1e-9));
                        const double excessDb = ratioDb - kThresholdRatioDb;
                        if (excessDb <= 0.0) {
                            targetGrDb_ = 0.0;
                        } else {
                            const double rawGr = std::min(kMaxReductionDb, excessDb * kSlopeDbPerDb);
                            targetGrDb_ = -std::clamp(veto * rawGr * scale_, 0.0, kMaxReductionDb);
                        }
                    }
                }
            }
        } else {
            targetGrDb_ = 0.0;
        }

        const double cGr = (targetGrDb_ < grDb_) ? grAtkCoeff_ : grRelCoeff_;
        grDb_ = cGr * grDb_ + (1.0 - cGr) * targetGrDb_;
        if (grDb_ > -1e-5 && targetGrDb_ == 0.0) {
            grDb_ = 0.0;
        }

        if (grDb_ > kBypassThresholdDb) {
            if (bellActive_) {
                bell_.reset();
                bell_.setIdentity();
                appliedDb_ = 0.0;
                bellActive_ = false;
            }
            if (scale_ <= 0.0) {
                sibMid_.reset();
                sibSide_.reset();
                bodyMid_.reset();
                sibMidSq_ = 0.0;
                sibSideSq_ = 0.0;
                bodyMidSq_ = 0.0;
                grDb_ = 0.0;
                detCounter_ = 0;
            }
            return;
        }

        if (!bellActive_ || std::fabs(grDb_ - appliedDb_) >= kCoeffUpdateStepDb) {
            appliedDb_ = grDb_;
            bell_.configure(Biquad64::Type::Peaking, sampleRate_, kBellFreqHz, kBellQ, appliedDb_);
            bellActive_ = true;
        }

        bell_.processStereo(left, right);
    }

private:
    static inline double smoothStep(double edge0, double edge1, double x) noexcept {
        const double t = std::clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    static void configureBandPass(Biquad64& bq, double sampleRate, double freqHz, double q) noexcept {
        const double sr = std::max(8000.0, sampleRate);
        const double fc = std::clamp(freqHz, 10.0, sr * 0.48);
        const double safeQ = std::clamp(q, 0.1, 20.0);
        const double w0 = 2.0 * kPi * fc / sr;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double alpha = sinW0 / (2.0 * safeQ);
        const double invA0 = 1.0 / (1.0 + alpha);
        bq.setRawCoefficients(
            alpha * invA0,
            0.0,
            -alpha * invA0,
            (-2.0 * cosW0) * invA0,
            (1.0 - alpha) * invA0
        );
    }

    double sampleRate_ = 48000.0;
    double scale_ = 0.0;

    Biquad64 sibMid_{};
    Biquad64 sibSide_{};
    Biquad64 bodyMid_{};
    Biquad64 bell_{};

    double sibAtkCoeff_ = 0.99;
    double sibRelCoeff_ = 0.999;
    double bodyAtkCoeff_ = 0.999;
    double bodyRelCoeff_ = 0.9995;
    double grAtkCoeff_ = 0.985;
    double grRelCoeff_ = 0.9995;

    double sibMidSq_ = 0.0;
    double sibSideSq_ = 0.0;
    double bodyMidSq_ = 0.0;
    double targetGrDb_ = 0.0;
    double grDb_ = 0.0;
    double appliedDb_ = 0.0;
    uint32_t detCounter_ = 0;
    bool bellActive_ = false;
};

} // namespace soundbrain::dsp
