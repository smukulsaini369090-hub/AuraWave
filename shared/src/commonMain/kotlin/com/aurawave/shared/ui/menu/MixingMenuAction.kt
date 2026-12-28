package com.aurawave.shared.ui.menu

import androidx.compose.runtime.Composable
import com.aurawave.shared.playback.automix.Automix
import com.aurawave.shared.settings.MixedPlaylists
import com.aurawave.shared.ui.components.PlayerMenuAction
import com.aurawave.shared.ui.components.mixingTitle
import com.aurawave.shared.ui.icons.AuraWaveIcons

/** The playlist menu's "Mix" switch, empty where transitions cannot run; it stays open on click so the switch animates. */
@Composable
fun mixingMenuActions(playlistId: String): List<PlayerMenuAction> {
    if (!Automix.isSupported) return emptyList()
    val mixed = MixedPlaylists.isMixed(playlistId)
    return listOf(
        PlayerMenuAction(
            icon = AuraWaveIcons.Outlined.Tune,
            title = mixingTitle(),
            selected = mixed,
            onClick = { MixedPlaylists.setMixed(playlistId, !mixed) },
        ),
    )
}
