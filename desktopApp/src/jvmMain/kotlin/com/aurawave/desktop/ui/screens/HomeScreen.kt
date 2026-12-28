@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.desktop.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurawave.desktop.state.app.DesktopNavigation
import com.aurawave.desktop.state.content.ArtistState
import com.aurawave.desktop.state.content.BrowseState
import com.aurawave.desktop.state.content.HomeState
import com.aurawave.desktop.state.content.LibraryState
import com.aurawave.desktop.state.content.PlaylistAlbumState
import com.aurawave.desktop.state.content.PodcastState
import com.aurawave.desktop.state.playback.PlayerState
import com.aurawave.desktop.ui.components.AlbumContextMenu
import com.aurawave.desktop.ui.components.ArtistContextMenu
import com.aurawave.desktop.ui.components.EpisodeContextMenu
import com.aurawave.desktop.ui.components.PlaylistContextMenu
import com.aurawave.desktop.ui.components.PodcastContextMenu
import com.aurawave.desktop.ui.components.RetryableError
import com.aurawave.desktop.ui.components.SongContextMenu
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.home_load_failed
import com.aurawave.shared.generated.resources.pin_to_speed_dial
import com.aurawave.shared.generated.resources.refetch
import com.aurawave.shared.generated.resources.refetch_desc
import com.aurawave.shared.generated.resources.shuffle
import com.aurawave.shared.generated.resources.unpin_from_speed_dial
import com.aurawave.shared.model.AlbumItem
import com.aurawave.shared.model.ArtistItem
import com.aurawave.shared.model.BrowseItem
import com.aurawave.shared.model.BuiltinPlaylist
import com.aurawave.shared.model.EpisodeItem
import com.aurawave.shared.model.PlaylistItem
import com.aurawave.shared.model.PodcastItem
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.YTItem
import com.aurawave.shared.model.toSongItem
import com.aurawave.shared.ui.components.ChipShelf
import com.aurawave.shared.ui.components.DesktopHorizontalScrollControls
import com.aurawave.shared.ui.components.HomeLoadingPlaceholder
import com.aurawave.shared.ui.components.PlayerMenuAction
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.localizedYouTubeRequestError
import com.aurawave.shared.ui.menu.MediaContextMenu
import com.aurawave.shared.ui.menu.contextMenuAnchor
import com.aurawave.shared.ui.menu.rememberCursorContextMenuState
import com.aurawave.shared.ui.navigation.ContentMaxWidth
import com.aurawave.shared.ui.navigation.Screen
import com.aurawave.shared.ui.screens.HomeContent
import com.aurawave.shared.ui.screens.forOfflineMode
import com.aurawave.shared.ui.screens.homeContentText
import com.aurawave.shared.ui.screens.offlineHomeEmptyText
import com.aurawave.shared.ui.screens.pageKey
import com.aurawave.shared.ui.screens.toHomeSection
import com.aurawave.shared.ui.theme.MdSpacing
import com.aurawave.shared.youtube.playback.PlaybackNetworkStateStore
import org.jetbrains.compose.resources.stringResource

