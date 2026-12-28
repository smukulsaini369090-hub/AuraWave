/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

private const val BS1770_SHELF_F0_HZ = 1681.974450955533
private const val BS1770_SHELF_GAIN_DB = 3.999843853973347
private const val BS1770_SHELF_Q = 0.7071752369554196
private const val BS1770_RLB_F0_HZ = 38.13547087602444
private const val BS1770_RLB_Q = 0.5003270373238773

private const val BS1770_OFFSET_DB = -0.691
private const val LUFS_FLOOR_DB = -96f
private const val LUFS_SILENCE_GATE_DB = -55.0
private const val LUFS_SILENCE_GATE_POWER = 3.706807e-6 // 10^((-55.0 - (-0.691)) / 10)
private const val DENORMAL_EPS = 1e-18

/**
 * Pure-KMP, zero-allocation **ITU-R BS.1770-4** K-weighted loudness meter (`400 ms` Momentary
 * and `3.0 s` Short-Term LUFS) with strict `-55 LUFS` silence gating.
 *
 * Uses exact bilinear-transformed Stage-1 head-shadow high-shelf + Stage-2 RLB high-pass filters
 * for any sample rate (`44.1 / 48 / 96 kHz`), operating on 100 ms sliding power blocks stored in
 * pre-allocated `DoubleArray` rings (zero allocations in [processFrame]).
 */
class LufsLoudnessMeter {
    private var sampleRate = 48_000
    private var blockFrames = 4_800
    private var blockCount = 0
    private var blockPowerSum = 0.0

    // Stage 1: K-weighting high-shelf (+4 dB @ 1682 Hz).
    private var s1b0 = 1.0; private var s1b1 = 0.0; private var s1b2 = 0.0
    private var s1a1 = 0.0; private var s1a2 = 0.0
    private var s1z1L = 0.0; private var s1z2L = 0.0
    private var s1z1R = 0.0; private var s1z2R = 0.0

    // Stage 2: Revised Low-frequency B-weighting (RLB) high-pass (~38 Hz).
    private var s2b0 = 1.0; private var s2b1 = 0.0; private var s2b2 = 0.0
    private var s2a1 = 0.0; private var s2a2 = 0.0
    private var s2z1L = 0.0; private var s2z2L = 0.0
    private var s2z1R = 0.0; private var s2z2R = 0.0

    // 100 ms sliding block ring buffers: 4 blocks = 400 ms Momentary, 30 blocks = 3.0 s Short-Term.
    private val momentaryRing = DoubleArray(MOMENTARY_BLOCKS)
    private var momentaryIdx = 0
    private var momentaryFilled = 0
    private var momentarySum = 0.0

    private val shortTermRing = DoubleArray(SHORT_TERM_BLOCKS)
    private var shortTermIdx = 0
    private var shortTermFilled = 0
    private var shortTermSum = 0.0

    var momentaryLufs: Float = LUFS_FLOOR_DB
        private set

    var shortTermLufs: Float = LUFS_FLOOR_DB
        private set

    /** True once at least one gated block above `-55 LUFS` has updated Short-Term LUFS. */
    var hasShortTermEstimate: Boolean = false
        private set

    fun configure(rate: Int) {
        sampleRate = rate.coerceIn(8_000, 192_000)
        blockFrames = (sampleRate * 0.100).roundToInt().coerceAtLeast(16)
        computeKWeightingCoefficients(sampleRate.toDouble())
        reset()
    }

    fun reset() {
        blockCount = 0
        blockPowerSum = 0.0
        s1z1L = 0.0; s1z2L = 0.0; s1z1R = 0.0; s1z2R = 0.0
        s2z1L = 0.0; s2z2L = 0.0; s2z1R = 0.0; s2z2R = 0.0
        momentaryRing.fill(0.0)
        momentaryIdx = 0; momentaryFilled = 0; momentarySum = 0.0
        shortTermRing.fill(0.0)
        shortTermIdx = 0; shortTermFilled = 0; shortTermSum = 0.0
        momentaryLufs = LUFS_FLOOR_DB
        shortTermLufs = LUFS_FLOOR_DB
        hasShortTermEstimate = false
    }

