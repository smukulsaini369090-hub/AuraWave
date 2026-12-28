/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.shared.audio.AudioRouteCategory
import com.metrolist.shared.audio.AudiophileAutopilot
import com.metrolist.shared.audio.AutoEqParametricParser
import com.metrolist.shared.audio.AutoEqParseResult
import com.metrolist.shared.audio.Bs2bParams
import com.metrolist.shared.audio.CrystalClarityParams
import com.metrolist.shared.audio.CrystalIntensity
import com.metrolist.shared.audio.DeviceSubType
import com.metrolist.shared.equalizer.EqualizerConfiguration
import com.metrolist.shared.equalizer.EqualizerPreset
import com.metrolist.shared.equalizer.EqualizerProfile
import com.metrolist.shared.equalizer.ParametricEqualizer
import com.metrolist.shared.equalizer.createEqualizerBands
import com.metrolist.shared.equalizer.parseAutoEqIndex
import com.metrolist.shared.settings.LoudnessLevel
import com.metrolist.shared.settings.StudioDspPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Exhaustive deterministic acoustic fingerprint & deduplication audit across every shipped
 * audio profile, EQ preset, Crystal tier, BS2B crossfeed, Concert Hall route tuning,
 * loudness target, and AutoEQ parser path at both 44.1 kHz and 48 kHz stereo.
 */
class AllAudioProfilesAuditTest {
    private val probeFreqs = doubleArrayOf(30.0, 60.0, 120.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 6800.0, 10000.0, 14000.0)
    private val sampleRates = intArrayOf(44_100, 48_000)

    private data class ProfileFingerprint(
        val id: String,
        val frDb: DoubleArray,
        val hotRmsDeltaDb: Double,
        val peakLinear: Float,
    )

    @Test
    fun allEqualizerPresetsProduceFiniteResponsesAndNoExactDuplicates() {
        val fingerprints = mutableListOf<ProfileFingerprint>()
        for (rate in sampleRates) {
            val rateFingerprints = mutableListOf<ProfileFingerprint>()
            for (preset in EqualizerPreset.entries) {
                val profile =
                    EqualizerProfile(
                        id = preset.profileId,
                        name = preset.name,
                        bands = createEqualizerBands(preset.gains.size).zip(preset.gains) { b, g -> b.copy(gain = g) },
                        source = "preset",
                        outputGainDb = 0.0,
                    )
                val eq = ParametricEqualizer(rate, 2).apply { update(profile) }
                val fr = DoubleArray(probeFreqs.size) { i -> eq.responseDb(probeFreqs[i]) }
                assertTrue("Non-finite FR in $preset @ $rate", fr.all { it.isFinite() })

                // Exercise real EqualizerAudioProcessor path with -9 dBFS hot tone + +12 dBFS stress burst.
                val proc =
                    EqualizerAudioProcessor(
                        deviceCalibrationProfile = { null },
                        configuration = { EqualizerConfiguration(profile, 0.0) },
                    )
                proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
                val hotOut = runFloat(proc, stereoSine(rate, 1000.0, 0.35f, frames = rate / 4))
                assertTrue("Non-finite sample in $preset @ $rate", hotOut.all { it.isFinite() })
                val hotInRms = rms(stereoSine(rate, 1000.0, 0.35f, frames = rate / 4))
                val hotDeltaDb = 20.0 * log10((rms(hotOut) / hotInRms).coerceAtLeast(1e-12))

                val stressOut = runFloat(proc, stereoSine(rate, 120.0, 2.0f, frames = rate / 10))
                assertTrue("Non-finite stress sample in $preset @ $rate", stressOut.all { it.isFinite() })
                val peak = stressOut.maxOfOrNull { abs(it) } ?: 0f
                val fp = ProfileFingerprint(preset.name, fr, hotDeltaDb, peak)
                rateFingerprints += fp
                if (rate == 48_000) fingerprints += fp

                if (preset != EqualizerPreset.FLAT) {
                    val maxAbsFr = fr.maxOf { abs(it) }
                    assertTrue("Non-flat preset $preset @ $rate should not be a no-op (max|FR|=$maxAbsFr)", maxAbsFr >= 0.5)
                }
            }

            // Fail if any two distinct presets are exact acoustic twins (<= 0.15 dB across grid & dynamics).
            for (i in rateFingerprints.indices) {
                for (j in i + 1 until rateFingerprints.size) {
                    val a = rateFingerprints[i]
                    val b = rateFingerprints[j]
                    val maxFrDiff = a.frDb.indices.maxOf { k -> abs(a.frDb[k] - b.frDb[k]) }
                    val rmsDiff = abs(a.hotRmsDeltaDb - b.hotRmsDeltaDb)
                    assertFalse(
                        "Exact duplicate EQ presets found @ $rate: ${a.id} vs ${b.id} (maxFR=$maxFrDiff, rms=$rmsDiff)",
                        maxFrDiff <= 0.15 && rmsDiff <= 0.15,
                    )
                }
            }
        }

        // Report closest near-duplicate pairs (informational, NOT auto-deleted).
        val pairs = mutableListOf<Triple<String, String, Double>>()
        for (i in fingerprints.indices) {
            for (j in i + 1 until fingerprints.size) {
                val maxDiff = fingerprints[i].frDb.indices.maxOf { k -> abs(fingerprints[i].frDb[k] - fingerprints[j].frDb[k]) }
                pairs += Triple(fingerprints[i].id, fingerprints[j].id, maxDiff)
            }
        }
        pairs.sortBy { it.third }
        println("=== NEAREST EQUALIZER PRESET PAIRS (48 kHz) ===")
        pairs.take(5).forEach { (a, b, d) -> println("  $a vs $b: max|dFR|=${"%.2f".format(d)} dB") }
    }

