/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.aurawave.dsp.NativeAuraWaveDsp
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val DEFAULT_CEILING_BLUETOOTH_SHIELD = 1
private const val CEILING_WIRED_DAC = 0
private const val DEVICE_CLASS_WIRED_DAC_AUX = 4
private const val MODE_PURE_DIRECT = 2

internal fun ceilingModeForDeviceClass(deviceClassId: Int): Int =
    if (deviceClassId == DEVICE_CLASS_WIRED_DAC_AUX) CEILING_WIRED_DAC else DEFAULT_CEILING_BLUETOOTH_SHIELD

internal interface EmbeddedDspBackend {
    val isAvailable: Boolean

    fun prepare(sampleRate: Int)

    fun reset()

    fun release()

    fun setParams(
        modeId: Int,
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
        ceilingMode: Int,
    )

    fun processFloat(
        buffer: FloatArray,
        numFrames: Int,
        channels: Int,
    )

    fun processPcm16(
        buffer: ShortArray,
        numFrames: Int,
        channels: Int,
    )
}

internal class NativeEmbeddedDspBackend : EmbeddedDspBackend {
    @Volatile
    private var handle: Long = NativeAuraWaveDsp.createOrZero()

    override val isAvailable: Boolean
        get() = handle != 0L

    override fun prepare(sampleRate: Int) {
        val h = handle
        if (h != 0L) NativeAuraWaveDsp.nativePrepare(h, sampleRate)
    }

    override fun reset() {
        val h = handle
        if (h != 0L) NativeAuraWaveDsp.nativeReset(h)
    }

    override fun release() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            NativeAuraWaveDsp.nativeDestroy(h)
        }
    }

    override fun setParams(
        modeId: Int,
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
        ceilingMode: Int,
    ) {
        val h = handle
        if (h != 0L) {
            NativeAuraWaveDsp.nativeSetParams(h, modeId, deviceClassId, volumeFraction, trackEpoch, ceilingMode)
        }
    }

    override fun processFloat(
        buffer: FloatArray,
        numFrames: Int,
        channels: Int,
    ) {
        val h = handle
        if (h != 0L) NativeAuraWaveDsp.nativeProcessFloat(h, buffer, numFrames, channels)
    }

    override fun processPcm16(
        buffer: ShortArray,
        numFrames: Int,
        channels: Int,
    ) {
        val h = handle
        if (h != 0L) NativeAuraWaveDsp.nativeProcessPcm16(h, buffer, numFrames, channels)
    }
}

/**
 * In-process Media3 `AudioProcessor` running SoundBrain's verified C++20 64-bit psychoacoustic
 * mastering engine directly inside AuraWave (`libaurawave_dsp.so`).
 *
 * - Zero separate app, zero SharedMemory IPC, zero Oboe stream, zero idle CPU when paused.
 * - Supports both `PCM_FLOAT` and `PCM_16BIT` (mono and stereo) with zero per-buffer heap allocations.
 * - Automatically falls back to bit-exact pass-through if the native library is unavailable.
 */
@OptIn(UnstableApi::class)
internal class EmbeddedMasteringAudioProcessor(
    private val backend: EmbeddedDspBackend = NativeEmbeddedDspBackend(),
) : BaseAudioProcessor() {
    val isAvailable: Boolean
        get() = backend.isAvailable

    @Volatile private var modeId: Int = 0

    @Volatile private var deviceClassId: Int = 6

    @Volatile private var volumeFraction: Float = 0.7f

    @Volatile private var trackEpoch: Int = 0

    @Volatile private var ceilingMode: Int = DEFAULT_CEILING_BLUETOOTH_SHIELD

    @Volatile private var configuredFormat = AudioProcessor.AudioFormat.NOT_SET

    @Volatile
    var bypassedForBridge: Boolean = false

    val isProcessingActive: Boolean
        get() = backend.isAvailable && !bypassedForBridge && modeId != MODE_PURE_DIRECT

    private var isFloatEncoding = false
    private var floatScratch = FloatArray(0)
    private var pcm16Scratch = ShortArray(0)
    private val passthrough = PassthroughView()

    fun updateContext(
        modeId: Int,
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
        ceilingMode: Int = ceilingModeForDeviceClass(deviceClassId),
    ) {
        val safeMode = modeId.coerceIn(0, 6)
        val safeClass = deviceClassId.coerceIn(0, 6)
        val safeVol = if (volumeFraction.isFinite()) volumeFraction.coerceIn(0f, 1f) else 0.7f
        val safeEpoch = trackEpoch.coerceAtLeast(0)
        val safeCeil = ceilingMode.coerceIn(0, 2)
        this.modeId = safeMode
        this.deviceClassId = safeClass
        this.volumeFraction = safeVol
        this.trackEpoch = safeEpoch
        this.ceilingMode = safeCeil
        backend.setParams(safeMode, safeClass, safeVol, safeEpoch, safeCeil)
    }

    fun diagnosticDetails(): Map<String, String> =
        mapOf(
            "embeddedDspLoaded" to backend.isAvailable.toString(),
            "embeddedDspMode" to modeId.toString(),
            "embeddedDspClass" to deviceClassId.toString(),
            "embeddedDspCeiling" to ceilingMode.toString(),
            "embeddedDspRate" to configuredFormat.sampleRate.toString(),
        )

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configuredFormat = inputAudioFormat
        val validEncoding =
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        val validChannels = inputAudioFormat.channelCount == 1 || inputAudioFormat.channelCount == 2
        if (!validEncoding || !validChannels || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        isFloatEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (backend.isAvailable) {
            backend.prepare(inputAudioFormat.sampleRate)
            backend.setParams(modeId, deviceClassId, volumeFraction, trackEpoch, ceilingMode)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (!backend.isAvailable || bypassedForBridge) {
            val view = passthrough.of(inputBuffer)
            replaceOutputBuffer(remaining).put(view).flip()
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val channels = inputAudioFormat.channelCount
        val bytesPerSample = if (isFloatEncoding) 4 else 2
        val frameSize = channels * bytesPerSample
        val numFrames = remaining / frameSize
        if (numFrames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val sampleCount = numFrames * channels
        val outBytes = numFrames * frameSize
        val outBuffer = replaceOutputBuffer(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        val srcOrder = inputBuffer.order()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)

        if (isFloatEncoding) {
            if (floatScratch.size < sampleCount) floatScratch = FloatArray(sampleCount)
            inputBuffer.asFloatBuffer().get(floatScratch, 0, sampleCount)
            inputBuffer.position(inputBuffer.position() + outBytes)
            backend.processFloat(floatScratch, numFrames, channels)
            outBuffer.asFloatBuffer().put(floatScratch, 0, sampleCount)
            outBuffer.position(outBuffer.position() + outBytes)
        } else {
            if (pcm16Scratch.size < sampleCount) pcm16Scratch = ShortArray(sampleCount)
            inputBuffer.asShortBuffer().get(pcm16Scratch, 0, sampleCount)
            inputBuffer.position(inputBuffer.position() + outBytes)
            backend.processPcm16(pcm16Scratch, numFrames, channels)
            outBuffer.asShortBuffer().put(pcm16Scratch, 0, sampleCount)
            outBuffer.position(outBuffer.position() + outBytes)
        }
        inputBuffer.order(srcOrder)
        outBuffer.flip()
    }

    override fun onFlush() {
        passthrough.reset()
        if (backend.isAvailable) backend.reset()
    }

    override fun onReset() {
        passthrough.reset()
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
        if (backend.isAvailable) backend.reset()
    }

    fun release() {
        backend.release()
    }
}
