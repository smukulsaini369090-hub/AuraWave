package com.aurawave.shared.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.playlist.LibraryBookmarkMutations
import com.aurawave.shared.state.AlbumLikeState
import com.aurawave.shared.state.SongLibraryState
import com.aurawave.shared.state.SongLikeState
import com.aurawave.shared.state.SongMetadataState
import kotlinx.coroutines.flow.map

@Composable
fun SongLikeState.isLikedAsState(songId: String): Boolean {
    if (songId.isBlank()) return false
    return remember(songId) {
        derivedStateOf { songId in likedSongIdsState || remotePreviewState?.containsKey(songId) == true }
    }.value
}

@Composable
fun SongLikeState.isDislikedAsState(songId: String): Boolean {
    if (songId.isBlank()) return false
    return remember(songId) {
        derivedStateOf { songId in dislikedSongIdsState }
    }.value
}

@Composable
fun SongLibraryState.isInLibraryAsState(song: SongItem): Boolean {
    val storedInLibrary = SongMetadataState.isInLibraryAsState(song)
    return LibraryBookmarkMutations.choice("song:${song.id}") ?: storedInLibrary
}

@Composable
fun AlbumLikeState.isLikedAsState(albumId: String): Boolean {
    if (albumId.isBlank()) return false
    val liked by remember(albumId) {
        likedAlbumIds.map { albumId in it }
    }.collectAsState(albumId in likedAlbumIds.value)
    return liked
}
