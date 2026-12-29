/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import com.aurawave.shared.audio.Bs2bParams
import com.aurawave.shared.audio.ConcertHallParams
import com.aurawave.shared.audio.CrystalClarityParams
import com.aurawave.shared.audio.CrystalIntensity
import com.aurawave.shared.equalizer.EqualizerConfiguration
import com.aurawave.shared.equalizer.EqualizerProfile
import com.aurawave.shared.equalizer.ParametricEqBand
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class BridgeRawPassThroughTest {
    private val manualEqProfile =
        EqualizerProfile(
            id = "bridge-test-manual",
            name = "Bridge Test Manual",
            preamp = 2.0,
            bands =
                listOf(
                    ParametricEqBand(frequency = 120.0, gain = 5.0, q = 0.9, enabled = true),
                    ParametricEqBand(frequency = 2_400.0, gain = 4.5, q = 1.1, enabled = true),
                ),
        )

    private val roomEqProfile =
        EqualizerProfile(
            id = "bridge-test-room",
            name = "Bridge Test Room",
            preamp = 0.0,
            bands =
                listOf(
                    ParametricEqBand(frequency = 480.0, gain = -3.5, q = 1.4, enabled = true),
                    ParametricEqBand(frequency = 6_000.0, gain = 3.0, q = 1.2, enabled = true),
                ),
        )

    private val hallParams =
        ConcertHallParams(
            enabled = true,
            wetMix = 0.22f,
            bassCrossoverHz = 160f,
            preDelayMs = 20f,
            rt60Seconds = 1.4f,
            dampingHz = 6_500f,
            earlyMix = 0.45f,
            midSideWidth = 1.15f,
        )

    private val crystalParams =
        CrystalClarityParams(
            enabled = true,
            intensity = CrystalIntensity.STUDIO,
            subSonicCutHz = 40f,
            mudCutHz = 210f,
            mudCutDb = -2.7f,
            mudCutQ = 1.1f,
            vocalCoreLowHz = 220f,
            vocalCoreHighHz = 4_500f,
            midVocalLiftDb = 2.6f,
            sideVocalDuckDb = -1.6f,
            upwardCompMaxDb = 3.2f,
            harshnessMaxCutDb = 3.0f,
            midPresenceHz = 3_200f,
            midPresenceDb = 3.2f,
            midPresenceQ = 0.95f,
            sidePresenceDb = 0.9f,
            airShelfHz = 10_500f,
            airShelfDb = 2.4f,
            deEsserMaxCutDb = 3.5f,
            makeupDriveDb = 3.0f,
            lookaheadMs = 3.0f,
            truePeakCeilingDbtp = CrystalClarityParams.WIRED_CEILING_DBTP,
            ceilingLinear = CrystalClarityParams.MAX_CEILING_LINEAR,
        )

    private inner class LocalChain(
        val equalizer: EqualizerAudioProcessor,
        val normalization: NormalizationAudioProcessor,
        val concertHall: ConcertHallAudioProcessor,
        val crystalClarity: CrystalClarityAudioProcessor,
        val bs2b: Bs2bCrossfeedAudioProcessor,
    ) {
        val all: List<AudioProcessor> = listOf(equalizer, normalization, concertHall, crystalClarity, bs2b)

        fun configure(format: AudioProcessor.AudioFormat) {
            all.forEach {
                assertEquals(format, it.configure(format))
                it.flush(AudioProcessor.StreamMetadata.DEFAULT)
            }
            normalization.refreshGain()
        }

        fun setBypassedForBridge(bypassed: Boolean) {
            equalizer.bypassedForBridge = bypassed
            normalization.bypassedForBridge = bypassed
            concertHall.bypassedForBridge = bypassed
            crystalClarity.bypassedForBridge = bypassed
            bs2b.bypassedForBridge = bypassed
        }

        fun processChunks(
            bytes: ByteArray,
            chunkBytes: Int = 4_096,
            order: ByteOrder = ByteOrder.nativeOrder(),
        ): ByteArray {
            var current = bytes
            for (processor in all) {
                current = runSingleProcessor(processor, current, chunkBytes, order)
            }
            return current
        }

        fun finishEndOfStream(order: ByteOrder = ByteOrder.nativeOrder()): ByteArray {
            val drained = ArrayList<ByteArray>()
            for (index in all.indices) {
                val processor = all[index]
                processor.queueEndOfStream()
                var tail = drainOutput(processor)
                for (next in index + 1 until all.size) {
                    if (tail.isEmpty()) break
                    tail = runSingleProcessor(all[next], tail, chunkBytes = tail.size.coerceAtLeast(1), order = order)
                }
                if (tail.isNotEmpty()) drained += tail
                assertTrue("Processor $processor must report isEnded() after EOS", processor.isEnded)
            }
            return concat(drained)
        }

        fun reset() {
            all.forEach { it.reset() }
        }
    }

    private fun createAggressiveChain(): LocalChain =
        LocalChain(
            equalizer =
                EqualizerAudioProcessor(
                    deviceCalibrationProfile = { roomEqProfile },
                    configuration = { EqualizerConfiguration(profile = manualEqProfile, preampDb = 3.0) },
                ),
            normalization = NormalizationAudioProcessor { 0.55f },
            concertHall = ConcertHallAudioProcessor(requestedFdnChannels = 8).apply { updateParams(hallParams) },
            crystalClarity = CrystalClarityAudioProcessor().apply { updateParams(crystalParams) },
            bs2b = Bs2bCrossfeedAudioProcessor().apply { updateParams(Bs2bParams.HEADPHONE_SUBTLE) },
        )

    @Test
    fun allFiveChainedProcessorsAreBitExactWhenBypassedForBridge() {
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)) {
            val chain = createAggressiveChain()
            chain.setBypassedForBridge(true)
            chain.configure(AudioProcessor.AudioFormat(48_000, 2, encoding))

            val inputSamples = generateStereoProgram(frameCount = 8_192, sampleRate = 48_000)
            val inputBytes = encodeToBytes(inputSamples, encoding)
            val outputChunks = chain.processChunks(inputBytes)
            val eosTail = chain.finishEndOfStream()
            val outputBytes = concat(listOf(outputChunks, eosTail))

            assertArrayEquals("Encoding=$encoding bridged output must be byte-exact", inputBytes, outputBytes)
            assertEquals(0.0f, maxAbsDiff(inputBytes, outputBytes, encoding), 0.0f)
            assertEquals("true", chain.equalizer.diagnosticDetails()["eqBridgeBypassed"])
            assertEquals("true", chain.concertHall.diagnosticDetails()["hallBridgeBypassed"])
            assertEquals("true", chain.crystalClarity.diagnosticDetails()["crystalBridgeBypassed"])
            assertEquals("true", chain.bs2b.diagnosticDetails()["bs2bBridgeBypassed"])
            assertEquals(1f, chain.normalization.normalizationGain, 0f)
            chain.normalization.applyAtSplice = true
            assertEquals(1f, chain.normalization.spliceGain, 0f)
            chain.reset()
        }
    }

    @Test
    fun allFiveChainedProcessorsModifySignalWhenUnbridged() {
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)) {
            val chain = createAggressiveChain()
            chain.setBypassedForBridge(false)
            chain.configure(AudioProcessor.AudioFormat(48_000, 2, encoding))

            val inputSamples = generateStereoProgram(frameCount = 8_192, sampleRate = 48_000)
            val inputBytes = encodeToBytes(inputSamples, encoding)
            val outputBytes = concat(listOf(chain.processChunks(inputBytes), chain.finishEndOfStream()))

            assertEquals("Frame count invariant for encoding=$encoding", inputBytes.size, outputBytes.size)
            val outFloats = decodeToFloats(outputBytes, encoding)
            assertTrue("All unbridged output samples must be finite", outFloats.all { it.isFinite() })
            val diff = maxAbsDiff(inputBytes, outputBytes, encoding)
            assertTrue("Expected unbridged DSP chain to modify signal (> 0.05f, got $diff)", diff > 0.05f)
            chain.reset()
        }
    }

    @Test
    fun midStreamBridgeTransitionsResetStateCleanlyWithoutStaleTailOrNan() {
        val encoding = C.ENCODING_PCM_FLOAT
        val chain = createAggressiveChain()
        chain.configure(AudioProcessor.AudioFormat(48_000, 2, encoding))

        // Phase A: bridged raw pass-through from start.
        chain.setBypassedForBridge(true)
        val rawA = encodeToBytes(generateStereoProgram(frameCount = 2_048, sampleRate = 48_000), encoding)
        val outA = chain.processChunks(rawA)
        assertEquals(0.0f, maxAbsDiff(rawA, outA, encoding), 0.0f)

        // Phase B: unbridged fallback builds EQ, FDN reverb tail, Crystal lookahead, and BS2B delay state.
        chain.setBypassedForBridge(false)
        val rawB = encodeToBytes(generateStereoProgram(frameCount = 12_288, sampleRate = 48_000), encoding)
        val outB = chain.processChunks(rawB)
        assertTrue(decodeToFloats(outB, encoding).all { it.isFinite() })
        assertTrue(maxAbsDiff(rawB, outB, encoding) > 0.05f)

        // Phase C: re-bridged mid-stream without manual flush() — must immediately emit bit-exact input with zero stale tail.
        chain.setBypassedForBridge(true)
        val silenceBytes = encodeToBytes(FloatArray(4_096 * 2), encoding)
        val outSilenceBridged = chain.processChunks(silenceBytes)
        assertEquals(0.0f, maxAbsDiff(silenceBytes, outSilenceBridged, encoding), 0.0f)

        val overshootInput =
            encodeToBytes(
                FloatArray(512 * 2) { idx -> if (idx % 2 == 0) 1.35f else -1.2f },
                encoding,
            )
        val outOvershootBridged = chain.processChunks(overshootInput)
        assertArrayEquals(overshootInput, outOvershootBridged)
        assertEquals(0.0f, maxAbsDiff(overshootInput, outOvershootBridged, encoding), 0.0f)

        // Phase D: unbridged again on silence — stale Phase B reverb/lookahead tail must be zeroed.
        chain.setBypassedForBridge(false)
        val outSilenceUnbridged = chain.processChunks(silenceBytes)
        val outSilenceFloats = decodeToFloats(outSilenceUnbridged, encoding)
        assertTrue(outSilenceFloats.all { it.isFinite() })
        val maxResidual = outSilenceFloats.maxOfOrNull { abs(it) } ?: 0f
        assertEquals("Re-entering unbridged mode must not leak stale DSP tail", 0.0f, maxResidual, 0.0f)

        val eosTail = chain.finishEndOfStream()
        assertTrue(decodeToFloats(eosTail, encoding).all { it.isFinite() })
        chain.reset()
    }

    @Test
    fun soundBrainBridgeAudioSinkInvokesCallbackOnConnectDisconnectAndFallback() {
        val fakeSink = RecordingAudioSink()
        val bridgeEvents = mutableListOf<Boolean>()
        val recordedVolumes = mutableListOf<Float>()
        var allowed = true
        var connected = false
        var sessionOk = true
        var writeStatus = BridgeWriteStatus.WRITTEN

        val sink =
            SoundBrainBridgeAudioSink(
                sink = fakeSink.proxy,
                isBridgeAllowed = { allowed },
                onBridgeActiveChanged = { bridgeEvents += it },
                isBridgeActive = { connected },
                ensureBridgeSession = { _, _ -> sessionOk },
                writeBridgePcm = { buf, _, _, vol ->
                    recordedVolumes += vol
                    if (writeStatus == BridgeWriteStatus.WRITTEN) {
                        val frames = buf.remaining() / 4
                        buf.position(buf.limit())
                        BridgeWriteOutcome(BridgeWriteStatus.WRITTEN, framesWritten = frames)
                    } else {
                        BridgeWriteOutcome(writeStatus)
                    }
                },
                setBridgePlaying = {},
                flushBridge = {},
                bridgePositionUs = { _, _, _ -> 0L },
                bridgeHasPendingAudio = { false },
            )

        val format =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build()
        sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        sink.play()

        fun buffer() = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())

        // 1. Unbridged initially -> zero callback spam, forwarded to local AudioSink.
        assertTrue(sink.handleBuffer(buffer(), 0L, 1))
        assertTrue(bridgeEvents.isEmpty())
        assertEquals(1, fakeSink.handledBuffers)

        // 2. Connect -> invokes onBridgeActiveChanged(true), pauses & flushes local sink, volumeGain stays 1f.
        connected = true
        assertTrue(sink.handleBuffer(buffer(), 1_000L, 1))
        assertEquals(listOf(true), bridgeEvents)
        assertEquals(1, fakeSink.pauseCalls)
        assertEquals(1, fakeSink.flushCalls)
        assertEquals(1, fakeSink.handledBuffers)
        assertEquals(1f, recordedVolumes.last(), 0f)

        // 3. Sleep-timer fade passes attenuated gain and restores 1f afterward.
        sink.setVolume(0.35f)
        assertTrue(sink.handleBuffer(buffer(), 2_000L, 1))
        assertEquals(0.35f, recordedVolumes.last(), 0f)
        sink.setVolume(1f)
        assertTrue(sink.handleBuffer(buffer(), 3_000L, 1))
        assertEquals(1f, recordedVolumes.last(), 0f)

        // 4. Disconnect -> invokes onBridgeActiveChanged(false) and resumes local AudioSink.
        connected = false
        assertTrue(sink.handleBuffer(buffer(), 4_000L, 1))
        assertEquals(listOf(true, false), bridgeEvents)
        assertEquals(2, fakeSink.handledBuffers)
        assertTrue(fakeSink.playCalls >= 2)

        // 5. Reconnect -> invokes onBridgeActiveChanged(true).
        connected = true
        assertTrue(sink.handleBuffer(buffer(), 5_000L, 1))
        assertEquals(listOf(true, false, true), bridgeEvents)

        // 6. Write SESSION_ERROR -> invokes onBridgeActiveChanged(false) and falls back immediately on that buffer.
        writeStatus = BridgeWriteStatus.SESSION_ERROR
        assertTrue(sink.handleBuffer(buffer(), 6_000L, 1))
        assertEquals(listOf(true, false, true, false), bridgeEvents)
        assertEquals(3, fakeSink.handledBuffers)

        // 7. Failed ensureBridgeSession -> stays in local fallback without duplicate callbacks.
        sessionOk = false
        writeStatus = BridgeWriteStatus.WRITTEN
        assertTrue(sink.handleBuffer(buffer(), 7_000L, 1))
        assertEquals(listOf(true, false, true, false), bridgeEvents)
        assertEquals(4, fakeSink.handledBuffers)

        // 8. Recovery then role demotion (allowSoundBrainBridge = false) -> true then false.
        sessionOk = true
        assertTrue(sink.handleBuffer(buffer(), 8_000L, 1))
        assertEquals(listOf(true, false, true, false, true), bridgeEvents)
        allowed = false
        assertTrue(sink.handleBuffer(buffer(), 9_000L, 1))
        assertEquals(listOf(true, false, true, false, true, false), bridgeEvents)
        assertEquals(5, fakeSink.handledBuffers)
    }

    @Test
    fun bridgeBypassAudioProcessorPreventsSilenceSkippingWhileBridged() {
        val threshold = (Short.MAX_VALUE * 10.0.pow(-50.0 / 20.0)).toInt().toShort()
        val delegate =
            SilenceSkippingAudioProcessor(
                500_000L,
                SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
                SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
                SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
                threshold,
            )
        delegate.setEnabled(true)
        var bridged = true
        val wrapper = BridgeBypassAudioProcessor(delegate) { bridged }
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(format, wrapper.configure(format))
        wrapper.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // 1.5 seconds of silence exceeds the 500 ms minimum silence duration.
        val silenceBytes = ByteArray(48_000 * 4 * 3 / 2)
        val bridgedOut = runSingleProcessor(wrapper, silenceBytes, chunkBytes = 4_096, order = ByteOrder.LITTLE_ENDIAN)
        wrapper.queueEndOfStream()
        val bridgedTail = drainOutput(wrapper)
        assertTrue(wrapper.isEnded)
        assertArrayEquals(silenceBytes, concat(listOf(bridgedOut, bridgedTail)))

        // Unbridged: delegate genuinely skips silence.
        bridged = false
        wrapper.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val unbridgedOut = runSingleProcessor(wrapper, silenceBytes, chunkBytes = 4_096, order = ByteOrder.LITTLE_ENDIAN)
        wrapper.queueEndOfStream()
        val unbridgedTotal = unbridgedOut.size + drainOutput(wrapper).size
        assertTrue(wrapper.isEnded)
        assertFalse("Unbridged SilenceSkippingAudioProcessor should skip prolonged silence", unbridgedTotal == silenceBytes.size)
        assertTrue(unbridgedTotal < silenceBytes.size)
        wrapper.reset()
    }

    private class RecordingAudioSink {
        var handledBuffers = 0
        var pauseCalls = 0
        var playCalls = 0
        var flushCalls = 0

        val proxy: AudioSink =
            Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "handleBuffer" -> {
                        handledBuffers++
                        true
                    }

                    "pause" -> {
                        pauseCalls++
                        Unit
                    }

                    "play" -> {
                        playCalls++
                        Unit
                    }

                    "flush" -> {
                        flushCalls++
                        Unit
                    }

                    "supportsFormat" -> true
                    "getFormatOffloadSupport" -> AudioOffloadSupport.DEFAULT_UNSUPPORTED
                    "getCurrentPositionUs" -> 0L
                    "isEnded", "hasPendingData" -> false
                    "getAudioSessionId" -> 0
                    "getPlaybackSpeed" -> 1f
                    "getVolume" -> 1f
                    "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    "equals" -> false
                    "hashCode" -> 0
                    "toString" -> "RecordingAudioSink"
                    else -> null
                }
            } as AudioSink
    }

    private fun runSingleProcessor(
        processor: AudioProcessor,
        bytes: ByteArray,
        chunkBytes: Int,
        order: ByteOrder,
    ): ByteArray {
        val chunks = ArrayList<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(chunkBytes, bytes.size - offset)
            val input = ByteBuffer.allocateDirect(len).order(order)
            input.put(bytes, offset, len)
            input.flip()
            processor.queueInput(input)
            val outBuf = processor.output
            if (outBuf.hasRemaining()) {
                assertEquals("Byte order must be preserved by $processor", order, outBuf.order())
                val chunk = ByteArray(outBuf.remaining())
                outBuf.get(chunk)
                chunks += chunk
            }
            offset += len
        }
        return concat(chunks)
    }

    private fun drainOutput(processor: AudioProcessor): ByteArray {
        val outBuf = processor.output
        val remaining = outBuf.remaining()
        if (remaining == 0) return ByteArray(0)
        return ByteArray(remaining).also { outBuf.get(it) }
    }

    private fun concat(chunks: List<ByteArray>): ByteArray {
        val total = chunks.sumOf { it.size }
        val result = ByteArray(total)
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, result, pos, chunk.size)
            pos += chunk.size
        }
        return result
    }

    private fun encodeToBytes(
        samples: FloatArray,
        encoding: Int,
    ): ByteArray {
        val bps = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val bb = ByteBuffer.allocate(samples.size * bps).order(ByteOrder.nativeOrder())
        for (s in samples) {
            if (encoding == C.ENCODING_PCM_FLOAT) {
                bb.putFloat(s)
            } else {
                bb.putShort((s.coerceIn(-1f, 1f) * 32_767f).toInt().toShort())
            }
        }
        return bb.array()
    }

    private fun decodeToFloats(
        bytes: ByteArray,
        encoding: Int,
    ): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        return if (encoding == C.ENCODING_PCM_FLOAT) {
            FloatArray(bytes.size / 4) { bb.float }
        } else {
            FloatArray(bytes.size / 2) { bb.short / 32_768f }
        }
    }

    private fun maxAbsDiff(
        expectedBytes: ByteArray,
        actualBytes: ByteArray,
        encoding: Int,
    ): Float {
        assertEquals(expectedBytes.size, actualBytes.size)
        val expected = decodeToFloats(expectedBytes, encoding)
        val actual = decodeToFloats(actualBytes, encoding)
        var maxDiff = 0f
        for (i in expected.indices) {
            val d = abs(expected[i] - actual[i])
            if (d > maxDiff) maxDiff = d
        }
        return maxDiff
    }

    private fun generateStereoProgram(
        frameCount: Int,
        sampleRate: Int,
    ): FloatArray {
        val out = FloatArray(frameCount * 2)
        for (i in 0 until frameCount) {
            val t = i.toDouble() / sampleRate
            val low = sin(2.0 * PI * 110.0 * t) * 0.20
            val mid = sin(2.0 * PI * 1_400.0 * t) * 0.22
            val side = sin(2.0 * PI * 620.0 * t) * 0.14
            val high = sin(2.0 * PI * 6_800.0 * t) * 0.08
            out[i * 2] = (low + mid + side + high).toFloat()
            out[i * 2 + 1] = (low + mid - side + high * 0.7).toFloat()
        }
        return out
    }
}
