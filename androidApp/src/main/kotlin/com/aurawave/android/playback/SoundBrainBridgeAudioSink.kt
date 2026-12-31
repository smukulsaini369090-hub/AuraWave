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
import timber.log.Timber
import java.nio.ByteBuffer

private const val BRIDGE_LOG_TAG = "SoundBrainBridge"

/**
 * Intercepts decoded PCM before AuraWave's local AudioTrack when the user opts into routing audio
 * to SoundBrain. Zero samples are forwarded to [super] while bridged (0 dB local output / zero echo).
 * Falls back transparently to [super] whenever the toggle is off, SoundBrain disconnects, or IPC fails.
 */
internal class SoundBrainBridgeAudioSink(
    sink: AudioSink,
    private val isBridgeAllowed: () -> Boolean = { true },
    private val onBridgeActiveChanged: (Boolean) -> Unit = {},
    private val isBridgeActive: () -> Boolean = { SoundBrainBridgeClient.isActive() },
    private val ensureBridgeSession: (Int, Int) -> Boolean = { rate, ch -> SoundBrainBridgeClient.ensureSession(rate, ch) },
    private val writeBridgePcm: (ByteBuffer, Int, Int, Float) -> BridgeWriteOutcome = { buf, enc, ch, vol ->
        SoundBrainBridgeClient.writePcm(buf, enc, ch, vol)
    },
    private val setBridgePlaying: (Boolean) -> Unit = { SoundBrainBridgeClient.setPlaying(it) },
    private val flushBridge: () -> Unit = { SoundBrainBridgeClient.flush() },
    private val bridgePositionUs: (Long, Long, Int) -> Long = { anchor, frames, rate ->
        SoundBrainBridgeClient.currentPositionUs(anchor, frames, rate)
    },
    private val bridgeHasPendingAudio: () -> Boolean = { SoundBrainBridgeClient.hasPendingAudio() },
) : ForwardingAudioSink(sink) {
    private var configuredConfig: AudioSink.AudioSinkConfig? = null
    private var superConfigured = false
    private var inputFormat: Format? = null
    private var bridgingActive = false
    private var sessionFallbackActive = false
    private var isPlaying = false
    private var volumeGain = 1f
    private var anchorPositionUs = C.TIME_UNSET
    private var submittedFrames = 0L
    private var receivedEndOfStream = false
    private var listener: AudioSink.Listener? = null
    private var notifiedAdvancing = false
    private var loggedLocalFallbackFailure = false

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

    override fun getFormatSupport(format: Format): Int =
        if (shouldIntercept() && isDirectBridgePcm(format) && super.supportsFormat(format)) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            super.getFormatSupport(format)
        }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (shouldIntercept()) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        configuredConfig = audioSinkConfig
        inputFormat = audioSinkConfig.format
        loggedLocalFallbackFailure = false
        resetBridgeCounters()
        super.configure(audioSinkConfig)
        superConfigured = true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!bridgingActive) return super.getCurrentPositionUs(sourceEnded)
        val format = inputFormat ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val positionUs = bridgePositionUs(anchorPositionUs, submittedFrames, format.sampleRate)
        return if (positionUs != AudioSink.CURRENT_POSITION_NOT_SET) positionUs else AudioSink.CURRENT_POSITION_NOT_SET
    }

    override fun play() {
        isPlaying = true
        if (bridgingActive) {
            setBridgePlaying(true)
        } else {
            super.play()
        }
    }

    override fun pause() {
        isPlaying = false
        if (bridgingActive) {
            setBridgePlaying(false)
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
            flushBridge()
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
            if (bridgingActive) {
                transitionToLocalFallback(sessionFailed = false)
            } else {
                sessionFallbackActive = false
            }
            return fallbackToLocalBuffer(format, buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val sessionReady = ensureBridgeSession(format.sampleRate, SoundBrainBridgeProtocol.CHANNEL_COUNT)
        if (!sessionReady) {
            if (bridgingActive) {
                transitionToLocalFallback(sessionFailed = true)
            } else if (!sessionFallbackActive) {
                sessionFallbackActive = true
                onBridgeActiveChanged(false)
            }
            return fallbackToLocalBuffer(format, buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        if (!bridgingActive) {
            // Silence and flush local AudioTrack immediately so AuraWave never doubles audio with SoundBrain.
            bridgingActive = true
            sessionFallbackActive = false
            onBridgeActiveChanged(true)
            notifiedAdvancing = false
            resetBridgeCounters()
            super.pause()
            super.flush()
            setBridgePlaying(isPlaying)
        }

        if (anchorPositionUs == C.TIME_UNSET) {
            anchorPositionUs = presentationTimeUs
            submittedFrames = 0L
        }

        val outcome =
            writeBridgePcm(
                buffer,
                format.pcmEncoding,
                format.channelCount,
                volumeGain,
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
                transitionToLocalFallback(sessionFailed = true)
                fallbackToLocalBuffer(format, buffer, presentationTimeUs, encodedAccessUnitCount)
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
            receivedEndOfStream && !bridgeHasPendingAudio()
        } else {
            super.isEnded()
        }

    override fun hasPendingData(): Boolean =
        if (bridgingActive) {
            bridgeHasPendingAudio()
        } else {
            super.hasPendingData()
        }

    override fun flush() {
        resetBridgeCounters()
        if (bridgingActive) {
            flushBridge()
        }
        super.flush()
    }

    override fun reset() {
        if (bridgingActive) {
            flushBridge()
            bridgingActive = false
        }
        sessionFallbackActive = false
        loggedLocalFallbackFailure = false
        resetBridgeCounters()
        configuredConfig = null
        superConfigured = false
        inputFormat = null
        super.reset()
    }

    override fun release() {
        bridgingActive = false
        sessionFallbackActive = false
        loggedLocalFallbackFailure = false
        resetBridgeCounters()
        configuredConfig = null
        superConfigured = false
        inputFormat = null
        super.release()
    }

    private fun shouldIntercept(): Boolean = isBridgeAllowed() && isBridgeActive()

    private fun isBridgeablePcm(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            Util.isEncodingLinearPcm(format.pcmEncoding) &&
            pcmBytesPerSample(format.pcmEncoding) != null &&
            (format.channelCount == 1 || format.channelCount == 2) &&
            format.sampleRate > 0

    private fun isDirectBridgePcm(format: Format): Boolean =
        isBridgeablePcm(format) &&
            when (format.pcmEncoding) {
                C.ENCODING_PCM_FLOAT,
                C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_32BIT,
                C.ENCODING_PCM_24BIT_BIG_ENDIAN,
                C.ENCODING_PCM_32BIT_BIG_ENDIAN,
                C.ENCODING_PCM_16BIT,
                -> true
                else -> false
            }

    private fun transitionToLocalFallback(sessionFailed: Boolean) {
        val wasBridging = bridgingActive
        bridgingActive = false
        sessionFallbackActive = sessionFailed
        if (wasBridging) {
            onBridgeActiveChanged(false)
        }
        notifiedAdvancing = false
        resetBridgeCounters()
        // Media3 DefaultAudioSink(enableFloatOutput=false) transcodes high-res PCM to PCM_16BIT via
        // ToInt16PcmAudioProcessor; guard defensively if a delegate ever reports unsupported or throws.
        if (ensureSuperConfiguredSafely(inputFormat)) {
            super.flush()
            if (isPlaying) {
                super.play()
            }
        }
    }

    private fun fallbackToLocalBuffer(
        format: Format?,
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (!ensureSuperConfiguredSafely(format)) {
            buffer.position(buffer.limit())
            return true
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    private fun ensureSuperConfiguredSafely(format: Format?): Boolean {
        if (format != null && !super.supportsFormat(format)) {
            logLocalFallbackFailureOnce(
                "Local fallback AudioSink does not support format encoding=%d rate=%d ch=%d; skipping buffer",
                format.pcmEncoding,
                format.sampleRate,
                format.channelCount,
            )
            return false
        }
        if (superConfigured) return true
        val config = configuredConfig ?: return false
        return try {
            super.configure(config)
            superConfigured = true
            true
        } catch (error: AudioSink.ConfigurationException) {
            logLocalFallbackFailureOnce(
                "Local fallback AudioSink configure failed encoding=%d rate=%d ch=%d: %s",
                config.format.pcmEncoding,
                config.format.sampleRate,
                config.format.channelCount,
                error.message ?: error::class.java.simpleName,
            )
            false
        } catch (error: RuntimeException) {
            logLocalFallbackFailureOnce(
                "Local fallback AudioSink runtime failure encoding=%d rate=%d ch=%d: %s",
                config.format.pcmEncoding,
                config.format.sampleRate,
                config.format.channelCount,
                error.message ?: error::class.java.simpleName,
            )
            false
        }
    }

    private fun logLocalFallbackFailureOnce(
        message: String,
        vararg args: Any?,
    ) {
        if (loggedLocalFallbackFailure) return
        loggedLocalFallbackFailure = true
        val _ = runCatching { Timber.tag(BRIDGE_LOG_TAG).w(message, *args) }
    }

    private fun resetBridgeCounters() {
        anchorPositionUs = C.TIME_UNSET
        submittedFrames = 0L
        receivedEndOfStream = false
        notifiedAdvancing = false
    }
}
