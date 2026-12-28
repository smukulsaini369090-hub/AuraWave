/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.audio_mode_auto_cd
import com.aurawave.shared.generated.resources.audio_mode_auto_short
import com.aurawave.shared.generated.resources.audio_mode_direct_cd
import com.aurawave.shared.generated.resources.pure_direct_short
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.theme.ComponentShapes
import com.aurawave.shared.youtube.playback.PlaybackResource
import org.jetbrains.compose.resources.stringResource

/**
 * Minimal, distraction-free Now Playing audio mode badge.
 * Adapts strictly to PlayerScreen's contrast-checked `contentColor` across Light, Dark,
 * Pure Black, and album-art / gradient / liquid backdrops.
 */
@Composable
fun PlayerAudioTelemetryRow(
    @Suppress("UNUSED_PARAMETER") resource: PlaybackResource?,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val autopilotState by AudiophileAutopilot.state.collectAsState()
    val isPureDirect = !autopilotState.autopilotEnabled && autopilotState.decision.pureDirect
    val haptics = rememberAuraWaveHaptics()

    val label =
        if (isPureDirect) {
            stringResource(Res.string.pure_direct_short)
        } else {
            stringResource(Res.string.audio_mode_auto_short)
        }
    val accessibilityLabel =
        if (isPureDirect) {
            stringResource(Res.string.audio_mode_direct_cd)
        } else {
            stringResource(Res.string.audio_mode_auto_cd)
        }

    val containerColor by animateColorAsState(
        targetValue =
            if (isPureDirect) {
                contentColor.copy(alpha = 0.08f)
            } else {
                contentColor.copy(alpha = 0.18f)
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeContainer",
    )
    val badgeContentColor by animateColorAsState(
        targetValue =
            if (isPureDirect) {
                contentColor.copy(alpha = 0.84f)
            } else {
                contentColor
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeContent",
    )
    val borderColor by animateColorAsState(
        targetValue =
            if (isPureDirect) {
                contentColor.copy(alpha = 0.30f)
            } else {
                contentColor.copy(alpha = 0.24f)
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeBorder",
    )

    Surface(
        onClick = {
            haptics.perform(if (isPureDirect) HapticEvent.TOGGLE_ON else HapticEvent.TOGGLE_OFF)
            if (isPureDirect) {
                AudiophileAutopilot.enableAuto()
            } else {
                AudiophileAutopilot.setPureDirect(true)
            }
        },
        color = containerColor,
        contentColor = badgeContentColor,
        border = BorderStroke(0.5.dp, borderColor),
        shape = ComponentShapes.SmallThumbnailShape,
        modifier =
            modifier
                .heightIn(min = 24.dp)
                .semantics { contentDescription = accessibilityLabel },
    ) {
        AnimatedContent(
            targetState = isPureDirect,
            label = "audioModeBadgeContent",
        ) { direct ->
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (direct) AuraWaveIcons.Outlined.Tune else AuraWaveIcons.Filled.Star,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
