/**
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.desktop.ui.screens
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurawave.desktop.state.app.AppState
import com.aurawave.desktop.state.content.ArtistState
import com.aurawave.desktop.state.content.HomeState
import com.aurawave.desktop.state.content.LibraryState
import com.aurawave.desktop.state.content.PlaylistAlbumState
import com.aurawave.desktop.state.playback.PlayerState
import com.aurawave.desktop.storage.DownloadManager
import com.aurawave.desktop.storage.DownloadState
import com.aurawave.desktop.ui.components.AlbumContextMenu
import com.aurawave.desktop.ui.components.RetryableError
import com.aurawave.desktop.ui.components.SongContextMenu
import com.aurawave.desktop.ui.components.SongSwipeActions
import com.aurawave.desktop.utils.AppLogger
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.error_occurred
import com.aurawave.shared.generated.resources.more_options
import com.aurawave.shared.generated.resources.play
import com.aurawave.shared.generated.resources.songs
import com.aurawave.shared.generated.resources.try_again
import com.aurawave.shared.model.AlbumItem
import com.aurawave.shared.model.AlbumPage
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.filterForPlaylistSearch
import com.aurawave.shared.model.playlistOccurrenceKey
import com.aurawave.shared.model.withDownloadsPlayable
import com.aurawave.shared.settings.BlockedContent
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.state.AlbumLikeState
import com.aurawave.shared.state.AlbumLikeToggleAlreadyInProgressException
import com.aurawave.shared.state.GlobalYouTubeRepository
import com.aurawave.shared.state.SongMetadataState
import com.aurawave.shared.ui.components.CollectionHeaderNavigation
import com.aurawave.shared.ui.components.CollectionPreviews
import com.aurawave.shared.ui.components.CollectionSongsLoadingPlaceholder
import com.aurawave.shared.ui.components.ContainedLoadingIndicator
import com.aurawave.shared.ui.components.LoadingScreen
import com.aurawave.shared.ui.components.LocalDownloadedSongIds
import com.aurawave.shared.ui.components.SongSelectionControls
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.menu.cursorContextMenu
import com.aurawave.shared.ui.menu.rememberCursorContextMenuState
import com.aurawave.shared.ui.navigation.LocalNavigator
import com.aurawave.shared.ui.navigation.Screen
import com.aurawave.shared.ui.navigation.navigationPopupSource
import com.aurawave.shared.ui.screens.AlbumContent
import com.aurawave.shared.ui.screens.albumContentText
import com.aurawave.shared.ui.selection.rememberSelectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import java.util.IdentityHashMap

private class RetainedAlbumPage {
    var page: AlbumPage? = null
}

@Composable
fun AlbumScreen(albumId: String) {
    val isFavorite by remember(albumId) { AlbumLikeState.albumLiked(albumId) }.collectAsState(false)

    val selected = PlaylistAlbumState.selectedAlbumId == albumId
    val retainedPage = remember(albumId) { RetainedAlbumPage() }
    val preview = remember(albumId) { CollectionPreviews.albumPage(albumId) }
    val currentPage = PlaylistAlbumState.albumPageData.takeIf { selected }
    SideEffect {
        if (currentPage != null) {
            retainedPage.page = currentPage
            CollectionPreviews.record(currentPage)
        }
    }
    val loaded = currentPage ?: retainedPage.page
    val page = loaded ?: preview
    if (selected && PlaylistAlbumState.albumLoadFailed && loaded == null) {
        val errorNavigator = LocalNavigator.current
        CollectionHeaderNavigation({ errorNavigator.goBack() }) {
            RetryableError(stringResource(Res.string.error_occurred)) {
                PlaylistAlbumState.fetchAlbumData(albumId, addToHistory = false)
            }
        }
        return
    }
    if (page == null) {
        val loadingNavigator = LocalNavigator.current
        CollectionHeaderNavigation({ loadingNavigator.goBack() }) { LoadingScreen() }
        return
    }

    val album = page.album
    val downloadedSongIds = LocalDownloadedSongIds.current
    val resolvedSongs =
        remember(page.songs, downloadedSongIds) {
            page.songs.withDownloadsPlayable(downloadedSongIds)
        }
    val (songs, occurrenceKeys) =
        remember(resolvedSongs) {
            val counts = HashMap<String, Int>()
            val keys =
                IdentityHashMap<SongItem, String>().apply {
                    resolvedSongs.forEach { song ->
                        val occurrence = counts[song.id] ?: 0
                        counts[song.id] = occurrence + 1
                        if (!containsKey(song)) put(song, song.playlistOccurrenceKey(occurrence))
                    }
                }
            resolvedSongs to keys
        }
    val listState = if (loaded != null) HomeState.rememberListState("album_$albumId") else rememberLazyListState()
    val albumMenu = rememberCursorContextMenuState()
    val songMenu = rememberCursorContextMenuState()
    var menuSong by remember { mutableStateOf<SongItem?>(null) }
    var searchQuery by remember(album.id) { mutableStateOf("") }
    val selection = rememberSelectionState(album.id)
    val inFlightAlbumIds by AlbumLikeState.inFlightAlbumIds.collectAsState()
    val isTogglingFavorite = album.id in inFlightAlbumIds
    val onFavorite: () -> Unit = {
        if (!isTogglingFavorite) {
            AlbumLikeState.toggleAlbumLike(album, songs) { result ->
                result
                    .onSuccess { liked ->
                        if (liked && Settings.shared.autoDownloadSavedCollections) {
                            AppState.scope.launch(Dispatchers.IO) {
                                try {
                                    val cursor = page.playlistPage
                                    val allSongs =
                                        if (cursor?.hasMore == true) {
                                            GlobalYouTubeRepository.instance.completePlaylistPage(cursor, applyContentFilters = false).songs
                                        } else {
                                            songs
                                        }
                                    DownloadManager.downloadAll(BlockedContent.filterSongs(allSongs))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    AppLogger.warning("AlbumAutoDownload", "Unable to load album for automatic download", e)
                                }
                            }
                        }
                    }.onFailure {
                        if (it !is AlbumLikeToggleAlreadyInProgressException) {
                            AppState.scope.launch {
                                AppState.snackbarHostState.showSnackbar(getString(Res.string.error_occurred))
                            }
                        }
                    }
            }
        }
    }
    val songMetadataRevision by SongMetadataState.revision.collectAsState()
    val displayedSongs =
        remember(page.songs, downloadedSongIds, searchQuery, songMetadataRevision) {
            songs.filterForPlaylistSearch(searchQuery)
        }

    fun occurrenceKey(song: SongItem): String = occurrenceKeys[song] ?: song.id

    Box(
        Modifier
            .fillMaxSize()
            .cursorContextMenu(
                songMenu,
                openOnSecondaryClick = false,
            ).cursorContextMenu(albumMenu, openOnSecondaryClick = false),
    ) {
        val navigator = LocalNavigator.current
        AlbumContent(
            onBackClick = { navigator.goBack() },
            trackContainer = { song, content -> SongSwipeActions(song, content = content) },
            album = album,
            songs = songs,
            paginationContent = {
                if (selected && PlaylistAlbumState.isAlbumLoading) {
                    CollectionSongsLoadingPlaceholder()
                } else if (selected && PlaylistAlbumState.albumLoadFailed) {
                    TextButton(
                        onClick = { PlaylistAlbumState.fetchAlbumData(albumId, addToHistory = false) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.try_again))
                    }
                }
            },
            searchQuery = searchQuery,
            onSearchQueryChange = { searchQuery = it },
            text = albumContentText(),
            onMoreOptions = { albumMenu.open() }.takeIf { loaded != null },
            isFavorite = isFavorite,
            onFavorite = onFavorite.takeIf { loaded != null },
            onPlayAll = { queue -> queue.firstOrNull { !it.isUnavailable }?.let { PlayerState.playTrack(it, queue) } },
            onShuffle = { queue ->
                PlayerState.shuffleQueue(queue)
            },
            onArtistClick = { ArtistState.fetchArtistData(it) },
            onTrackClick = { song, queue, _ ->
                if (selection.active) selection.toggle(occurrenceKey(song)) else PlayerState.playTrack(song, queue)
            },
            onTrackLongClick = { song, displayedSongs ->
                selection.selectRange(occurrenceKey(song), displayedSongs.map(::occurrenceKey))
            },
            selectionActive = selection.active,
            selectionControls = {
                val selectedSongs = songs.filter { selection.isSelected(occurrenceKey(it)) }
                val displayedIds = displayedSongs.mapTo(mutableSetOf(), ::occurrenceKey)
                SongSelectionControls(
                    selectedCount = selectedSongs.size,
                    selectedSongs = selectedSongs,
                    onPlay = { selectedSongs.firstOrNull { !it.isUnavailable }?.let { PlayerState.playTrack(it, selectedSongs) } },
                    onShuffle = {
                        PlayerState.shuffleQueue(selectedSongs)
                    },
                    allSelected = selection.allSelected(displayedIds),
                    onDone = selection::exit,
                    onSelectAll = { selection.toggleAll(displayedIds) },
                    onPlayNext = { PlayerState.playNext(selectedSongs) },
                    onAddToQueue = { PlayerState.addToQueue(selectedSongs) },
                    onDownload = { DownloadManager.downloadAll(selectedSongs) },
                    onAddToPlaylist = { PlayerState.showAddToPlaylistSongs = selectedSongs },
                )
            },
            trackTrailingContent = { song, _ ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selection.active) {
                        val key = occurrenceKey(song)
                        Checkbox(checked = selection.isSelected(key), onCheckedChange = { selection.toggle(key) })
                    } else {
                        IconButton(
                            modifier = Modifier.navigationPopupSource(),
                            onClick = {
                                menuSong = song
                                songMenu.open()
                            },
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(AuraWaveIcons.Default.MoreVert, stringResource(Res.string.more_options))
                        }
                    }
                }
            },
            onTrackMenuClick = {
                menuSong = it
                songMenu.open()
            },
            listState = listState,
            contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
            currentSongId = PlayerState.currentTrack?.id,
            isPlaying = PlayerState.isPlaying,
            description = page.description,
            otherVersions = page.otherVersions,
            onAlbumClick = { PlaylistAlbumState.fetchAlbumData(it) },
            onAlbumArtworkClick = { id, token -> PlaylistAlbumState.fetchAlbumData(id, artworkSource = token) },
        )
        if (loaded != null && selected && PlaylistAlbumState.isAlbumLoading) {
            ContainedLoadingIndicator(Modifier.align(Alignment.TopCenter))
        }
        AlbumContextMenu(
            album = album,
            isFavorite = isFavorite,
            onFavorite = onFavorite,
            songs = songs,
            expanded = albumMenu.expanded,
            offset = albumMenu.offset,
            onDismiss = albumMenu::dismiss,
        )
        menuSong?.let { song ->
            SongContextMenu(
                song = song,
                expanded = songMenu.expanded,
                offset = songMenu.offset,
                onDismiss = songMenu::dismiss,
            )
        }
    }
}
