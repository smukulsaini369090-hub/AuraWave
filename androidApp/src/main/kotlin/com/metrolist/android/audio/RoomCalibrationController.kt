/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.metrolist.android.BuildConfig
import com.metrolist.shared.audio.AudiophileAutopilot
import com.metrolist.shared.audio.ROOM_CAL_NOISE_BASELINE_SEC
import com.metrolist.shared.audio.ROOM_CAL_SAMPLE_RATE
import com.metrolist.shared.audio.RoomCalibrationConfidence
import com.metrolist.shared.audio.RoomCalibrationEngine
import com.metrolist.shared.ui.equalizer.RoomCalibrationPhase
import com.metrolist.shared.ui.equalizer.RoomCalibrationUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Android hardware runner for the 4-second on-device Room & Speaker Calibration sweep.
 *
 * Key properties:
 *  - Plays the calibration probe through a dedicated `AudioTrack(USAGE_MEDIA)` in dual-mono PCM16,
 *    bypassing 100% of ExoPlayer's DSP chain (`Crystal`, `Hall`, `BS2B`, `EQ`, `Normalization`).
 *  - Picks `UNPROCESSED` mic source when `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED == "true"`,
 *    falling back cleanly to `VOICE_RECOGNITION` and reporting the exact chosen source honestly.
 *  - Aborts safely if the active audio output disconnects mid-sweep (`AudioDeviceCallback`).
 *  - Pauses active music playback before sweeping and restores it in `finally`.
 */
