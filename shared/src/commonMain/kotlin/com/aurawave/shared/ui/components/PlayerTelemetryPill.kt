/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.shared.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.ActiveAudioRoute
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.audio.CrystalIntensity
import com.aurawave.shared.audio.DEVICE_CLASS_CAR
import com.aurawave.shared.audio.DEVICE_CLASS_EARBUDS
import com.aurawave.shared.audio.DEVICE_CLASS_OVER_EAR
import com.aurawave.shared.audio.DEVICE_CLASS_PHONE_SPEAKER
import com.aurawave.shared.audio.DEVICE_CLASS_SOUNDBAR
import com.aurawave.shared.audio.DEVICE_CLASS_WIRED_DAC
import com.aurawave.shared.audio.toSoundBrainDeviceClassId
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.audio_mode_auto
import com.aurawave.shared.generated.resources.audio_mode_auto_short
import com.aurawave.shared.generated.resources.audio_mode_auto_status_caption
import com.aurawave.shared.generated.resources.audio_mode_crystal
import com.aurawave.shared.generated.resources.audio_mode_desc_auto
import com.aurawave.shared.generated.resources.audio_mode_desc_bass
import com.aurawave.shared.generated.resources.audio_mode_desc_crystal
import com.aurawave.shared.generated.resources.audio_mode_desc_direct
import com.aurawave.shared.generated.resources.audio_mode_desc_flat
import com.aurawave.shared.generated.resources.audio_mode_desc_hall
import com.aurawave.shared.generated.resources.audio_mode_desc_vocal
import com.aurawave.shared.generated.resources.audio_mode_device_bluetooth
import com.aurawave.shared.generated.resources.audio_mode_device_car
import com.aurawave.shared.generated.resources.audio_mode_device_earbuds
import com.aurawave.shared.generated.resources.audio_mode_device_headphones
import com.aurawave.shared.generated.resources.audio_mode_device_soundbar
import com.aurawave.shared.generated.resources.audio_mode_device_speaker
import com.aurawave.shared.generated.resources.audio_mode_device_wired
import com.aurawave.shared.generated.resources.audio_mode_sheet_subtitle
import com.aurawave.shared.generated.resources.audio_mode_short_bass
import com.aurawave.shared.generated.resources.audio_mode_short_flat
import com.aurawave.shared.generated.resources.audio_mode_short_hall
import com.aurawave.shared.generated.resources.audio_mode_short_vocal
import com.aurawave.shared.generated.resources.audio_mode_tap_cd
import com.aurawave.shared.generated.resources.audio_mode_title
import com.aurawave.shared.generated.resources.close
import com.aurawave.shared.generated.resources.crystal_clarity_short
import com.aurawave.shared.generated.resources.crystal_strength_extreme
import com.aurawave.shared.generated.resources.crystal_strength_light
import com.aurawave.shared.generated.resources.crystal_strength_studio
import com.aurawave.shared.generated.resources.crystal_strength_title
import com.aurawave.shared.generated.resources.pure_direct_short
import com.aurawave.shared.generated.resources.ultra_profile_bass
import com.aurawave.shared.generated.resources.ultra_profile_clarity
import com.aurawave.shared.generated.resources.ultra_profile_concert_hall
import com.aurawave.shared.generated.resources.ultra_profile_flat
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.settings.settingsRowContainerColor
import com.aurawave.shared.ui.theme.ComponentShapes
import com.aurawave.shared.ui.theme.morphSafe
import com.aurawave.shared.youtube.playback.PlaybackResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Minimal, distraction-free Now Playing audio mode badge.
 * Shows the active mode in one compact word (`Auto` by default) and opens a clean
 * grouped mode sheet on tap so Crystal Clarity, Pure Direct, Concert Hall, Vocal, Bass,
 * and Flat remain 1 tap away with zero player clutter.
 */
