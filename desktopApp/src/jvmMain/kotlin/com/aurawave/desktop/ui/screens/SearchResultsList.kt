/**
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.desktop.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurawave.desktop.state.app.AppState
import com.aurawave.desktop.state.content.ArtistState
import com.aurawave.desktop.state.content.PlaylistAlbumState
import com.aurawave.desktop.state.content.PodcastState
import com.aurawave.desktop.state.content.SearchState
import com.aurawave.desktop.state.playback.PlayerState
import com.aurawave.desktop.ui.components.AlbumContextMenu
import com.aurawave.desktop.ui.components.ArtistContextMenu
import com.aurawave.desktop.ui.components.EpisodeContextMenu
import com.aurawave.desktop.ui.components.PlaylistContextMenu
import com.aurawave.desktop.ui.components.PodcastContextMenu
import com.aurawave.desktop.ui.components.SongContextMenu
import com.aurawave.desktop.ui.components.SongSwipeActions
import com.aurawave.shared.generated.resources.album
import com.aurawave.shared.generated.resources.artist
import com.aurawave.shared.generated.resources.episode
import com.aurawave.shared.generated.resources.playlist
import com.aurawave.shared.generated.resources.podcast
import com.aurawave.shared.generated.resources.search
import com.aurawave.shared.generated.resources.songs
import com.aurawave.shared.model.AlbumItem
import com.aurawave.shared.model.ArtistItem
import com.aurawave.shared.model.EpisodeItem
import com.aurawave.shared.model.PlaylistItem
import com.aurawave.shared.model.PodcastItem
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.YTItem
import com.aurawave.shared.model.toSongItem
import com.aurawave.shared.playback.fromPlaylist
import com.aurawave.shared.state.GlobalYouTubeRepository
import com.aurawave.shared.ui.menu.contextMenuAnchor
import com.aurawave.shared.ui.menu.rememberCursorContextMenuState
import com.aurawave.shared.ui.playback.LocalPlaybackKeyFocus
import com.aurawave.shared.ui.screens.SearchScreen
import com.aurawave.shared.ui.screens.searchPlaylistPlayer
import com.aurawave.shared.ui.screens.searchScreenText
import kotlinx.coroutines.launch

@Composable
fun SearchResultsList(
    requestBackgroundFocus: () -> Unit,
    onBack: () -> Unit,
) {
    val uiState = SearchState.uiState
    val keyFocus = LocalPlaybackKeyFocus.current
    var selectedItemForMenu by remember { mutableStateOf<YTItem?>(null) }
    val menuAnchor = rememberCursorContextMenuState()

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .contextMenuAnchor(menuAnchor),
    ) {
        SearchScreen(
            itemContainer = { item, content ->
                if (item is SongItem) SongSwipeActions(item, content = content) else content()
            },
            uiState = uiState,
            text = searchScreenText(),
            onQueryChange = { SearchState.onQueryChange(it) },
            onSearch = { SearchState.search(it) },
            onRemoveHistoryItem = SearchState::removeSearchQuery,
            onBack = onBack,
            onItemClick = { item ->
                if (item is SongItem && keyFocus?.keyboardNavigation != true) requestBackgroundFocus()
                openSearchItem(item, emptyList())
            },
            onItemLongClick = { item ->
                selectedItemForMenu = item
                menuAnchor.open()
            },
            onSongSave = { PlayerState.showAddToPlaylistSong = it },
            onPlaylistPlay = searchPlaylistPlayer(AppState.scope, AppState.snackbarHostState),
            onAlbumPlay = { PlaylistAlbumState.playAlbum(it.id) },
            onHistoryItemClick = { query ->
                SearchState.search(query)
            },
            onHistoryItemInsert = { query ->
                SearchState.onQueryChange(query)
            },
            onClearHistory = {
                SearchState.clearSearchHistory()
            },
            onFilterSelected = { filter ->
                SearchState.updateSearchFilter(filter)
            },
            onRetryLoadMore = SearchState::retryLoadMoreFilteredResults,
            onLoadMore = {
                SearchState.loadMoreFilteredResults()
            },
            onArtistClick = { artistId ->
                ArtistState.fetchArtistData(artistId)
            },
            onShuffleClick = { item ->
                if (item is ArtistItem) {
                    AppState.scope.launch {
                        GlobalYouTubeRepository.instance
                            .getArtistSongs(
                                item.id,
                            ).takeIf { it.isNotEmpty() }
                            ?.let {
                                PlayerState.shuffleQueue(it, songsOnly = true)
                            }
                    }
                }
            },
            onMixClick = { item ->
                if (item is ArtistItem) {
                    AppState.scope.launch {
                        GlobalYouTubeRepository.instance
                            .startArtistRadio(
                                item.id,
                            ).fromPlaylist(id = null, title = item.title)
                            .takeIf { it.isNotEmpty() }
                            ?.let {
                                PlayerState.playTrack(it.first(), it)
                            }
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            showSearchBar = false,
        )

        selectedItemForMenu?.let { item ->
            when (item) {
                is SongItem -> {
                    SongContextMenu(
                        song = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                is AlbumItem -> {
                    AlbumContextMenu(
                        album = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                is ArtistItem -> {
                    ArtistContextMenu(
                        artist = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                is PlaylistItem -> {
                    PlaylistContextMenu(
                        playlist = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                is PodcastItem -> {
                    PodcastContextMenu(
                        podcast = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                is EpisodeItem -> {
                    EpisodeContextMenu(
                        episode = item,
                        expanded = menuAnchor.expanded,
                        offset = menuAnchor.offset,
                        onDismiss = menuAnchor::dismiss,
                    )
                }

                else -> {
                    selectedItemForMenu = null
                }
            }
        }
    }
}

private fun openSearchItem(
    item: YTItem,
    songs: List<SongItem>,
) {
    when (item) {
        is SongItem -> PlayerState.playTrack(item, songs.ifEmpty { null })
        is EpisodeItem -> PlayerState.playTrack(item.toSongItem())
        is PodcastItem -> PodcastState.fetch(item.id)
        is AlbumItem -> PlaylistAlbumState.fetchAlbumData(item.id)
        is ArtistItem -> ArtistState.fetchArtistData(item)
        is PlaylistItem -> PlaylistAlbumState.fetchPlaylistData(item.id, item.thumbnail)
        else -> Unit
    }
}
