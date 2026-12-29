/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SharedMemory
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioSink
import com.aurawave.shared.audio.DEVICE_CLASS_PHONE_SPEAKER
import com.aurawave.shared.settings.Settings
import com.soundbrain.app.bridge.ISoundBrainBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

private const val TAG = "SoundBrainBridge"
private const val MAX_RECONNECT_ATTEMPTS = 4
private const val FLUSH_ACK_TIMEOUT_MS = 250L
private val RECONNECT_DELAYS_MS = longArrayOf(1_000L, 2_000L, 5_000L, 15_000L)

internal object SoundBrainBridgeProtocol {
    const val PACKAGE_NAME = "com.soundbrain.app"
    const val SERVICE_CLASS_NAME = "com.soundbrain.app.bridge.SoundBrainBridgeService"

    const val HEADER_BYTES = 64
    const val RING_CAPACITY_FRAMES = 8_192
    const val RING_MASK = RING_CAPACITY_FRAMES - 1
    const val CHANNEL_COUNT = 2
    const val BYTES_PER_SAMPLE = 4
    const val BYTES_PER_STEREO_FRAME = CHANNEL_COUNT * BYTES_PER_SAMPLE
    const val RING_BYTES = RING_CAPACITY_FRAMES * BYTES_PER_STEREO_FRAME
    const val TOTAL_SHARED_MEMORY_BYTES = HEADER_BYTES + RING_BYTES

    const val OFF_WRITE_FRAME = 0
    const val OFF_READ_FRAME = 8
    const val OFF_FLUSH_EPOCH = 16
    const val OFF_ACK_FLUSH_EPOCH = 24
    const val OFF_SAMPLE_RATE = 32
    const val OFF_PLAYING = 36
    const val OFF_OBOE_LATENCY_FRAMES = 40
    const val OFF_OBOE_BUFFERED_FRAMES = 48
    const val OFF_MAGIC = 56
    const val HEADER_MAGIC = 0x5342425249444731L
}

internal data class SoundBrainTrackMetadata(
    val title: String,
    val artist: String,
    val artworkUri: String,
    val durationMs: Long,
)

internal enum class BridgeWriteStatus {
    WRITTEN,
    WAITING_FLUSH_ACK,
    SESSION_UNAVAILABLE,
    SESSION_ERROR,
}

internal data class BridgeWriteOutcome(
    val status: BridgeWriteStatus,
    val framesWritten: Int = 0,
)

/**
 * Pure-JVM ring-buffer write & PCM conversion helper for the SoundBrain stereo float32 LE SharedMemory ring.
 * Mutates [input]'s position only by the exact number of input frames committed to [ring].
 */
