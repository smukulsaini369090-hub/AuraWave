@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.cancel
import com.aurawave.shared.generated.resources.collaborate
import com.aurawave.shared.generated.resources.collaboration_channel_required
import com.aurawave.shared.generated.resources.collaboration_create_link
import com.aurawave.shared.generated.resources.collaboration_description
import com.aurawave.shared.generated.resources.collaboration_join
import com.aurawave.shared.generated.resources.collaboration_join_description
import com.aurawave.shared.generated.resources.collaboration_join_failed
import com.aurawave.shared.generated.resources.collaboration_join_not_saved
import com.aurawave.shared.generated.resources.collaboration_join_sign_in
import com.aurawave.shared.generated.resources.collaboration_join_title
import com.aurawave.shared.generated.resources.collaboration_make_unlisted
import com.aurawave.shared.generated.resources.collaboration_owner_only
import com.aurawave.shared.generated.resources.collaboration_people
import com.aurawave.shared.generated.resources.collaboration_private
import com.aurawave.shared.generated.resources.collaboration_stop
import com.aurawave.shared.generated.resources.collaboration_stop_description
import com.aurawave.shared.generated.resources.collaboration_unlisted_without_link
import com.aurawave.shared.generated.resources.copied
import com.aurawave.shared.generated.resources.copy
import com.aurawave.shared.generated.resources.ok
import com.aurawave.shared.generated.resources.playlist_update_failed
import com.aurawave.shared.generated.resources.retry
import com.aurawave.shared.generated.resources.youtube_request_failed
import com.aurawave.shared.model.PlaylistItem
import com.aurawave.shared.playlist.JoinedPlaylistNotSavedException
import com.aurawave.shared.playlist.PlaylistCollaboration
import com.aurawave.shared.playlist.PlaylistCollaborationEditor
import com.aurawave.shared.playlist.PlaylistCollaborationFailure
import com.aurawave.shared.playlist.PlaylistInviteOffer
import com.aurawave.shared.playlist.joinPlaylist
import com.aurawave.shared.playlist.loadInvitedPlaylist
import com.aurawave.shared.state.GlobalYouTubeRepository
import com.aurawave.shared.ui.tv.PointerSelectionContainer
import com.aurawave.shared.ui.utils.setText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Mount once at the root of each app, because menus and links open these dialogs from anywhere. */
@Composable
fun PlaylistCollaborationDialogs(database: MusicDatabase) {
    PopupContent(PlaylistCollaboration.playlist) { CollaborationDialog(it) }
    // A join that YouTube accepted must still reach Library when another link closes its dialog.
    val joinScope = rememberCoroutineScope()
    PopupContent(PlaylistCollaboration.offer) { JoinPlaylistDialog(it, database, joinScope) }
}