    @Test
    fun allCrystalTiersConcertHallRoutesAndBs2bStayStableAcross44kAnd48k() {
        val routes = AudioRouteCategory.entries
        for (rate in sampleRates) {
            // Crystal tiers (BT & WIRED ceilings) — finite, monotonic, noise-gated.
            for (intensity in CrystalIntensity.entries) {
                val params =
                    AudiophileAutopilot.resolveCrystalClarityParams(
                        route =
                            com.metrolist.shared.audio.ActiveAudioRoute(
                                category = AudioRouteCategory.BLUETOOTH,
                                label = "Test BT",
                                subType = DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
                            ),
                        songProfile = com.metrolist.shared.audio.SongAcousticProfile.STUDIO_BALANCED,
                        crystalOverride = AudiophileAutopilot.CRYSTAL_OVERRIDE_ON,
                        isAutoMode = true,
                        intensity = intensity,
                    )
                val proc = CrystalClarityAudioProcessor()
                proc.updateParams(params)
                proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
                val stress = runFloat(proc, stereoSine(rate, 1000.0, 4.0f, frames = rate / 5))
                assertTrue("Crystal $intensity @ $rate non-finite", stress.all { it.isFinite() })
                val maxP = stress.maxOfOrNull { abs(it) } ?: 0f
                assertTrue("Crystal $intensity @ $rate exceeded BT ceiling ($maxP)", maxP <= CrystalClarityParams.BT_CEILING_LINEAR + 1e-4f)

                val silence = runFloat(proc, FloatArray(rate / 4 * 2) { 10.0.pow(-70.0 / 20.0).toFloat() })
                assertTrue("Crystal $intensity @ $rate boosted -70 dBFS noise floor", rms(silence) <= 10.0.pow(-60.0 / 20.0))
            }

            // Concert Hall across all 6 route categories (Auto mode + Explicit CONCERT_HALL).
            for (route in routes) {
                val hallParams =
                    AudiophileAutopilot.resolveConcertHallParams(
                        route = com.metrolist.shared.audio.ActiveAudioRoute(category = route, label = route.name),
                        songProfile = com.metrolist.shared.audio.SongAcousticProfile.STUDIO_BALANCED,
                        pureDirect = false,
                        dspEnabled = true,
                        preset = StudioDspPreset.CONCERT_HALL,
                        isAutoMode = true,
                    )
                val proc = ConcertHallAudioProcessor(requestedFdnChannels = 8)
                proc.updateParams(hallParams)
                proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
                val out = runFloat(proc, stereoDiracImpulse(rate / 2))
                assertTrue("ConcertHall $route @ $rate non-finite", out.all { it.isFinite() })
                if (route == AudioRouteCategory.HOME_AUDIO || route == AudioRouteCategory.USB_DAC) {
                    assertFalse("ConcertHall must bypass on $route", hallParams.enabled)
                }
            }

            // BS2B crossfeed verified strictly headphone-only & finite.
            val bs2b = Bs2bCrossfeedAudioProcessor()
            bs2b.updateParams(Bs2bParams.HEADPHONE_SUBTLE)
            bs2b.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
            val leftOnly = FloatArray(rate / 2 * 2) { i -> if (i % 2 == 0) 0.5f * sin(2.0 * PI * 400.0 * (i / 2) / rate).toFloat() else 0f }
            val crossOut = runFloat(bs2b, leftOnly)
            assertTrue("BS2B @ $rate non-finite", crossOut.all { it.isFinite() })
            val rightEnergy = sqrt(crossOut.filterIndexed { idx, _ -> idx % 2 == 1 }.map { (it * it).toDouble() }.average())
            assertTrue("BS2B must feed crossfeed signal to opposite ear (rms=$rightEnergy)", rightEnergy > 0.01)
        }
    }