    /** Processes one stereo frame with zero heap allocations. */
    fun processFrame(
        left: Float,
        right: Float,
    ) {
        val xL = if (left.isFinite()) left.toDouble() else 0.0
        val xR = if (right.isFinite()) right.toDouble() else 0.0

        // Stage 1: Head-shadow high-shelf (Direct Form II Transposed).
        var yL = s1b0 * xL + s1z1L
        s1z1L = flush(s1b1 * xL - s1a1 * yL + s1z2L)
        s1z2L = flush(s1b2 * xL - s1a2 * yL)

        var yR = s1b0 * xR + s1z1R
        s1z1R = flush(s1b1 * xR - s1a1 * yR + s1z2R)
        s1z2R = flush(s1b2 * xR - s1a2 * yR)

        // Stage 2: RLB high-pass.
        val kL = s2b0 * yL + s2z1L
        s2z1L = flush(s2b1 * yL - s2a1 * kL + s2z2L)
        s2z2L = flush(s2b2 * yL - s2a2 * kL)

        val kR = s2b0 * yR + s2z1R
        s2z1R = flush(s2b1 * yR - s2a1 * kR + s2z2R)
        s2z2R = flush(s2b2 * yR - s2a2 * kR)

        // BS.1770-4 stereo channel weights: g_L = 1.0, g_R = 1.0 (sum, not average).
        blockPowerSum += kL * kL + kR * kR
        blockCount++

        if (blockCount >= blockFrames) {
            val blockMeanPower = blockPowerSum / blockCount
            blockCount = 0
            blockPowerSum = 0.0
            commitBlock(blockMeanPower)
        }
    }

    private fun commitBlock(blockMeanPower: Double) {
        if (blockMeanPower < LUFS_SILENCE_GATE_POWER) {
            // Freeze Short-Term LUFS on silence so intros/pauses never pull adaptive drive up.
            momentaryLufs = LUFS_FLOOR_DB
            return
        }

        // Momentary (400 ms sliding window over active blocks).
        momentarySum -= momentaryRing[momentaryIdx]
        momentaryRing[momentaryIdx] = blockMeanPower
        momentarySum += blockMeanPower
        momentaryIdx = (momentaryIdx + 1) % MOMENTARY_BLOCKS
        if (momentaryFilled < MOMENTARY_BLOCKS) momentaryFilled++
        val mMean = (momentarySum / momentaryFilled).coerceAtLeast(1e-18)
        momentaryLufs = powerToLufs(mMean)

        // Short-Term (3.0 s sliding window over active blocks).
        shortTermSum -= shortTermRing[shortTermIdx]
        shortTermRing[shortTermIdx] = blockMeanPower
        shortTermSum += blockMeanPower
        shortTermIdx = (shortTermIdx + 1) % SHORT_TERM_BLOCKS
        if (shortTermFilled < SHORT_TERM_BLOCKS) shortTermFilled++
        val sMean = (shortTermSum / shortTermFilled).coerceAtLeast(1e-18)
        val sLufs = powerToLufs(sMean)
        if (sLufs >= LUFS_SILENCE_GATE_DB) {
            shortTermLufs = sLufs
            hasShortTermEstimate = true
        }
    }

    private fun computeKWeightingCoefficients(fs: Double) {
        // Stage 1: Acoustic pre-filter high-shelf.
        val vh = 10.0.pow(BS1770_SHELF_GAIN_DB / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val k1 = tan(PI * BS1770_SHELF_F0_HZ / fs)
        val a01 = 1.0 + k1 / BS1770_SHELF_Q + k1 * k1
        s1b0 = (vh + vb * k1 / BS1770_SHELF_Q + k1 * k1) / a01
        s1b1 = 2.0 * (k1 * k1 - vh) / a01
        s1b2 = (vh - vb * k1 / BS1770_SHELF_Q + k1 * k1) / a01
        s1a1 = 2.0 * (k1 * k1 - 1.0) / a01
        s1a2 = (1.0 - k1 / BS1770_SHELF_Q + k1 * k1) / a01

        // Stage 2: RLB high-pass (high-frequency unity gain normalized via / a02).
        val k2 = tan(PI * BS1770_RLB_F0_HZ / fs)
        val a02 = 1.0 + k2 / BS1770_RLB_Q + k2 * k2
        s2b0 = 1.0 / a02
        s2b1 = -2.0 / a02
        s2b2 = 1.0 / a02
        s2a1 = 2.0 * (k2 * k2 - 1.0) / a02
        s2a2 = (1.0 - k2 / BS1770_RLB_Q + k2 * k2) / a02
    }

    private fun powerToLufs(meanPowerSum: Double): Float =
        (BS1770_OFFSET_DB + 10.0 * log10(meanPowerSum.coerceAtLeast(1e-18)))
            .toFloat()
            .coerceIn(LUFS_FLOOR_DB, 24f)

    private fun flush(v: Double): Double = if (abs(v) < DENORMAL_EPS) 0.0 else v

    companion object {
        const val MOMENTARY_BLOCKS = 4 // 400 ms @ 100 ms/block
        const val SHORT_TERM_BLOCKS = 30 // 3.0 s @ 100 ms/block
    }
}

/**
 * Pure-KMP, zero-allocation **ITU-R BS.1770-4 Annex 2** 48-tap 4x polyphase FIR True-Peak estimator.
 *
 * Uses the normative 4-phase × 12-tap linear-phase FIR coefficients (`itu.int` BS.1770-4 Table 3),
 * giving accurate inter-sample peak estimation (e.g., worst-case `fs/4` +45° signals) with zero JNI
 * transitions and zero heap allocations per frame.
 */
class TruePeakFirEstimator {
    private val histL = FloatArray(TAPS_PER_PHASE)
    private val histR = FloatArray(TAPS_PER_PHASE)
    private var writeIdx = 0