internal fun writePcmToBridgeRing(
    ring: ByteBuffer,
    input: ByteBuffer,
    pcmEncoding: Int,
    inputChannels: Int,
    volumeGain: Float,
    expectedFlushEpoch: Long,
    releaseFence: () -> Unit,
    acquireFence: () -> Long,
): BridgeWriteOutcome {
    if (ring.capacity() < SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES) {
        return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
    }
    val bytesPerSample = pcmBytesPerSample(pcmEncoding) ?: return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
    if (inputChannels != 1 && inputChannels != 2) {
        return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
    }
    val bytesPerInputFrame = bytesPerSample * inputChannels
    val remainingBytes = input.remaining()
    if (remainingBytes < bytesPerInputFrame) {
        return BridgeWriteOutcome(BridgeWriteStatus.WRITTEN, framesWritten = 0)
    }

    val _ = acquireFence()
    if (ring.getLong(SoundBrainBridgeProtocol.OFF_MAGIC) != SoundBrainBridgeProtocol.HEADER_MAGIC) {
        return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
    }
    val ackEpoch = ring.getLong(SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH)
    if (ackEpoch < expectedFlushEpoch) {
        return BridgeWriteOutcome(BridgeWriteStatus.WAITING_FLUSH_ACK, framesWritten = 0)
    }

    val writeFrame = ring.getLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME)
    val readFrame = ring.getLong(SoundBrainBridgeProtocol.OFF_READ_FRAME)
    val buffered = (writeFrame - readFrame).coerceAtLeast(0L)
    if (buffered > SoundBrainBridgeProtocol.RING_CAPACITY_FRAMES.toLong()) {
        // Guard against corrupt header indices rather than overwriting live memory.
        return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
    }
    val freeFrames = (SoundBrainBridgeProtocol.RING_CAPACITY_FRAMES.toLong() - buffered).toInt()
    if (freeFrames <= 0) {
        return BridgeWriteOutcome(BridgeWriteStatus.WRITTEN, framesWritten = 0)
    }

    val availableFrames = remainingBytes / bytesPerInputFrame
    val framesToWrite = minOf(availableFrames, freeFrames)
    val startPos = input.position()
    val applyGain = volumeGain != 1f
    val clampedGain = volumeGain.coerceIn(0f, 1f)
    val ringMask = SoundBrainBridgeProtocol.RING_MASK
    val headerBytes = SoundBrainBridgeProtocol.HEADER_BYTES
    val frameStride = SoundBrainBridgeProtocol.BYTES_PER_STEREO_FRAME

    for (frame in 0 until framesToWrite) {
        val inOffset = startPos + frame * bytesPerInputFrame
        var left = readPcmSampleNormalized(input, inOffset, pcmEncoding)
        var right =
            if (inputChannels == 2) {
                readPcmSampleNormalized(input, inOffset + bytesPerSample, pcmEncoding)
            } else {
                left
            }
        if (applyGain) {
            left *= clampedGain
            right *= clampedGain
        }
        val ringIndex = ((writeFrame + frame) and ringMask.toLong()).toInt()
        val outOffset = headerBytes + ringIndex * frameStride
        ring.putFloat(outOffset, left)
        ring.putFloat(outOffset + 4, right)
    }

    input.position(startPos + framesToWrite * bytesPerInputFrame)
    releaseFence()
    ring.putLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME, writeFrame + framesToWrite.toLong())
    releaseFence()
    return BridgeWriteOutcome(BridgeWriteStatus.WRITTEN, framesWritten = framesToWrite)
}

internal fun computeBridgePositionUs(
    anchorPositionUs: Long,
    submittedFrames: Long,
    sampleRate: Int,
    writeFrame: Long,
    readFrame: Long,
    oboeBufferedFrames: Long,
    oboeLatencyFrames: Long,
): Long {
    if (anchorPositionUs == C.TIME_UNSET || anchorPositionUs < 0L || sampleRate <= 0) {
        return AudioSink.CURRENT_POSITION_NOT_SET
    }
    val ringBuffered = (writeFrame - readFrame).coerceAtLeast(0L)
    val oboeBuffered = oboeBufferedFrames.coerceAtLeast(0L)
    val oboeLatency = oboeLatencyFrames.coerceAtLeast(0L)
    val playedFrames = (submittedFrames - ringBuffered - oboeBuffered - oboeLatency).coerceAtLeast(0L)
    val deltaUs = (playedFrames * 1_000_000L) / sampleRate.toLong()
    return anchorPositionUs + deltaUs
}

internal fun pcmBytesPerSample(encoding: Int): Int? =
    when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> null
    }

