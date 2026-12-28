package com.aurawave.android.playback

import com.aurawave.shared.model.SongItem
import com.aurawave.shared.playback.PlaybackErrorContext
import com.aurawave.shared.youtube.playback.PlaybackResource

internal object PlaybackErrorReporter {
    fun setActivePlayback(
        song: SongItem,
        resource: PlaybackResource?,
    ) = Unit

    fun clearActivePlayback() = Unit

    fun report(
        error: Throwable,
        context: PlaybackErrorContext,
    ) = Unit
}