class RoomCalibrationController(
    private val context: Context,
    private val isPlaybackActive: () -> Boolean,
    private val pausePlayback: () -> Unit,
    private val resumePlayback: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(RoomCalibrationUiState())
    val state: StateFlow<RoomCalibrationUiState> = _state.asStateFlow()

    private var activeJob: Job? = null

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun markPermissionDenied(permanentlyDenied: Boolean) {
        _state.update {
            it.copy(
                phase = RoomCalibrationPhase.PERMISSION_DENIED,
                progress = 0f,
                permissionPermanentlyDenied = permanentlyDenied,
                errorMessage = "",
            )
        }
    }

    fun startCalibration(
        deviceKey: String,
        deviceLabel: String,
    ) {
        if (!hasRecordPermission()) {
            markPermissionDenied(permanentlyDenied = false)
            return
        }
        cancel()
        val chosenKey = deviceKey.ifBlank { AudiophileAutopilot.state.value.activeRoute.deviceKey }
        val chosenLabel = deviceLabel.ifBlank { AudiophileAutopilot.state.value.activeRoute.label }
        activeJob =
            scope.launch {
                try {
                    runCalibrationSession(chosenKey, chosenLabel)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    if (BuildConfig.DEBUG) {
                        try {
                            Log.w(TAG, "Calibration failed: ${err.message}")
                        } catch (_: Throwable) {
                        }
                    }
                    _state.update {
                        it.copy(
                            phase = RoomCalibrationPhase.ERROR,
                            progress = 0f,
                            errorMessage = err.message ?: "Calibration failed",
                        )
                    }
                }
            }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        _state.update { current ->
            if (current.phase == RoomCalibrationPhase.MEASURING_NOISE_FLOOR ||
                current.phase == RoomCalibrationPhase.PLAYING_SWEEP ||
                current.phase == RoomCalibrationPhase.ANALYZING
            ) {
                current.copy(phase = RoomCalibrationPhase.IDLE, progress = 0f)
            } else {
                current
            }
        }
    }

    fun reset() {
        cancel()
        _state.value = RoomCalibrationUiState()
    }

    private suspend fun runCalibrationSession(
        deviceKey: String,
        deviceLabel: String,
    ) {
        val shouldResumePlayback =
            withContext(Dispatchers.Main) {
                val active = isPlaybackActive()
                if (active) pausePlayback()
                active
            }

        val disconnected = AtomicBoolean(false)
        val callback =
            object : AudioDeviceCallback() {
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    val relevantRemoved =
                        removedDevices.any { info ->
                            info.isSink &&
                                info.type in OUTPUT_DISCONNECT_TYPES
                        }
                    if (relevantRemoved) {
                        disconnected.set(true)
                    }
                }
            }
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

        try {
            val (micSourceLabel, audioSourceInt) = choosePreferredMicSource()
            _state.value =
                RoomCalibrationUiState(
                    phase = RoomCalibrationPhase.MEASURING_NOISE_FLOOR,
                    progress = 0.04f,
                    deviceKey = deviceKey,
                    deviceLabel = deviceLabel,
                    micSource = micSourceLabel,
                )

            // Let lingering Bluetooth A2DP pause tail (~600 ms on soundbars) and tap noise die out before sampling.
            delay(if (shouldResumePlayback) 850L else 250L)

            val recordedResult =
                withContext(Dispatchers.IO) {
                    recordAndPlayProbe(
                        audioSourceInt = audioSourceInt,
                        initialSourceLabel = micSourceLabel,
                        disconnected = disconnected,
                    )
                }

            if (disconnected.get()) {
                _state.update {
                    it.copy(
                        phase = RoomCalibrationPhase.ERROR,
                        progress = 0f,
                        errorMessage = "Audio output disconnected during calibration",
                    )
                }
                return
            }

            _state.update {
                it.copy(
                    phase = RoomCalibrationPhase.ANALYZING,
                    progress = 0.88f,
                    micSource = recordedResult.micSource,
                )
            }

            val result =
                withContext(Dispatchers.Default) {
                    RoomCalibrationEngine.analyze(
                        recorded = recordedResult.samples,
                        deviceKey = deviceKey,
                        micSource = recordedResult.micSource,
                        sampleRate = ROOM_CAL_SAMPLE_RATE,
                    )
                }

            // Save only when SNR & clipping gates pass (user can inspect retry warning otherwise).
            if (result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY &&
                result.profile.bands.isNotEmpty()
            ) {
                AudiophileAutopilot.setDeviceRoomEq(
                    profile = result.profile,
                    enabled = true,
                    targetDeviceKey = deviceKey,
                    targetDeviceLabel = deviceLabel,
                )
            } else if (result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY &&
                result.profile.bands.isEmpty()
            ) {
                // Flat room verified cleanly — clear stale correction if any.
                AudiophileAutopilot.setDeviceRoomEq(
                    profile = result.profile,
                    enabled = true,
                    targetDeviceKey = deviceKey,
                    targetDeviceLabel = deviceLabel,
                )
            }

            if (BuildConfig.DEBUG) {
                try {
                    val us = java.util.Locale.US
                    val bandSummary =
                        result.profile.bands.joinToString(",") { b ->
                            String.format(us, "%.0fHz:%.1fdB@Q%.2f", b.frequencyHz, b.gainDb, b.q)
                        }
                    Log.i(
                        TAG,
                        String.format(
                            us,
                            "Completed key=%s src=%s snr=%.1fdB noise=%.1fdB sweep=%.1fdB lag=%.1fms corr=%.3f psr=%.1f clip=%s(%d) conf=%s preamp=%.1fdB bands=%d [%s]",
                            deviceKey,
                            result.micSource,
                            result.snrDb,
                            result.noiseFloorDb,
                            result.sweepLevelDb,
                            result.detectedLatencyMs,
                            result.syncCorrelation,
                            result.syncPeakToMedian,
                            result.clipped,
                            result.clippedSampleCount,
                            result.confidence,
                            result.profile.preampDb,
                            result.profile.bands.size,
                            bandSummary,
                        ),
                    )
                } catch (_: Throwable) {
                }
            }

            _state.value =
                RoomCalibrationUiState(
                    phase = RoomCalibrationPhase.COMPLETED,
                    progress = 1f,
                    deviceKey = deviceKey,
                    deviceLabel = deviceLabel,
                    micSource = result.micSource,
                    lastResult = result,
                )
        } finally {
            audioManager.unregisterAudioDeviceCallback(callback)
            if (shouldResumePlayback) {
                withContext(Dispatchers.Main) {
                    resumePlayback()
                }
            }
        }
    }

    private fun choosePreferredMicSource(): Pair<String, Int> {
        val supportsUnprocessed =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            } else {
                false
            }
        return if (supportsUnprocessed) {
            "UNPROCESSED" to MediaRecorder.AudioSource.UNPROCESSED
        } else {
            "VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
    }

    private data class CaptureOutcome(
        val samples: FloatArray,
        val micSource: String,
    )

    @SuppressLint("MissingPermission")
    private suspend fun recordAndPlayProbe(
        audioSourceInt: Int,
        initialSourceLabel: String,
        disconnected: AtomicBoolean,
    ): CaptureOutcome =
        coroutineScope {
            val fs = ROOM_CAL_SAMPLE_RATE
            val probeMono = RoomCalibrationEngine.generateProbeSignal(fs)
            val totalRecord = RoomCalibrationEngine.totalRecordSamples

            val minRecBuf =
                AudioRecord.getMinBufferSize(
                    fs,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(fs / 5)
            val recBufBytes = maxOf(minRecBuf * 2, 16_384)

            var usedSource = initialSourceLabel
            var record =
                try {
                    AudioRecord(
                        audioSourceInt,
                        fs,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recBufBytes,
                    )
                } catch (_: Throwable) {
                    null
                }
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                record?.release()
                usedSource = "VOICE_RECOGNITION"
                record =
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        fs,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        recBufBytes,
                    )
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("Microphone failed to initialize")
            }

            val minTrackBuf =
                AudioTrack.getMinBufferSize(
                    fs,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(fs / 5)
            val trackBufBytes = maxOf(minTrackBuf * 2, 16_384)
            val track =
                AudioTrack
                    .Builder()
                    .setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    ).setAudioFormat(
                        AudioFormat
                            .Builder()
                            .setSampleRate(fs)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    ).setBufferSizeInBytes(trackBufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

            val recorded = FloatArray(totalRecord)
            val noiseSamples = (ROOM_CAL_NOISE_BASELINE_SEC * fs).roundToInt()

            try {
                record.startRecording()
                track.play()

                val playbackDeferred =
                    async(Dispatchers.IO) {
                        val stereoChunk = ShortArray(2048) // 1024 stereo frames
                        var offset = 0
                        while (offset < probeMono.size && isActive && !disconnected.get()) {
                            val frames = minOf(1024, probeMono.size - offset)
                            for (i in 0 until frames) {
                                val pcm = (probeMono[offset + i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                stereoChunk[i * 2] = pcm
                                stereoChunk[i * 2 + 1] = pcm
                            }
                            val written = track.write(stereoChunk, 0, frames * 2, AudioTrack.WRITE_BLOCKING)
                            if (written < 0) break
                            offset += frames
                        }
                    }

                val readBuf = ShortArray(2048)
                var readOffset = 0
                while (readOffset < totalRecord && isActive && !disconnected.get()) {
                    val want = minOf(readBuf.size, totalRecord - readOffset)
                    val got = record.read(readBuf, 0, want)
                    if (got <= 0) {
                        if (got < 0) break
                        continue
                    }
                    for (i in 0 until got) {
                        recorded[readOffset + i] = readBuf[i] / 32768f
                    }
                    readOffset += got
                    val frac = readOffset.toFloat() / totalRecord
                    val nextPhase =
                        if (readOffset < noiseSamples) {
                            RoomCalibrationPhase.MEASURING_NOISE_FLOOR
                        } else {
                            RoomCalibrationPhase.PLAYING_SWEEP
                        }
                    val mappedProgress = 0.05f + frac * 0.78f
                    _state.update { it.copy(phase = nextPhase, progress = mappedProgress, micSource = usedSource) }
                }
                playbackDeferred.await()
            } finally {
                try {
                    track.stop()
                } catch (_: Throwable) {
                }
                track.release()
                try {
                    record.stop()
                } catch (_: Throwable) {
                }
                record.release()
            }

            CaptureOutcome(samples = recorded, micSource = usedSource)
        }

    companion object {
        private const val TAG = "RoomCal"

        private val OUTPUT_DISCONNECT_TYPES =
            setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_LINE_DIGITAL,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
            )
    }
}
