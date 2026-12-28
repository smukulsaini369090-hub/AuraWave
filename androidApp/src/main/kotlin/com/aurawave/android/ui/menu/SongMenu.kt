package com.aurawave.android.ui.menu

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.aurawave.android.LocalListenTogetherManager
import com.aurawave.android.LocalPlaylistAdder
import com.aurawave.android.listentogether.AndroidListenTogetherManager
import com.aurawave.android.playback.PlayerConnection
import com.aurawave.android.utils.shareText
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.blocked_artists_count
import com.aurawave.shared.generated.resources.disliked_song
import com.aurawave.shared.generated.resources.refetch
import com.aurawave.shared.generated.resources.refetch_desc
import com.aurawave.shared.generated.resources.removed_dislike
import com.aurawave.shared.generated.resources.share_song
import com.aurawave.shared.generated.resources.song_updated
import com.aurawave.shared.generated.resources.suggested_to_host
import com.aurawave.shared.listentogether.ListenTogetherRoomRole
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.isPodcast
import com.aurawave.shared.settings.BlockedContent
import com.aurawave.shared.state.SongLikeState
import com.aurawave.shared.ui.LocalIsTv
import com.aurawave.shared.ui.components.PlayerMenuAction
import com.aurawave.shared.ui.components.isDislikedAsState
import com.aurawave.shared.ui.components.rememberModalSheetState
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.menu.LocalContextMenuAnchor
import com.aurawave.shared.ui.menu.MediaDownloadState
import com.aurawave.shared.ui.menu.MediaMenuSheetContent
import com.aurawave.shared.ui.menu.SongMetadataEditorDialog
import com.aurawave.shared.ui.menu.rememberDeleteUploadAction
import com.aurawave.shared.ui.menu.songMediaMenuModel
import com.aurawave.shared.utils.ShareUrls
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SongMenu(
    song: SongItem,
    isLiked: Boolean,
    onDismiss: () -> Unit,
    onPlay: (() -> Unit)? = null,
    onStartRadio: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onLike: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onAltShare: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    onGoToAlbum: (() -> Unit)? = null,
    onGoToArtist: ((String) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    removeLabel: String? = null,
    onRefetch: (() -> Unit)? = null,
    onShowInfo: (() -> Unit)? = null,
    entryActions: List<PlayerMenuAction> = emptyList(),
    showEditAction: Boolean = true,
    onHideFromLibrary: (() -> Unit)? = null,
    additionalActions: List<PlayerMenuAction> = emptyList(),
) {
    val suggestedToHostText = stringResource(Res.string.suggested_to_host)

    val blockedArtistText = pluralStringResource(Res.plurals.blocked_artists_count, 1, 1)
    val dislikedText = stringResource(Res.string.disliked_song)
    val removedDislikeText = stringResource(Res.string.removed_dislike)
    val context = LocalContext.current
    val shareSongText = stringResource(Res.string.share_song)
    val database: MusicDatabase = koinInject()
    val playerConnection: PlayerConnection = koinInject()
    val downloadAction = rememberMediaDownloadAction(song, onDismiss, onDownload)
    val speedDialToggle = rememberSpeedDialToggle(song)
    val addToPlaylist = LocalPlaylistAdder.current
    val listenTogetherManager = LocalListenTogetherManager.current
    val listenTogetherRole by listenTogetherManager?.role?.collectAsState()
        ?: remember { mutableStateOf(ListenTogetherRoomRole.NONE) }
    val isInListenTogetherRoom by listenTogetherManager?.isInRoom?.collectAsState()
        ?: remember { mutableStateOf(false) }
    val isGuest = isInListenTogetherRoom && listenTogetherRole == ListenTogetherRoomRole.GUEST
    var showEditDialog by remember { mutableStateOf(false) }
    var showDetails by remember(song.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val menuSheetState = rememberModalSheetState(confirmValueChange = { it != SheetValue.Hidden || !downloadAction.isConfirming() })
    val isTv = LocalIsTv.current
    val isMouseInput = LocalContextMenuAnchor.current.isMouseInput
    val showSongDetails: () -> Unit = {
        if (onShowInfo != null) {
            onShowInfo()
            onDismiss()
        } else {
            scope.launch {
                if (isTv || isMouseInput || menuSheetState.hide()) showDetails = true
            }
        }
    }

    val model =
        songMediaMenuModel(
            song = song,
            deleteUploadAction = rememberDeleteUploadAction(song, database, onDismiss),
            onDismiss = { if (!downloadAction.isConfirming()) onDismiss() },
            isLiked = isLiked,
            isDisliked = SongLikeState.isDislikedAsState(song.id),
            isGuest = isGuest,
            isPinned = speedDialToggle.isPinned,
            downloadState =
                if (downloadAction.isDownloaded) {
                    MediaDownloadState.DOWNLOADED
                } else {
                    MediaDownloadState.NOT_DOWNLOADED
                },
            onPlay = onPlay,
            onLike = onLike,
            onDislike = {
                playerConnection.toggleDislike(song)
                val isDisliked = SongLikeState.isDisliked(song.id)
                Toast
                    .makeText(
                        context,
                        if (isDisliked) dislikedText else removedDislikeText,
                        Toast.LENGTH_SHORT,
                    ).show()
            },
            onStartRadio = onStartRadio?.takeUnless { song.isPodcast || song.isLocal || song.id.startsWith("local_") },
            onAddToPlaylist = {
                if (onAddToPlaylist != null) {
                    onAddToPlaylist()
                } else {
                    addToPlaylist(listOf(song))
                    onDismiss()
                }
            },
            onShare =
                onShare ?: {
                    context.shareText(ShareUrls.song(song.id), shareSongText)
                },
            onAltShare =
                onAltShare ?: {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("AuraWave", ShareUrls.song(song.id)))
                    Unit
                },
            onSuggestToHost = {
                AndroidListenTogetherManager.suggestTrack(song)
                Toast.makeText(context, suggestedToHostText, Toast.LENGTH_SHORT).show()
            },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onTogglePin = speedDialToggle.toggle,
            pinMoves = speedDialToggle.moves,
            onDownload = downloadAction.invoke,
            onBlockArtist =
                song.artists.firstOrNull { it.id != null }?.let { artist ->
                    {
                        BlockedContent.blockArtist(artist)
                        Toast
                            .makeText(
                                context,
                                blockedArtistText,
                                Toast.LENGTH_SHORT,
                            ).show()
                    }
                },
            onHideFromLibrary = onHideFromLibrary,
            onRemove = onRemove,
            removeLabel = removeLabel,
            onShowDetails = showSongDetails,
            onEdit = if (showEditAction) ({ showEditDialog = true }) else null,
            onGoToArtist = onGoToArtist,
            onGoToAlbum = onGoToAlbum,
            entryActions = entryActions,
            additionalActions =
                listOfNotNull(
                    onRefetch?.let {
                        PlayerMenuAction(
                            AuraWaveIcons.Outlined.Refresh,
                            stringResource(Res.string.refetch),
                            stringResource(Res.string.refetch_desc),
                        ) {
                            it()
                            onDismiss()
                        }
                    },
                ) + additionalActions,
        )
    if (showDetails) {
        SongDetailsSheet(song = song, onDismiss = onDismiss)
    } else if (showEditDialog) {
        SongMetadataEditorDialog(
            song = song,
            database = database,
            onEdited = { Toast.makeText(context, getString(Res.string.song_updated), Toast.LENGTH_SHORT).show() },
            onSaved = {
                showEditDialog = false
                onDismiss()
            },
            onDismiss = { showEditDialog = false },
        )
    }
    if (!showEditDialog) {
        MediaMenuBottomSheet(
            model = model,
            expanded = !showDetails,
            onDismissRequest = onDismiss,
            sheetState = menuSheetState,
            canDismiss = { !downloadAction.isConfirming() },
        ) {
            MediaMenuSheetContent(model)
        }
    }
}
