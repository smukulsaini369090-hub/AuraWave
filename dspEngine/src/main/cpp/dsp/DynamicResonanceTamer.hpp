#pragma once

#include "Biquad64.hpp"
#include "DspParams.hpp"
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace soundbrain::dsp {

/**
 * Dual-band relative-excess dynamic resonance tamer (zero heap allocs, zero locks, 64-bit DF2T).
 *
 * Band 1 — Boxy Low-Mid Mud (300 Hz, Q=1.7, max cut -2.5 dB):
 *   Compares targetMud_ (300 Hz, Q=1.4) against adjacent refs refSub_ (110 Hz, Q=1.1)
 *   and refMid_ (1000 Hz, Q=1.0).
 *
 * Band 2 — Harsh Upper-Mid Glare (3200 Hz, Q=2.2, max cut -2.5 dB):
 *   Compares targetGlare_ (3200 Hz, Q=1.6) against adjacent refs refLowMid_ (1000 Hz, Q=1.0)
 *   and refAir_ (7500 Hz, Q=1.1).
 *
 * Normalization by sqrt(Q) equalizes constant-0 dB-peak RBJ bandpass pink-noise energy
 * across frequencies and sample rates (44.1 / 48 / 96 kHz), keeping flat pink noise < 0.3 dB GR.
 * Slow tracking (180 ms attack / 280 ms release) avoids pumping on musical transients.
 * Both peaking bells skip processing identically when grDb > -0.02 dB and throttle coeff updates
 * to >= 0.04 dB deltas.
 */
class DynamicResonanceTamer {
public:
    static constexpr double kMudBellHz = 300.0;
    static constexpr double kMudBellQ = 1.7;
    static constexpr double kMudDetQ = 1.4;
    static constexpr double kRefSubHz = 110.0;
    static constexpr double kRefSubQ = 1.1;
    static constexpr double kRefMidHz = 1000.0;
    static constexpr double kRefMidQ = 1.0;

    static constexpr double kGlareBellHz = 3200.0;
    static constexpr double kGlareBellQ = 2.2;
    static constexpr double kGlareDetQ = 1.6;
    static constexpr double kRefAirHz = 7500.0;
    static constexpr double kRefAirQ = 1.1;

    static constexpr double kMaxReductionDb = 2.5;
    static constexpr double kExcessThresholdDb = 2.0;
    static constexpr double kSlopeDbPerDb = 0.55;
    static constexpr double kMinTargetRmsLinear = 1e-4; // -80 dBFS
    static constexpr double kBypassThresholdDb = -0.02;
    static constexpr double kCoeffUpdateStepDb = 0.04;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = (sampleRate > 8000.0) ? sampleRate : 48000.0;

        configureBandPass(targetMud_, sampleRate_, kMudBellHz, kMudDetQ);
        configureBandPass(refSub_, sampleRate_, kRefSubHz, kRefSubQ);
        configureBandPass(refMid_, sampleRate_, kRefMidHz, kRefMidQ);

        configureBandPass(targetGlare_, sampleRate_, kGlareBellHz, kGlareDetQ);
        configureBandPass(refLowMid_, sampleRate_, kRefMidHz, kRefMidQ);
        configureBandPass(refAir_, sampleRate_, kRefAirHz, kRefAirQ);

        mudSqrtQ_ = std::sqrt(kMudDetQ);
        subSqrtQ_ = std::sqrt(kRefSubQ);
        midSqrtQ_ = std::sqrt(kRefMidQ);
        glareSqrtQ_ = std::sqrt(kGlareDetQ);
        airSqrtQ_ = std::sqrt(kRefAirQ);

        detRmsCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.060));
        atkCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.180));
        relCoeff_ = std::exp(-1.0 / (sampleRate_ * 0.280));

        mudScale_ = 0.0;
        glareScale_ = 0.0;
        reset();
    }

    void reset() noexcept {
        targetMud_.reset();
        refSub_.reset();
        refMid_.reset();
        mudBell_.reset();
        mudBell_.setIdentity();

        targetGlare_.reset();
        refLowMid_.reset();
        refAir_.reset();
        glareBell_.reset();
        glareBell_.setIdentity();

        mudSq_ = subSq_ = midSq_ = 0.0;
        glareSq_ = lowMidSq_ = airSq_ = 0.0;
        mudTargetGrDb_ = mudGrDb_ = appliedMudDb_ = 0.0;
        glareTargetGrDb_ = glareGrDb_ = appliedGlareDb_ = 0.0;
        mudBellActive_ = false;
        glareBellActive_ = false;
        detCounter_ = 0;
    }

    void setScales(float mudScale, float glareScale) noexcept {
        const double m = std::clamp(
            std::isfinite(mudScale) ? static_cast<double>(mudScale) : 0.0,
            0.0,
            1.0
        );
        const double g = std::clamp(
            std::isfinite(glareScale) ? static_cast<double>(glareScale) : 0.0,
            0.0,
            1.0
        );
        mudScale_ = (m > 1e-4) ? m : 0.0;
        glareScale_ = (g > 1e-4) ? g : 0.0;
        if (mudScale_ == 0.0) mudTargetGrDb_ = 0.0;
        if (glareScale_ == 0.0) glareTargetGrDb_ = 0.0;
    }

    bool isIdle() const noexcept {
        return mudScale_ <= 0.0 && glareScale_ <= 0.0 &&
               mudGrDb_ > kBypassThresholdDb && glareGrDb_ > kBypassThresholdDb &&
               !mudBellActive_ && !glareBellActive_;
    }

    float lastMudGrDb() const noexcept { return static_cast<float>(mudGrDb_); }
    float lastGlareGrDb() const noexcept { return static_cast<float>(glareGrDb_); }

    inline void processStereo(double& left, double& right) noexcept {
        if (isIdle()) {
            return;
        }

        const bool updateDet = (detCounter_++ & 15U) == 0U; // 3 kHz control rate @ 48 kHz
        const double inL = left;
        const double inR = right;

        // Band 1: 300 Hz Boxy Low-Mid Mud.
        if (mudScale_ > 0.0 || mudGrDb_ <= kBypassThresholdDb || mudBellActive_) {
            if (mudScale_ > 0.0) {
                double mL = inL, mR = inR;
                targetMud_.processStereo(mL, mR);
                double sL = inL, sR = inR;
                refSub_.processStereo(sL, sR);
                double rL = inL, rR = inR;
                refMid_.processStereo(rL, rR);

                const double k = 1.0 - detRmsCoeff_;
                mudSq_ = detRmsCoeff_ * mudSq_ + k * 0.5 * (mL * mL + mR * mR);
                subSq_ = detRmsCoeff_ * subSq_ + k * 0.5 * (sL * sL + sR * sR);
                midSq_ = detRmsCoeff_ * midSq_ + k * 0.5 * (rL * rL + rR * rR);
                if (mudSq_ < 1e-24) mudSq_ = 0.0;
                if (subSq_ < 1e-24) subSq_ = 0.0;
                if (midSq_ < 1e-24) midSq_ = 0.0;

                if (updateDet) {
                    mudTargetGrDb_ = computeTargetGrDb(
                        std::sqrt(mudSq_),
                        std::sqrt(subSq_),
                        std::sqrt(midSq_),
                        mudSqrtQ_,
                        subSqrtQ_,
                        midSqrtQ_,
                        mudScale_
                    );
                }
            } else {
                mudTargetGrDb_ = 0.0;
            }

            stepBandBell(
                mudBell_,
                mudTargetGrDb_,
                mudGrDb_,
                appliedMudDb_,
                mudBellActive_,
                kMudBellHz,
                kMudBellQ,
                mudScale_,
                left,
                right,
                /*isMud=*/true
            );
        }

        // Band 2: 3.2 kHz Harsh Upper-Mid Glare.
        if (glareScale_ > 0.0 || glareGrDb_ <= kBypassThresholdDb || glareBellActive_) {
            if (glareScale_ > 0.0) {
                double gL = inL, gR = inR;
                targetGlare_.processStereo(gL, gR);
                double lmL = inL, lmR = inR;
                refLowMid_.processStereo(lmL, lmR);
                double aL = inL, aR = inR;
                refAir_.processStereo(aL, aR);

                const double k = 1.0 - detRmsCoeff_;
                glareSq_ = detRmsCoeff_ * glareSq_ + k * 0.5 * (gL * gL + gR * gR);
                lowMidSq_ = detRmsCoeff_ * lowMidSq_ + k * 0.5 * (lmL * lmL + lmR * lmR);
                airSq_ = detRmsCoeff_ * airSq_ + k * 0.5 * (aL * aL + aR * aR);
                if (glareSq_ < 1e-24) glareSq_ = 0.0;
                if (lowMidSq_ < 1e-24) lowMidSq_ = 0.0;
                if (airSq_ < 1e-24) airSq_ = 0.0;

                if (updateDet) {
                    glareTargetGrDb_ = computeTargetGrDb(
                        std::sqrt(glareSq_),
                        std::sqrt(lowMidSq_),
                        std::sqrt(airSq_),
                        glareSqrtQ_,
                        midSqrtQ_,
                        airSqrtQ_,
                        glareScale_
                    );
                }
            } else {
                glareTargetGrDb_ = 0.0;
            }

            stepBandBell(
                glareBell_,
                glareTargetGrDb_,
                glareGrDb_,
                appliedGlareDb_,
                glareBellActive_,
                kGlareBellHz,
                kGlareBellQ,
                glareScale_,
                left,
                right,
                /*isMud=*/false
            );
        }
    }

