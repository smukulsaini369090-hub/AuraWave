/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import com.metrolist.shared.audio.ROOM_CAL_MAX_Q
import com.metrolist.shared.audio.ROOM_CAL_MIN_Q
import com.metrolist.shared.audio.ROOM_CAL_SAMPLE_RATE
import com.metrolist.shared.audio.RoomCalibrationConfidence
import com.metrolist.shared.audio.RoomCalibrationEngine
import com.metrolist.shared.equalizer.FilterType
import com.metrolist.shared.equalizer.ParametricEqBand
import com.metrolist.shared.equalizer.ParametricEqualizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random

class RoomCalibrationEngineTest {
    @Test
    fun syntheticRoomWith220msBtLatencyDetectsLagCutsBoomAndProtectsDeepNull() {
        val fs = ROOM_CAL_SAMPLE_RATE
        val probe = RoomCalibrationEngine.generateProbeSignal(fs)
        val latencySamples = (0.220 * fs).toInt() // 10,560 samples

        // Synthetic room: +7 dB boom @ 110 Hz, -14 dB deep null @ 240 Hz, +4 dB glare @ 3.2 kHz.
        val roomEq = ParametricEqualizer(fs, 1)
        roomEq.update(
            com.metrolist.shared.equalizer.EqualizerProfile(
                id = "synth_room",
                name = "Synthetic Room",
                bands =
                    listOf(
                        ParametricEqBand(frequency = 110.0, gain = 7.0, q = 2.8, filterType = FilterType.PK, enabled = true),
                        ParametricEqBand(frequency = 240.0, gain = -14.0, q = 3.2, filterType = FilterType.PK, enabled = true),
                        ParametricEqBand(frequency = 3200.0, gain = 4.0, q = 2.2, filterType = FilterType.PK, enabled = true),
                    ),
                preamp = -8.0,
            ),
        )
        val roomFiltered = probe.copyOf()
        roomEq.processPcmFloat(roomFiltered, roomFiltered.size, 0.0)

        // Add 220 ms Bluetooth latency + -40 dBFS ambient room noise.
        val rng = Random(42)
        val noiseAmp = 10.0.pow(-40.0 / 20.0).toFloat()
        val recorded = FloatArray(RoomCalibrationEngine.totalRecordSamples) {
            (rng.nextFloat() * 2f - 1f) * noiseAmp
        }
        val copyCount = roomFiltered.size.coerceAtMost(recorded.size - latencySamples)
        for (i in 0 until copyCount) {
            recorded[latencySamples + i] = (recorded[latencySamples + i] + roomFiltered[i]).coerceIn(-1f, 1f)
        }

        val result =
            RoomCalibrationEngine.analyze(
                recorded = recorded,
                deviceKey = "BLUETOOTH:aavante bar 1800v2",
                micSource = "SYNTH_TEST",
                sampleRate = fs,
            )

        val boomBand = result.profile.bands.minByOrNull { abs(it.frequencyHz - 110.0) }
        val glareBand = result.profile.bands.minByOrNull { abs(it.frequencyHz - 3200.0) }
        val nullBands = result.profile.bands.filter { it.frequencyHz in 200.0..290.0 }
        println(
            "RoomCalTest: lag=${"%.2f".format(result.detectedLatencyMs)}ms " +
                "snr=${"%.1f".format(result.snrDb)}dB conf=${result.confidence} " +
                "rms=${"%.2f".format(result.residualRmsBeforeDb)}->${"%.2f".format(result.residualRmsAfterDb)}dB " +
                "peakCut=${"%.1f".format(result.peakCutMaxDb)}dB bands=${result.profile.bands.size} " +
                "boom=$boomBand glare=$glareBand nullBands=$nullBands",
        )

        assertFalse("Synthetic recording must not clip", result.clipped)
        assertTrue(
            "Latency ${result.detectedLatencyMs} ms should be within ±5 ms of 220 ms",
            abs(result.detectedLatencyMs - 220.0) <= 5.0,
        )
        assertTrue("Expected GOOD or FAIR confidence, got ${result.confidence}", result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY)
        assertTrue(
            "Boom @ 110 Hz should be cut significantly (found $boomBand)",
            boomBand != null && boomBand.gainDb <= -3.0 && abs(boomBand.frequencyHz - 110.0) <= 35.0,
        )
        assertTrue(
            "Glare @ 3.2 kHz should be cut (found $glareBand)",
            glareBand != null && glareBand.gainDb <= -1.5 && abs(glareBand.frequencyHz - 3200.0) <= 800.0,
        )
        assertTrue(
            "Deep -14 dB null @ 240 Hz and its immediate flanks must never be boosted (found $nullBands)",
            nullBands.isEmpty(),
        )
        assertTrue(
            "All bands must respect Q bounds [$ROOM_CAL_MIN_Q, $ROOM_CAL_MAX_Q]",
            result.profile.bands.all { it.q in ROOM_CAL_MIN_Q..ROOM_CAL_MAX_Q },
        )
        assertTrue(
            "Overall residual RMS should drop after correction (${result.residualRmsBeforeDb} -> ${result.residualRmsAfterDb})",
            result.residualRmsAfterDb < result.residualRmsBeforeDb - 0.5,
        )
    }

