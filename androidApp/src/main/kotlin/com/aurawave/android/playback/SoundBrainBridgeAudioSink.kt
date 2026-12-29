/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Intercepts decoded PCM before AuraWave's local AudioTrack when the user opts into routing audio
 * to SoundBrain. Zero samples are forwarded to [super] while bridged (0 dB local output / zero echo).
 * Falls back transparently to [super] whenever the toggle is off, SoundBrain disconnects, or IPC fails.
 */
internal class SoundBrainBridgeAudioSink(
    sink: AudioSink,
    private val isBridgeAllowed: () -> Boolean = { true },
) : ForwardingAudioSink(sink) {
    private var configuredConfig: AudioSink.AudioSinkConfig? = null
    private var superConfigured = false
    private var inputFormat: Format? = null
    private var bridgingActive = false
    private var isPlaying = false
    private var volumeGain = 1f
    private var anchorPositionUs = C.TIME_UNSET
    private var submittedFrames = 0L
    private var receivedEndOfStream = false
    private var listener: AudioSink.Listener? = null
    private var notifiedAdvancing = false

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun supportsFormat(format: Format): Boolean =
        if (shouldIntercept()) {
            format.sampleMimeType == MimeTypes.AUDIO_RAW &&
                isBridgeablePcm(format) &&
                super.supportsFormat(format)
        } else {
            super.supportsFormat(format)
        }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (shouldIntercept()) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        configuredConfig = audioSinkConfig
        inputFormat = audioSinkConfig.format
        resetBridgeCounters()
        super.configure(audioSinkConfig)
        superConfigured = true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!bridgingActive) return super.getCurrentPositionUs(sourceEnded)
        val format = inputFormat ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val positionUs = SoundBrainBridgeClient.currentPositionUs(anchorPositionUs, submittedFrames, format.sampleRate)
        return if (positionUs != AudioSink.CURRENT_POSITION_NOT_SET) positionUs else AudioSink.CURRENT_POSITION_NOT_SET
    }

    override fun play() {
        isPlaying = true
        if (bridgingActive) {
            SoundBrainBridgeClient.setPlaying(true)
        } else {
            super.play()
        }
    }

    override fun pause() {
        isPlaying = false
        if (bridgingActive) {
            SoundBrainBridgeClient.setPlaying(false)
        } else {
            super.pause()
        }
    }

    override fun setVolume(volume: Float) {
        volumeGain = volume.coerceIn(0f, 1f)
        super.setVolume(volume)
    }

    override fun handleDiscontinuity() {
        resetBridgeCounters()
        if (bridgingActive) {
            SoundBrainBridgeClient.flush()
        }
        super.handleDiscontinuity()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val format = inputFormat
        if (format == null || !shouldIntercept() || !isBridgeablePcm(format)) {
            if (bridgingActive) transitionToLocalFallback()
            ensureSuperConfigured()
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val sessionReady = SoundBrainBridgeClient.ensureSession(format.sampleRate, SoundBrainBridgeProtocol.CHANNEL_COUNT)
        if (!sessionReady) {
            if (bridgingActive) transitionToLocalFallback()
            ensureSuperConfigured()
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        if (!bridgingActive) {
            // Silence and flush local AudioTrack immediately so AuraWave never doubles audio with SoundBrain.
            bridgingActive = true
            notifiedAdvancing = false
            resetBridgeCounters()
            super.pause()
            super.flush()
            SoundBrainBridgeClient.setPlaying(isPlaying)
        }

        if (anchorPositionUs == C.TIME_UNSET) {
            anchorPositionUs = presentationTimeUs
            submittedFrames = 0L
        }

        val outcome =
            SoundBrainBridgeClient.writePcm(
                input = buffer,
                pcmEncoding = format.pcmEncoding,
                inputChannels = format.channelCount,
                volumeGain = volumeGain,
            )

        return when (outcome.status) {
            BridgeWriteStatus.WRITTEN -> {
                if (outcome.framesWritten > 0) {
                    submittedFrames += outcome.framesWritten.toLong()
                    if (!notifiedAdvancing && isPlaying) {
                        notifiedAdvancing = true
                        listener?.onPositionAdvancing(System.currentTimeMillis())
                    }
                }
                !buffer.hasRemaining()
            }

            BridgeWriteStatus.WAITING_FLUSH_ACK -> false

            BridgeWriteStatus.SESSION_UNAVAILABLE,
            BridgeWriteStatus.SESSION_ERROR,
            -> {
                transitionToLocalFallback()
                ensureSuperConfigured()
                super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }
    }

    override fun playToEndOfStream() {
        if (bridgingActive) {
            receivedEndOfStream = true
        } else {
            super.playToEndOfStream()
        }
    }

    override fun isEnded(): Boolean =
        if (bridgingActive) {
            receivedEndOfStream && !SoundBrainBridgeClient.hasPendingAudio()
        } else {
            super.isEnded()
        }

    override fun hasPendingData(): Boolean =
        if (bridgingActive) {
            SoundBrainBridgeClient.hasPendingAudio()
        } else {
            super.hasPendingData()
        }

    override fun flush() {
        resetBridgeCounters()
        if (bridgingActive) {
            SoundBrainBridgeClient.flush()
        }
        super.flush()
    }

    override fun reset() {
        if (bridgingActive) {
            SoundBrainBridgeClient.flush()
            bridgingActive = false
        }
        resetBridgeCounters()
        configuredConfig = null
        superConfigured = false
        inputFormat = null
        super.reset()
    }

    override fun release() {
        bridgingActive = false
        resetBridgeCounters()
        configuredConfig = null
        superConfigured = false
        inputFormat = null
        super.release()
    }

    private fun shouldIntercept(): Boolean = isBridgeAllowed() && SoundBrainBridgeClient.isActive()

    private fun isBridgeablePcm(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            Util.isEncodingLinearPcm(format.pcmEncoding) &&
            pcmBytesPerSample(format.pcmEncoding) != null &&
            (format.channelCount == 1 || format.channelCount == 2) &&
            format.sampleRate > 0

    private fun transitionToLocalFallback() {
        bridgingActive = false
        notifiedAdvancing = false
        resetBridgeCounters()
        super.flush()
        if (isPlaying) {
            super.play()
        }
    }

    private fun ensureSuperConfigured() {
        if (superConfigured) return
        val config = configuredConfig ?: return
        super.configure(config)
        superConfigured = true
    }

    private fun resetBridgeCounters() {
        anchorPositionUs = C.TIME_UNSET
        submittedFrames = 0L
        receivedEndOfStream = false
        notifiedAdvancing = false
    }
}
