/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.audio

import com.metrolist.shared.equalizer.FilterType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val ROOM_CAL_SAMPLE_RATE = 48_000
const val ROOM_CAL_NOISE_BASELINE_SEC = 0.40
const val ROOM_CAL_SYNC_CHIRP_SEC = 0.15
const val ROOM_CAL_GUARD_GAP_SEC = 0.25
const val ROOM_CAL_LOG_SWEEP_SEC = 4.00
const val ROOM_CAL_TAIL_SEC = 0.60
const val ROOM_CAL_EXTRA_RECORD_MARGIN_SEC = 1.10

const val ROOM_CAL_SWEEP_F1_HZ = 40.0
const val ROOM_CAL_SWEEP_F2_HZ = 16_000.0
const val ROOM_CAL_SYNC_F1_HZ = 1_000.0
const val ROOM_CAL_SYNC_F2_HZ = 4_000.0
const val ROOM_CAL_SWEEP_AMPLITUDE = 0.35

const val ROOM_CAL_MAX_BANDS = 8
const val ROOM_CAL_MAX_CUT_DB = -8.0
const val ROOM_CAL_MAX_BOOST_DB = 3.0
const val ROOM_CAL_NULL_SKIP_DB = -10.0
const val ROOM_CAL_MIN_Q = 0.8
const val ROOM_CAL_MAX_Q = 4.5
const val ROOM_CAL_CURVE_POINTS = 64
const val ROOM_CAL_CURVE_MIN_HZ = 50.0
const val ROOM_CAL_CURVE_MAX_HZ = 10_000.0

enum class RoomCalibrationConfidence {
    GOOD,
    FAIR,
    LOW_SNR_RETRY,
}

data class RoomCalibrationResult(
    val deviceKey: String,
    val snrDb: Double,
    val detectedLatencyMs: Double,
    val clipped: Boolean,
    val clippedSampleCount: Int,
    val micSource: String,
    val rawCurveHz: List<Double>,
    val rawCurveDb: List<Double>,
    val correctedCurveDb: List<Double>,
    val profile: SavedDeviceEqProfile,
    val peakCutMaxDb: Double,
    val confidence: RoomCalibrationConfidence,
    val residualRmsBeforeDb: Double,
    val residualRmsAfterDb: Double,
    val syncCorrelation: Double = 0.0,
    val syncPeakToMedian: Double = 0.0,
    val noiseFloorDb: Double = -100.0,
    val sweepLevelDb: Double = -100.0,
)

/**
 * Pure-KMP, zero-dependency acoustic room/speaker calibration engine using:
 *  - Linear `1–4 kHz` sync chirp + FFT normalized cross-correlation for Bluetooth A2DP latency alignment
 *  - Farina exponential logarithmic sine sweep (`40 Hz–16 kHz`) + amplitude-compensated inverse deconvolution
 *  - Asymmetric `[-5 ms, +250 ms]` Tukey-style IR windowing & `32,768`-pt Radix-2 FFT magnitude
 *  - `1/3`-octave psychoacoustic smoothing (`50 Hz–10 kHz`) normalized to median `[200 Hz, 2.5 kHz]`
 *  - Conservative peak-cut-biased 8-band RBJ solver (`-8.0 dB` cuts, `+3.0 dB` boosts, null skip `< -10 dB`)
 */