@Composable
private fun CollaborationDialog(playlist: PlaylistItem) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val editor = remember(playlist.id) { PlaylistCollaborationEditor(scope, playlist.id) }
    var copied by remember(editor.link) { mutableStateOf(false) }
    var confirmingStop by remember(playlist.id) { mutableStateOf(false) }
    LaunchedEffect(editor) { editor.load() }
    val sharing = editor.sharing
    val link = editor.link
    val collaborators = sharing?.collaborators
    AlertDialog(
        onDismissRequest = { if (!editor.busy || sharing == null) PlaylistCollaboration.dismissPlaylist() },
        title = { Text(stringResource(if (confirmingStop) Res.string.collaboration_stop else Res.string.collaborate)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (confirmingStop) {
                    Text(stringResource(Res.string.collaboration_stop_description))
                } else if (sharing != null) {
                    Text(
                        stringResource(
                            when {
                                !sharing.isOwner -> Res.string.collaboration_owner_only
                                sharing.isPrivate -> Res.string.collaboration_private
                                else -> Res.string.collaboration_description
                            },
                        ),
                    )
                    if (!collaborators.isNullOrBlank()) Text(stringResource(Res.string.collaboration_people, collaborators))
                    if (link != null) PointerSelectionContainer { Text(link, color = MaterialTheme.colorScheme.primary) }
                }
                if (editor.busy) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                editor.failure?.let { failure ->
                    Text(
                        stringResource(
                            when (failure) {
                                PlaylistCollaborationFailure.CHANNEL_REQUIRED -> Res.string.collaboration_channel_required
                                PlaylistCollaborationFailure.LOAD -> Res.string.youtube_request_failed
                                PlaylistCollaborationFailure.UPDATE -> Res.string.playlist_update_failed
                                PlaylistCollaborationFailure.UNLISTED_WITHOUT_LINK -> Res.string.collaboration_unlisted_without_link
                            },
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (sharing?.isOwner == true && collaborators != null && !confirmingStop) {
                    TextButton(
                        onClick = { confirmingStop = true },
                        enabled = !editor.busy,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.collaboration_stop), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            val (label, action) =
                when {
                    confirmingStop -> {
                        Res.string.collaboration_stop to {
                            confirmingStop = false
                            editor.stop()
                        }
                    }

                    sharing == null -> {
                        Res.string.retry to editor::load
                    }

                    !sharing.isOwner -> {
                        Res.string.ok to PlaylistCollaboration::dismissPlaylist
                    }

                    link != null -> {
                        (if (copied) Res.string.copied else Res.string.copy) to {
                            val _ =
                                scope.launch {
                                    clipboard.setText(link)
                                    copied = true
                                }
                        }
                    }

                    sharing.isPrivate -> {
                        Res.string.collaboration_make_unlisted to editor::createLink
                    }

                    else -> {
                        Res.string.collaboration_create_link to editor::createLink
                    }
                }
            TextButton(onClick = { action() }, enabled = !editor.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(label))
            }
        },
        dismissButton = {
            if (sharing == null || sharing.isOwner) {
                TextButton(
                    onClick = { if (confirmingStop) confirmingStop = false else PlaylistCollaboration.dismissPlaylist() },
                    enabled = !editor.busy || sharing == null,
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.cancel)) }
            }
        },
    )
}

@Composable
private fun JoinPlaylistDialog(
    offer: PlaylistInviteOffer,
    database: MusicDatabase,
    scope: CoroutineScope,
) {
    val signedIn = GlobalYouTubeRepository.instance.canManagePlaylists()
    var busy by remember(offer) { mutableStateOf(false) }
    var failure by remember(offer) { mutableStateOf<StringResource?>(null) }
    var playlist by remember(offer) { mutableStateOf<PlaylistItem?>(null) }
    var loadAttempt by remember(offer) { mutableStateOf(0) }
    LaunchedEffect(offer, loadAttempt) {
        if (!signedIn) return@LaunchedEffect
        busy = true
        failure = null
        try {
            loadInvitedPlaylist(GlobalYouTubeRepository.instance, offer.invite)
                .onSuccess { playlist = it }
                .onFailure { failure = Res.string.youtube_request_failed }
        } finally {
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy || playlist == null) PlaylistCollaboration.dismissOffer(offer) },
        title = { Text(stringResource(Res.string.collaboration_join_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                playlist?.let { Text(it.title, style = MaterialTheme.typography.titleMedium) }
                Text(stringResource(if (signedIn) Res.string.collaboration_join_description else Res.string.collaboration_join_sign_in))
                if (busy) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!signedIn) {
                        PlaylistCollaboration.dismissOffer(offer)
                    } else if (playlist == null) {
                        loadAttempt++
                    } else if (!busy) {
                        busy = true
                        failure = null
                        scope.launch {
                            try {
                                joinPlaylist(database, GlobalYouTubeRepository.instance, offer.invite)
                                    .onSuccess { PlaylistCollaboration.dismissOffer(offer) }
                                    .onFailure {
                                        failure =
                                            if (it is JoinedPlaylistNotSavedException) {
                                                Res.string.collaboration_join_not_saved
                                            } else {
                                                Res.string.collaboration_join_failed
                                            }
                                    }
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(
                    stringResource(
                        when {
                            !signedIn -> Res.string.ok
                            playlist == null && !busy -> Res.string.retry
                            else -> Res.string.collaboration_join
                        },
                    ),
                )
            }
        },
        dismissButton = {
            if (signedIn) {
                TextButton(
                    onClick = { PlaylistCollaboration.dismissOffer(offer) },
                    enabled = !busy || playlist == null,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.cancel))
                }
            }
        },
    )
}
