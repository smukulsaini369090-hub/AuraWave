package com.aurawave.shared.ui.menu

import androidx.compose.runtime.Composable
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.add_to_playlist
import com.aurawave.shared.generated.resources.adjust_audio_equalizer
import com.aurawave.shared.generated.resources.allow_song_to_be_liked_again
import com.aurawave.shared.generated.resources.block_artist
import com.aurawave.shared.generated.resources.dislike_song
import com.aurawave.shared.generated.resources.dislike_this_song_on_youtube_music
import com.aurawave.shared.generated.resources.equalizer
import com.aurawave.shared.generated.resources.listen_together
import com.aurawave.shared.generated.resources.playback_speed
import com.aurawave.shared.generated.resources.remove_dislike
import com.aurawave.shared.generated.resources.share
import com.aurawave.shared.generated.resources.start_radio
import com.aurawave.shared.generated.resources.suggest_to_host
import com.aurawave.shared.generated.resources.tempo_and_pitch
import com.aurawave.shared.generated.resources.view_album
import com.aurawave.shared.generated.resources.view_podcast
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.ui.LocalIsTv
import com.aurawave.shared.ui.components.PlayerMenuAction
import com.aurawave.shared.ui.icons.AuraWaveIcons
import org.jetbrains.compose.resources.stringResource

@Composable
fun songPrimaryActions(
    onDismiss: () -> Unit,
    isGuest: Boolean = false,
    onStartRadio: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onAltShare: (() -> Unit)? = null,
    playbackEnabled: Boolean = true,
): List<PlayerMenuAction> =
    listOfNotNull(
        onStartRadio?.takeUnless { isGuest }?.let {
            action(AuraWaveIcons.Outlined.Sensors, stringResource(Res.string.start_radio), onDismiss, it).copy(enabled = playbackEnabled)
        },
        onAddToPlaylist?.let {
            PlayerMenuAction(AuraWaveIcons.AutoMirrored.Outlined.PlaylistAdd, stringResource(Res.string.add_to_playlist), onClick = it)
        },
        onShare?.takeUnless { LocalIsTv.current }?.let {
            action(AuraWaveIcons.Outlined.Share, stringResource(Res.string.share), onDismiss, it, onLongClick = onAltShare)
        },
    )

@Composable
fun dislikeMenuAction(
    isDisliked: Boolean,
    onDismiss: () -> Unit,
    onDislike: (() -> Unit)?,
    showDescription: Boolean = false,
): PlayerMenuAction? =
    onDislike?.let {
        action(
            if (isDisliked) AuraWaveIcons.Filled.ThumbDown else AuraWaveIcons.Outlined.ThumbDown,
            stringResource(if (isDisliked) Res.string.remove_dislike else Res.string.dislike_song),
            onDismiss,
            it,
            description =
                if (showDescription) {
                    stringResource(
                        if (isDisliked) Res.string.allow_song_to_be_liked_again else Res.string.dislike_this_song_on_youtube_music,
                    )
                } else {
                    null
                },
        )
    }

@Composable
fun blockArtistMenuAction(
    onDismiss: () -> Unit,
    onBlockArtist: (() -> Unit)?,
    description: String? = null,
): PlayerMenuAction? =
    onBlockArtist?.let {
        action(AuraWaveIcons.Outlined.Block, stringResource(Res.string.block_artist), onDismiss, it, description)
    }

@Composable
fun albumNavigationMenuAction(
    onDismiss: () -> Unit,
    onGoToAlbum: (() -> Unit)?,
    description: String? = null,
    isPodcast: Boolean = false,
): PlayerMenuAction? =
    onGoToAlbum?.let {
        action(
            AuraWaveIcons.Outlined.Album,
            stringResource(if (isPodcast) Res.string.view_podcast else Res.string.view_album),
            onDismiss,
            it,
            description,
        )
    }

@Composable
fun suggestToHostMenuAction(
    onDismiss: () -> Unit,
    onSuggest: () -> Unit,
): PlayerMenuAction =
    action(AuraWaveIcons.AutoMirrored.Outlined.QueueMusic, stringResource(Res.string.suggest_to_host), onDismiss, onSuggest)

@Composable
fun listenTogetherMenuAction(
    onDismiss: () -> Unit,
    onNavigate: (() -> Unit)?,
): PlayerMenuAction? =
    onNavigate?.takeIf { Settings.shared.listenTogetherEnabled }?.let {
        action(AuraWaveIcons.Outlined.Group, stringResource(Res.string.listen_together), onDismiss, it)
    }

@Composable
fun equalizerMenuAction(
    onOpen: () -> Unit,
    showDescription: Boolean = true,
): PlayerMenuAction =
    PlayerMenuAction(
        AuraWaveIcons.Outlined.BarChart,
        stringResource(Res.string.equalizer),
        if (showDescription) stringResource(Res.string.adjust_audio_equalizer) else null,
        onClick = onOpen,
    )

@Composable
fun tempoPitchMenuAction(
    varispeed: Boolean,
    onOpen: () -> Unit,
): PlayerMenuAction =
    PlayerMenuAction(
        AuraWaveIcons.Outlined.Tune,
        stringResource(if (varispeed) Res.string.playback_speed else Res.string.tempo_and_pitch),
        onClick = onOpen,
    )