internal fun readPcmSampleNormalized(
    buffer: ByteBuffer,
    offset: Int,
    encoding: Int,
): Float =
    when (encoding) {
        C.ENCODING_PCM_8BIT -> ((buffer.get(offset).toInt() and 0xFF) - 128) / 128f
        C.ENCODING_PCM_16BIT -> buffer.getShort(offset) / 32768f
        C.ENCODING_PCM_24BIT -> {
            val b0 = buffer.get(offset).toInt() and 0xFF
            val b1 = buffer.get(offset + 1).toInt() and 0xFF
            val b2 = buffer.get(offset + 2).toInt()
            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
        }
        C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
            val b0 = buffer.get(offset).toInt()
            val b1 = buffer.get(offset + 1).toInt() and 0xFF
            val b2 = buffer.get(offset + 2).toInt() and 0xFF
            ((b0 shl 16) or (b1 shl 8) or b2) / 8388608f
        }
        C.ENCODING_PCM_32BIT -> (buffer.getInt(offset).toDouble() / 2147483648.0).toFloat()
        C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
            val b0 = buffer.get(offset).toInt() and 0xFF
            val b1 = buffer.get(offset + 1).toInt() and 0xFF
            val b2 = buffer.get(offset + 2).toInt() and 0xFF
            val b3 = buffer.get(offset + 3).toInt() and 0xFF
            val sample = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
            (sample.toDouble() / 2147483648.0).toFloat()
        }
        C.ENCODING_PCM_FLOAT -> {
            val sample = buffer.getFloat(offset)
            if (sample.isFinite()) sample else 0f
        }
        else -> 0f
    }

internal data class BridgeBufferDepth(
    val writeFrame: Long,
    val readFrame: Long,
    val oboeBufferedFrames: Long,
    val oboeLatencyFrames: Long,
    val ackFlushEpoch: Long,
) {
    val ringBufferedFrames: Long get() = (writeFrame - readFrame).coerceAtLeast(0L)
}

/**
 * Manages opt-in cross-process binding and SharedMemory float32 PCM transport from AuraWave to SoundBrain.
 * Lock order: [ipcLock] -> [sessionLock] (strictly one-way; never perform Binder IPC under [sessionLock]).
 */
object SoundBrainBridgeClient {
    private val ipcLock = Any()
    private val sessionLock = Any()
    private val ipcScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _connectedFlow = MutableStateFlow(false)
    val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

    @Volatile private var memoryFence: Long = 0L

    @Volatile private var bound = false

    @Volatile private var appContext: Context? = null

    @Volatile private var binder: IBinder? = null

    @Volatile private var bridge: ISoundBrainBridge? = null

    @Volatile private var reconnectAttempts = 0

    @Volatile private var reconnectScheduled = false

    @Volatile private var lastMetadata: SoundBrainTrackMetadata? = null

    @Volatile private var lastPlayingState = false

    @Volatile private var lastAudioModeId = 0

    @Volatile private var hasPlaybackContext = false

    @Volatile private var lastDeviceClassId = DEVICE_CLASS_PHONE_SPEAKER

    @Volatile private var lastVolumeFraction = 1f

    @Volatile private var lastTrackEpoch = 0

    @Volatile private var pendingFlushEpoch = 0L

    @Volatile private var pendingFlushStartedMs = 0L

    private class MappedSession(
        val sampleRate: Int,
        val channelCount: Int,
        val sharedMemory: Any,
        val buffer: ByteBuffer,
    )

    private var activeSession: MappedSession? = null