@Composable
fun PlayerAudioTelemetryRow(
    @Suppress("UNUSED_PARAMETER") resource: PlaybackResource?,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val autopilotState by AudiophileAutopilot.state.collectAsState()
    val activeMode = AudiophileAutopilot.currentAudioMode(autopilotState)
    val haptics = rememberAuraWaveHaptics()
    var showModeSheet by remember { mutableStateOf(false) }

    val label = stringResource(activeMode.shortLabelRes())
    val accessibilityLabel = stringResource(Res.string.audio_mode_tap_cd, label)
    val isBypass = activeMode == AudioModeSelection.PURE_DIRECT || activeMode == AudioModeSelection.FLAT

    val containerColor by animateColorAsState(
        targetValue =
            if (isBypass) {
                contentColor.copy(alpha = 0.08f)
            } else {
                contentColor.copy(alpha = 0.18f)
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeContainer",
    )
    val badgeContentColor by animateColorAsState(
        targetValue =
            if (isBypass) {
                contentColor.copy(alpha = 0.84f)
            } else {
                contentColor
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeContent",
    )
    val borderColor by animateColorAsState(
        targetValue =
            if (isBypass) {
                contentColor.copy(alpha = 0.30f)
            } else {
                contentColor.copy(alpha = 0.24f)
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeBorder",
    )

    Surface(
        onClick = {
            haptics.perform(HapticEvent.PRESS)
            showModeSheet = true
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
            targetState = activeMode,
            label = "audioModeBadgeContent",
        ) { mode ->
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = mode.icon(),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = stringResource(mode.shortLabelRes()),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    if (showModeSheet) {
        AudioModePickerSheet(
            activeMode = activeMode,
            crystalIntensity = autopilotState.crystalIntensity,
            activeRoute = autopilotState.activeRoute,
            onDismiss = { showModeSheet = false },
        )
    }
}

@Composable
fun AudioModePickerSheet(
    activeMode: AudioModeSelection,
    crystalIntensity: CrystalIntensity,
    onDismiss: () -> Unit,
    activeRoute: ActiveAudioRoute = ActiveAudioRoute(),
) {
    val haptics = rememberAuraWaveHaptics()
    val sheetState = rememberModalSheetState()
    val modes = AudioModeSelection.entries
    val sheetSubtitle =
        if (activeMode == AudioModeSelection.AUTO) {
            val deviceLabel = stringResource(activeRoute.toSoundBrainDeviceClassId().autoDeviceLabelRes())
            stringResource(Res.string.audio_mode_auto_status_caption, deviceLabel)
        } else {
            stringResource(Res.string.audio_mode_sheet_subtitle)
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.audio_mode_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = sheetSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(Res.string.close))
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                modes.forEachIndexed { index, mode ->
                    val selected = mode == activeMode
                    AudioModeSheetRow(
                        title = stringResource(mode.fullLabelRes()),
                        subtitle = stringResource(mode.descRes()),
                        icon = mode.icon(),
                        selected = selected,
                        shape = audioModeRowShape(index, modes.size),
                        onClick = {
                            haptics.perform(HapticEvent.TOGGLE_ON)
                            AudiophileAutopilot.selectAudioMode(mode)
                        },
                    )
                    if (mode == AudioModeSelection.CRYSTAL) {
                        AnimatedVisibility(visible = selected) {
                            CrystalStrengthRow(
                                selected = crystalIntensity,
                                onSelect = { intensity ->
                                    haptics.perform(HapticEvent.SEGMENT_TICK)
                                    AudiophileAutopilot.setCrystalIntensity(intensity, enableIfDisabled = true)
                                },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun AudioModeSheetRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.settingsRowContainerColor()
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeRowBg",
    )
    val contentColor by animateColorAsState(
        targetValue =
            if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "audioModeRowFg",
    )

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = if (selected) 0.85f else 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Icon(
                    imageVector = AuraWaveIcons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CrystalStrengthRow(
    selected: CrystalIntensity,
    onSelect: (CrystalIntensity) -> Unit,
) {
    val entries = CrystalIntensity.entries
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(Res.string.crystal_strength_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            entries.forEach { level ->
                val isCurrent = level == selected
                Surface(
                    onClick = { onSelect(level) },
                    shape = ComponentShapes.ThumbnailShape,
                    color =
                        if (isCurrent) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.settingsRowContainerColor()
                        },
                    contentColor =
                        if (isCurrent) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    modifier = Modifier.weight(1f).heightIn(min = 38.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text =
                                stringResource(
                                    when (level) {
                                        CrystalIntensity.LIGHT -> Res.string.crystal_strength_light
                                        CrystalIntensity.STUDIO -> Res.string.crystal_strength_studio
                                        CrystalIntensity.EXTREME -> Res.string.crystal_strength_extreme
                                    },
                                ),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private fun audioModeRowShape(
    index: Int,
    count: Int,
): Shape =
    when {
        count <= 1 -> ComponentShapes.MenuGroupShape
        index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 5.dp, bottomEnd = 5.dp).morphSafe()
        index == count - 1 -> RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 20.dp, bottomEnd = 20.dp).morphSafe()
        else -> RoundedCornerShape(5.dp).morphSafe()
    }

private fun AudioModeSelection.shortLabelRes(): StringResource =
    when (this) {
        AudioModeSelection.AUTO -> Res.string.audio_mode_auto_short
        AudioModeSelection.CRYSTAL -> Res.string.crystal_clarity_short
        AudioModeSelection.PURE_DIRECT -> Res.string.pure_direct_short
        AudioModeSelection.CONCERT_HALL -> Res.string.audio_mode_short_hall
        AudioModeSelection.VOCAL -> Res.string.audio_mode_short_vocal
        AudioModeSelection.BASS -> Res.string.audio_mode_short_bass
        AudioModeSelection.FLAT -> Res.string.audio_mode_short_flat
    }

private fun AudioModeSelection.fullLabelRes(): StringResource =
    when (this) {
        AudioModeSelection.AUTO -> Res.string.audio_mode_auto
        AudioModeSelection.CRYSTAL -> Res.string.audio_mode_crystal
        AudioModeSelection.PURE_DIRECT -> Res.string.pure_direct_short
        AudioModeSelection.CONCERT_HALL -> Res.string.ultra_profile_concert_hall
        AudioModeSelection.VOCAL -> Res.string.ultra_profile_clarity
        AudioModeSelection.BASS -> Res.string.ultra_profile_bass
        AudioModeSelection.FLAT -> Res.string.ultra_profile_flat
    }

private fun AudioModeSelection.descRes(): StringResource =
    when (this) {
        AudioModeSelection.AUTO -> Res.string.audio_mode_desc_auto
        AudioModeSelection.CRYSTAL -> Res.string.audio_mode_desc_crystal
        AudioModeSelection.PURE_DIRECT -> Res.string.audio_mode_desc_direct
        AudioModeSelection.CONCERT_HALL -> Res.string.audio_mode_desc_hall
        AudioModeSelection.VOCAL -> Res.string.audio_mode_desc_vocal
        AudioModeSelection.BASS -> Res.string.audio_mode_desc_bass
        AudioModeSelection.FLAT -> Res.string.audio_mode_desc_flat
    }

private fun Int.autoDeviceLabelRes(): StringResource =
    when (this) {
        DEVICE_CLASS_SOUNDBAR -> Res.string.audio_mode_device_soundbar
        DEVICE_CLASS_EARBUDS -> Res.string.audio_mode_device_earbuds
        DEVICE_CLASS_OVER_EAR -> Res.string.audio_mode_device_headphones
        DEVICE_CLASS_CAR -> Res.string.audio_mode_device_car
        DEVICE_CLASS_WIRED_DAC -> Res.string.audio_mode_device_wired
        DEVICE_CLASS_PHONE_SPEAKER -> Res.string.audio_mode_device_speaker
        else -> Res.string.audio_mode_device_bluetooth
    }

private fun AudioModeSelection.icon(): ImageVector =
    when (this) {
        AudioModeSelection.AUTO -> AuraWaveIcons.Filled.Star
        AudioModeSelection.CRYSTAL -> AuraWaveIcons.Outlined.Equalizer
        AudioModeSelection.PURE_DIRECT -> AuraWaveIcons.Outlined.Tune
        AudioModeSelection.CONCERT_HALL -> AuraWaveIcons.Filled.MusicNote
        AudioModeSelection.VOCAL -> AuraWaveIcons.Outlined.MusicNote
        AudioModeSelection.BASS -> AuraWaveIcons.Outlined.Equalizer
        AudioModeSelection.FLAT -> AuraWaveIcons.Outlined.Tune
    }