    fun reset() {
        histL.fill(0f)
        histR.fill(0f)
        writeIdx = 0
    }

    /** Returns the max 4x-oversampled true peak across `(left, right)` in linear amplitude. */
    fun estimatePeak(
        left: Float,
        right: Float,
    ): Float {
        val xL = if (left.isFinite()) left else 0f
        val xR = if (right.isFinite()) right else 0f
        histL[writeIdx] = xL
        histR[writeIdx] = xR

        var peak = max(abs(xL), abs(xR))
        var p0L = 0f; var p1L = 0f; var p2L = 0f; var p3L = 0f
        var p0R = 0f; var p1R = 0f; var p2R = 0f; var p3R = 0f

        var idx = writeIdx
        for (tap in 0 until TAPS_PER_PHASE) {
            val sL = histL[idx]
            val sR = histR[idx]
            p0L += sL * PHASE_0[tap]; p0R += sR * PHASE_0[tap]
            p1L += sL * PHASE_1[tap]; p1R += sR * PHASE_1[tap]
            p2L += sL * PHASE_2[tap]; p2R += sR * PHASE_2[tap]
            p3L += sL * PHASE_3[tap]; p3R += sR * PHASE_3[tap]
            idx = if (idx == 0) TAPS_PER_PHASE - 1 else idx - 1
        }
        writeIdx = if (writeIdx + 1 >= TAPS_PER_PHASE) 0 else writeIdx + 1

        peak = max(peak, abs(p0L)); peak = max(peak, abs(p0R))
        peak = max(peak, abs(p1L)); peak = max(peak, abs(p1R))
        peak = max(peak, abs(p2L)); peak = max(peak, abs(p2R))
        peak = max(peak, abs(p3L)); peak = max(peak, abs(p3R))
        return peak
    }

    companion object {
        const val TAPS_PER_PHASE = 12

        // Normative ITU-R BS.1770-4 Annex 2 48-tap 4-phase FIR coefficients (Phase 3 = rev(0), Phase 2 = rev(1)).
        private val PHASE_0 =
            floatArrayOf(
                0.001708984375f,
                0.010986328125f,
                -0.0196533203125f,
                0.033203125f,
                -0.0594482421875f,
                0.1373291015625f,
                0.97216796875f,
                -0.102294921875f,
                0.047607421875f,
                -0.026611328125f,
                0.014892578125f,
                -0.00830078125f,
            )

        private val PHASE_1 =
            floatArrayOf(
                -0.0291748046875f,
                0.029296875f,
                -0.0517578125f,
                0.089111328125f,
                -0.16650390625f,
                0.465087890625f,
                0.77978515625f,
                -0.2003173828125f,
                0.1015625f,
                -0.0582275390625f,
                0.0330810546875f,
                -0.0189208984375f,
            )

        private val PHASE_2 =
            floatArrayOf(
                -0.0189208984375f,
                0.0330810546875f,
                -0.0582275390625f,
                0.1015625f,
                -0.2003173828125f,
                0.77978515625f,
                0.465087890625f,
                -0.16650390625f,
                0.089111328125f,
                -0.0517578125f,
                0.029296875f,
                -0.0291748046875f,
            )

        private val PHASE_3 =
            floatArrayOf(
                -0.00830078125f,
                0.014892578125f,
                -0.026611328125f,
                0.047607421875f,
                -0.102294921875f,
                0.97216796875f,
                0.1373291015625f,
                -0.0594482421875f,
                0.033203125f,
                -0.0196533203125f,
                0.010986328125f,
                0.001708984375f,
            )
    }
}
