/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SoundBrainBridgeTest {
    private fun allocateRing(): ByteBuffer =
        ByteBuffer
            .allocateDirect(SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putLong(SoundBrainBridgeProtocol.OFF_MAGIC, SoundBrainBridgeProtocol.HEADER_MAGIC)
            }

    @Test
    fun headerLayoutAndTotalSizeMatchSharedContract() {
        assertEquals(64, SoundBrainBridgeProtocol.HEADER_BYTES)
        assertEquals(8_192, SoundBrainBridgeProtocol.RING_CAPACITY_FRAMES)
        assertEquals(65_600, SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES)
        assertEquals(0x5342425249444731L, SoundBrainBridgeProtocol.HEADER_MAGIC)
        assertEquals(0, SoundBrainBridgeProtocol.OFF_WRITE_FRAME)
        assertEquals(8, SoundBrainBridgeProtocol.OFF_READ_FRAME)
        assertEquals(16, SoundBrainBridgeProtocol.OFF_FLUSH_EPOCH)
        assertEquals(24, SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH)
        assertEquals(32, SoundBrainBridgeProtocol.OFF_SAMPLE_RATE)
        assertEquals(36, SoundBrainBridgeProtocol.OFF_PLAYING)
        assertEquals(40, SoundBrainBridgeProtocol.OFF_OBOE_LATENCY_FRAMES)
        assertEquals(48, SoundBrainBridgeProtocol.OFF_OBOE_BUFFERED_FRAMES)
        assertEquals(56, SoundBrainBridgeProtocol.OFF_MAGIC)
    }

    @Test
    fun convertsPcm16MonoAndStereoToStereoFloat32Le() {
        val ring = allocateRing()
        val monoInput =
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(16384)
                putShort(-16384)
                flip()
            }
        val monoResult =
            writePcmToBridgeRing(
                ring = ring,
                input = monoInput,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                inputChannels = 1,
                volumeGain = 1f,
                expectedFlushEpoch = 0L,
                releaseFence = {},
                acquireFence = { 0L },
            )
        assertEquals(BridgeWriteStatus.WRITTEN, monoResult.status)
        assertEquals(2, monoResult.framesWritten)
        assertFalse(monoInput.hasRemaining())
        assertEquals(0.5f, ring.getFloat(64), 1e-5f)
        assertEquals(0.5f, ring.getFloat(68), 1e-5f)
        assertEquals(-0.5f, ring.getFloat(72), 1e-5f)
        assertEquals(-0.5f, ring.getFloat(76), 1e-5f)
        assertEquals(2L, ring.getLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME))

        val stereoInput =
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(32767)
                putShort(-32768)
                flip()
            }
        val stereoResult =
            writePcmToBridgeRing(
                ring = ring,
                input = stereoInput,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                inputChannels = 2,
                volumeGain = 0.5f,
                expectedFlushEpoch = 0L,
                releaseFence = {},
                acquireFence = { 0L },
            )
        assertEquals(1, stereoResult.framesWritten)
        assertEquals(0.5f, ring.getFloat(80), 1e-4f)
        assertEquals(-0.5f, ring.getFloat(84), 1e-5f)
    }

    @Test
    fun convertsPcm24AndPcm32AndSanitizesFloat32() {
        val ring = allocateRing()
        // 24-bit LE +0.5 = 0x400000 (bytes: 00, 00, 40)
        val pcm24 = ByteBuffer.wrap(byteArrayOf(0x00, 0x00, 0x40))
        val res24 = writePcmToBridgeRing(ring, pcm24, C.ENCODING_PCM_24BIT, 1, 1f, 0L, {}, { 0L })
        assertEquals(1, res24.framesWritten)
        assertEquals(0.5f, ring.getFloat(64), 1e-5f)
        assertEquals(0.5f, ring.getFloat(68), 1e-5f)

        val pcm32 =
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(-1_073_741_824) // -0.5
                flip()
            }
        val res32 = writePcmToBridgeRing(ring, pcm32, C.ENCODING_PCM_32BIT, 1, 1f, 0L, {}, { 0L })
        assertEquals(1, res32.framesWritten)
        assertEquals(-0.5f, ring.getFloat(72), 1e-5f)

        val pcmFloat =
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(Float.NaN)
                putFloat(Float.POSITIVE_INFINITY)
                flip()
            }
        val resFloat = writePcmToBridgeRing(ring, pcmFloat, C.ENCODING_PCM_FLOAT, 2, 1f, 0L, {}, { 0L })
        assertEquals(1, resFloat.framesWritten)
        assertEquals(0f, ring.getFloat(80), 0f)
        assertEquals(0f, ring.getFloat(84), 0f)
    }

    @Test
    fun backpressuresWhenFullWrapsCleanlyAndWaitsForFlushAck() {
        val ring = allocateRing()
        val cap = SoundBrainBridgeProtocol.RING_CAPACITY_FRAMES.toLong()
        ring.putLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME, cap - 1L)
        ring.putLong(SoundBrainBridgeProtocol.OFF_READ_FRAME, cap - 3L) // 2 buffered -> cap - 2 free

        val twoFrames =
            ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(0.25f)
                putFloat(-0.25f)
                putFloat(0.75f)
                putFloat(-0.75f)
                flip()
            }
        val wrapped = writePcmToBridgeRing(ring, twoFrames, C.ENCODING_PCM_FLOAT, 2, 1f, 0L, {}, { 0L })
        assertEquals(2, wrapped.framesWritten)
        assertEquals(0.25f, ring.getFloat(64 + (cap - 1L).toInt() * 8), 1e-6f)
        assertEquals(0.75f, ring.getFloat(64), 1e-6f) // wrapped to slot 0

        // Now mark ring completely full.
        ring.putLong(SoundBrainBridgeProtocol.OFF_READ_FRAME, ring.getLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME) - cap)
        val blockedInput =
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(0.1f)
                putFloat(0.1f)
                flip()
            }
        val fullRes = writePcmToBridgeRing(ring, blockedInput, C.ENCODING_PCM_FLOAT, 2, 1f, 0L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WRITTEN, fullRes.status)
        assertEquals(0, fullRes.framesWritten)
        assertTrue(blockedInput.hasRemaining())

        // Flush ack gating.
        ring.putLong(SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH, 1L)
        val flushWait = writePcmToBridgeRing(ring, blockedInput, C.ENCODING_PCM_FLOAT, 2, 1f, 2L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WAITING_FLUSH_ACK, flushWait.status)
        assertEquals(0, flushWait.framesWritten)
    }

    @Test
    fun computesLatencyCompensatedPositionUs() {
        assertEquals(
            AudioSink.CURRENT_POSITION_NOT_SET,
            computeBridgePositionUs(C.TIME_UNSET, 48_000, 48_000, 48_000, 0, 0, 0),
        )
        // Submitted 96000 frames (2s), 24000 in ring (0.5s), 12000 in Oboe (0.25s), 12000 latency (0.25s) -> 1.0s played
        assertEquals(
            11_000_000L,
            computeBridgePositionUs(
                anchorPositionUs = 10_000_000L,
                submittedFrames = 96_000L,
                sampleRate = 48_000,
                writeFrame = 96_000L,
                readFrame = 72_000L,
                oboeBufferedFrames = 12_000L,
                oboeLatencyFrames = 12_000L,
            ),
        )
        // Clamps safely at anchor when latency exceeds submitted frames
        assertEquals(
            5_000_000L,
            computeBridgePositionUs(5_000_000L, 1_000L, 48_000, 1_000L, 0L, 2_000L, 4_000L),
        )
    }

    @Test
    fun writesAllFourPcmEncodingsAtUnityGainWithExactFloat32Bits() {
        // 1. PCM_16BIT: exact sample / 32768f across full signed range.
        val ring16 = allocateRing()
        val samples16 = shortArrayOf(-32768, 0, 16384, 32767)
        val input16 =
            ByteBuffer.allocate(samples16.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                samples16.forEach { putShort(it) }
                flip()
            }
        val res16 = writePcmToBridgeRing(ring16, input16, C.ENCODING_PCM_16BIT, 2, 1f, 0L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WRITTEN, res16.status)
        assertEquals(2, res16.framesWritten)
        assertFalse(input16.hasRemaining())
        for (i in samples16.indices) {
            assertEquals(samples16[i] / 32768f, ring16.getFloat(64 + i * 4), 0f)
        }

        // 2. PCM_24BIT: 3-byte LE signed including -0x800000, -1, 0, and +0x7FFFFF.
        val ring24 = allocateRing()
        val input24 =
            ByteBuffer.wrap(
                byteArrayOf(
                    0x00, 0x00, 0x80.toByte(), // -0x800000 = -8388608 -> -1.0f
                    0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), // -1
                    0x00, 0x00, 0x00, // 0
                    0xFF.toByte(), 0xFF.toByte(), 0x7F, // +0x7FFFFF = +8388607
                ),
            )
        val res24 = writePcmToBridgeRing(ring24, input24, C.ENCODING_PCM_24BIT, 2, 1f, 0L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WRITTEN, res24.status)
        assertEquals(2, res24.framesWritten)
        assertFalse(input24.hasRemaining())
        assertEquals(-1.0f, ring24.getFloat(64), 0f)
        assertEquals(-1f / 8388608f, ring24.getFloat(68), 0f)
        assertEquals(0f, ring24.getFloat(72), 0f)
        assertEquals(8388607f / 8388608f, ring24.getFloat(76), 0f)

        // 3. PCM_32BIT: int32 LE signed including extremes.
        val ring32 = allocateRing()
        val samples32 = intArrayOf(Int.MIN_VALUE, -1_073_741_824, 0, 0x7FFFFF00, Int.MAX_VALUE, 1)
        val input32 =
            ByteBuffer.allocate(samples32.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                samples32.forEach { putInt(it) }
                flip()
            }
        val res32 = writePcmToBridgeRing(ring32, input32, C.ENCODING_PCM_32BIT, 2, 1f, 0L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WRITTEN, res32.status)
        assertEquals(3, res32.framesWritten)
        assertFalse(input32.hasRemaining())
        for (i in samples32.indices) {
            val expected = (samples32[i].toDouble() / 2147483648.0).toFloat()
            assertEquals(expected, ring32.getFloat(64 + i * 4), 0f)
        }

        // 4. PCM_FLOAT: bit-exact IEEE-754 pass-through at volumeGain == 1f (including -0.0f & subnormal).
        val ringF = allocateRing()
        val samplesF = floatArrayOf(-0.0f, 0.0f, Float.MIN_VALUE, 0.12345679f, -0.9876543f, 1.375f)
        val inputF =
            ByteBuffer.allocate(samplesF.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                samplesF.forEach { putFloat(it) }
                flip()
            }
        val resF = writePcmToBridgeRing(ringF, inputF, C.ENCODING_PCM_FLOAT, 2, 1f, 0L, {}, { 0L })
        assertEquals(BridgeWriteStatus.WRITTEN, resF.status)
        assertEquals(3, resF.framesWritten)
        assertFalse(inputF.hasRemaining())
        for (i in samplesF.indices) {
            assertEquals(
                java.lang.Float.floatToRawIntBits(samplesF[i]),
                java.lang.Float.floatToRawIntBits(ringF.getFloat(64 + i * 4)),
            )
        }
    }

    @Test
    fun negotiatesDirectHighResFormatSupportOnlyWhenBridged() {
        val fakeSink = FakeLocalAudioSink()
        var allowed = true
        var active = true
        val bridgeSink =
            SoundBrainBridgeAudioSink(
                sink = fakeSink.proxy,
                isBridgeAllowed = { allowed },
                isBridgeActive = { active },
            )

        val directEncodings =
            listOf(
                C.ENCODING_PCM_FLOAT,
                C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_32BIT,
                C.ENCODING_PCM_24BIT_BIG_ENDIAN,
                C.ENCODING_PCM_32BIT_BIG_ENDIAN,
                C.ENCODING_PCM_16BIT,
            )

        for (encoding in directEncodings) {
            val format = pcmFormat(encoding, sampleRate = 48_000, channelCount = 2)
            assertTrue("Bridged supportsFormat should accept encoding=$encoding", bridgeSink.supportsFormat(format))
            assertEquals(
                "Bridged getFormatSupport must return DIRECTLY for encoding=$encoding",
                AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                bridgeSink.getFormatSupport(format),
            )
        }

        // PCM_8BIT and multichannel streams delegate to super instead of claiming direct bridge support.
        val pcm8 = pcmFormat(C.ENCODING_PCM_8BIT, sampleRate = 48_000, channelCount = 2)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, bridgeSink.getFormatSupport(pcm8))
        val surround = pcmFormat(C.ENCODING_PCM_FLOAT, sampleRate = 48_000, channelCount = 6)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, bridgeSink.getFormatSupport(surround))

        // Unbridged via isBridgeActive=false: delegates straight to DefaultAudioSink(enableFloatOutput=false).
        active = false
        for (encoding in directEncodings) {
            val format = pcmFormat(encoding, sampleRate = 48_000, channelCount = 2)
            val expected =
                if (encoding == C.ENCODING_PCM_16BIT) {
                    AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                } else {
                    AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                }
            assertEquals(expected, bridgeSink.getFormatSupport(format))
            assertTrue(bridgeSink.supportsFormat(format))
        }

        // Unbridged via isBridgeAllowed=false even if active=true: delegates straight to super.
        active = true
        allowed = false
        val pcmFloat = pcmFormat(C.ENCODING_PCM_FLOAT, sampleRate = 48_000, channelCount = 2)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, bridgeSink.getFormatSupport(pcmFloat))

        // If super reports UNSUPPORTED, bridged sink also returns false / UNSUPPORTED.
        allowed = true
        fakeSink.supportOverride = AudioSink.SINK_FORMAT_UNSUPPORTED
        assertFalse(bridgeSink.supportsFormat(pcmFloat))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, bridgeSink.getFormatSupport(pcmFloat))
    }

    @Test
    fun fallsBackCleanlyOnMidSongDisconnectDuringPcmFloatStream() {
        val fakeSink = FakeLocalAudioSink()
        val bridgeEvents = mutableListOf<Boolean>()
        var active = true
        var writeStatus = BridgeWriteStatus.WRITTEN
        val bridgeSink =
            SoundBrainBridgeAudioSink(
                sink = fakeSink.proxy,
                isBridgeAllowed = { true },
                onBridgeActiveChanged = { bridgeEvents += it },
                isBridgeActive = { active },
                ensureBridgeSession = { _, _ -> true },
                writeBridgePcm = { buf, enc, _, vol ->
                    assertEquals(C.ENCODING_PCM_FLOAT, enc)
                    assertEquals(1f, vol, 0f)
                    if (writeStatus == BridgeWriteStatus.WRITTEN) {
                        val frames = buf.remaining() / 8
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

        val pcmFloatFormat = pcmFormat(C.ENCODING_PCM_FLOAT, sampleRate = 48_000, channelCount = 2)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, bridgeSink.getFormatSupport(pcmFloatFormat))
        bridgeSink.configure(AudioSink.AudioSinkConfig.Builder(pcmFloatFormat).build())
        bridgeSink.play()

        fun floatStereoBuffer(sample: Float): ByteBuffer =
            ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                repeat(4) { putFloat(sample) }
                flip()
            }

        // Phase 1: Active PCM_FLOAT bridge write.
        assertTrue(bridgeSink.handleBuffer(floatStereoBuffer(0.25f), 0L, 1))
        assertEquals(listOf(true), bridgeEvents)
        assertEquals(0, fakeSink.handledBuffers)
        assertEquals(1, fakeSink.pauseCalls)
        assertEquals(1, fakeSink.flushCalls)

        // Phase 2: Mid-song SESSION_UNAVAILABLE -> transitions to local fallback and forwards PCM_FLOAT buffer cleanly.
        writeStatus = BridgeWriteStatus.SESSION_UNAVAILABLE
        val fallbackBuf = floatStereoBuffer(0.5f)
        assertTrue(bridgeSink.handleBuffer(fallbackBuf, 1_000L, 1))
        assertEquals(listOf(true, false), bridgeEvents)
        assertEquals(1, fakeSink.handledBuffers)
        assertEquals(16, fakeSink.lastBufferRemaining)
        assertEquals(0.5f, fakeSink.lastFirstFloat, 0f)
        assertEquals(2, fakeSink.flushCalls)
        assertTrue(fakeSink.playCalls >= 1)

        // Phase 3: Reconnect then drop via isActive=false with super reporting unsupported -> skips safely without crash.
        writeStatus = BridgeWriteStatus.WRITTEN
        assertTrue(bridgeSink.handleBuffer(floatStereoBuffer(0.125f), 2_000L, 1))
        assertEquals(listOf(true, false, true), bridgeEvents)

        active = false
        fakeSink.supportOverride = AudioSink.SINK_FORMAT_UNSUPPORTED
        val skippedBuf = floatStereoBuffer(0.75f)
        assertTrue(bridgeSink.handleBuffer(skippedBuf, 3_000L, 1))
        assertEquals(listOf(true, false, true, false), bridgeEvents)
        assertFalse(skippedBuf.hasRemaining())
        assertEquals(1, fakeSink.handledBuffers)
    }

    private fun pcmFormat(
        pcmEncoding: Int,
        sampleRate: Int,
        channelCount: Int,
    ): Format =
        Format
            .Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(sampleRate)
            .setChannelCount(channelCount)
            .setPcmEncoding(pcmEncoding)
            .build()

    private class FakeLocalAudioSink {
        var supportOverride: Int? = null
        var handledBuffers = 0
        var lastBufferRemaining = 0
        var lastFirstFloat = 0f
        var pauseCalls = 0
        var playCalls = 0
        var flushCalls = 0

        private fun formatSupportFor(format: Format): Int {
            supportOverride?.let { return it }
            return if (format.sampleMimeType == MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_16BIT) {
                AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            } else {
                AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
            }
        }

        val proxy: AudioSink =
            Proxy.newProxyInstance(
                AudioSink::class.java.classLoader,
                arrayOf(AudioSink::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getFormatSupport" -> formatSupportFor(args[0] as Format)
                    "supportsFormat" -> formatSupportFor(args[0] as Format) != AudioSink.SINK_FORMAT_UNSUPPORTED
                    "getFormatOffloadSupport" -> AudioOffloadSupport.DEFAULT_UNSUPPORTED
                    "handleBuffer" -> {
                        val buffer = args[0] as ByteBuffer
                        handledBuffers++
                        lastBufferRemaining = buffer.remaining()
                        lastFirstFloat = if (buffer.remaining() >= 4) buffer.getFloat(buffer.position()) else 0f
                        buffer.position(buffer.limit())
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
                    "getCurrentPositionUs" -> 0L
                    "isEnded", "hasPendingData" -> false
                    "getAudioSessionId" -> 0
                    "getPlaybackSpeed" -> 1f
                    "getVolume" -> 1f
                    "equals" -> false
                    "hashCode" -> 0
                    "toString" -> "FakeLocalAudioSink"
                    else -> null
                }
            } as AudioSink
    }
}
