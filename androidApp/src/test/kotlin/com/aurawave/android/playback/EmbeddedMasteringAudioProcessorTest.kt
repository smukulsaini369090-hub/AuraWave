/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.aurawave.shared.equalizer.EqualizerConfiguration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EmbeddedMasteringAudioProcessorTest {
    private class FakeEmbeddedBackend(
        override val isAvailable: Boolean = true,
        private val floatGain: Float = 1f,
        private val pcm16Delta: Short = 0,
    ) : EmbeddedDspBackend {
        var preparedRate = -1
        var resetCount = 0
        var releaseCount = 0
        var lastMode = -1
        var lastClass = -1
        var lastVol = -1f
        var lastEpoch = -1
        var lastCeiling = -1
        var floatCalls = 0
        var floatFrames = 0
        var pcm16Calls = 0
        var pcm16Frames = 0

        override fun prepare(sampleRate: Int) {
            preparedRate = sampleRate
        }

        override fun reset() {
            resetCount += 1
        }

        override fun release() {
            releaseCount += 1
        }

        override fun setParams(
            modeId: Int,
            deviceClassId: Int,
            volumeFraction: Float,
            trackEpoch: Int,
            ceilingMode: Int,
        ) {
            lastMode = modeId
            lastClass = deviceClassId
            lastVol = volumeFraction
            lastEpoch = trackEpoch
            lastCeiling = ceilingMode
        }

        override fun processFloat(
            buffer: FloatArray,
            numFrames: Int,
            channels: Int,
        ) {
            floatCalls += 1
            floatFrames += numFrames
            for (i in 0 until numFrames * channels) buffer[i] *= floatGain
        }

        override fun processPcm16(
            buffer: ShortArray,
            numFrames: Int,
            channels: Int,
        ) {
            pcm16Calls += 1
            pcm16Frames += numFrames
            for (i in 0 until numFrames * channels) buffer[i] = (buffer[i] + pcm16Delta).toShort()
        }
    }

    @Test
    fun mapsDeviceClassToExpectedTruePeakCeiling() {
        assertEquals(0, ceilingModeForDeviceClass(4)) // WIRED_DAC_AUX -> -0.3 dBTP
        assertEquals(1, ceilingModeForDeviceClass(0)) // Soundbar -> -1.5 dBTP
        assertEquals(1, ceilingModeForDeviceClass(1)) // TWS -> -1.5 dBTP
        assertEquals(1, ceilingModeForDeviceClass(3)) // Car -> -1.5 dBTP
        assertEquals(1, ceilingModeForDeviceClass(5)) // Phone speaker -> -1.5 dBTP
        assertEquals(1, ceilingModeForDeviceClass(6)) // Generic BT -> -1.5 dBTP
    }

    @Test
    fun configuresAndProcessesPcmFloatAndPcm16WithClampSafety() {
        val backend = FakeEmbeddedBackend(isAvailable = true, floatGain = 0.5f, pcm16Delta = 10)
        val proc = EmbeddedMasteringAudioProcessor(backend)

        proc.updateContext(modeId = 99, deviceClassId = 4, volumeFraction = Float.NaN, trackEpoch = -5)
        assertEquals(6, backend.lastMode)
        assertEquals(4, backend.lastClass)
        assertEquals(0.7f, backend.lastVol, 1e-6f)
        assertEquals(0, backend.lastEpoch)
        assertEquals(0, backend.lastCeiling)

        // Stereo PCM_FLOAT
        val fFmt = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)
        assertEquals(fFmt, proc.configure(fFmt))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertEquals(44_100, backend.preparedRate)

        val fIn = ByteBuffer.allocate(4 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val expected = floatArrayOf(0.5f, -0.5f, 0.25f, -0.25f, 0.125f, -0.125f, 1.0f, -1.0f)
        expected.forEach { fIn.putFloat(it) }
        fIn.flip()
        proc.queueInput(fIn)
        val fOut = proc.output
        assertEquals(32, fOut.remaining())
        val outFloats = FloatArray(8)
        fOut.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(outFloats)
        assertArrayEquals(expected.map { it * 0.5f }.toFloatArray(), outFloats, 1e-6f)
        assertEquals(4, backend.floatFrames)

        // Stereo PCM_16BIT (covers DefaultAudioSink enableFloatOutput=false path)
        val sFmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(sFmt, proc.configure(sFmt))
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertEquals(48_000, backend.preparedRate)

        val sIn = ByteBuffer.allocate(2 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        val inShorts = shortArrayOf(100, -100, 200, -200)
        inShorts.forEach { sIn.putShort(it) }
        sIn.flip()
        proc.queueInput(sIn)
        val sOut = proc.output
        val outShorts = ShortArray(4)
        sOut.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(outShorts)
        assertArrayEquals(shortArrayOf(110, -90, 210, -190), outShorts)
        assertEquals(2, backend.pcm16Frames)

        proc.release()
        assertEquals(1, backend.releaseCount)
    }

    @Test
    fun bypassesBitExactlyWhenNativeUnavailableOrPureDirect() {
        val unavailable = FakeEmbeddedBackend(isAvailable = false)
        val proc = EmbeddedMasteringAudioProcessor(unavailable)
        assertFalse(proc.isProcessingActive)

        val fmt = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        proc.configure(fmt)
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(1234).putShort(-5678).putShort(99).putShort(-42).flip()
        proc.queueInput(input)
        val out = proc.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1234.toShort(), out.short)
        assertEquals((-5678).toShort(), out.short)
        assertEquals(99.toShort(), out.short)
        assertEquals((-42).toShort(), out.short)
        assertEquals(0, unavailable.pcm16Calls)

        val available = FakeEmbeddedBackend(isAvailable = true)
        val activeProc = EmbeddedMasteringAudioProcessor(available)
        activeProc.updateContext(modeId = 0, deviceClassId = 0, volumeFraction = 0.7f, trackEpoch = 1)
        assertTrue(activeProc.isProcessingActive)
        activeProc.updateContext(modeId = 2, deviceClassId = 0, volumeFraction = 0.7f, trackEpoch = 1) // PURE_DIRECT
        assertFalse(activeProc.isProcessingActive)
    }

    @Test
    fun audioOffloadEligibilityBlocksOffloadWhileEmbeddedMasteringIsActive() {
        val base =
            AudioOffloadEligibility(
                equalizer = EqualizerConfiguration(profile = null, preampDb = 0.0),
                normalizationGain = 1f,
                skipSilence = false,
                speed = 1f,
                pitch = 1f,
                crossfade = false,
                meterActive = false,
                audioResourceAvailable = true,
                embeddedMasteringActive = false,
            )
        assertTrue(base.canOffload)
        assertFalse(base.copy(embeddedMasteringActive = true).canOffload)
    }
}