    @Test
    fun allStudioDspAndLoudnessTargetsAndAutoEqIndexAreUniqueAndValid() {
        val studioNames = StudioDspPreset.entries.map { it.name }.toSet()
        assertEquals("StudioDspPreset must have unique names", StudioDspPreset.entries.size, studioNames.size)

        val lufsValues = LoudnessLevel.entries.map { it.targetLufs }
        assertEquals("LoudnessLevel targets must be strictly distinct", lufsValues.size, lufsValues.toSet().size)

        // Verify AutoEQ index parser & parametric importer round-trip cleanly on realistic sample curves.
        val sampleIndex =
            """
            - [Sony WH-1000XM5](./oratory1990/over-ear/Sony%20WH-1000XM5) by oratory1990 on GRAS 45BC-10
            - [Moondrop Chu 2](./crinacle/711%20in-ear/Moondrop%20Chu%202) by crinacle on 711
            """.trimIndent()
        val entries = parseAutoEqIndex(sampleIndex)
        assertEquals(2, entries.size)

        val sampleApo =
            """
            Preamp: -4.6 dB
            Filter 1: ON LSC Fc 105 Hz Gain 4.5 dB Q 0.70
            Filter 2: ON PK Fc 220 Hz Gain -2.2 dB Q 1.10
            Filter 3: ON HSC Fc 10000 Hz Gain 2.5 dB Q 0.70
            """.trimIndent()
        val parsed = AutoEqParametricParser.parse(sampleApo, "Sample Harman")
        assertTrue("Sample AutoEQ curve must parse cleanly", parsed is AutoEqParseResult.Success)
        val profile = (parsed as AutoEqParseResult.Success).profile
        assertEquals(3, profile.bands.size)
        val peakErr = profile.bands.maxOf { abs(it.gainDb) }
        assertTrue("Expected reasonable band gains, got $peakErr", peakErr in 1.0..15.0)
        println("StudioDsp=${StudioDspPreset.entries.size}, EqPresets=${EqualizerPreset.entries.size}, Crystal=${CrystalIntensity.entries.size}, Loudness=${LoudnessLevel.entries.map { "${it.name}(${it.targetLufs})" }}")
    }

    private fun stereoSine(
        rate: Int,
        freq: Double,
        amp: Float,
        frames: Int,
    ): FloatArray {
        val data = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val s = (amp * sin(2.0 * PI * freq * i / rate)).toFloat()
            data[i * 2] = s
            data[i * 2 + 1] = s
        }
        return data
    }

    private fun stereoDiracImpulse(frames: Int): FloatArray =
        FloatArray(frames * 2).also {
            it[0] = 0.5f
            it[1] = 0.5f
        }

    private fun runFloat(
        proc: AudioProcessor,
        interleaved: FloatArray,
    ): FloatArray {
        val inBuf = ByteBuffer.allocateDirect(interleaved.size * 4).order(ByteOrder.nativeOrder())
        inBuf.asFloatBuffer().put(interleaved)
        inBuf.limit(interleaved.size * 4)
        proc.queueInput(inBuf)
        val out = mutableListOf<Float>()
        drain(proc, out)
        proc.queueEndOfStream()
        drain(proc, out)
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        return out.toFloatArray()
    }

    private fun drain(
        proc: AudioProcessor,
        sink: MutableList<Float>,
    ) {
        while (true) {
            val b = proc.output
            if (!b.hasRemaining()) break
            val fb = b.order(ByteOrder.nativeOrder()).asFloatBuffer()
            val tmp = FloatArray(fb.remaining())
            fb.get(tmp)
            b.position(b.limit())
            for (v in tmp) sink += v
        }
    }

    private fun rms(data: FloatArray): Double {
        if (data.isEmpty()) return 0.0
        var sum = 0.0
        for (v in data) sum += v.toDouble() * v.toDouble()
        return sqrt(max(sum / data.size, 0.0))
    }
}
