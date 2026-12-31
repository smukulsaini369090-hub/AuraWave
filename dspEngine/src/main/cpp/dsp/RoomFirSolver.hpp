#pragma once

#include "Biquad64.hpp"
#include "pffft.h"
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

namespace soundbrain::dsp {

struct RoomEqBand {
    int32_t type = 0; // 0 = PK, 1 = LS, 2 = HS
    float freqHz = 1000.0f;
    float gainDb = 0.0f;
    float q = 1.0f;
};

struct HybridCorrectionResult {
    std::vector<RoomEqBand> bands{};
    std::vector<float> firTaps{};
    float preampDb = 0.0f;
    float maxPeakBoostDb = 0.0f;
};

/**
 * Off-thread acoustics solver:
 *  - buildMinimumPhaseFir(): Real-cepstrum minimum-phase FIR via pffft (zero pre-ringing!).
 *  - solveHybridCorrection(): Surgical < 300 Hz Biquad64 modal peaks (-12 dB max cut, +3 dB max boost,
 *    deep narrow nulls < -6 dB protected) + smooth >= 250 Hz 2048-tap min-phase FIR residual.
 *  - computeSafePreampDb(): Analytical peak positive gain scanner across 20 Hz - 20 kHz.
 */
class RoomFirSolver {
public:
    static constexpr size_t kMaxModalBands = 12;
    static constexpr double kMaxCutDb = -12.0;
    static constexpr double kMaxBoostDb = 3.0;
    static constexpr double kNullProtectThresholdDb = -6.0;
    static constexpr double kMinPreampDb = -18.0;
    static constexpr double kMaxPreampDb = 0.0;

    static inline double interpolateLogDb(
        const std::vector<double>& freqsHz,
        const std::vector<double>& valuesDb,
        double queryHz
    ) noexcept {
        if (freqsHz.empty() || valuesDb.empty()) return 0.0;
        const size_t n = std::min(freqsHz.size(), valuesDb.size());
        if (queryHz <= freqsHz[0]) return valuesDb[0];
        if (queryHz >= freqsHz[n - 1]) return valuesDb[n - 1];

        const auto it = std::lower_bound(freqsHz.begin(), freqsHz.begin() + static_cast<std::ptrdiff_t>(n), queryHz);
        if (it == freqsHz.begin()) return valuesDb[0];
        const size_t hi = static_cast<size_t>(it - freqsHz.begin());
        const size_t lo = hi - 1;
        const double fLo = std::max(1.0, freqsHz[lo]);
        const double fHi = std::max(fLo + 1e-6, freqsHz[hi]);
        const double t = (std::log(queryHz) - std::log(fLo)) / (std::log(fHi) - std::log(fLo));
        return valuesDb[lo] + t * (valuesDb[hi] - valuesDb[lo]);
    }