private:
    static inline double smoothStep(double edge0, double edge1, double x) noexcept {
        const double t = std::clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    static inline double computeTargetGrDb(
        double targetRms,
        double ref1Rms,
        double ref2Rms,
        double targetSqrtQ,
        double ref1SqrtQ,
        double ref2SqrtQ,
        double scale
    ) noexcept {
        if (targetRms < kMinTargetRmsLinear) {
            return 0.0;
        }
        const double targetNorm = targetRms * targetSqrtQ;
        const double r1 = ref1Rms * ref1SqrtQ;
        const double r2 = ref2Rms * ref2SqrtQ;
        const double refNorm = 0.5 * (r1 + r2);
        const double ratio = targetNorm / (refNorm + 1e-9);
        const double relDb = 20.0 * std::log10(std::max(ratio, 1e-9));
        // Guard against solo tonal instruments where adjacent BPFs see only filter skirt bleed (~0.33).
        // Broadband boxy/harsh buildups over an active mix maintain strong adjacent support (~0.50+).
        const double support = std::min(r1, r2) / (targetNorm + 1e-9);
        const double mixConf = smoothStep(0.36, 0.48, support);
        const double excessDb = relDb - kExcessThresholdDb;
        if (excessDb <= 0.0 || mixConf <= 1e-4) {
            return 0.0;
        }
        return -std::clamp(mixConf * excessDb * kSlopeDbPerDb * scale, 0.0, kMaxReductionDb * scale);
    }

    inline void stepBandBell(
        Biquad64& bell,
        double targetGrDb,
        double& grDb,
        double& appliedDb,
        bool& bellActive,
        double freqHz,
        double q,
        double scale,
        double& left,
        double& right,
        bool isMud
    ) noexcept {
        const double c = (targetGrDb < grDb) ? atkCoeff_ : relCoeff_;
        grDb = c * grDb + (1.0 - c) * targetGrDb;
        if (grDb > -1e-5 && targetGrDb == 0.0) {
            grDb = 0.0;
        }

        if (grDb > kBypassThresholdDb) {
            if (bellActive) {
                bell.reset();
                bell.setIdentity();
                appliedDb = 0.0;
                bellActive = false;
            }
            if (scale <= 0.0) {
                grDb = 0.0;
                if (isMud) {
                    targetMud_.reset();
                    refSub_.reset();
                    refMid_.reset();
                    mudSq_ = subSq_ = midSq_ = 0.0;
                } else {
                    targetGlare_.reset();
                    refLowMid_.reset();
                    refAir_.reset();
                    glareSq_ = lowMidSq_ = airSq_ = 0.0;
                }
            }
            return;
        }

        if (!bellActive || std::fabs(grDb - appliedDb) >= kCoeffUpdateStepDb) {
            appliedDb = grDb;
            bell.configure(Biquad64::Type::Peaking, sampleRate_, freqHz, q, appliedDb);
            bellActive = true;
        }

        bell.processStereo(left, right);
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
    double mudScale_ = 0.0;
    double glareScale_ = 0.0;

    double mudSqrtQ_ = 1.0;
    double subSqrtQ_ = 1.0;
    double midSqrtQ_ = 1.0;
    double glareSqrtQ_ = 1.0;
    double airSqrtQ_ = 1.0;

    double detRmsCoeff_ = 0.9996;
    double atkCoeff_ = 0.9999;
    double relCoeff_ = 0.9999;

    Biquad64 targetMud_{};
    Biquad64 refSub_{};
    Biquad64 refMid_{};
    Biquad64 mudBell_{};

    Biquad64 targetGlare_{};
    Biquad64 refLowMid_{};
    Biquad64 refAir_{};
    Biquad64 glareBell_{};

    double mudSq_ = 0.0, subSq_ = 0.0, midSq_ = 0.0;
    double glareSq_ = 0.0, lowMidSq_ = 0.0, airSq_ = 0.0;

    double mudTargetGrDb_ = 0.0, mudGrDb_ = 0.0, appliedMudDb_ = 0.0;
    double glareTargetGrDb_ = 0.0, glareGrDb_ = 0.0, appliedGlareDb_ = 0.0;
    bool mudBellActive_ = false;
    bool glareBellActive_ = false;
    uint32_t detCounter_ = 0;
};

} // namespace soundbrain::dsp