object RoomCalibrationEngine {
    val noiseBaselineSamples: Int = (ROOM_CAL_NOISE_BASELINE_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()
    val syncChirpSamples: Int = (ROOM_CAL_SYNC_CHIRP_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()
    val guardGapSamples: Int = (ROOM_CAL_GUARD_GAP_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()
    val sweepSamples: Int = (ROOM_CAL_LOG_SWEEP_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()
    val tailSamples: Int = (ROOM_CAL_TAIL_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()

    val syncChirpStartSample: Int = noiseBaselineSamples
    val sweepStartSample: Int = noiseBaselineSamples + syncChirpSamples + guardGapSamples
    val totalProbeSamples: Int = sweepStartSample + sweepSamples + tailSamples
    val totalRecordSamples: Int =
        totalProbeSamples + (ROOM_CAL_EXTRA_RECORD_MARGIN_SEC * ROOM_CAL_SAMPLE_RATE).roundToInt()

    private const val IR_FFT_SIZE = 32_768
    private const val CLIP_THRESHOLD = 0.98f
    private const val MAX_CLIPPED_SAMPLES = 20
    private const val MAX_LATENCY_SEARCH_MS = 1_000.0
    private const val MIN_SYNC_CORRELATION = 0.08
    private const val MIN_REVERB_SYNC_CORRELATION = 0.022
    private const val MIN_SYNC_PEAK_TO_MEDIAN = 8.0
    private const val SNR_GOOD_DB = 22.0
    private const val SNR_FAIR_DB = 15.0

    /** Generates the safe `-12 dBFS` RMS / `0.35` peak mono calibration probe (`48 kHz`). */
    fun generateProbeSignal(sampleRate: Int = ROOM_CAL_SAMPLE_RATE): FloatArray {
        val noiseLen = (ROOM_CAL_NOISE_BASELINE_SEC * sampleRate).roundToInt()
        val syncLen = (ROOM_CAL_SYNC_CHIRP_SEC * sampleRate).roundToInt()
        val guardLen = (ROOM_CAL_GUARD_GAP_SEC * sampleRate).roundToInt()
        val swpLen = (ROOM_CAL_LOG_SWEEP_SEC * sampleRate).roundToInt()
        val tlLen = (ROOM_CAL_TAIL_SEC * sampleRate).roundToInt()
        val probe = FloatArray(noiseLen + syncLen + guardLen + swpLen + tlLen)

        val sync = generateSyncChirp(sampleRate, syncLen)
        sync.copyInto(probe, destinationOffset = noiseLen)

        val sweep = generateLogSweep(sampleRate, swpLen)
        sweep.copyInto(probe, destinationOffset = noiseLen + syncLen + guardLen)

        return probe
    }

    internal fun generateSyncChirp(
        sampleRate: Int = ROOM_CAL_SAMPLE_RATE,
        length: Int = (ROOM_CAL_SYNC_CHIRP_SEC * sampleRate).roundToInt(),
    ): FloatArray {
        val out = FloatArray(length)
        val duration = length.toDouble() / sampleRate
        val slope = (ROOM_CAL_SYNC_F2_HZ - ROOM_CAL_SYNC_F1_HZ) / duration
        val taper = (0.005 * sampleRate).roundToInt().coerceAtLeast(1)
        for (i in 0 until length) {
            val t = i.toDouble() / sampleRate
            val phase = 2.0 * PI * (ROOM_CAL_SYNC_F1_HZ * t + 0.5 * slope * t * t)
            val env = cosineTaper(i, length, taper)
            out[i] = (ROOM_CAL_SWEEP_AMPLITUDE * env * sin(phase)).toFloat()
        }
        return out
    }

    internal fun generateLogSweep(
        sampleRate: Int = ROOM_CAL_SAMPLE_RATE,
        length: Int = (ROOM_CAL_LOG_SWEEP_SEC * sampleRate).roundToInt(),
    ): FloatArray {
        val out = FloatArray(length)
        val duration = length.toDouble() / sampleRate
        val ratio = ROOM_CAL_SWEEP_F2_HZ / ROOM_CAL_SWEEP_F1_HZ
        val r = ln(ratio)
        val k = 2.0 * PI * ROOM_CAL_SWEEP_F1_HZ * duration / r
        val taper = (0.020 * sampleRate).roundToInt().coerceAtLeast(1)
        for (i in 0 until length) {
            val t = i.toDouble() / sampleRate
            val phase = k * (exp(t * r / duration) - 1.0)
            val env = cosineTaper(i, length, taper)
            out[i] = (ROOM_CAL_SWEEP_AMPLITUDE * env * sin(phase)).toFloat()
        }
        return out
    }

    private fun cosineTaper(
        index: Int,
        length: Int,
        taperSamples: Int,
    ): Double =
        when {
            index < taperSamples -> 0.5 * (1.0 - cos(PI * index / taperSamples))
            index >= length - taperSamples -> 0.5 * (1.0 - cos(PI * (length - 1 - index) / taperSamples))
            else -> 1.0
        }

    /**
     * Analyzes a mono `48 kHz` recording of [generateProbeSignal] played through a speaker/BT route.
     */
    fun analyze(
        recorded: FloatArray,
        deviceKey: String,
        micSource: String,
        sampleRate: Int = ROOM_CAL_SAMPLE_RATE,
    ): RoomCalibrationResult {
        val fs = sampleRate.coerceAtLeast(8_000)
        val noiseLen = (ROOM_CAL_NOISE_BASELINE_SEC * fs).roundToInt()
        val syncLen = (ROOM_CAL_SYNC_CHIRP_SEC * fs).roundToInt()
        val guardLen = (ROOM_CAL_GUARD_GAP_SEC * fs).roundToInt()
        val swpLen = (ROOM_CAL_LOG_SWEEP_SEC * fs).roundToInt()
        val tlLen = (ROOM_CAL_TAIL_SEC * fs).roundToInt()

        val syncStart = noiseLen
        val sweepStart = noiseLen + syncLen + guardLen

        var clippedCount = 0
        for (s in recorded) {
            if (abs(s) > CLIP_THRESHOLD) clippedCount++
        }
        val clipped = clippedCount > MAX_CLIPPED_SAMPLES

        val noiseStartIdx = (0.04 * fs).roundToInt().coerceAtMost(recorded.size)
        val noiseEndIdx = (0.38 * fs).roundToInt().coerceAtMost(recorded.size)
        val noiseRms = computeRobustNoiseRms(recorded, noiseStartIdx, noiseEndIdx, fs)
        val noiseFloorDb = 20.0 * log10(noiseRms.coerceAtLeast(1e-6))

        val syncChirp = generateSyncChirp(fs, syncLen)
        val maxLagSamples = (MAX_LATENCY_SEARCH_MS * 0.001 * fs).roundToInt()
        val lagResult =
            detectLatencyByCrossCorrelation(
                recorded = recorded,
                syncChirp = syncChirp,
                expectedStart = syncStart,
                maxLagSamples = maxLagSamples,
            )
        val detectedLagSamples = lagResult.lagSamples
        val detectedLatencyMs = detectedLagSamples * 1000.0 / fs

        val alignedSweepStart = (sweepStart + detectedLagSamples).coerceIn(0, recorded.size)
        val alignedSweepEnd = (alignedSweepStart + swpLen).coerceIn(alignedSweepStart, recorded.size)
        val sweepRms = computeRms(recorded, alignedSweepStart, alignedSweepEnd)
        val sweepLevelDb = 20.0 * log10(sweepRms.coerceAtLeast(1e-6))
        val snrDb =
            if (sweepRms <= 1e-9 || alignedSweepEnd - alignedSweepStart < swpLen / 2) {
                0.0
            } else {
                val estSignalPower = (sweepRms * sweepRms - noiseRms * noiseRms).coerceAtLeast(sweepRms * sweepRms * 0.01)
                (10.0 * log10(estSignalPower / (noiseRms * noiseRms).coerceAtLeast(1e-18))).coerceIn(-20.0, 96.0)
            }

        val recSegmentLen = (swpLen + tlLen).coerceAtMost((recorded.size - alignedSweepStart).coerceAtLeast(0))
        val recSegment =
            if (recSegmentLen > 0) {
                recorded.copyOfRange(alignedSweepStart, alignedSweepStart + recSegmentLen)
            } else {
                FloatArray(0)
            }

        val curveHz = buildLogCurveFrequencies(ROOM_CAL_CURVE_POINTS, ROOM_CAL_CURVE_MIN_HZ, ROOM_CAL_CURVE_MAX_HZ)
        if (recSegment.size < swpLen / 2) {
            return emptyFallbackResult(
                deviceKey = deviceKey,
                micSource = micSource,
                snrDb = snrDb,
                latencyMs = detectedLatencyMs,
                clipped = clipped,
                clippedCount = clippedCount,
                curveHz = curveHz,
                syncCorrelation = lagResult.correlation,
                syncPeakToMedian = lagResult.peakToMedianRatio,
                noiseFloorDb = noiseFloorDb,
                sweepLevelDb = sweepLevelDb,
            )
        }

        // Farina deconvolution: convolve aligned recording with amplitude-compensated reversed sweep.
        val sweep = generateLogSweep(fs, swpLen)
        val ir = deconvolveFarina(recSegment, sweep, fs)
        val windowedIr = windowImpulseResponse(ir, expectedPeakIndex = swpLen - 1, sampleRate = fs)

        // 32,768-pt FFT magnitude + 1/3-octave psychoacoustic smoothing.
        val magDb = computeIrMagnitudeDb(windowedIr, IR_FFT_SIZE)
        val rawSmoothed = smoothThirdOctave(magDb, IR_FFT_SIZE, fs, curveHz)
        val refDb = medianInBand(curveHz, rawSmoothed, 200.0, 2_500.0)
        val normalizedCurve = rawSmoothed.map { (it - refDb).coerceIn(-30.0, 24.0) }

        val bands = solveConservativeRoomEq(curveHz, normalizedCurve, fs)
        val preampDb = AutoEqParametricParser.computeSafeNegativePreamp(bands, fs)
        val correctedCurve =
            curveHz.mapIndexed { idx, freq ->
                normalizedCurve[idx] + AutoEqParametricParser.evaluateCombinedMagnitudeDb(bands, freq, fs.toDouble())
            }

        val rmsBefore = computeRmsInRange(curveHz, normalizedCurve, 55.0, 8_000.0)
        val rmsAfter = computeRmsInRange(curveHz, correctedCurve, 55.0, 8_000.0)
        val peakCutMax = bands.minOfOrNull { it.gainDb }?.coerceAtMost(0.0) ?: 0.0

        val syncLocked =
            lagResult.correlation >= MIN_SYNC_CORRELATION ||
                (lagResult.correlation >= MIN_REVERB_SYNC_CORRELATION && lagResult.peakToMedianRatio >= MIN_SYNC_PEAK_TO_MEDIAN)

        val confidence =
            when {
                clipped -> RoomCalibrationConfidence.LOW_SNR_RETRY
                snrDb < SNR_FAIR_DB -> RoomCalibrationConfidence.LOW_SNR_RETRY
                !syncLocked -> RoomCalibrationConfidence.LOW_SNR_RETRY
                snrDb < SNR_GOOD_DB -> RoomCalibrationConfidence.FAIR
                else -> RoomCalibrationConfidence.GOOD
            }

        val profile =
            SavedDeviceEqProfile(
                name = "Room EQ",
                preampDb = preampDb,
                bands = bands,
                source = "RoomCal",
                originalBandCount = bands.size,
            )

        return RoomCalibrationResult(
            deviceKey = deviceKey,
            snrDb = snrDb,
            detectedLatencyMs = detectedLatencyMs,
            clipped = clipped,
            clippedSampleCount = clippedCount,
            micSource = micSource,
            rawCurveHz = curveHz,
            rawCurveDb = normalizedCurve,
            correctedCurveDb = correctedCurve,
            profile = profile,
            peakCutMaxDb = peakCutMax,
            confidence = confidence,
            residualRmsBeforeDb = rmsBefore,
            residualRmsAfterDb = rmsAfter,
            syncCorrelation = lagResult.correlation,
            syncPeakToMedian = lagResult.peakToMedianRatio,
            noiseFloorDb = noiseFloorDb,
            sweepLevelDb = sweepLevelDb,
        )
    }

    private data class LagResult(
        val lagSamples: Int,
        val correlation: Double,
        val peakToMedianRatio: Double,
    )

    private fun detectLatencyByCrossCorrelation(
        recorded: FloatArray,
        syncChirp: FloatArray,
        expectedStart: Int,
        maxLagSamples: Int,
    ): LagResult {
        if (recorded.isEmpty() || syncChirp.isEmpty()) return LagResult(0, 0.0, 0.0)
        val searchEnd = (expectedStart + syncChirp.size + maxLagSamples).coerceAtMost(recorded.size)
        val searchStart = expectedStart.coerceAtMost(searchEnd)
        val segLen = searchEnd - searchStart
        if (segLen < syncChirp.size / 2) return LagResult(0, 0.0, 0.0)

        val fftSize = nextPowerOfTwo(segLen + syncChirp.size)
        val sigRe = DoubleArray(fftSize)
        val sigIm = DoubleArray(fftSize)
        val refRe = DoubleArray(fftSize)
        val refIm = DoubleArray(fftSize)

        var chirpEnergy = 0.0
        for (i in 0 until segLen) {
            sigRe[i] = recorded[searchStart + i].toDouble()
        }
        // Time-reverse the chirp so circular convolution computes cross-correlation.
        for (i in syncChirp.indices) {
            val v = syncChirp[syncChirp.size - 1 - i].toDouble()
            refRe[i] = v
            chirpEnergy += v * v
        }

        fftInPlace(sigRe, sigIm, inverse = false)
        fftInPlace(refRe, refIm, inverse = false)

        for (i in 0 until fftSize) {
            val ar = sigRe[i]
            val ai = sigIm[i]
            val br = refRe[i]
            val bi = refIm[i]
            sigRe[i] = ar * br - ai * bi
            sigIm[i] = ar * bi + ai * br
        }
        fftInPlace(sigRe, sigIm, inverse = true)

        // Peak at index (syncChirp.size - 1 + lag) corresponds to lag samples after expectedStart.
        val baseOffset = syncChirp.size - 1
        val maxSearchLag = maxLagSamples.coerceAtMost((fftSize - 1 - baseOffset).coerceAtLeast(0))
        var bestLag = 0
        var bestAbs = 0.0
        for (lag in 0..maxSearchLag) {
            val c = abs(sigRe[baseOffset + lag])
            if (c > bestAbs) {
                bestAbs = c
                bestLag = lag
            }
        }

        // Compute median correlation magnitude across search lags (stride 16 for speed).
        val stride = 16
        val sampleCount = (maxSearchLag / stride) + 1
        val sampled = DoubleArray(sampleCount)
        var idx = 0
        var lag = 0
        while (lag <= maxSearchLag && idx < sampleCount) {
            sampled[idx++] = abs(sigRe[baseOffset + lag])
            lag += stride
        }
        sampled.sort(0, idx)
        val medianAbs = if (idx > 0) sampled[idx / 2].coerceAtLeast(1e-18) else 1e-18
        val peakToMedian = (bestAbs / medianAbs).coerceIn(0.0, 999.0)

        // Normalized correlation against local window energy.
        val winStart = (searchStart + bestLag).coerceIn(0, recorded.size)
        val winEnd = (winStart + syncChirp.size).coerceIn(winStart, recorded.size)
        var localEnergy = 0.0
        for (i in winStart until winEnd) {
            val v = recorded[i].toDouble()
            localEnergy += v * v
        }
        val denom = sqrt((chirpEnergy * localEnergy).coerceAtLeast(1e-24))
        val normalizedCorr = (bestAbs / denom).coerceIn(0.0, 1.0)
        return LagResult(bestLag, normalizedCorr, peakToMedian)
    }

    internal fun deconvolveFarina(
        recordedSegment: FloatArray,
        sweep: FloatArray,
        sampleRate: Int,
    ): DoubleArray {
        val swpLen = sweep.size
        val duration = swpLen.toDouble() / sampleRate
        val r = ln(ROOM_CAL_SWEEP_F2_HZ / ROOM_CAL_SWEEP_F1_HZ)
        val fftSize = nextPowerOfTwo(recordedSegment.size + swpLen)

        val sigRe = DoubleArray(fftSize)
        val sigIm = DoubleArray(fftSize)
        val invRe = DoubleArray(fftSize)
        val invIm = DoubleArray(fftSize)

        for (i in recordedSegment.indices) {
            sigRe[i] = recordedSegment[i].toDouble()
        }

        // Farina inverse filter: time-reversed sweep weighted by exp((t - T) * R / T) = f(t) / f2.
        var invEnergy = 0.0
        for (k in 0 until swpLen) {
            val t = k.toDouble() / sampleRate
            val weight = exp((t - duration) * r / duration)
            val v = sweep[k].toDouble() * weight
            invRe[swpLen - 1 - k] = v
            invEnergy += v * v
        }

        fftInPlace(sigRe, sigIm, inverse = false)
        fftInPlace(invRe, invIm, inverse = false)
        for (i in 0 until fftSize) {
            val ar = sigRe[i]
            val ai = sigIm[i]
            val br = invRe[i]
            val bi = invIm[i]
            sigRe[i] = ar * br - ai * bi
            sigIm[i] = ar * bi + ai * br
        }
        fftInPlace(sigRe, sigIm, inverse = true)

        val scale = if (invEnergy > 1e-18) 1.0 / invEnergy else 1.0
        val outLen = (recordedSegment.size + swpLen - 1).coerceAtMost(fftSize)
        val ir = DoubleArray(outLen)
        for (i in 0 until outLen) {
            ir[i] = sigRe[i] * scale
        }
        return ir
    }

    private fun windowImpulseResponse(
        ir: DoubleArray,
        expectedPeakIndex: Int,
        sampleRate: Int,
    ): DoubleArray {
        val searchHalf = (0.040 * sampleRate).roundToInt()
        val lo = (expectedPeakIndex - searchHalf).coerceIn(0, ir.lastIndex)
        val hi = (expectedPeakIndex + searchHalf).coerceIn(lo, ir.lastIndex)
        var peakIdx = expectedPeakIndex.coerceIn(0, ir.lastIndex)
        var peakAbs = 0.0
        for (i in lo..hi) {
            val a = abs(ir[i])
            if (a > peakAbs) {
                peakAbs = a
                peakIdx = i
            }
        }

        val preSamples = (0.012 * sampleRate).roundToInt()
        val preFadeSamples = (0.008 * sampleRate).roundToInt()
        val postSamples = (0.250 * sampleRate).roundToInt()
        val fadeOutSamples = (0.050 * sampleRate).roundToInt()
        val totalLen = (preSamples + postSamples).coerceAtMost(IR_FFT_SIZE)
        val out = DoubleArray(IR_FFT_SIZE)

        val start = peakIdx - preSamples
        for (i in 0 until totalLen) {
            val srcIdx = start + i
            if (srcIdx !in ir.indices) continue
            val win =
                when {
                    i < preFadeSamples -> 0.5 * (1.0 - cos(PI * i / preFadeSamples.coerceAtLeast(1)))
                    i >= totalLen - fadeOutSamples ->
                        0.5 * (1.0 - cos(PI * (totalLen - 1 - i) / fadeOutSamples.coerceAtLeast(1)))
                    else -> 1.0
                }
            out[i] = ir[srcIdx] * win
        }
        return out
    }

    private fun computeIrMagnitudeDb(
        windowedIr: DoubleArray,
        fftSize: Int,
    ): DoubleArray {
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        windowedIr.copyInto(re, endIndex = windowedIr.size.coerceAtMost(fftSize))
        fftInPlace(re, im, inverse = false)
        val bins = fftSize / 2 + 1
        val magDb = DoubleArray(bins)
        for (k in 0 until bins) {
            val magSq = (re[k] * re[k] + im[k] * im[k]).coerceAtLeast(1e-24)
            magDb[k] = 10.0 * log10(magSq)
        }
        return magDb
    }

    private fun smoothThirdOctave(
        magDb: DoubleArray,
        fftSize: Int,
        sampleRate: Int,
        curveHz: List<Double>,
    ): List<Double> {
        val binHz = sampleRate.toDouble() / fftSize
        val halfRatio = 2.0.pow(1.0 / 6.0)
        return curveHz.map { fc ->
            val loBin = ((fc / halfRatio) / binHz).roundToInt().coerceIn(1, magDb.lastIndex)
            val hiBin = ((fc * halfRatio) / binHz).roundToInt().coerceIn(loBin, magDb.lastIndex)
            var powerSum = 0.0
            val count = hiBin - loBin + 1
            for (b in loBin..hiBin) {
                powerSum += 10.0.pow(magDb[b] / 10.0)
            }
            10.0 * log10((powerSum / count).coerceAtLeast(1e-24))
        }
    }

    private fun medianInBand(
        hz: List<Double>,
        db: List<Double>,
        fLo: Double,
        fHi: Double,
    ): Double {
        val values =
            hz
                .zip(db)
                .filter { it.first in fLo..fHi }
                .map { it.second }
                .sorted()
        if (values.isEmpty()) return db.average()
        val mid = values.size / 2
        return if (values.size % 2 == 0) (values[mid - 1] + values[mid]) * 0.5 else values[mid]
    }

    /**
     * Greedy peak-cut-biased Room EQ solver:
     *  - Max 8 `PK` filters (`Q in [0.8, 4.5]`)
     *  - Cuts up to `-8.0 dB` (prioritized first to tame room booms/glare)
     *  - Boosts capped at `+3.0 dB`, strictly skipping raw acoustic nulls `< -10.0 dB`
     */
    internal fun solveConservativeRoomEq(
        curveHz: List<Double>,
        rawDb: List<Double>,
        sampleRate: Int,
    ): List<SavedDeviceEqBand> {
        val residual = rawDb.toMutableList()
        val chosen = mutableListOf<SavedDeviceEqBand>()
        val usedIndices = mutableSetOf<Int>()

        for (iter in 0 until ROOM_CAL_MAX_BANDS) {
            val prevRms = computeRmsInRange(curveHz, residual, 55.0, 8_000.0)
            var candidateIdx = -1
            var candidateScore = 0.0
            var candidateIsCut = true

            // Pass 1: find prominent positive peak (room boom / glare).
            for (i in curveHz.indices) {
                val f = curveHz[i]
                if (f < 55.0 || f > 8_500.0) continue
                if (isTooClose(f, chosen)) continue
                if (i in usedIndices) continue
                val v = residual[i]
                if (v > 1.5 && v > candidateScore) {
                    candidateScore = v
                    candidateIdx = i
                    candidateIsCut = true
                }
            }

            // Pass 2: if no major peak remains, fill gentle non-null dips (never deep nulls < -10 dB or their flanks).
            if (candidateIdx < 0) {
                for (i in curveHz.indices) {
                    val f = curveHz[i]
                    if (f < 70.0 || f > 7_500.0) continue
                    if (isNearDeepNull(curveHz, rawDb, i)) continue
                    if (isTooClose(f, chosen)) continue
                    if (i in usedIndices) continue
                    val dip = -residual[i]
                    if (dip > 2.0 && dip > candidateScore) {
                        candidateScore = dip
                        candidateIdx = i
                        candidateIsCut = false
                    }
                }
            }

            if (candidateIdx < 0) break
            val fc = curveHz[candidateIdx]
            val targetGain =
                if (candidateIsCut) {
                    (-residual[candidateIdx]).coerceIn(ROOM_CAL_MAX_CUT_DB, -1.0)
                } else {
                    (-residual[candidateIdx]).coerceIn(1.0, ROOM_CAL_MAX_BOOST_DB)
                }
            val estimatedQ = estimateBandQ(curveHz, residual, candidateIdx, isCut = candidateIsCut)
            val roundedFreq = fc.roundToInt().toDouble().coerceIn(MIN_AUTOEQ_FREQ_HZ, sampleRate * 0.45)
            val roundedGain = (targetGain * 10.0).roundToInt() / 10.0
            val roundedQ = (estimatedQ * 100.0).roundToInt() / 100.0
            val band =
                SavedDeviceEqBand(
                    frequencyHz = roundedFreq,
                    gainDb = roundedGain,
                    q = roundedQ,
                    filterType = FilterType.PK,
                )

            val nextResidual =
                curveHz.mapIndexed { idx, freq ->
                    residual[idx] + AutoEqParametricParser.evaluateCombinedMagnitudeDb(listOf(band), freq, sampleRate.toDouble())
                }
            val nextRms = computeRmsInRange(curveHz, nextResidual, 55.0, 8_000.0)
            if (prevRms - nextRms < 0.20) {
                usedIndices += candidateIdx
                continue
            }

            chosen += band
            usedIndices += candidateIdx
            for (idx in residual.indices) residual[idx] = nextResidual[idx]
        }

        return chosen.sortedBy { it.frequencyHz }
    }

    private fun isNearDeepNull(
        curveHz: List<Double>,
        rawDb: List<Double>,
        idx: Int,
    ): Boolean {
        val fc = curveHz[idx]
        val guardRatio = 2.0.pow(1.0 / 3.0) // +/- 1/3 octave guard prevents boosting null flanks
        val lo = fc / guardRatio
        val hi = fc * guardRatio
        for (j in curveHz.indices) {
            if (curveHz[j] in lo..hi && rawDb[j] < ROOM_CAL_NULL_SKIP_DB) {
                return true
            }
        }
        return false
    }

    private fun isTooClose(
        freqHz: Double,
        existing: List<SavedDeviceEqBand>,
    ): Boolean {
        val minRatio = 2.0.pow(1.0 / 6.0)
        return existing.any { b ->
            val ratio = if (freqHz > b.frequencyHz) freqHz / b.frequencyHz else b.frequencyHz / freqHz
            ratio < minRatio
        }
    }

    private fun estimateBandQ(
        curveHz: List<Double>,
        residual: List<Double>,
        peakIdx: Int,
        isCut: Boolean,
    ): Double {
        val peakVal = residual[peakIdx]
        val halfVal = peakVal * 0.5
        var loIdx = peakIdx
        while (loIdx > 0) {
            val v = residual[loIdx - 1]
            if (if (isCut) v <= halfVal else v >= halfVal) break
            loIdx--
        }
        var hiIdx = peakIdx
        while (hiIdx < residual.lastIndex) {
            val v = residual[hiIdx + 1]
            if (if (isCut) v <= halfVal else v >= halfVal) break
            hiIdx++
        }
        val bwHz = (curveHz[hiIdx] - curveHz[loIdx]).coerceAtLeast(curveHz[peakIdx] / ROOM_CAL_MAX_Q)
        return (curveHz[peakIdx] / bwHz).coerceIn(ROOM_CAL_MIN_Q, ROOM_CAL_MAX_Q)
    }

    private fun emptyFallbackResult(
        deviceKey: String,
        micSource: String,
        snrDb: Double,
        latencyMs: Double,
        clipped: Boolean,
        clippedCount: Int,
        curveHz: List<Double>,
        syncCorrelation: Double = 0.0,
        syncPeakToMedian: Double = 0.0,
        noiseFloorDb: Double = -100.0,
        sweepLevelDb: Double = -100.0,
    ): RoomCalibrationResult {
        val zeros = List(curveHz.size) { 0.0 }
        return RoomCalibrationResult(
            deviceKey = deviceKey,
            snrDb = snrDb,
            detectedLatencyMs = latencyMs,
            clipped = clipped,
            clippedSampleCount = clippedCount,
            micSource = micSource,
            rawCurveHz = curveHz,
            rawCurveDb = zeros,
            correctedCurveDb = zeros,
            profile = SavedDeviceEqProfile(name = "Room EQ", preampDb = 0.0, bands = emptyList(), source = "RoomCal"),
            peakCutMaxDb = 0.0,
            confidence = RoomCalibrationConfidence.LOW_SNR_RETRY,
            residualRmsBeforeDb = 0.0,
            residualRmsAfterDb = 0.0,
            syncCorrelation = syncCorrelation,
            syncPeakToMedian = syncPeakToMedian,
            noiseFloorDb = noiseFloorDb,
            sweepLevelDb = sweepLevelDb,
        )
    }

    /**
     * Splits the noise baseline into 50 ms sub-windows and takes the lower-quartile RMS so a
     * brief screen-tap click or lingering BT fade-out pop cannot poison the room floor, while
     * genuinely loud steady ambient noise still triggers `LOW_SNR_RETRY`.
     */
    private fun computeRobustNoiseRms(
        samples: FloatArray,
        start: Int,
        end: Int,
        sampleRate: Int,
    ): Double {
        if (end <= start) return 0.0
        val winLen = (0.050 * sampleRate).roundToInt().coerceAtLeast(64)
        val total = end - start
        if (total < winLen * 2) return computeRms(samples, start, end)
        val windows = mutableListOf<Double>()
        var pos = start
        while (pos + winLen <= end) {
            windows += computeRms(samples, pos, pos + winLen)
            pos += winLen
        }
        windows.sort()
        val idx = (windows.size / 4).coerceIn(0, windows.lastIndex)
        return windows[idx]
    }

    private fun buildLogCurveFrequencies(
        points: Int,
        fMin: Double,
        fMax: Double,
    ): List<Double> =
        List(points) { i ->
            val frac = i.toDouble() / (points - 1).coerceAtLeast(1)
            fMin * (fMax / fMin).pow(frac)
        }

    private fun computeRms(
        samples: FloatArray,
        start: Int,
        end: Int,
    ): Double {
        if (end <= start) return 0.0
        var sumSq = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (end - start))
    }

    private fun computeRmsInRange(
        hz: List<Double>,
        db: List<Double>,
        fLo: Double,
        fHi: Double,
    ): Double {
        var sumSq = 0.0
        var count = 0
        for (i in hz.indices) {
            if (hz[i] in fLo..fHi) {
                sumSq += db[i] * db[i]
                count++
            }
        }
        return if (count > 0) sqrt(sumSq / count) else 0.0
    }

    internal fun nextPowerOfTwo(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /** Iterative in-place Cooley-Tukey Radix-2 FFT. [real.size] must be a power of 2. */
    internal fun fftInPlace(
        real: DoubleArray,
        imag: DoubleArray,
        inverse: Boolean,
    ) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        val angleSign = if (inverse) 2.0 * PI else -2.0 * PI
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = angleSign / len
            val wStepRe = cos(ang)
            val wStepIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uIdx = i + k
                    val vIdx = uIdx + half
                    val vr = real[vIdx] * wRe - imag[vIdx] * wIm
                    val vi = real[vIdx] * wIm + imag[vIdx] * wRe
                    real[vIdx] = real[uIdx] - vr
                    imag[vIdx] = imag[uIdx] - vi
                    real[uIdx] += vr
                    imag[uIdx] += vi
                    val nextWRe = wRe * wStepRe - wIm * wStepIm
                    wIm = wRe * wStepIm + wIm * wStepRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1.0 / n
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }
}
