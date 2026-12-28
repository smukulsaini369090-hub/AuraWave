/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.shared.audio.AutoEqParametricParser
import com.metrolist.shared.audio.AutoEqParseError
import com.metrolist.shared.audio.AutoEqParseResult
import com.metrolist.shared.audio.DeviceAudioChoice
import com.metrolist.shared.audio.DeviceAudioMemoryStore
import com.metrolist.shared.audio.MAX_AUTOEQ_ACTIVE_BANDS
import com.metrolist.shared.audio.SavedDeviceEqBand
import com.metrolist.shared.audio.SavedDeviceEqProfile
import com.metrolist.shared.equalizer.EqualizerConfiguration
import com.metrolist.shared.equalizer.EqualizerProfile
import com.metrolist.shared.equalizer.FilterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class AutoEqParametricParserTest {
    @Test
    fun parsesValidAutoEqProfileWithPkLscHscAndPreamp() {
        val txt =
            """
            # Exported from AutoEQ
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70
            Filter 2: ON PK Fc 220 Hz Gain -3.2 dB Q 1.40
            Filter 3: ON PK Fc 3200 Hz Gain 4.0 dB Q 2.10
            Filter 4: ON HSC Fc 10000 Hz Gain -2.5 dB Q 0.70
            Filter 5: OFF PK Fc 500 Hz Gain 8.0 dB Q 2.00
            """.trimIndent()
        val result = AutoEqParametricParser.parse(txt, profileName = "HD650 ParametricEQ.txt")
        assertTrue(result is AutoEqParseResult.Success)
        val ok = result as AutoEqParseResult.Success
        assertEquals("HD650", ok.profile.name)
        assertEquals(-6.2, ok.profile.preampDb, 1e-4)
        assertEquals(4, ok.profile.bands.size)
        assertEquals(FilterType.LSC, ok.profile.bands[0].filterType)
        assertEquals(FilterType.PK, ok.profile.bands[1].filterType)
        assertEquals(FilterType.HSC, ok.profile.bands[3].filterType)
        assertEquals(false, ok.autoPreampApplied)
    }

    @Test
    fun missingPreampComputesSafeNegativeHeadroomAutomatically() {
        val txt =
            """
            Filter 1: ON PK Fc 1000 Hz Gain 5.0 dB Q 1.00
            Filter 2: ON PK Fc 4000 Hz Gain 2.0 dB Q 1.50
            """.trimIndent()
        val ok = AutoEqParametricParser.parse(txt, "Test") as AutoEqParseResult.Success
        assertTrue(ok.autoPreampApplied)
        assertTrue("Auto preamp must be negative (got ${ok.profile.preampDb})", ok.profile.preampDb <= -4.5)
    }

    @Test
    fun moreThanTenFiltersPrioritizesHighestMagnitudeBands() {
        val lines =
            (1..14).joinToString("\n") { i ->
                val gain = if (i <= 4) 0.3 else i.toDouble() * 0.5
                "Filter $i: ON PK Fc ${100 * i} Hz Gain $gain dB Q 1.5"
            }
        val ok = AutoEqParametricParser.parse(lines, "Many") as AutoEqParseResult.Success
        assertEquals(MAX_AUTOEQ_ACTIVE_BANDS, ok.profile.bands.size)
        assertEquals(4, ok.trimmedBands)
        assertTrue("Lowest kept gain must beat dropped 0.3 dB bands", ok.profile.bands.all { it.gainDb >= 2.5 })
    }

    @Test
    fun rejectsOversizedNanInfAndMalformedProfilesSafely() {
        val big = "Filter 1: ON PK Fc 1000 Hz Gain 2.0 dB Q 1.0\n".repeat(2000)
        assertEquals(AutoEqParseError.FILE_TOO_LARGE, (AutoEqParametricParser.parse(big) as AutoEqParseResult.Failure).reason)

        val nanTxt = "Filter 1: ON PK Fc NaN Hz Gain 2.0 dB Q 1.0"
        assertEquals(AutoEqParseError.INVALID_NUMBER, (AutoEqParametricParser.parse(nanTxt) as AutoEqParseResult.Failure).reason)

        val infTxt = "Preamp: Infinity dB\nFilter 1: ON PK Fc 1000 Hz Gain 2.0 dB Q 1.0"
        assertEquals(AutoEqParseError.INVALID_NUMBER, (AutoEqParametricParser.parse(infTxt) as AutoEqParseResult.Failure).reason)

        val badLines =
            """
            # comment
            Filter 1: ON UNKNOWN Fc 500 Hz Gain 3.0 dB Q 1.0
            Filter 2: ON PK Fc 1000 Hz Gain -3.5 dB Q 2.0
            """.trimIndent()
        val ok = AutoEqParametricParser.parse(badLines) as AutoEqParseResult.Success
        assertEquals(1, ok.profile.bands.size)
        assertEquals(1, ok.skippedLines)
    }

    @Test
    fun parametricBiquadMatchesTargetWithinQuarterDbAndStaysStableAt40HzQ8() {
        val rate = 48_000
        val peakProfile =
            EqualizerProfile(
                id = "biquad-check",
                name = "Check",
                preamp = -6.0,
                bands = listOf(SavedDeviceEqBand(frequencyHz = 1000.0, gainDb = 6.0, q = 2.0, filterType = FilterType.PK).toParametricBand()),
            )
        val proc = EqualizerAudioProcessor(
            configuration = { EqualizerConfiguration(null, 0.0) },
            deviceCalibrationProfile = { peakProfile },
        )
        proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // At fc = 1000 Hz, +6 dB peak + -6 dB preamp must yield ~0.00 dB net gain (+/-0.25 dB).
        val fcGainDb = measureSteadyGainDb(proc, rate, 1000.0, 0.25f)
        // One octave away (500 Hz), Q=2.0 gives narrow attenuation so net gain should be ~-5.5 to -6.0 dB.
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val octGainDb = measureSteadyGainDb(proc, rate, 500.0, 0.25f)
        println("Biquad accuracy: fc(1kHz)=%+.2f dB (expect 0.00), 1oct(500Hz)=%+.2f dB (expect ~-5.7)".format(fcGainDb, octGainDb))
        assertTrue("fc gain must be within +/-0.25 dB of 0.0 (got $fcGainDb)", abs(fcGainDb) <= 0.25)
        assertTrue("1 octave down must be near -5.8 dB (got $octGainDb)", octGainDb in -6.2..-5.0)

        // Stress test extreme low-frequency high-Q filter (40 Hz, Q = 8.0) across >100,000 frames.
        val lowQProfile =
            EqualizerProfile(
                id = "low-q",
                name = "LowQ",
                preamp = -4.0,
                bands = listOf(SavedDeviceEqBand(frequencyHz = 40.0, gainDb = -8.0, q = 8.0, filterType = FilterType.PK).toParametricBand()),
            )
        val lowProc = EqualizerAudioProcessor(
            configuration = { EqualizerConfiguration(null, 0.0) },
            deviceCalibrationProfile = { lowQProfile },
        )
        lowProc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        lowProc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val totalFrames = 105_000
        var offset = 0
        while (offset < totalFrames) {
            val chunkFrames = minOf(4096, totalFrames - offset)
            val input = ByteBuffer.allocateDirect(chunkFrames * 8).order(ByteOrder.nativeOrder())
            for (f in 0 until chunkFrames) {
                val s = (sin(2.0 * PI * 40.0 * (offset + f) / rate) * 0.4).toFloat()
                input.putFloat(s); input.putFloat(s)
            }
            input.flip()
            lowProc.queueInput(input)
            val out = lowProc.output
            while (out.hasRemaining()) {
                val v = out.float
                assertTrue("Non-finite sample at 40 Hz Q=8", v.isFinite() && abs(v) <= 1.0f)
            }
            offset += chunkFrames
        }
        proc.reset()
        lowProc.reset()
    }

    @Test
    fun lru32JsonBackwardCompatibilityWithPhase1Entries() {
        // Legacy Phase 1 JSON missing autoEqProfile / roomEqProfile / enable flags.
        val legacyJson = """[{"key":"BLUETOOTH:aavante bar 1800v2","choice":"CRYSTAL_ON","crystalIntensity":"EXTREME"}]"""
        val entry = DeviceAudioMemoryStore.lookupEntry(legacyJson, "BLUETOOTH:aavante bar 1800v2")
        assertNotNull(entry)
        assertEquals(DeviceAudioChoice.CRYSTAL_ON.name, entry!!.choice)
        assertEquals("EXTREME", entry.crystalIntensity)
        assertNull(entry.autoEqProfile)
        assertNull(entry.roomEqProfile)
        assertTrue(entry.autoEqEnabled)
        assertTrue(entry.roomEqEnabled)

        val autoEq = SavedDeviceEqProfile("Test IEM", -4.0, listOf(SavedDeviceEqBand(1000.0, 4.0, 1.5, FilterType.PK)))
        val withAutoEq = DeviceAudioMemoryStore.upsertAutoEq(legacyJson, "BLUETOOTH:aavante bar 1800v2", autoEq, enabled = true)
        val restored = DeviceAudioMemoryStore.lookupEntry(withAutoEq, "BLUETOOTH:aavante bar 1800v2")
        assertEquals("EXTREME", restored?.crystalIntensity)
        assertEquals("Test IEM", restored?.autoEqProfile?.name)
        assertEquals(1, restored?.autoEqProfile?.bands?.size)
    }

    private fun measureSteadyGainDb(
        processor: EqualizerAudioProcessor,
        sampleRate: Int,
        freqHz: Double,
        amp: Float,
    ): Double {
        val frames = sampleRate / 2
        val input = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
        val inc = 2.0 * PI * freqHz / sampleRate
        var phase = 0.0
        for (i in 0 until frames) {
            val s = (sin(phase) * amp).toFloat()
            input.putFloat(s); input.putFloat(s)
            phase += inc
        }
        input.flip()
        processor.queueInput(input)
        val out = processor.output
        val skip = (sampleRate / 4) * 2
        var sumSq = 0.0
        var count = 0
        var idx = 0
        while (out.hasRemaining()) {
            val v = out.float
            if (idx >= skip) {
                sumSq += v.toDouble() * v.toDouble()
                count++
            }
            idx++
        }
        val outRms = sqrt(sumSq / count.coerceAtLeast(1))
        val inRms = amp / sqrt(2.0)
        return 20.0 * log10(outRms / inRms.coerceAtLeast(1e-12))
    }
}
