/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.equalizer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.metrolist.shared.audio.RoomCalibrationResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Pure-KMP host hook allowing Android to supply a SAF `OpenDocument` `.txt` picker
 * to both `MetroEqScreen` and `PlayerTelemetryPill -> MetroEqDialog` without adding
 * any storage permissions or Android imports to `shared`.
 */
fun interface AutoEqProfilePickerHost {
    @Composable
    fun rememberLauncher(onPicked: (fileName: String, content: String) -> Unit): () -> Unit
}

val LocalAutoEqProfilePicker = staticCompositionLocalOf<AutoEqProfilePickerHost?> { null }

enum class RoomCalibrationPhase {
    IDLE,
    PERMISSION_DENIED,
    MEASURING_NOISE_FLOOR,
    PLAYING_SWEEP,
    ANALYZING,
    COMPLETED,
    ERROR,
}

data class RoomCalibrationUiState(
    val phase: RoomCalibrationPhase = RoomCalibrationPhase.IDLE,
    val progress: Float = 0f,
    val deviceKey: String = "",
    val deviceLabel: String = "",
    val micSource: String = "",
    val lastResult: RoomCalibrationResult? = null,
    val errorMessage: String = "",
    val permissionPermanentlyDenied: Boolean = false,
)

interface RoomCalibrationHost {
    val state: StateFlow<RoomCalibrationUiState>

    fun startOrRequestPermission(
        deviceKey: String,
        deviceLabel: String,
    )

    fun cancel()

    fun reset()

    fun openAppSettings()
}

val LocalRoomCalibrationHost = staticCompositionLocalOf<RoomCalibrationHost?> { null }