@Composable
fun HomeScreen() {
    val uiState = HomeState.uiState.forOfflineMode()
    val networkState by PlaybackNetworkStateStore.state.collectAsState()
    val listState = rememberLazyListState()
    val contextMenu = rememberCursorContextMenuState()
    var selectedMenuItem by remember { mutableStateOf<YTItem?>(null) }
    var showSurpriseMenu by remember { mutableStateOf(false) }

    fun dismissContextMenu() {
        contextMenu.dismiss()
    }

    if (uiState.showLoadingPlaceholder) {
        HomeLoadingPlaceholder(Modifier.fillMaxSize().padding(top = MdSpacing.sm))
        return
    }

    val homeError = uiState.error?.localizedYouTubeRequestError(Res.string.home_load_failed)
    if (homeError != null && uiState.hasNoHomeContent()) {
        RetryableError(homeError, HomeState::refresh)
        return
    }

    Box(
        Modifier
            .fillMaxSize()
            .contextMenuAnchor(contextMenu),
    ) {
        HomeContent(
            uiState = uiState,
            text = homeContentText(),
            onItemClick = ::openHomeItem,
            onLocalShelfClick = { shelf ->
                DesktopNavigation.navigate(Screen.HomeSection(shelf.pageKey, shelf.title, shelf.toHomeSection()))
            },
            onItemLongClick = { item ->
                if (item !is BrowseItem) {
                    selectedMenuItem = item
                    showSurpriseMenu = false
                    contextMenu.open()
                }
            },
            onShuffleSongs = { songs -> PlayerState.shuffleQueue(songs) },
            onPlaySongs = { songs -> songs.firstOrNull()?.let { PlayerState.playTrack(it, songs) } },
            onSpeedDialItemSecondaryClick = { item ->
                if (item !is BrowseItem) {
                    selectedMenuItem = item
                    showSurpriseMenu = false
                    contextMenu.open()
                }
            },
            onShowSurpriseMenu = {
                selectedMenuItem = null
                showSurpriseMenu = true
                contextMenu.open()
            },
            onShowSurpriseSecondaryMenu = {
                selectedMenuItem = null
                showSurpriseMenu = true
                contextMenu.open()
            },
            onLoadMore = HomeState::loadMoreSections,
            shelves = if (uiState.isContentLoading) emptyList() else null,
            onArtistClick = ArtistState::fetchArtistData,
            currentSongId = remember { derivedStateOf { PlayerState.currentTrack?.id } },
            isPlaying = remember { derivedStateOf { PlayerState.isPlaying } },
            listState = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = MdSpacing.sm, bottom = 32.dp),
            header = { horizontalShelves ->
                if (uiState.chips.isNotEmpty()) {
                    item(key = "chips") {
                        val scrollState = rememberScrollState()
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            Box(Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth()) {
                                DesktopHorizontalScrollControls(scrollState) {
                                    ChipShelf(
                                        options = uiState.chips,
                                        selectedOption = uiState.selectedChip,
                                        onSelectionChange = HomeState::toggleChip,
                                        label = { it.title },
                                        scrollState = scrollState,
                                    )
                                }
                            }
                        }
                    }
                }
                if (uiState.isContentLoading) {
                    item(key = "home_loading") {
                        HomeLoadingPlaceholder(Modifier.fillMaxWidth().height(600.dp), horizontalShelves)
                    }
                } else if (!networkState.connected && uiState.hasNoHomeContent()) {
                    item(key = "home_offline") {
                        Text(offlineHomeEmptyText(), modifier = Modifier.padding(32.dp))
                    }
                } else if (homeError != null && uiState.showLoadError) {
                    item(key = "home_error") {
                        Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(homeError)
                            TextButton(onClick = HomeState::refresh, shapes = ButtonDefaults.shapes()) {
                                Text(homeContentText().tryAgain)
                            }
                        }
                    }
                }
            },
        )

        selectedMenuItem?.let { item ->
            when (item) {
                is SongItem -> {
                    SongContextMenu(
                        song = item,
                        expanded = contextMenu.expanded,
                        offset = contextMenu.offset,
                        additionalActions =
                            listOf(
                                PlayerMenuAction(
                                    AuraWaveIcons.Outlined.Refresh,
                                    stringResource(Res.string.refetch),
                                    stringResource(Res.string.refetch_desc),
                                ) {
                                    HomeState.refetchSongMetadata(item)
                                    dismissContextMenu()
                                },
                            ),
                        onDismiss = ::dismissContextMenu,
                    )
                }

                is AlbumItem -> {
                    AlbumContextMenu(item, expanded = contextMenu.expanded, offset = contextMenu.offset, onDismiss = ::dismissContextMenu)
                }

                is ArtistItem -> {
                    ArtistContextMenu(item, expanded = contextMenu.expanded, offset = contextMenu.offset, onDismiss = ::dismissContextMenu)
                }

                is PlaylistItem -> {
                    PlaylistContextMenu(
                        item,
                        expanded = contextMenu.expanded,
                        offset = contextMenu.offset,
                        onDismiss = ::dismissContextMenu,
                    )
                }

                is PodcastItem -> {
                    PodcastContextMenu(item, expanded = contextMenu.expanded, offset = contextMenu.offset, onDismiss = ::dismissContextMenu)
                }

                is EpisodeItem -> {
                    EpisodeContextMenu(item, expanded = contextMenu.expanded, offset = contextMenu.offset, onDismiss = ::dismissContextMenu)
                }

                is BrowseItem -> {
                    Unit
                }
            }
        }

        if (showSurpriseMenu) {
            val isPinned = uiState.speedDialSurprisePinned
            MediaContextMenu(
                expanded = contextMenu.expanded,
                offset = contextMenu.offset,
                onDismiss = ::dismissContextMenu,
                title = stringResource(Res.string.shuffle),
                subtitle = null,
                thumbnail = null,
                fallbackIcon = AuraWaveIcons.Rounded.Shuffle,
                actionGroups =
                    listOf(
                        listOf(
                            PlayerMenuAction(
                                if (isPinned) AuraWaveIcons.Outlined.KeepOff else AuraWaveIcons.Filled.PushPin,
                                stringResource(
                                    if (isPinned) Res.string.unpin_from_speed_dial else Res.string.pin_to_speed_dial,
                                ),
                            ) {
                                HomeState.setSpeedDialSurprisePinned(!isPinned)
                                dismissContextMenu()
                            },
                        ),
                    ),
            )
        }
    }
}

private fun openHomeItem(item: YTItem) {
    when (item) {
        is SongItem -> {
            PlayerState.playTrack(item)
        }

        is AlbumItem -> {
            PlaylistAlbumState.fetchAlbumData(item.id)
        }

        is ArtistItem -> {
            ArtistState.fetchArtistData(item)
        }

        is PlaylistItem -> {
            val builtin = BuiltinPlaylist.fromId(item.id)
            val collectionType = builtin?.collectionType
            when {
                builtin == BuiltinPlaylist.HISTORY -> DesktopNavigation.navigate(Screen.History)
                builtin == BuiltinPlaylist.NEW_EPISODES -> BrowseState.fetchBrowseData("VLRDPN", title = item.title)
                builtin == BuiltinPlaylist.SAVED_EPISODES -> BrowseState.fetchBrowseData("VLSE", title = item.title)
                collectionType != null -> LibraryState.navigateToAutoPlaylist(collectionType)
                else -> PlaylistAlbumState.fetchPlaylistData(item.id, item.thumbnail)
            }
        }

        is BrowseItem -> {
            BrowseState.fetchBrowseData(item.id, item.params, item.title)
        }

        is PodcastItem -> {
            PodcastState.fetch(item.id)
        }

        is EpisodeItem -> {
            PlayerState.playTrack(item.toSongItem())
        }
    }
}
