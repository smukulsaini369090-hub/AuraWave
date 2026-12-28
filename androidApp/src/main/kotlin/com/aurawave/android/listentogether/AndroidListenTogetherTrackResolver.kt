package com.aurawave.android.listentogether

import com.aurawave.shared.listentogether.ListenTogetherTrackResolver
import com.aurawave.shared.listentogether.toSongItem
import com.aurawave.shared.model.SongItem

internal fun androidListenTogetherTrackResolver(
    metadata: suspend (String) -> SongItem?,
    fallbackArtist: suspend () -> String,
): ListenTogetherTrackResolver =
    ListenTogetherTrackResolver { track ->
        metadata(track.id) ?: track.toSongItem(
            fallbackArtist = fallbackArtist(),
            omitNonPositiveDuration = true,
        )
    }