    private val deathRecipient =
        IBinder.DeathRecipient {
            Timber.tag(TAG).w("SoundBrain bridge binder died; falling back to local AudioSink")
            handleDisconnect(scheduleRetry = true)
        }

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName,
                service: IBinder,
            ) {
                if (!Settings.shared.routeAudioToSoundBrain) {
                    val _ = runCatching { appContext?.unbindService(this) }
                    bound = false
                    return
                }
                val stub = ISoundBrainBridge.Stub.asInterface(service)
                synchronized(ipcLock) {
                    binder?.let { old -> val _ = runCatching { old.unlinkToDeath(deathRecipient, 0) } }
                    binder = service
                    bridge = stub
                    reconnectAttempts = 0
                    val _ =
                        runCatching { service.linkToDeath(deathRecipient, 0) }
                            .onFailure { error ->
                                Timber.tag(TAG).w(error, "Failed to link death recipient to SoundBrain bridge")
                            }
                }
                _connectedFlow.value = true
                Timber.tag(TAG).i("Connected to SoundBrain audio engine")
                val modeId = lastAudioModeId
                val meta = lastMetadata
                val hasCtx = hasPlaybackContext
                val deviceClassId = lastDeviceClassId
                val volumeFraction = lastVolumeFraction
                val trackEpoch = lastTrackEpoch
                ipcScope.launch {
                    pushAudioModeInternal(modeId)
                    if (hasCtx) {
                        pushPlaybackContextInternal(deviceClassId, volumeFraction, trackEpoch)
                    }
                    if (meta != null) {
                        pushMetadataInternal(meta)
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                Timber.tag(TAG).w("SoundBrain bridge service disconnected; falling back to local AudioSink")
                handleDisconnect(scheduleRetry = true)
            }

            override fun onBindingDied(name: ComponentName) {
                Timber.tag(TAG).w("SoundBrain bridge binding died; attempting bounded reconnect")
                handleDisconnect(scheduleRetry = true)
            }

            override fun onNullBinding(name: ComponentName) {
                Timber.tag(TAG).w("SoundBrain bridge returned null binding")
                handleDisconnect(scheduleRetry = false)
            }
        }

    private val reconnectRunnable =
        Runnable {
            reconnectScheduled = false
            val ctx = appContext ?: return@Runnable
            if (!Settings.shared.routeAudioToSoundBrain || _connectedFlow.value) return@Runnable
            bindInternal(ctx, resetBackoff = false)
        }

    fun isConnected(): Boolean = _connectedFlow.value && bridge != null

    fun isActive(): Boolean = Settings.shared.routeAudioToSoundBrain && isConnected()

    fun syncEnabledState(
        context: Context,
        enabled: Boolean = Settings.shared.routeAudioToSoundBrain,
    ) {
        val applicationContext = context.applicationContext
        appContext = applicationContext
        if (enabled) {
            bindInternal(applicationContext, resetBackoff = true)
        } else {
            unbind(applicationContext)
        }
    }

    fun bindIfEnabled(context: Context) {
        if (Settings.shared.routeAudioToSoundBrain) {
            syncEnabledState(context, enabled = true)
        }
    }

    fun unbind(context: Context? = appContext) {
        cancelScheduledReconnect()
        reconnectAttempts = 0
        val ctx = context?.applicationContext ?: appContext
        val wasBound = bound
        bound = false
        closeAndClearSession(notifyRemote = true)
        synchronized(ipcLock) {
            binder?.let { old -> val _ = runCatching { old.unlinkToDeath(deathRecipient, 0) } }
            binder = null
            bridge = null
        }
        _connectedFlow.value = false
        if (wasBound && ctx != null) {
            val _ =
                runCatching { ctx.unbindService(serviceConnection) }
                    .onFailure { Timber.tag(TAG).d(it, "Ignoring unbind failure") }
        }
    }

    fun openSoundBrainApp(context: Context): Boolean {
        val launchIntent =
            runCatching {
                context.packageManager.getLaunchIntentForPackage(SoundBrainBridgeProtocol.PACKAGE_NAME)
            }.getOrNull() ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Unable to launch SoundBrain")
        }.getOrDefault(false)
    }

    internal fun ensureSession(
        sampleRate: Int,
        channelCount: Int = SoundBrainBridgeProtocol.CHANNEL_COUNT,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return false
        if (!isActive() || sampleRate <= 0) return false
        synchronized(sessionLock) {
            val current = activeSession
            if (current != null && current.sampleRate == sampleRate && current.channelCount == channelCount) {
                return true
            }
        }
        return Api27SharedMemory.openAndMap(this, sampleRate, channelCount)
    }

    internal fun writePcm(
        input: ByteBuffer,
        pcmEncoding: Int,
        inputChannels: Int,
        volumeGain: Float,
    ): BridgeWriteOutcome {
        val outcome =
            synchronized(sessionLock) {
                val session = activeSession ?: return@synchronized BridgeWriteOutcome(BridgeWriteStatus.SESSION_UNAVAILABLE)
                writePcmToBridgeRing(
                    ring = session.buffer,
                    input = input,
                    pcmEncoding = pcmEncoding,
                    inputChannels = inputChannels,
                    volumeGain = volumeGain,
                    expectedFlushEpoch = pendingFlushEpoch,
                    releaseFence = ::publishFence,
                    acquireFence = ::acquireFence,
                )
            }
        if (outcome.status == BridgeWriteStatus.WAITING_FLUSH_ACK) {
            val elapsed = SystemClock.elapsedRealtime() - pendingFlushStartedMs
            if (pendingFlushStartedMs > 0L && elapsed >= FLUSH_ACK_TIMEOUT_MS) {
                Timber.tag(TAG).w("SoundBrain flush ack timed out after %d ms; falling back to local output", elapsed)
                onSessionFailure("flush_ack_timeout")
                return BridgeWriteOutcome(BridgeWriteStatus.SESSION_ERROR)
            }
        }
        if (outcome.status == BridgeWriteStatus.SESSION_ERROR) {
            onSessionFailure("ring_write_error")
        }
        return outcome
    }

    internal fun readBufferDepth(): BridgeBufferDepth? =
        synchronized(sessionLock) {
            val session = activeSession ?: return@synchronized null
            val ring = session.buffer
            if (ring.capacity() < SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES) return@synchronized null
            val _ = acquireFence()
            if (ring.getLong(SoundBrainBridgeProtocol.OFF_MAGIC) != SoundBrainBridgeProtocol.HEADER_MAGIC) {
                return@synchronized null
            }
            BridgeBufferDepth(
                writeFrame = ring.getLong(SoundBrainBridgeProtocol.OFF_WRITE_FRAME),
                readFrame = ring.getLong(SoundBrainBridgeProtocol.OFF_READ_FRAME),
                oboeBufferedFrames = ring.getLong(SoundBrainBridgeProtocol.OFF_OBOE_BUFFERED_FRAMES),
                oboeLatencyFrames = ring.getLong(SoundBrainBridgeProtocol.OFF_OBOE_LATENCY_FRAMES),
                ackFlushEpoch = ring.getLong(SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH),
            )
        }

    internal fun currentPositionUs(
        anchorPositionUs: Long,
        submittedFrames: Long,
        sampleRate: Int,
    ): Long {
        val depth = readBufferDepth() ?: return AudioSink.CURRENT_POSITION_NOT_SET
        return computeBridgePositionUs(
            anchorPositionUs = anchorPositionUs,
            submittedFrames = submittedFrames,
            sampleRate = sampleRate,
            writeFrame = depth.writeFrame,
            readFrame = depth.readFrame,
            oboeBufferedFrames = depth.oboeBufferedFrames,
            oboeLatencyFrames = depth.oboeLatencyFrames,
        )
    }

    internal fun hasPendingAudio(): Boolean {
        val depth = readBufferDepth() ?: return false
        if (depth.ackFlushEpoch < pendingFlushEpoch) return false
        return depth.ringBufferedFrames > 0L || depth.oboeBufferedFrames > 0L
    }

    internal fun setPlaying(playing: Boolean) {
        lastPlayingState = playing
        synchronized(sessionLock) {
            val session = activeSession ?: return@synchronized
            if (session.buffer.capacity() >= SoundBrainBridgeProtocol.HEADER_BYTES) {
                session.buffer.putInt(SoundBrainBridgeProtocol.OFF_PLAYING, if (playing) 1 else 0)
                publishFence()
            }
        }
        val service = bridge ?: return
        ipcScope.launch {
            synchronized(ipcLock) {
                if (bridge !== service) return@synchronized
                val _ =
                    runCatching { service.setPlaying(playing) }
                        .onFailure { error ->
                            Timber.tag(TAG).w(error, "SoundBrain setPlaying(%b) failed", playing)
                            onSessionFailure("set_playing_failed")
                        }
            }
        }
    }

    internal fun flush() {
        val epoch =
            synchronized(sessionLock) {
                val session = activeSession ?: return@synchronized 0L
                val ring = session.buffer
                if (ring.capacity() < SoundBrainBridgeProtocol.HEADER_BYTES) return@synchronized 0L
                val _ = acquireFence()
                val nextEpoch =
                    maxOf(
                        ring.getLong(SoundBrainBridgeProtocol.OFF_FLUSH_EPOCH),
                        ring.getLong(SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH),
                        pendingFlushEpoch,
                    ) + 1L
                pendingFlushEpoch = nextEpoch
                pendingFlushStartedMs = SystemClock.elapsedRealtime()
                ring.putLong(SoundBrainBridgeProtocol.OFF_FLUSH_EPOCH, nextEpoch)
                publishFence()
                nextEpoch
            }
        if (epoch <= 0L) return
        val service = bridge ?: return
        ipcScope.launch {
            synchronized(ipcLock) {
                if (bridge !== service) return@synchronized
                val _ =
                    runCatching { service.flush(epoch) }
                        .onFailure { error ->
                            Timber.tag(TAG).w(error, "SoundBrain flush(%d) failed", epoch)
                            onSessionFailure("flush_failed")
                        }
            }
        }
    }

    fun setAudioMode(modeId: Int) {
        val safeMode = modeId.coerceIn(0, 6)
        lastAudioModeId = safeMode
        if (!isConnected()) return
        ipcScope.launch { pushAudioModeInternal(safeMode) }
    }

    fun updatePlaybackContext(
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
    ) {
        val safeClassId = deviceClassId.coerceIn(0, 6)
        val safeVolume = if (volumeFraction.isFinite()) volumeFraction.coerceIn(0f, 1f) else 1f
        val safeEpoch = trackEpoch.coerceAtLeast(0)
        val unchanged =
            hasPlaybackContext &&
                lastDeviceClassId == safeClassId &&
                abs(lastVolumeFraction - safeVolume) < 0.005f &&
                lastTrackEpoch == safeEpoch
        if (unchanged) return
        hasPlaybackContext = true
        lastDeviceClassId = safeClassId
        lastVolumeFraction = safeVolume
        lastTrackEpoch = safeEpoch
        if (!isConnected()) return
        ipcScope.launch { pushPlaybackContextInternal(safeClassId, safeVolume, safeEpoch) }
    }

    fun getActiveAudioMode(): Int? {
        val service = bridge ?: return null
        return synchronized(ipcLock) {
            if (bridge !== service) return@synchronized null
            runCatching { service.activeAudioMode }.getOrNull()
        }
    }

    fun readTelemetrySnapshot(): FloatArray? {
        val service = bridge ?: return null
        return synchronized(ipcLock) {
            if (bridge !== service) return@synchronized null
            runCatching { service.readTelemetrySnapshot() }.getOrNull()
        }
    }

    internal fun updateMetadata(
        title: String,
        artist: String,
        artworkUri: String,
        durationMs: Long,
    ) {
        val metadata =
            SoundBrainTrackMetadata(
                title = title,
                artist = artist,
                artworkUri = artworkUri,
                durationMs = durationMs.coerceAtLeast(0L),
            )
        if (lastMetadata == metadata) return
        lastMetadata = metadata
        if (!isConnected()) return
        ipcScope.launch { pushMetadataInternal(metadata) }
    }

    internal fun clearMetadata() {
        if (lastMetadata == null) return
        lastMetadata = null
        if (!isConnected()) return
        ipcScope.launch { pushMetadataInternal(SoundBrainTrackMetadata("", "", "", 0L)) }
    }

    internal fun onSessionFailure(reason: String) {
        Timber.tag(TAG).w("Tearing down SoundBrain bridge session (%s); resuming local playback", reason)
        closeAndClearSession(notifyRemote = false)
    }

    private fun pushAudioModeInternal(modeId: Int) {
        val service = bridge ?: return
        synchronized(ipcLock) {
            if (bridge !== service) return
            val _ =
                runCatching { service.setAudioMode(modeId) }
                    .onFailure { error ->
                        Timber.tag(TAG).w(error, "SoundBrain setAudioMode(%d) failed", modeId)
                    }
        }
    }

    private fun pushPlaybackContextInternal(
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
    ) {
        val service = bridge ?: return
        synchronized(ipcLock) {
            if (bridge !== service) return
            val _ =
                runCatching { service.updatePlaybackContext(deviceClassId, volumeFraction, trackEpoch) }
                    .onFailure { error ->
                        Timber.tag(TAG).w(error, "SoundBrain updatePlaybackContext failed")
                    }
        }
    }

    private fun pushMetadataInternal(metadata: SoundBrainTrackMetadata) {
        val service = bridge ?: return
        synchronized(ipcLock) {
            if (bridge !== service) return
            val _ =
                runCatching {
                    service.updateMetadata(metadata.title, metadata.artist, metadata.artworkUri, metadata.durationMs)
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "SoundBrain updateMetadata failed")
                }
        }
    }

    private fun bindInternal(
        context: Context,
        resetBackoff: Boolean,
    ) {
        if (resetBackoff) {
            reconnectAttempts = 0
            cancelScheduledReconnect()
        }
        if (_connectedFlow.value && bridge != null) return
        if (bound) {
            val _ = runCatching { context.unbindService(serviceConnection) }
            bound = false
        }
        val intent =
            Intent().apply {
                component =
                    ComponentName(
                        SoundBrainBridgeProtocol.PACKAGE_NAME,
                        SoundBrainBridgeProtocol.SERVICE_CLASS_NAME,
                    )
            }
        val started =
            runCatching { context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE) }
                .onFailure { error ->
                    Timber.tag(TAG).w(error, "bindService to SoundBrain bridge failed")
                }.getOrDefault(false)
        bound = started
        if (!started) {
            _connectedFlow.value = false
            scheduleReconnectIfNeeded()
        }
    }

    private fun handleDisconnect(scheduleRetry: Boolean) {
        closeAndClearSession(notifyRemote = false)
        synchronized(ipcLock) {
            binder?.let { old -> val _ = runCatching { old.unlinkToDeath(deathRecipient, 0) } }
            binder = null
            bridge = null
        }
        _connectedFlow.value = false
        if (scheduleRetry && Settings.shared.routeAudioToSoundBrain) {
            scheduleReconnectIfNeeded()
        }
    }

    private fun scheduleReconnectIfNeeded() {
        if (!Settings.shared.routeAudioToSoundBrain || reconnectScheduled) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) return
        val delayMs = RECONNECT_DELAYS_MS[reconnectAttempts.coerceAtMost(RECONNECT_DELAYS_MS.lastIndex)]
        reconnectAttempts++
        reconnectScheduled = true
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun cancelScheduledReconnect() {
        reconnectScheduled = false
        mainHandler.removeCallbacks(reconnectRunnable)
    }

    private fun closeAndClearSession(notifyRemote: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            Api27SharedMemory.unmapAndClose(this)
        } else {
            synchronized(sessionLock) { activeSession = null }
        }
        pendingFlushEpoch = 0L
        pendingFlushStartedMs = 0L
        if (notifyRemote) {
            val service = bridge ?: return
            ipcScope.launch {
                synchronized(ipcLock) {
                    if (bridge !== service) return@synchronized
                    val _ =
                        runCatching { service.closeSession() }
                            .onFailure { Timber.tag(TAG).d(it, "Ignoring remote closeSession failure") }
                }
            }
        }
    }

    private fun publishFence() {
        memoryFence += 1L
    }

    private fun acquireFence(): Long = memoryFence

    @RequiresApi(Build.VERSION_CODES.O_MR1)
    private object Api27SharedMemory {
        fun openAndMap(
            client: SoundBrainBridgeClient,
            sampleRate: Int,
            channelCount: Int,
        ): Boolean {
            val service = client.bridge ?: return false
            synchronized(client.ipcLock) {
                if (client.bridge !== service || !client.isActive()) return false
                unmapAndClose(client)
                val sharedMemory: SharedMemory =
                    runCatching {
                        if (!service.isReady) {
                            Timber.tag(TAG).d("SoundBrain bridge reported not ready yet")
                        }
                        service.openSession(sampleRate, channelCount)
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "SoundBrain openSession failed")
                    }.getOrNull() ?: return false
                val mapped =
                    runCatching {
                        sharedMemory.mapReadWrite().order(ByteOrder.LITTLE_ENDIAN)
                    }.onFailure { error ->
                        Timber.tag(TAG).w(error, "Failed to map SoundBrain SharedMemory")
                        val _ = runCatching { sharedMemory.close() }
                    }.getOrNull() ?: return false

                val _ = client.acquireFence()
                if (mapped.capacity() < SoundBrainBridgeProtocol.TOTAL_SHARED_MEMORY_BYTES ||
                    mapped.getLong(SoundBrainBridgeProtocol.OFF_MAGIC) != SoundBrainBridgeProtocol.HEADER_MAGIC
                ) {
                    Timber.tag(TAG).w("Invalid SoundBrain SharedMemory header or capacity (%d)", mapped.capacity())
                    val _ = runCatching { SharedMemory.unmap(mapped) }
                    val _ = runCatching { sharedMemory.close() }
                    return false
                }

                mapped.putInt(SoundBrainBridgeProtocol.OFF_SAMPLE_RATE, sampleRate)
                mapped.putInt(SoundBrainBridgeProtocol.OFF_PLAYING, if (client.lastPlayingState) 1 else 0)
                val initialEpoch =
                    maxOf(
                        mapped.getLong(SoundBrainBridgeProtocol.OFF_FLUSH_EPOCH),
                        mapped.getLong(SoundBrainBridgeProtocol.OFF_ACK_FLUSH_EPOCH),
                    )
                client.publishFence()

                synchronized(client.sessionLock) {
                    client.pendingFlushEpoch = initialEpoch
                    client.pendingFlushStartedMs = 0L
                    client.activeSession = MappedSession(sampleRate, channelCount, sharedMemory, mapped)
                }
                val hasCtx = client.hasPlaybackContext
                val deviceClassId = client.lastDeviceClassId
                val volumeFraction = client.lastVolumeFraction
                val trackEpoch = client.lastTrackEpoch
                val meta = client.lastMetadata
                client.ipcScope.launch {
                    if (hasCtx) {
                        client.pushPlaybackContextInternal(deviceClassId, volumeFraction, trackEpoch)
                    }
                    if (meta != null) {
                        client.pushMetadataInternal(meta)
                    }
                }
                Timber.tag(TAG).i("Opened SoundBrain SharedMemory session (%d Hz, %d ch)", sampleRate, channelCount)
                return true
            }
        }

        fun unmapAndClose(client: SoundBrainBridgeClient) {
            val old =
                synchronized(client.sessionLock) {
                    client.activeSession.also { client.activeSession = null }
                } ?: return
            val _ =
                runCatching { SharedMemory.unmap(old.buffer) }
                    .onFailure { Timber.tag(TAG).d(it, "Ignoring SharedMemory.unmap failure") }
            val shm = old.sharedMemory as? SharedMemory
            val _ =
                runCatching { shm?.close() }
                    .onFailure { Timber.tag(TAG).d(it, "Ignoring SharedMemory.close failure") }
        }
    }
}