    /**
     * Exact analytical magnitude response (dB) of an RBJ Biquad64 filter at freqHz.
     */
    static double biquadMagnitudeDb(const RoomEqBand& band, double sampleRate, double freqHz) noexcept {
        const double sr = std::max(8000.0, sampleRate);
        const double fc = std::clamp(static_cast<double>(band.freqHz), 10.0, sr * 0.48);
        const double safeQ = std::clamp(static_cast<double>(band.q), 0.1, 20.0);
        const double gainDb = static_cast<double>(band.gainDb);
        if (std::fabs(gainDb) < 1e-4) return 0.0;

        const double w0 = 2.0 * kPi * fc / sr;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double A = std::pow(10.0, gainDb / 40.0);
        const double alpha = sinW0 / (2.0 * safeQ);

        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a0 = 1.0, a1 = 0.0, a2 = 0.0;
        switch (band.type) {
            case 1: { // LowShelf
                const double s = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) - (A - 1.0) * cosW0 + s);
                b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) - (A - 1.0) * cosW0 - s);
                a0 = (A + 1.0) + (A - 1.0) * cosW0 + s;
                a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW0);
                a2 = (A + 1.0) + (A - 1.0) * cosW0 - s;
                break;
            }
            case 2: { // HighShelf
                const double s = 2.0 * std::sqrt(A) * alpha;
                b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + s);
                b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - s);
                a0 = (A + 1.0) - (A - 1.0) * cosW0 + s;
                a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
                a2 = (A + 1.0) - (A - 1.0) * cosW0 - s;
                break;
            }
            case 0: // Peaking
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

        const double w = 2.0 * kPi * std::clamp(freqHz, 1.0, sr * 0.499) / sr;
        const std::complex<double> zm1 = std::polar(1.0, -w);
        const std::complex<double> zm2 = std::polar(1.0, -2.0 * w);
        const std::complex<double> num = b0 + b1 * zm1 + b2 * zm2;
        const std::complex<double> den = a0 + a1 * zm1 + a2 * zm2;
        const double mag = std::abs(num / den);
        return (mag <= 1e-12) ? -120.0 : (20.0 * std::log10(mag));
    }

    /**
     * Real-cepstrum minimum-phase FIR builder using pffft.
     * Pipeline: log(|H|) -> IFFT -> causal lifter [1, 2, ..., 1, 0, ...] -> FFT -> exp() -> IFFT.
     */
    static std::vector<float> buildMinimumPhaseFir(
        const std::vector<double>& freqsHz,
        const std::vector<double>& targetDb,
        size_t numTaps,
        double sampleRate
    ) {
        const size_t safeTaps = std::clamp<size_t>(numTaps, 64, 4096);
        std::vector<float> out(safeTaps, 0.0f);
        if (freqsHz.empty() || targetDb.empty()) {
            out[0] = 1.0f;
            return out;
        }

        // Oversample FFT grid (min 8192, >= 4x numTaps) to prevent cepstral wraparound aliasing.
        int fftSize = 8192;
        while (static_cast<size_t>(fftSize) < safeTaps * 4U && fftSize < 32768) {
            fftSize <<= 1;
        }

        struct ScopedPffft {
            PFFFT_Setup* setup = nullptr;
            float* work = nullptr;
            float* ordered = nullptr;
            float* unordered = nullptr;
            float* time = nullptr;
            explicit ScopedPffft(int n) {
                setup = pffft_new_setup(n, PFFFT_REAL);
                work = static_cast<float*>(pffft_aligned_malloc(static_cast<size_t>(n) * sizeof(float)));
                ordered = static_cast<float*>(pffft_aligned_malloc(static_cast<size_t>(n) * sizeof(float)));
                unordered = static_cast<float*>(pffft_aligned_malloc(static_cast<size_t>(n) * sizeof(float)));
                time = static_cast<float*>(pffft_aligned_malloc(static_cast<size_t>(n) * sizeof(float)));
            }
            ~ScopedPffft() {
                pffft_aligned_free(time);
                pffft_aligned_free(unordered);
                pffft_aligned_free(ordered);
                pffft_aligned_free(work);
                if (setup) pffft_destroy_setup(setup);
            }
            bool ok() const noexcept {
                return setup && work && ordered && unordered && time;
            }
        } ctx(fftSize);

        if (!ctx.ok()) {
            out[0] = 1.0f;
            return out;
        }

        constexpr double kDbToLn = 0.1151292546497022842; // ln(10) / 20
        const int half = fftSize / 2;
        const double sr = std::max(8000.0, sampleRate);
        const double binHz = sr / static_cast<double>(fftSize);

        // 1. Sample target log-magnitude spectrum into pffft canonical real order.
        const double dcDb = std::clamp(interpolateLogDb(freqsHz, targetDb, 20.0), -30.0, 18.0);
        const double nyqDb = std::clamp(interpolateLogDb(freqsHz, targetDb, sr * 0.49), -30.0, 18.0);
        ctx.ordered[0] = static_cast<float>(dcDb * kDbToLn);
        ctx.ordered[1] = static_cast<float>(nyqDb * kDbToLn);
        for (int k = 1; k < half; ++k) {
            const double f = static_cast<double>(k) * binHz;
            const double db = std::clamp(interpolateLogDb(freqsHz, targetDb, f), -30.0, 18.0);
            ctx.ordered[2 * k] = static_cast<float>(db * kDbToLn);
            ctx.ordered[2 * k + 1] = 0.0f;
        }

        // 2. Inverse FFT -> real cepstrum.
        pffft_zreorder(ctx.setup, ctx.ordered, ctx.unordered, PFFFT_BACKWARD);
        pffft_transform(ctx.setup, ctx.unordered, ctx.time, ctx.work, PFFFT_BACKWARD);
        const float invN = 1.0f / static_cast<float>(fftSize);
        for (int i = 0; i < fftSize; ++i) {
            ctx.time[i] *= invN;
        }

        // 3. Causal minimum-phase lifter: [1, 2, 2, ..., 1, 0, 0, ...].
        for (int i = 1; i < half; ++i) {
            ctx.time[i] *= 2.0f;
        }
        std::memset(ctx.time + half + 1, 0, static_cast<size_t>(half - 1) * sizeof(float));

        // 4. Forward FFT -> minimum-phase complex log-spectrum.
        pffft_transform(ctx.setup, ctx.time, ctx.unordered, ctx.work, PFFFT_FORWARD);
        pffft_zreorder(ctx.setup, ctx.unordered, ctx.ordered, PFFFT_FORWARD);

        // 5. Exponentiate log-spectrum -> causal minimum-phase frequency response.
        ctx.ordered[0] = std::exp(std::clamp(ctx.ordered[0], -6.0f, 3.0f));
        ctx.ordered[1] = std::exp(std::clamp(ctx.ordered[1], -6.0f, 3.0f));
        for (int k = 1; k < half; ++k) {
            const float re = std::clamp(ctx.ordered[2 * k], -6.0f, 3.0f);
            const float im = ctx.ordered[2 * k + 1];
            const float mag = std::exp(re);
            ctx.ordered[2 * k] = mag * std::cos(im);
            ctx.ordered[2 * k + 1] = mag * std::sin(im);
        }

        // 6. Inverse FFT -> minimum-phase impulse response (peak right at tap 0, zero pre-ringing).
        pffft_zreorder(ctx.setup, ctx.ordered, ctx.unordered, PFFFT_BACKWARD);
        pffft_transform(ctx.setup, ctx.unordered, ctx.time, ctx.work, PFFFT_BACKWARD);

        for (size_t i = 0; i < safeTaps; ++i) {
            const float v = ctx.time[i] * invN;
            out[i] = std::isfinite(v) ? v : 0.0f;
        }

        // Gentle right-edge cosine taper on the final 10% (never touching onset taps).
        const size_t taperLen = std::min<size_t>(std::max<size_t>(16, safeTaps / 10U), 128);
        const size_t taperStart = safeTaps - taperLen;
        for (size_t i = 0; i < taperLen; ++i) {
            const double t = static_cast<double>(i) / static_cast<double>(taperLen - 1U);
            const float w = static_cast<float>(0.5 * (1.0 + std::cos(kPi * t)));
            out[taperStart + i] *= w;
        }
        return out;
    }

    /**
     * Analytical scanner finding peak positive combined gain (Stage A Biquads + Stage B FIR)
     * across 20 Hz - 20 kHz, returning clamp(-maxPeakBoostDb - 0.5, -18.0, +6.0).
     */
    static float computeSafePreampDb(
        const std::vector<RoomEqBand>& bands,
        const std::vector<float>& firTaps,
        double sampleRate,
        float* maxPeakBoostOut = nullptr
    ) {
        const double sr = std::max(8000.0, sampleRate);
        const double fMax = std::min(20000.0, sr * 0.48);

        // Precompute dense FIR magnitude response via pffft (8192-pt) when FIR is present.
        constexpr int kScanFft = 8192;
        std::vector<double> firMagDb(kScanFft / 2 + 1, 0.0);
        if (!firTaps.empty()) {
            PFFFT_Setup* setup = pffft_new_setup(kScanFft, PFFFT_REAL);
            float* in = static_cast<float*>(pffft_aligned_malloc(kScanFft * sizeof(float)));
            float* spec = static_cast<float*>(pffft_aligned_malloc(kScanFft * sizeof(float)));
            float* ord = static_cast<float*>(pffft_aligned_malloc(kScanFft * sizeof(float)));
            float* work = static_cast<float*>(pffft_aligned_malloc(kScanFft * sizeof(float)));
            if (setup && in && spec && ord && work) {
                std::memset(in, 0, kScanFft * sizeof(float));
                const size_t copyN = std::min(firTaps.size(), static_cast<size_t>(kScanFft));
                std::memcpy(in, firTaps.data(), copyN * sizeof(float));
                pffft_transform(setup, in, spec, work, PFFFT_FORWARD);
                pffft_zreorder(setup, spec, ord, PFFFT_FORWARD);
                const auto toDb = [](double mag) noexcept {
                    return (mag <= 1e-12) ? -120.0 : (20.0 * std::log10(mag));
                };
                firMagDb[0] = toDb(std::fabs(static_cast<double>(ord[0])));
                firMagDb[kScanFft / 2] = toDb(std::fabs(static_cast<double>(ord[1])));
                for (int k = 1; k < kScanFft / 2; ++k) {
                    const double re = ord[2 * k];
                    const double im = ord[2 * k + 1];
                    firMagDb[static_cast<size_t>(k)] = toDb(std::sqrt(re * re + im * im));
                }
            }
            pffft_aligned_free(work);
            pffft_aligned_free(ord);
            pffft_aligned_free(spec);
            pffft_aligned_free(in);
            if (setup) pffft_destroy_setup(setup);
        }

        double maxBoostDb = 0.0;
        constexpr int kScanPoints = 512;
        for (int p = 0; p < kScanPoints; ++p) {
            const double t = static_cast<double>(p) / static_cast<double>(kScanPoints - 1);
            const double f = 20.0 * std::pow(fMax / 20.0, t);
            double totalDb = 0.0;
            for (const auto& b : bands) {
                totalDb += biquadMagnitudeDb(b, sr, f);
            }
            if (!firTaps.empty()) {
                const double binPos = f * static_cast<double>(kScanFft) / sr;
                const size_t k0 = std::min<size_t>(static_cast<size_t>(binPos), kScanFft / 2 - 1);
                const double frac = std::clamp(binPos - static_cast<double>(k0), 0.0, 1.0);
                totalDb += firMagDb[k0] + frac * (firMagDb[k0 + 1] - firMagDb[k0]);
            }
            if (totalDb > maxBoostDb) {
                maxBoostDb = totalDb;
            }
        }

        if (maxPeakBoostOut) {
            *maxPeakBoostOut = static_cast<float>(maxBoostDb);
        }
        return static_cast<float>(std::clamp(-maxBoostDb - 0.5, kMinPreampDb, kMaxPreampDb));
    }

    /**
     * Hybrid room correction solver:
     *  - Stage 1: surgical < 300 Hz modal PK cuts (max -12 dB) & broad gentle dips (max +3 dB),
     *             protecting deep narrow nulls (< -6 dB).
     *  - Stage 2: smooth >= 250 Hz minimum-phase FIR residual via pffft (2048 taps default).
     *  - Stage 3: safe analytical negative preamp scan across 20 Hz - 20 kHz.
     */
    static HybridCorrectionResult solveHybridCorrection(
        const std::vector<double>& freqsHz,
        const std::vector<double>& measuredDb,
        double sampleRate,
        size_t firTaps = 2048
    ) {
        HybridCorrectionResult result{};
        const size_t n = std::min(freqsHz.size(), measuredDb.size());
        if (n < 4) {
            result.firTaps = buildMinimumPhaseFir({}, {}, firTaps, sampleRate);
            result.preampDb = -0.5f;
            return result;
        }

        // Compute median reference level in 400 Hz - 2 kHz.
        std::vector<double> refVals;
        for (size_t i = 0; i < n; ++i) {
            if (freqsHz[i] >= 400.0 && freqsHz[i] <= 2000.0 && std::isfinite(measuredDb[i])) {
                refVals.push_back(measuredDb[i]);
            }
        }
        double refDb = 0.0;
        if (!refVals.empty()) {
            std::sort(refVals.begin(), refVals.end());
            refDb = refVals[refVals.size() / 2];
        } else {
            double sum = 0.0;
            for (size_t i = 0; i < n; ++i) sum += measuredDb[i];
            refDb = sum / static_cast<double>(n);
        }

        std::vector<double> errorDb(n, 0.0);
        std::vector<double> residualDb(n, 0.0);
        std::vector<bool> nullProtected(n, false);
        for (size_t i = 0; i < n; ++i) {
            const double e = std::isfinite(measuredDb[i]) ? (measuredDb[i] - refDb) : 0.0;
            errorDb[i] = e;
            residualDb[i] = e;
            nullProtected[i] = (e < kNullProtectThresholdDb);
        }

        // Stage 1: iterative surgical < 300 Hz modal peaking bands.
        std::vector<bool> usedIndex(n, false);
        for (size_t iter = 0; iter < kMaxModalBands; ++iter) {
            size_t bestIdx = n;
            double bestScore = 2.0; // Ignore deviations <= 2 dB in modal stage.
            bool bestIsCut = true;

            for (size_t i = 0; i < n; ++i) {
                if (usedIndex[i]) continue;
                const double f = freqsHz[i];
                if (f < 25.0 || f > 300.0) continue;

                const double r = residualDb[i];
                if (r > 2.0 && r > bestScore) {
                    bestScore = r;
                    bestIdx = i;
                    bestIsCut = true;
                } else if (r < -2.0 && !nullProtected[i]) {
                    // Reject any dip near a protected < -6 dB null.
                    bool nearNull = false;
                    for (size_t j = 0; j < n; ++j) {
                        if (nullProtected[j] && std::fabs(std::log2(std::max(1.0, freqsHz[j]) / f)) < 0.25) {
                            nearNull = true;
                            break;
                        }
                    }
                    if (!nearNull && std::fabs(r) > bestScore) {
                        bestScore = std::fabs(r);
                        bestIdx = i;
                        bestIsCut = false;
                    }
                }
            }

            if (bestIdx == n) break;
            usedIndex[bestIdx] = true;

            const double fc = freqsHz[bestIdx];
            const double rPeak = residualDb[bestIdx];
            const double halfLevel = rPeak * 0.5;

            size_t lo = bestIdx;
            while (lo > 0 && ((bestIsCut && residualDb[lo - 1] >= halfLevel) ||
                              (!bestIsCut && residualDb[lo - 1] <= halfLevel))) {
                --lo;
            }
            size_t hi = bestIdx;
            while (hi + 1 < n && ((bestIsCut && residualDb[hi + 1] >= halfLevel) ||
                                  (!bestIsCut && residualDb[hi + 1] <= halfLevel))) {
                ++hi;
            }
            const double fLo = std::max(15.0, freqsHz[lo]);
            const double fHi = std::max(fLo * 1.05, freqsHz[hi]);
            const double bwOct = std::max(0.10, std::log2(fHi / fLo));
            const double rawQ = 1.0 / (2.0 * std::sinh(0.34657359027997264 * bwOct)); // ln(2)/2

            double gainDb = 0.0;
            double q = 4.0;
            if (bestIsCut) {
                gainDb = std::clamp(-rPeak, kMaxCutDb, 0.0);
                q = std::clamp(rawQ, 2.0, 10.0);
            } else {
                // Only boost broad moderate dips (Q <= 4.0).
                if (rawQ > 4.0) continue;
                gainDb = std::clamp(-rPeak * 0.85, 0.0, kMaxBoostDb);
                q = std::clamp(rawQ, 1.0, 4.0);
            }

            RoomEqBand band{0, static_cast<float>(fc), static_cast<float>(gainDb), static_cast<float>(q)};
            result.bands.push_back(band);
            for (size_t i = 0; i < n; ++i) {
                residualDb[i] += biquadMagnitudeDb(band, sampleRate, freqsHz[i]);
            }
        }

        // Stage 2: smooth >= 250 Hz minimum-phase FIR residual via pffft.
        std::vector<double> firTargetDb(n, 0.0);
        constexpr double kSigmaOct = 1.0 / 12.0; // ~1/6-octave Gaussian smoothing
        for (size_t i = 0; i < n; ++i) {
            const double logFi = std::log2(std::max(1.0, freqsHz[i]));
            double num = 0.0;
            double den = 0.0;
            for (size_t j = 0; j < n; ++j) {
                const double dOct = std::log2(std::max(1.0, freqsHz[j])) - logFi;
                if (std::fabs(dOct) > 0.5) continue;
                const double w = std::exp(-0.5 * (dOct / kSigmaOct) * (dOct / kSigmaOct));
                num += w * (-residualDb[j]);
                den += w;
            }
            double smoothed = (den > 1e-12) ? (num / den) : 0.0;

            // Smooth raised-cosine crossover ramp from 180 Hz (0.0) to 300 Hz (1.0), 0.5 @ 240 Hz.
            const double f = freqsHz[i];
            double weight = 1.0;
            if (f <= 180.0) {
                weight = 0.0;
            } else if (f < 300.0) {
                weight = 0.5 - 0.5 * std::cos(kPi * (f - 180.0) / 120.0);
            }
            smoothed *= weight;
            smoothed = std::clamp(smoothed, -9.0, kMaxBoostDb);

            // Strictly protect deep narrow nulls (< -6 dB) from FIR boosting.
            for (size_t j = 0; j < n; ++j) {
                if (nullProtected[j] && std::fabs(std::log2(std::max(1.0, freqsHz[j]) / std::max(1.0, f))) < 0.16) {
                    if (smoothed > 0.0) smoothed = 0.0;
                    break;
                }
            }
            firTargetDb[i] = smoothed;
        }

        result.firTaps = buildMinimumPhaseFir(freqsHz, firTargetDb, firTaps, sampleRate);

        // Stage 3: analytical peak positive gain scanner (20 Hz - 20 kHz).
        result.preampDb = computeSafePreampDb(result.bands, result.firTaps, sampleRate, &result.maxPeakBoostDb);
        return result;
    }
};

} // namespace soundbrain::dsp
