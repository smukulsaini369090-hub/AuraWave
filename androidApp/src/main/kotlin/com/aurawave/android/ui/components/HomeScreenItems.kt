package com.aurawave.android.ui.components

import com.aurawave.android.playback.PlayerConnection
import com.aurawave.android.ui.utils.playSong
import com.aurawave.shared.model.AlbumItem
import com.aurawave.shared.model.ArtistItem
import com.aurawave.shared.model.BrowseItem
import com.aurawave.shared.model.EpisodeItem
import com.aurawave.shared.model.PlaylistItem
import com.aurawave.shared.model.PodcastItem
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.YTItem
import com.aurawave.shared.model.toSongItem
import com.aurawave.shared.ui.components.CollectionPreviews
import kotlinx.coroutines.CoroutineScope

fun handleItemClick(
    item: YTItem,
    onNavigateToAlbum: (String) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToPlaylist: (String, String?) -> Unit,
    onNavigateToPodcast: (String) -> Unit,
    playerConnection: PlayerConnection?,
    scope: CoroutineScope,
    onNavigateToBrowse: (String, String?, String) -> Unit = { _, _, _ -> },
    songs: List<SongItem> = emptyList(),
    startVideo: Boolean = false,
) {
    when (item) {
        is SongItem -> {
            playSong(item, playerConnection, scope, songs, startVideo = startVideo)
        }

        is AlbumItem -> {
            onNavigateToAlbum(item.id)
        }

        is ArtistItem -> {
            CollectionPreviews.record(item)
            onNavigateToArtist(item.id)
        }

        is PlaylistItem -> {
            onNavigateToPlaylist(item.id, item.thumbnail)
        }

        is PodcastItem -> {
            onNavigateToPodcast(item.id)
        }

        is EpisodeItem -> {
            playSong(item.toSongItem(), playerConnection, scope, songs)
        }

        is BrowseItem -> {
            onNavigateToBrowse(item.id, item.params, item.title)
        }
    }
}
