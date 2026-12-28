/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.metrolist.shared.audio.CrystalClarityParams
import com.metrolist.shared.audio.CrystalIntensity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class CrystalClarityAudioProcessorTest {
    private val carParams =
        CrystalClarityParams(
            enabled = true,
            intensity = CrystalIntensity.STUDIO,
            subSonicCutHz = 40f,
            mudCutHz = 210f,
            mudCutDb = -3.0f,
            mudCutQ = 1.1f,
            vocalCoreLowHz = 220f,
            vocalCoreHighHz = 4500f,
            midVocalLiftDb = 2.6f,
            sideVocalDuckDb = -1.8f,
            upwardCompMaxDb = 4.2f,
            harshnessMaxCutDb = 3.0f,
            midPresenceHz = 3200f,
            midPresenceDb = 3.6f,
            midPresenceQ = 0.95f,
            sidePresenceDb = 1.0f,
            airShelfHz = 10500f,
            airShelfDb = 2.4f,
            deEsserMaxCutDb = 3.5f,
            makeupDriveDb = 3.0f,
            lookaheadMs = 3.0f,
            truePeakCeilingDbtp = CrystalClarityParams.WIRED_CEILING_DBTP,
            ceilingLinear = CrystalClarityParams.MAX_CEILING_LINEAR,
        )

    private fun tierParams(
        intensity: CrystalIntensity,
        bluetoothCeiling: Boolean = false,
    ): CrystalClarityParams {
        val ceilingDb = if (bluetoothCeiling) CrystalClarityParams.BT_CEILING_DBTP else CrystalClarityParams.WIRED_CEILING_DBTP
        val ceilingLin = if (bluetoothCeiling) CrystalClarityParams.BT_CEILING_LINEAR else CrystalClarityParams.MAX_CEILING_LINEAR
        return when (intensity) {
            CrystalIntensity.LIGHT ->
                carParams.copy(
                    intensity = CrystalIntensity.LIGHT,
                    mudCutDb = -1.50f,
                    midVocalLiftDb = 0.8f,
                    sideVocalDuckDb = 0f,
                    upwardCompMaxDb = 1.4f,
                    harshnessMaxCutDb = 1.5f,
                    midPresenceDb = 1.80f,
                    sidePresenceDb = 0.50f,
                    airShelfDb = 1.20f,
                    deEsserMaxCutDb = 2.4f,
                    makeupDriveDb = 1.0f,
                    truePeakCeilingDbtp = ceilingDb,
                    ceilingLinear = ceilingLin,
                )

            CrystalIntensity.STUDIO ->
                carParams.copy(
                    intensity = CrystalIntensity.STUDIO,
                    mudCutDb = -2.70f,
                    midVocalLiftDb = 2.0f,
                    sideVocalDuckDb = -1.6f,
                    upwardCompMaxDb = 3.2f,
                    harshnessMaxCutDb = 3.0f,
                    midPresenceDb = 3.06f,
                    sidePresenceDb = 0.85f,
                    airShelfDb = 2.16f,
                    deEsserMaxCutDb = 3.5f,
                    makeupDriveDb = 2.4f,
                    truePeakCeilingDbtp = ceilingDb,
                    ceilingLinear = ceilingLin,
                )

            CrystalIntensity.EXTREME ->
                carParams.copy(
                    intensity = CrystalIntensity.EXTREME,
                    mudCutDb = -4.05f,
                    midVocalLiftDb = 3.8f,
                    sideVocalDuckDb = -4.0f,
                    upwardCompMaxDb = 6.8f,
                    harshnessMaxCutDb = 4.5f,
                    midPresenceDb = 4.50f,
                    sidePresenceDb = 1.25f,
                    airShelfDb = 2.88f,
                    deEsserMaxCutDb = 4.8f,
                    makeupDriveDb = 5.1f,
                    truePeakCeilingDbtp = ceilingDb,
                    ceilingLinear = ceilingLin,
                )
        }.sanitized()
    }

    @Test
    fun bypassedProcessorIsBitExactForFloatAndPcm16() {
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)) {
            val processor = CrystalClarityAudioProcessor()
            processor.updateParams(CrystalClarityParams.DISABLED)
            val format = AudioProcessor.AudioFormat(48_000, 2, encoding)
            assertEquals(format, processor.configure(format))
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

            val samples = generateSineStereo(frameCount = 2048, sampleRate = 48_000, freqHz = 440.0, amp = 0.6f)
            val inputBytes = encodeToBytes(samples, encoding)
            val outBytes = processWhole(processor, inputBytes)

            assertArrayEquals("Encoding=$encoding bypass must be bit-identical", inputBytes, outBytes)
            assertEquals("Lazy init must keep bypassed memory at 0 bytes", 0L, processor.currentEstimatedMemoryBytes())
            assertEquals(2048L, processor.bypassedFrames)
            assertEquals(0L, processor.processedFrames)
            processor.reset()
        }
    }

    @Test
    fun zeroClipTruePeakStressTestAcrossBtAndWiredOver100kFrames() {
        val rate = 48_000
        val frames = 105_600 // > 100,000 frames (2.2s)
        val hotSignal = FloatArray(frames * 2)
        val rng = Random(2026)
        // Worst-case +12 dBFS (linear ~3.98) multi-tone + Fs/4 inter-sample phase + impulses.
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            val multiTone =
                (
                    sin(2.0 * PI * 110.0 * t) * 1.1 +
                        sin(2.0 * PI * 1_850.0 * t) * 1.2 +
                        sin(2.0 * PI * 6_800.0 * t) * 0.9 +
                        sin(2.0 * PI * (rate / 4.0) * t + PI / 4.0) * 1.1
                ).toFloat()
            val impulse = if (i % 6_000 == 123) 3.98f else 0f
            val grit = (rng.nextFloat() * 2f - 1f) * 0.35f
            hotSignal[i * 2] = multiTone + impulse + grit
            hotSignal[i * 2 + 1] = multiTone - impulse + grit * 0.7f
        }

        for (isBt in listOf(true, false)) {
            val ceilingDb = if (isBt) CrystalClarityParams.BT_CEILING_DBTP else CrystalClarityParams.WIRED_CEILING_DBTP
            val ceilingLin = if (isBt) CrystalClarityParams.BT_CEILING_LINEAR else CrystalClarityParams.MAX_CEILING_LINEAR
            val proc = CrystalClarityAudioProcessor()
            proc.updateParams(tierParams(CrystalIntensity.EXTREME, bluetoothCeiling = isBt).copy(makeupDriveDb = 6.0f))
            proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
            proc.flush(AudioProcessor.StreamMetadata.DEFAULT)

            val out = decodeFromBytes(processWithEos(proc, encodeToBytes(hotSignal, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
            assertEquals("Frame count invariant over 100k+ frames", hotSignal.size, out.size)

            var maxSample = 0f
            var maxTruePeak = 0f
            for (i in 0 until out.size / 2) {
                val l = out[i * 2]
                val r = out[i * 2 + 1]
                assertTrue("Non-finite sample at frame $i", l.isFinite() && r.isFinite())
                maxSample = max(maxSample, max(abs(l), abs(r)))
                if (i >= 3) {
                    val tpL = measureCatmullRomPeak(out[(i - 3) * 2], out[(i - 2) * 2], out[(i - 1) * 2], l)
                    val tpR = measureCatmullRomPeak(out[(i - 3) * 2 + 1], out[(i - 2) * 2 + 1], out[(i - 1) * 2 + 1], r)
                    maxTruePeak = max(maxTruePeak, max(tpL, tpR))
                }
            }
            val sampleDbtp = 20.0 * log10(maxSample.toDouble().coerceAtLeast(1e-9))
            val estDbtp = 20.0 * log10(maxTruePeak.toDouble().coerceAtLeast(1e-9))
            println(
                "Stress +12dBFS (${if (isBt) "BT" else "WIRED"}): maxSample=%.3f (%.2f dBFS), maxEstTP=%.3f (%.2f dBTP), ceil=%.2f dBTP, limGR=-%.2f dB"
                    .format(maxSample, sampleDbtp, maxTruePeak, estDbtp, ceilingDb, proc.lastTelemetry.limiterGainReductionDb),
            )
            assertTrue("Sample peak $maxSample exceeded ceiling $ceilingLin", maxSample <= ceilingLin + 1e-4f)
            assertTrue("Estimated true peak $estDbtp dBTP exceeded ceiling $ceilingDb dBTP (+0.25 dB tolerance)", estDbtp <= ceilingDb + 0.25)
            assertTrue("Telemetry limiter GR must be > 0 dB under +12 dBFS overload", proc.lastTelemetry.limiterGainReductionDb > 1.0f)
            proc.reset()
        }
    }

    @Test
    fun crossoverThreeBandSumIsFlatWhenNeutral() {
        val rate = 48_000
        val neutral =
            CrystalClarityParams(
                enabled = true,
                subSonicCutHz = 25f,
                mudCutDb = 0f,
                midVocalLiftDb = 0f,
                sideVocalDuckDb = 0f,
                upwardCompMaxDb = 0f,
                harshnessMaxCutDb = 0f,
                midPresenceDb = 0f,
                sidePresenceDb = 0f,
                airShelfDb = 0f,
                deEsserMaxCutDb = 0f,
                makeupDriveDb = 0f,
                adaptiveDynamicsEnabled = false,
                speakerExcursionGuard = false,
            )
        val probeFreqs = listOf(120.0, 220.0, 600.0, 1500.0, 4500.0, 9000.0)
        var maxDeviationDb = 0.0
        for (f in probeFreqs) {
            val outRms = measureSteadyRms(rate, f, 0.2f, neutral)
            val inRms = 0.2 / sqrt(2.0)
            val errDb = abs(20.0 * log10(outRms / inRms))
            maxDeviationDb = max(maxDeviationDb, errDb)
        }
        println("LR4 + AP2 3-band neutral sum max magnitude error across 120Hz..9kHz: %.3f dB".format(maxDeviationDb))
        assertTrue("Expected LR4+AP2 neutral sum deviation < 0.35 dB (got $maxDeviationDb dB)", maxDeviationDb < 0.35)
    }

    @Test
    fun vocalToClutterSnrImprovesMonotonicallyAcrossLightStudioExtreme() {
        val rate = 48_000
        val frames = rate // 1.0s
        val vocalSignal = generateSineStereo(frames, rate, 1_800.0, 0.14f)
        val clutterSignal = FloatArray(frames * 2)
        val incMud = 2.0 * PI * 180.0 / rate
        val incSide = 2.0 * PI * 1_600.0 / rate
        for (i in 0 until frames) {
            val mud = (sin(i * incMud) * 0.14).toFloat()
            val side = (sin(i * incSide) * 0.14).toFloat()
            clutterSignal[i * 2] = mud + side
            clutterSignal[i * 2 + 1] = mud - side
        }

        val inSnrDb = 20.0 * log10(rms(vocalSignal, skipFrames = rate / 4) / rms(clutterSignal, skipFrames = rate / 4).coerceAtLeast(1e-9))
        val snrLifts = LinkedHashMap<CrystalIntensity, Double>()
        for (intensity in CrystalIntensity.entries) {
            val p = tierParams(intensity, bluetoothCeiling = false).copy(adaptiveDynamicsEnabled = false, upwardCompMaxDb = 0f, makeupDriveDb = 0f)
            val vocRms = measureRmsOfSignal(rate, vocalSignal, p)
            val cluRms = measureRmsOfSignal(rate, clutterSignal, p)
            val outSnrDb = 20.0 * log10(vocRms / cluRms.coerceAtLeast(1e-9))
            snrLifts[intensity] = outSnrDb - inSnrDb
        }
        println(
            "Vocal-vs-Clutter SNR lift (vs raw %.2f dB): LIGHT=+%.2f dB, STUDIO=+%.2f dB, EXTREME=+%.2f dB"
                .format(inSnrDb, snrLifts[CrystalIntensity.LIGHT], snrLifts[CrystalIntensity.STUDIO], snrLifts[CrystalIntensity.EXTREME]),
        )
        assertTrue(snrLifts.getValue(CrystalIntensity.LIGHT) > 1.0)
        assertTrue(snrLifts.getValue(CrystalIntensity.STUDIO) > snrLifts.getValue(CrystalIntensity.LIGHT) + 1.5)
        assertTrue(snrLifts.getValue(CrystalIntensity.EXTREME) > snrLifts.getValue(CrystalIntensity.STUDIO) + 1.5)
    }

    @Test
    fun monoTrackGuardPreventsAbnormalGainJumpAndInstability() {
        val rate = 48_000
        val frames = rate * 2
        val monoSignal = generateSineStereo(frames, rate, 1_000.0, 0.25f) // L == R
        val stereoSignal = FloatArray(frames * 2)
        val incM = 2.0 * PI * 1_000.0 / rate
        val incS = 2.0 * PI * 1_250.0 / rate
        for (i in 0 until frames) {
            val m = (sin(i * incM) * 0.18).toFloat()
            val s = (sin(i * incS) * 0.18).toFloat()
            stereoSignal[i * 2] = m + s
            stereoSignal[i * 2 + 1] = m - s
        }

        val monoProc = CrystalClarityAudioProcessor()
        monoProc.updateParams(tierParams(CrystalIntensity.EXTREME))
        monoProc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        monoProc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val monoOut = decodeFromBytes(processWithEos(monoProc, encodeToBytes(monoSignal, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
        val monoGuard = monoProc.lastTelemetry.monoGuardAmount
        val monoLift = monoProc.lastTelemetry.vocalLiftDb
        monoProc.reset()

        val stereoProc = CrystalClarityAudioProcessor()
        stereoProc.updateParams(tierParams(CrystalIntensity.EXTREME))
        stereoProc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        stereoProc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processWithEos(stereoProc, encodeToBytes(stereoSignal, C.ENCODING_PCM_FLOAT))
        val stereoGuard = stereoProc.lastTelemetry.monoGuardAmount
        val stereoLift = stereoProc.lastTelemetry.vocalLiftDb
        stereoProc.reset()

        println("Mono guard check: monoGuard=%.2f (lift=+%.2f dB), stereoGuard=%.2f (lift=+%.2f dB)".format(monoGuard, monoLift, stereoGuard, stereoLift))
        assertTrue("Mono track must engage guard > 0.8 (got $monoGuard)", monoGuard > 0.8f)
        assertTrue("Stereo track must keep guard < 0.2 (got $stereoGuard)", stereoGuard < 0.2f)
        assertTrue("Mono vocal lift ($monoLift) must stay below stereo vocal lift ($stereoLift)", monoLift < stereoLift)
        assertTrue("All mono samples must remain finite & bounded", monoOut.all { it.isFinite() && abs(it) <= CrystalClarityParams.MAX_CEILING_LINEAR + 1e-4f })
    }

    @Test
    fun noiseGateBlocksUpwardBoostOnMinus70DbfsFloor() {
        val rate = 48_000
        val frames = rate * 2
        val floorAmp = 0.000316f // -70 dBFS
        val noiseFloor = generateWhiteNoiseStereo(frames, seed = 7, amp = floorAmp)
        val inRms = rms(noiseFloor, skipFrames = 0)

        val proc = CrystalClarityAudioProcessor()
        proc.updateParams(tierParams(CrystalIntensity.EXTREME).copy(makeupDriveDb = 0f, midPresenceDb = 0f, airShelfDb = 0f, midVocalLiftDb = 0f))
        proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out = decodeFromBytes(processWithEos(proc, encodeToBytes(noiseFloor, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
        val outRms = rms(out, skipFrames = rate / 2)
        val deltaDb = 20.0 * log10(outRms / inRms.coerceAtLeast(1e-12))
        println("Noise gate -70 dBFS floor delta: %+.2f dB (driveTrim=%.2f dB)".format(deltaDb, proc.adaptiveDriveTrimDb))
        assertTrue("Noise floor must NOT be boosted (delta=$deltaDb dB)", deltaDb <= 0.25)
        assertEquals(0f, proc.adaptiveDriveTrimDb, 0f)
        proc.reset()
    }

    @Test
    fun dynamicSibilanceEngagesOnlyOnLoud6k8Burst() {
        val rate = 48_000
        val flatHigh =
            CrystalClarityParams(
                enabled = true,
                subSonicCutHz = 25f,
                mudCutDb = 0f,
                midVocalLiftDb = 0f,
                sideVocalDuckDb = 0f,
                upwardCompMaxDb = 0f,
                harshnessMaxCutDb = 0f,
                midPresenceDb = 0f,
                sidePresenceDb = 0f,
                airShelfDb = 0f,
                makeupDriveDb = 0f,
                adaptiveDynamicsEnabled = false,
                speakerExcursionGuard = false,
            )

        val quietNoDeEss = measureSteadyRms(rate, 6800.0, amp = 0.04f, params = flatHigh.copy(deEsserMaxCutDb = 0f))
        val quietWithDeEss = measureSteadyRms(rate, 6800.0, amp = 0.04f, params = flatHigh.copy(deEsserMaxCutDb = 4.8f))
        val quietCutDb = 20.0 * log10(quietNoDeEss / quietWithDeEss.coerceAtLeast(1e-12))

        val loudNoDeEss = measureSteadyRms(rate, 6800.0, amp = 0.50f, params = flatHigh.copy(deEsserMaxCutDb = 0f))
        val loudWithDeEss = measureSteadyRms(rate, 6800.0, amp = 0.50f, params = flatHigh.copy(deEsserMaxCutDb = 4.8f))
        val loudCutDb = 20.0 * log10(loudNoDeEss / loudWithDeEss.coerceAtLeast(1e-12))

        println("Dynamic 6.8 kHz de-esser: quietCut=-%.2f dB, loudCut=-%.2f dB".format(quietCutDb, loudCutDb))
        assertTrue("Quiet 6.8 kHz below threshold must stay untouched (<0.2 dB cut, got $quietCutDb)", abs(quietCutDb) < 0.2)
        assertTrue("Loud 6.8 kHz burst must attenuate >= 2.0 dB (got $loudCutDb)", loudCutDb >= 2.0)
    }

    @Test
    fun loudnessMaximizerRaisesMinus16DbfsMusicMonotonicallyAcrossTiers() {
        val rate = 48_000
        val frames = rate * 2
        val music = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            // Simulated -16 dBFS RMS stereo mix (bass + vocal mid + harmony side + highs).
            val mid = (sin(2.0 * PI * 90.0 * t) * 0.08 + sin(2.0 * PI * 1_400.0 * t) * 0.14 + sin(2.0 * PI * 5_200.0 * t) * 0.04).toFloat()
            val side = (sin(2.0 * PI * 620.0 * t) * 0.08 + sin(2.0 * PI * 3_800.0 * t) * 0.05).toFloat()
            music[i * 2] = mid + side
            music[i * 2 + 1] = mid - side
        }
        val inRms = rms(music, skipFrames = rate / 4)
        val outDbMap = LinkedHashMap<CrystalIntensity, Double>()
        for (intensity in CrystalIntensity.entries) {
            val proc = CrystalClarityAudioProcessor()
            proc.updateParams(tierParams(intensity, bluetoothCeiling = true))
            proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
            proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
            val out = decodeFromBytes(processWithEos(proc, encodeToBytes(music, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
            val gainDb = 20.0 * log10(rms(out, skipFrames = rate / 2) / inRms.coerceAtLeast(1e-12))
            val peak = out.maxOfOrNull { abs(it) } ?: 0f
            assertTrue("BT ceiling respected for $intensity ($peak)", peak <= CrystalClarityParams.BT_CEILING_LINEAR + 1e-4f)
            outDbMap[intensity] = gainDb
            proc.reset()
        }
        println(
            "Clean RMS loudness lift (-16 dBFS music, BT -1.0 dBTP): LIGHT=+%.2f dB, STUDIO=+%.2f dB, EXTREME=+%.2f dB"
                .format(outDbMap[CrystalIntensity.LIGHT], outDbMap[CrystalIntensity.STUDIO], outDbMap[CrystalIntensity.EXTREME]),
        )
        assertTrue(outDbMap.getValue(CrystalIntensity.LIGHT) > 0.3)
        assertTrue(outDbMap.getValue(CrystalIntensity.STUDIO) > outDbMap.getValue(CrystalIntensity.LIGHT) + 1.0)
        assertTrue(outDbMap.getValue(CrystalIntensity.EXTREME) > outDbMap.getValue(CrystalIntensity.STUDIO) + 1.0)
    }

    @Test
    fun stabilityAndPeakCeilingHoldAcrossRatesAndEncodings() {
        val rates = listOf(44_100, 48_000, 96_000)
        val encodings = listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)

        for (rate in rates) {
            for (encoding in encodings) {
                val processor = CrystalClarityAudioProcessor()
                processor.updateParams(tierParams(CrystalIntensity.EXTREME, bluetoothCeiling = false))
                val format = AudioProcessor.AudioFormat(rate, 2, encoding)
                assertEquals(format, processor.configure(format))
                processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

                val frames = rate / 5
                val impulse = FloatArray(frames * 2).apply { this[0] = 1f; this[1] = 1f }
                val sweep = generateLinearSweepStereo(frames, rate, startHz = 20.0, endHz = 18_000.0, amp = 1.0f)
                val noise = generateWhiteNoiseStereo(frames, seed = 99, amp = 1.0f)

                for (signal in listOf(impulse, sweep, noise)) {
                    val out = decodeFromBytes(processWithEos(processor, encodeToBytes(signal, encoding)), encoding)
                    assertEquals(signal.size, out.size)
                    for (sample in out) {
                        assertTrue("Non-finite sample at rate=$rate enc=$encoding", sample.isFinite())
                        val limit = if (encoding == C.ENCODING_PCM_FLOAT) 0.97f else 1.0f
                        assertTrue("Peak exceeded ceiling ($sample > $limit) at rate=$rate enc=$encoding", abs(sample) <= limit)
                    }
                    processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
                }
                assertTrue(processor.currentEstimatedMemoryBytes() > 0L)
                processor.reset()
            }
        }
    }

    @Test
    fun frameCountIsInvariantAndFlushClearsFilterState() {
        val processor = CrystalClarityAudioProcessor()
        processor.updateParams(carParams)
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val totalFrames = 10_000
        var producedBytes = 0
        var offset = 0
        while (offset < totalFrames) {
            val count = minOf(1_024, totalFrames - offset)
            val chunk = generateSineStereo(count, 48_000, 1000.0, 0.4f)
            val input = ByteBuffer.wrap(encodeToBytes(chunk, C.ENCODING_PCM_FLOAT)).order(ByteOrder.nativeOrder())
            processor.queueInput(input)
            producedBytes += drainOutput(processor).size
            offset += count
        }
        processor.queueEndOfStream()
        producedBytes += drainOutput(processor).size
        assertTrue(processor.isEnded)
        assertEquals(totalFrames * 8, producedBytes)
        assertEquals(totalFrames.toLong(), processor.processedFrames)

        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val silence = FloatArray(4096 * 2)
        val afterFlush = decodeFromBytes(processWithEos(processor, encodeToBytes(silence, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
        assertEquals("Flush must leave zero residual filter tail", 0f, afterFlush.maxOfOrNull { abs(it) } ?: 0f, 0f)
        processor.reset()
    }

    @Test
    fun enableAndDisableTransitionsAreClickFree() {
        val rate = 48_000
        val processor = CrystalClarityAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val blockFrames = 256
        val outputs = ArrayList<Float>(rate)
        var phase = 0.0
        val inc = 2.0 * PI * 440.0 / rate
        val totalBlocks = (rate * 0.35f).toInt() / blockFrames

        for (b in 0 until totalBlocks) {
            when (b) {
                0 -> processor.updateParams(CrystalClarityParams.DISABLED)
                16 -> processor.updateParams(carParams)
                42 -> processor.updateParams(CrystalClarityParams.DISABLED)
            }
            val block = FloatArray(blockFrames * 2)
            for (f in 0 until blockFrames) {
                val s = (sin(phase) * 0.45).toFloat()
                block[f * 2] = s
                block[f * 2 + 1] = s
                phase += inc
            }
            val out = decodeFromBytes(processWhole(processor, encodeToBytes(block, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
            for (v in out) outputs += v
        }

        var maxDeltaL = 0f
        var maxDeltaR = 0f
        for (i in 1 until outputs.size / 2) {
            maxDeltaL = maxOf(maxDeltaL, abs(outputs[i * 2] - outputs[(i - 1) * 2]))
            maxDeltaR = maxOf(maxDeltaR, abs(outputs[i * 2 + 1] - outputs[(i - 1) * 2 + 1]))
        }
        println("CrystalClarity v2 max transition delta: L=$maxDeltaL, R=$maxDeltaR, mem48k=${estimateMemoryBytes(48_000)} B")
        assertTrue("Detected click on L ($maxDeltaL)", maxDeltaL < 0.15f)
        assertTrue("Detected click on R ($maxDeltaR)", maxDeltaR < 0.15f)
        processor.reset()
    }

    @Test
    fun songAdaptiveRmsTrimsLoudAndQuietMastersWithinStrictBounds() {
        val rate = 48_000
        val frames = rate * 4

        val loudProc = CrystalClarityAudioProcessor()
        loudProc.updateParams(carParams.copy(adaptiveDynamicsEnabled = true))
        loudProc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        loudProc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processWithEos(loudProc, encodeToBytes(generateSineStereo(frames, rate, 1000.0, 0.71f), C.ENCODING_PCM_FLOAT))
        val loudTrim = loudProc.adaptiveDriveTrimDb
        loudProc.reset()

        val quietProc = CrystalClarityAudioProcessor()
        quietProc.updateParams(carParams.copy(adaptiveDynamicsEnabled = true))
        quietProc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        quietProc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processWithEos(quietProc, encodeToBytes(generateSineStereo(frames, rate, 1000.0, 0.112f), C.ENCODING_PCM_FLOAT))
        val quietTrim = quietProc.adaptiveDriveTrimDb
        quietProc.reset()

        println("Song-adaptive 1.2s RMS drive trim: loud=%.2f dB, quiet=+%.2f dB".format(loudTrim, quietTrim))
        assertTrue("Loud master must trim down in [-4.5, -1.0] dB (got $loudTrim dB)", loudTrim in -4.5f..-1.0f)
        assertTrue("Quiet master must open up in [0.5, 2.0] dB (got $quietTrim dB)", quietTrim in 0.5f..2.0f)
    }

    @Test
    fun hotMasterDoesNotOverLimitAndStaysPunchyOnBluetoothCeiling() {
        val rate = 48_000
        val frames = rate * 4
        val hotMix = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            // Simulated modern -7 dBFS hot stereo mix (bass + vocal + side harmony).
            val mid = (sin(2.0 * PI * 85.0 * t) * 0.25 + sin(2.0 * PI * 1_600.0 * t) * 0.30 + sin(2.0 * PI * 5_500.0 * t) * 0.10).toFloat()
            val side = (sin(2.0 * PI * 580.0 * t) * 0.20 + sin(2.0 * PI * 3_500.0 * t) * 0.14).toFloat()
            hotMix[i * 2] = (mid + side).coerceIn(-0.98f, 0.98f)
            hotMix[i * 2 + 1] = (mid - side).coerceIn(-0.98f, 0.98f)
        }
        val inRmsDb = 20.0 * log10(rms(hotMix, skipFrames = rate / 2))
        val proc = CrystalClarityAudioProcessor()
        proc.updateParams(tierParams(CrystalIntensity.STUDIO, bluetoothCeiling = true))
        proc.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out = decodeFromBytes(processWithEos(proc, encodeToBytes(hotMix, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
        val outRmsDb = 20.0 * log10(rms(out, skipFrames = rate * 2))
        val grDb = proc.lastTelemetry.limiterGainReductionDb
        println("Hot master (STUDIO BT -1.0 dBTP): in=%.2f dBFS -> out=%.2f dBFS, limGR=-%.2f dB".format(inRmsDb, outRmsDb, grDb))
        assertTrue("Hot master must not lose >2.5 dB loudness (in=$inRmsDb, out=$outRmsDb)", outRmsDb >= inRmsDb - 2.5)
        assertTrue("Hot master peak must respect BT ceiling", out.all { abs(it) <= CrystalClarityParams.BT_CEILING_LINEAR + 1e-4f })
        proc.reset()
    }

    @Test
    fun silenceFreezesAdaptationSpeakerExcursionShavesBassAndFlushResets() {
        val rate = 48_000
        val processor = CrystalClarityAudioProcessor()
        processor.updateParams(carParams.copy(subSonicCutHz = 70f, adaptiveDynamicsEnabled = true, speakerExcursionGuard = true))
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val nearSilence = generateSineStereo(rate * 2, rate, 1000.0, 0.0005f)
        processWithEos(processor, encodeToBytes(nearSilence, C.ENCODING_PCM_FLOAT))
        assertEquals(0f, processor.adaptiveDriveTrimDb, 0f)
        assertEquals(0f, processor.adaptiveMudTiltDb, 0f)
        assertEquals(0f, processor.speakerExcursionCutDb, 0f)

        val loudBass = generateSineStereo(rate * 3, rate, 95.0, 0.7f)
        processWithEos(processor, encodeToBytes(loudBass, C.ENCODING_PCM_FLOAT))
        val excCut = processor.speakerExcursionCutDb
        println("Speaker 95 Hz excursion guard cut: -%.2f dB".format(excCut))
        assertTrue("Speaker excursion guard must shave sustained 95 Hz bass in (0.1, 1.2] dB (got $excCut dB)", excCut in 0.1f..1.2f)

        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertEquals(0f, processor.adaptiveDriveTrimDb, 0f)
        assertEquals(0f, processor.adaptiveMudTiltDb, 0f)
        assertEquals(0f, processor.speakerExcursionCutDb, 0f)
        processor.reset()
    }

    @Test
    fun unsupportedFormatsReturnNotSetSafely() {
        val processor = CrystalClarityAudioProcessor()
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT)))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(AudioProcessor.AudioFormat(4_000, 2, C.ENCODING_PCM_FLOAT)))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, processor.configure(AudioProcessor.AudioFormat(384_000, 2, C.ENCODING_PCM_FLOAT)))
    }

    private fun measureCatmullRomPeak(
        p0: Float,
        p1: Float,
        p2: Float,
        p3: Float,
    ): Float {
        var peak = max(abs(p1), abs(p2))
        val c0 = 2f * p1
        val c1 = -p0 + p2
        val c2 = 2f * p0 - 5f * p1 + 4f * p2 - p3
        val c3 = -p0 + 3f * p1 - 3f * p2 + p3
        for (t in floatArrayOf(0.25f, 0.5f, 0.75f)) {
            val v = abs(0.5f * (c0 + c1 * t + c2 * t * t + c3 * t * t * t))
            if (v > peak) peak = v
        }
        return peak
    }

    private fun measureSteadyRms(
        sampleRate: Int,
        freqHz: Double,
        amp: Float,
        params: CrystalClarityParams,
    ): Double = measureRmsOfSignal(sampleRate, generateSineStereo(sampleRate / 2, sampleRate, freqHz, amp), params)

    private fun measureRmsOfSignal(
        sampleRate: Int,
        input: FloatArray,
        params: CrystalClarityParams,
    ): Double {
        val processor = CrystalClarityAudioProcessor()
        processor.updateParams(params)
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val output = decodeFromBytes(processWithEos(processor, encodeToBytes(input, C.ENCODING_PCM_FLOAT)), C.ENCODING_PCM_FLOAT)
        processor.reset()
        return rms(output, skipFrames = input.size / 4)
    }

    private fun rms(
        samples: FloatArray,
        skipFrames: Int,
    ): Double {
        val start = (skipFrames * 2).coerceIn(0, (samples.size - 2).coerceAtLeast(0))
        var sumSq = 0.0
        for (i in start until samples.size) sumSq += samples[i].toDouble() * samples[i].toDouble()
        return sqrt(sumSq / (samples.size - start).coerceAtLeast(1))
    }

    private fun estimateMemoryBytes(sampleRate: Int): Long {
        val processor = CrystalClarityAudioProcessor()
        processor.updateParams(carParams)
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processWhole(processor, encodeToBytes(FloatArray(256 * 2), C.ENCODING_PCM_FLOAT))
        return processor.currentEstimatedMemoryBytes().also { processor.reset() }
    }

    private fun processWithEos(
        processor: CrystalClarityAudioProcessor,
        bytes: ByteArray,
    ): ByteArray {
        val chunks = ArrayList<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(4096, bytes.size - offset)
            val input = ByteBuffer.allocateDirect(len).order(ByteOrder.nativeOrder())
            input.put(bytes, offset, len)
            input.flip()
            processor.queueInput(input)
            val chunk = drainOutput(processor)
            if (chunk.isNotEmpty()) chunks += chunk
            offset += len
        }
        processor.queueEndOfStream()
        val tail = drainOutput(processor)
        if (tail.isNotEmpty()) chunks += tail
        return concat(chunks)
    }

    private fun processWhole(
        processor: CrystalClarityAudioProcessor,
        bytes: ByteArray,
    ): ByteArray {
        val chunks = ArrayList<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(4096, bytes.size - offset)
            val input = ByteBuffer.allocateDirect(len).order(ByteOrder.nativeOrder())
            input.put(bytes, offset, len)
            input.flip()
            processor.queueInput(input)
            val chunk = drainOutput(processor)
            if (chunk.isNotEmpty()) chunks += chunk
            offset += len
        }
        return concat(chunks)
    }

    private fun concat(chunks: List<ByteArray>): ByteArray {
        val out = ByteArray(chunks.sumOf { it.size })
        var pos = 0
        for (c in chunks) {
            System.arraycopy(c, 0, out, pos, c.size)
            pos += c.size
        }
        return out
    }

    private fun drainOutput(processor: AudioProcessor): ByteArray {
        val buf = processor.output
        val rem = buf.remaining()
        if (rem == 0) return ByteArray(0)
        return ByteArray(rem).also { buf.get(it) }
    }

    private fun encodeToBytes(
        samples: FloatArray,
        encoding: Int,
    ): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2).order(ByteOrder.nativeOrder())
        for (s in samples) {
            if (encoding == C.ENCODING_PCM_FLOAT) bb.putFloat(s) else bb.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        return bb.array()
    }

    private fun decodeFromBytes(
        bytes: ByteArray,
        encoding: Int,
    ): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        return if (encoding == C.ENCODING_PCM_FLOAT) FloatArray(bytes.size / 4) { bb.float } else FloatArray(bytes.size / 2) { bb.short / 32768f }
    }

    private fun generateSineStereo(
        frameCount: Int,
        sampleRate: Int,
        freqHz: Double,
        amp: Float,
    ): FloatArray {
        val out = FloatArray(frameCount * 2)
        val inc = 2.0 * PI * freqHz / sampleRate
        var phase = 0.0
        for (i in 0 until frameCount) {
            val s = (sin(phase) * amp).toFloat()
            out[i * 2] = s
            out[i * 2 + 1] = s
            phase += inc
        }
        return out
    }

    private fun generateLinearSweepStereo(
        frameCount: Int,
        sampleRate: Int,
        startHz: Double,
        endHz: Double,
        amp: Float,
    ): FloatArray {
        val out = FloatArray(frameCount * 2)
        var phase = 0.0
        val denom = frameCount.coerceAtLeast(1).toDouble()
        for (i in 0 until frameCount) {
            val freq = startHz + (endHz - startHz) * (i / denom)
            phase += 2.0 * PI * freq / sampleRate
            val s = (sin(phase) * amp).toFloat()
            out[i * 2] = s
            out[i * 2 + 1] = s
        }
        return out
    }

    private fun generateWhiteNoiseStereo(
        frameCount: Int,
        seed: Int,
        amp: Float,
    ): FloatArray {
        val rng = Random(seed)
        return FloatArray(frameCount * 2) { (rng.nextFloat() * 2f - 1f) * amp }
    }
}