    @Test
    fun loudAmbientNoiseTriggersLowSnrRetry() {
        val fs = ROOM_CAL_SAMPLE_RATE
        val probe = RoomCalibrationEngine.generateProbeSignal(fs)
        val rng = Random(99)
        // -15 dBFS noise vs ~-12 dBFS sweep RMS -> SNR well below 15 dB threshold.
        val noiseAmp = 10.0.pow(-15.0 / 20.0).toFloat() * 1.732f // uniform RMS match
        val recorded = FloatArray(RoomCalibrationEngine.totalRecordSamples) {
            (rng.nextFloat() * 2f - 1f) * noiseAmp
        }
        val latency = (0.180 * fs).toInt()
        for (i in probe.indices) {
            val idx = latency + i
            if (idx < recorded.size) recorded[idx] = (recorded[idx] + probe[i]).coerceIn(-1f, 1f)
        }

        val result = RoomCalibrationEngine.analyze(recorded, "SPEAKER:default", "SYNTH_NOISY", fs)
        println("RoomCalNoisyTest: snr=${"%.1f".format(result.snrDb)}dB conf=${result.confidence}")
        assertEquals(RoomCalibrationConfidence.LOW_SNR_RETRY, result.confidence)
    }

    @Test
    fun farinaDeconvolutionFlatRoomRemainsSmooth() {
        val fs = ROOM_CAL_SAMPLE_RATE
        val probe = RoomCalibrationEngine.generateProbeSignal(fs)
        val recorded = FloatArray(RoomCalibrationEngine.totalRecordSamples)
        probe.copyInto(recorded)

        val result = RoomCalibrationEngine.analyze(recorded, "WIRED:default", "SYNTH_FLAT", fs)
        val worstPoint =
            result.rawCurveHz
                .zip(result.rawCurveDb)
                .filter { it.first in 80.0..8_000.0 }
                .maxBy { abs(it.second) }
        val maxDeviationDb = abs(worstPoint.second)
        println("RoomCalFlatTest: maxDev=${"%.2f".format(maxDeviationDb)}dB@${"%.0f".format(worstPoint.first)}Hz lag=${"%.2f".format(result.detectedLatencyMs)}ms bands=${result.profile.bands.size}")
        assertTrue("Flat response should stay within ±1.0 dB (was $maxDeviationDb dB)", maxDeviationDb <= 1.0)
        assertTrue("Flat room latency should be near 0 ms (was ${result.detectedLatencyMs} ms)", abs(result.detectedLatencyMs) <= 2.0)
        assertTrue("Flat room should need no EQ corrections", result.profile.bands.isEmpty())
    }

    @Test
    fun highLatency600msSoundbarWithTapClickAndReverbSucceeds() {
        val fs = ROOM_CAL_SAMPLE_RATE
        val probe = RoomCalibrationEngine.generateProbeSignal(fs)
        val latency = (0.600 * fs).toInt() // 600 ms soundbar BT latency (matches Aavante Bar 1800v2)
        val rng = Random(7)
        val noiseAmp = 10.0.pow(-42.0 / 20.0).toFloat()
        val recorded = FloatArray(RoomCalibrationEngine.totalRecordSamples) {
            (rng.nextFloat() * 2f - 1f) * noiseAmp
        }

        // Add a brief 80 ms screen-tap / BT pause click inside the noise baseline window.
        val tapStart = (0.10 * fs).toInt()
        val tapEnd = (0.18 * fs).toInt()
        for (i in tapStart until tapEnd) {
            recorded[i] += 0.25f * kotlin.math.sin(2.0 * kotlin.math.PI * 180.0 * i / fs).toFloat()
        }

        // Add realistic reverberant multi-echo reflections that lower raw chirp correlation.
        val echoes = listOf(0 to 0.35f, 180 to 0.28f, 430 to 0.22f, 920 to 0.17f, 1850 to 0.13f, 3400 to 0.09f)
        for ((offset, gain) in echoes) {
            val base = latency + offset
            for (i in probe.indices) {
                val dst = base + i
                if (dst < recorded.size) {
                    recorded[dst] = (recorded[dst] + probe[i] * gain).coerceIn(-0.95f, 0.95f)
                }
            }
        }

        val result = RoomCalibrationEngine.analyze(recorded, "BLUETOOTH:aavante bar 1800v2", "VOICE_RECOGNITION", fs)
        println(
            "RoomCalSoundbarTest: lag=${"%.2f".format(result.detectedLatencyMs)}ms " +
                "snr=${"%.1f".format(result.snrDb)}dB noise=${"%.1f".format(result.noiseFloorDb)}dB " +
                "corr=${"%.3f".format(result.syncCorrelation)} psr=${"%.1f".format(result.syncPeakToMedian)} conf=${result.confidence}",
        )
        assertTrue("Expected latency near 600 ms, got ${result.detectedLatencyMs} ms", abs(result.detectedLatencyMs - 600.0) <= 10.0)
        assertTrue("Reverb + tap click must still pass (got ${result.confidence})", result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY)
    }

    @Test
    fun mutedSpeakerPureNoiseIsRejected() {
        val fs = ROOM_CAL_SAMPLE_RATE
        val rng = Random(123)
        val noiseAmp = 10.0.pow(-38.0 / 20.0).toFloat()
        val recorded = FloatArray(RoomCalibrationEngine.totalRecordSamples) {
            (rng.nextFloat() * 2f - 1f) * noiseAmp
        }
        val result = RoomCalibrationEngine.analyze(recorded, "BLUETOOTH:muted", "VOICE_RECOGNITION", fs)
        println(
            "RoomCalMutedTest: snr=${"%.1f".format(result.snrDb)}dB corr=${"%.3f".format(result.syncCorrelation)} " +
                "psr=${"%.1f".format(result.syncPeakToMedian)} conf=${result.confidence}",
        )
        assertEquals(RoomCalibrationConfidence.LOW_SNR_RETRY, result.confidence)
    }
}
