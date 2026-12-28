/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.shared.audio.AudiophileAutopilot
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.audio_mode_auto_cd
import com.metrolist.shared.generated.resources.audio_mode_auto_short
import com.metrolist.shared.generated.resources.audio_mode_direct_cd
import com.metrolist.shared.generated.resources.pure_direct_short
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.youtube.playback.PlaybackResource
import org.jetbrains.compose.resources.stringResource

/**
 * Minimal, distraction-free Now Playing audio mode badge.
 * Displays strictly `Auto` or `Pure Direct` with zero codec strings, diagnostic menus, or telemetry.
 * One tap switches cleanly between automated Autopilot and uncolored Pure Direct bypass.
 */
@Composable
fun PlayerAudioTelemetryRow(
    @Suppress("UNUSED_PARAMETER") resource: PlaybackResource?,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val autopilotState by AudiophileAutopilot.state.collectAsState()
    val isPureDirect = !autopilotState.autopilotEnabled && autopilotState.decision.pureDirect
    val haptic = LocalHapticFeedback.current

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

    Surface(
        color =
            if (isPureDirect) {
                contentColor.copy(alpha = 0.08f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            },
        contentColor =
            if (isPureDirect) {
                contentColor.copy(alpha = 0.82f)
            } else {
                MaterialTheme.colorScheme.primary
            },
        border =
            if (isPureDirect) {
                BorderStroke(0.5.dp, contentColor.copy(alpha = 0.26f))
            } else {
                null
            },
        shape = RoundedCornerShape(6.dp),
        modifier =
            modifier
                .semantics { contentDescription = accessibilityLabel }
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (isPureDirect) {
                        AudiophileAutopilot.enableAuto()
                    } else {
                        AudiophileAutopilot.setPureDirect(true)
                    }
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isPureDirect) MetrolistIcons.Outlined.Tune else MetrolistIcons.Filled.Star,
                contentDescription = null,
                modifier = Modifier.size(11.dp),
            )
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.1.sp,
                    ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
