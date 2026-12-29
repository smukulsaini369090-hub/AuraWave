/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
        assertEquals(131_072, SoundBrainBridgeProtocol.RING_CAPACITY_FRAMES)
        assertEquals(1_048_640, SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES)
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
}
