package com.aurawave.shared.ui.menu

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.db.deleteUploadedSong
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.action_cannot_be_undone
import com.aurawave.shared.generated.resources.cancel
import com.aurawave.shared.generated.resources.delete
import com.aurawave.shared.generated.resources.delete_failed
import com.aurawave.shared.generated.resources.delete_upload
import com.aurawave.shared.generated.resources.delete_upload_question
import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.isUploadedType
import com.aurawave.shared.state.GlobalYouTubeRepository
import com.aurawave.shared.ui.components.AlertDialog
import com.aurawave.shared.ui.components.PlayerMenuAction
import com.aurawave.shared.ui.icons.AuraWaveIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberDeleteUploadAction(
    song: SongItem,
    database: MusicDatabase,
    onDismiss: () -> Unit,
): PlayerMenuAction? {
    val stored by remember(database, song.id) { database.dao().song(song.id) }.collectAsState(null)
    val repository = GlobalYouTubeRepository.instance
    if (song.isLocal || stored?.song?.isLocal == true ||
        (
            !song.isUploaded && song.uploadEntityId == null && !isUploadedType(song.musicVideoType) &&
                stored?.song?.isUploaded != true && stored?.song?.uploadEntityId == null
        ) || !repository.canManagePlaylists()
    ) {
        return null
    }
    val scope = rememberCoroutineScope()
    var confirming by remember(song.id) { mutableStateOf(false) }
    var deleting by remember(song.id) { mutableStateOf(false) }
    var failed by remember(song.id) { mutableStateOf(false) }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirming = false },
            title = { Text(stringResource(Res.string.delete_upload_question)) },
            text = { Text(stringResource(if (failed) Res.string.delete_failed else Res.string.action_cannot_be_undone)) },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    shapes = ButtonDefaults.shapes(),
                    onClick = {
                        deleting = true
                        scope.launch {
                            try {
                                if (database.deleteUploadedSong(song, repository)) {
                                    confirming = false
                                    onDismiss()
                                } else {
                                    failed = true
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                deleting = false
                            }
                        }
                    },
                ) { Text(stringResource(Res.string.delete)) }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { confirming = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
    return PlayerMenuAction(AuraWaveIcons.Outlined.Delete, stringResource(Res.string.delete_upload)) {
        failed = false
        confirming = true
    }
}
