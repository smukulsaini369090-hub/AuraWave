/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.settings

import android.util.Log
import com.aurawave.shared.youtube.playback.PlaybackEventLevel
import com.aurawave.shared.youtube.playback.PlaybackEventLog

internal fun logSettingsFailure(
    message: String,
    error: Throwable,
) {
    PlaybackEventLog.captureApplicationFailure(PlaybackEventLevel.ERROR, "Settings", message, error)
    Log.e("Settings", message, error)
}
