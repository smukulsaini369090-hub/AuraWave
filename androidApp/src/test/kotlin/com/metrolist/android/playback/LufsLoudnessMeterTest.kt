/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import com.metrolist.shared.audio.LufsLoudnessMeter
import com.metrolist.shared.audio.TruePeakFirEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class LufsLoudnessMeterTest {
    @Test
    fun stereo1kHzSineMatchesMinus23LufsWithinTenthLu() {
        val fs = 48_000
        val meter = LufsLoudnessMeter().apply { configure(fs) }
        // EBU Tech 3341 / BS.1770-4 stereo in-phase 1 kHz calibration tone for -23.0 LUFS:
        // K-weighting adds ~+0.65 dB at 1 kHz, cancelled by -0.691 dB offset; dual-mono peak A = 10^(-23/20).
        val amp = 10.0.pow(-23.0 / 20.0)
        for (i in 0 until fs * 4) {
            val s = (amp * sin(2.0 * PI * 1_000.0 * i / fs)).toFloat()
            meter.processFrame(s, s)
        }
        println("LufsTest 1kHz -23: M=${"%.2f".format(meter.momentaryLufs)} S=${"%.2f".format(meter.shortTermLufs)}")
        assertTrue("Expected Short-Term LUFS estimate ready", meter.hasShortTermEstimate)
        assertTrue("Momentary ${meter.momentaryLufs} must match -23.0 ±0.10 LU", abs(meter.momentaryLufs - (-23.0f)) <= 0.10f)
        assertTrue("Short-Term ${meter.shortTermLufs} must match -23.0 ±0.10 LU", abs(meter.shortTermLufs - (-23.0f)) <= 0.10f)
    }

    @Test
    fun polyphaseFirDetectsWorstCaseInterSamplePeakNearPlus3Dbtp() {
        val fir = TruePeakFirEstimator()
        // Worst-case fs/4 sine shifted by +45°: samples hit ±0.7071 (-3.01 dBFS), true analog peak hits +1.0 (0.0 dBTP, +3.01 dB over sample peak!).
        val sampleAmp = 1.0 // Peak of underlying analog sine = 1.0; sampled at 45°, 135°, 225°, 315° => ±0.7071!
        var maxSamplePeak = 0f
        var maxFirPeak = 0f
        for (i in 0 until 512) {
            val v = (sampleAmp * sin(2.0 * PI * 0.25 * i + PI / 4.0)).toFloat()
            if (abs(v) > maxSamplePeak) maxSamplePeak = abs(v)
            val est = fir.estimatePeak(v, v)
            if (i > 48 && est > maxFirPeak) maxFirPeak = est
        }
        val sampleDb = 20.0 * log10(maxSamplePeak.toDouble())
        val firDb = 20.0 * log10(maxFirPeak.toDouble())
        println("TruePeakFirTest fs/4+45deg: samplePeak=${"%.2f".format(sampleDb)}dBFS firTruePeak=${"%.2f".format(firDb)}dBTP delta=+${"%.2f".format(firDb - sampleDb)}dB")
        assertTrue("Sample peak should sit near -3.01 dBFS (was $sampleDb)", abs(sampleDb - (-3.01)) <= 0.05)
        assertTrue("48-tap BS.1770-4 FIR must catch inter-sample peak near 0.0 dBTP (was $firDb)", firDb >= -0.35 && firDb <= 0.35)
    }

    @Test
    fun silenceBelowMinus55LufsFreezesAndResetClearsCleanly() {
        val fs = 48_000
        val meter = LufsLoudnessMeter().apply { configure(fs) }
        val loudAmp = 10.0.pow(-12.0 / 20.0)
        for (i in 0 until fs * 2) {
            val s = (loudAmp * sin(2.0 * PI * 1_000.0 * i / fs)).toFloat()
            meter.processFrame(s, s)
        }
        val frozenShortTerm = meter.shortTermLufs
        assertTrue("Loud tone should measure near -12 LUFS (was $frozenShortTerm)", abs(frozenShortTerm - (-12.0f)) <= 0.25f)

        // Let the single 100 ms transition block settle after the step drop, then snapshot frozen Short-Term.
        val quietAmp = 10.0.pow(-60.0 / 20.0)
        for (i in 0 until fs / 5) {
            val s = (quietAmp * sin(2.0 * PI * 440.0 * i / fs)).toFloat()
            meter.processFrame(s, s)
        }
        val settledShortTerm = meter.shortTermLufs
        assertTrue("Loud tone should settle near -12 LUFS (was $settledShortTerm)", abs(settledShortTerm - (-12.0f)) <= 0.4f)

        // Feed 2s of -60 dBFS quiet floor (well below -55 LUFS gate) — must freeze bit-for-bit.
        for (i in 0 until fs * 2) {
            val s = (quietAmp * sin(2.0 * PI * 440.0 * i / fs)).toFloat()
            meter.processFrame(s, s)
        }
        assertEquals("Short-Term LUFS must freeze during silence", settledShortTerm, meter.shortTermLufs, 0.001f)
        assertEquals("Momentary LUFS should drop to floor during silence", -96f, meter.momentaryLufs, 0.01f)

        meter.reset()
        assertFalse(meter.hasShortTermEstimate)
        assertEquals(-96f, meter.shortTermLufs, 0.01f)
        assertEquals(-96f, meter.momentaryLufs, 0.01f)
    }
}
