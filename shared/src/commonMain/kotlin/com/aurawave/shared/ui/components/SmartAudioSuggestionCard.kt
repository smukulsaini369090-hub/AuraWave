/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.shared.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.AdvisorDeviceProfile
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.ListeningTaste
import com.aurawave.shared.audio.SmartAudioAdvisor
import com.aurawave.shared.audio.SmartAudioNotice
import com.aurawave.shared.audio.SmartAudioSuggestion
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.audio_mode_auto
import com.aurawave.shared.generated.resources.audio_mode_crystal
import com.aurawave.shared.generated.resources.pure_direct_short
import com.aurawave.shared.generated.resources.smart_audio_active_banner
import com.aurawave.shared.generated.resources.smart_audio_benefit_auto_safe
import com.aurawave.shared.generated.resources.smart_audio_benefit_auto_smart
import com.aurawave.shared.generated.resources.smart_audio_benefit_bass_headroom
import com.aurawave.shared.generated.resources.smart_audio_benefit_bass_tight
import com.aurawave.shared.generated.resources.smart_audio_benefit_car_road
import com.aurawave.shared.generated.resources.smart_audio_benefit_crystal_balance
import com.aurawave.shared.generated.resources.smart_audio_benefit_crystal_crisp
import com.aurawave.shared.generated.resources.smart_audio_benefit_direct_headroom
import com.aurawave.shared.generated.resources.smart_audio_benefit_direct_pure
import com.aurawave.shared.generated.resources.smart_audio_benefit_night_gentle
import com.aurawave.shared.generated.resources.smart_audio_benefit_night_smooth
import com.aurawave.shared.generated.resources.smart_audio_benefit_speaker_body
import com.aurawave.shared.generated.resources.smart_audio_benefit_stage_air
import com.aurawave.shared.generated.resources.smart_audio_benefit_stage_wide
import com.aurawave.shared.generated.resources.smart_audio_benefit_vocal_clear
import com.aurawave.shared.generated.resources.smart_audio_benefit_vocal_detail
import com.aurawave.shared.generated.resources.smart_audio_dont_ask_device
import com.aurawave.shared.generated.resources.smart_audio_explore_modes
import com.aurawave.shared.generated.resources.smart_audio_not_now
import com.aurawave.shared.generated.resources.smart_audio_subtitle_format
import com.aurawave.shared.generated.resources.smart_audio_taste_balanced
import com.aurawave.shared.generated.resources.smart_audio_taste_bass
import com.aurawave.shared.generated.resources.smart_audio_taste_live
import com.aurawave.shared.generated.resources.smart_audio_taste_night
import com.aurawave.shared.generated.resources.smart_audio_taste_vocal
import com.aurawave.shared.generated.resources.smart_audio_turn_on
import com.aurawave.shared.generated.resources.ultra_profile_bass
import com.aurawave.shared.generated.resources.ultra_profile_clarity
import com.aurawave.shared.generated.resources.ultra_profile_concert_hall
import com.aurawave.shared.generated.resources.ultra_profile_flat
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.theme.ComponentShapes
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Clean, non-intrusive floating M3 Expressive suggestion card shown once per unconfigured device
 * after a passive listening window. Zero technical jargon.
 */
@Composable
fun SmartAudioSuggestionOverlay(
    suggestion: SmartAudioSuggestion?,
    notice: SmartAudioNotice?,
    onTurnOn: (SmartAudioSuggestion) -> Unit,
    onExploreModes: () -> Unit,
    onDismiss: (SmartAudioSuggestion, Boolean) -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAuraWaveHaptics()

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(3_200L)
            onDismissNotice()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(
            visible = notice != null && suggestion == null,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) + slideInVertically { it / 2 },
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + slideOutVertically { it / 2 },
        ) {
            notice?.let { active ->
                Surface(
                    shape = ComponentShapes.MenuGroupShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    tonalElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = AuraWaveIcons.Outlined.Equalizer,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text =
                                stringResource(
                                    Res.string.smart_audio_active_banner,
                                    active.deviceLabel,
                                    stringResource(active.mode.displayLabelRes()),
                                ),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = suggestion != null,
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) + slideInVertically { it / 3 },
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + slideOutVertically { it / 3 },
        ) {
            suggestion?.let { item ->
                val modeName = stringResource(item.recommendedMode.displayLabelRes())
                val tasteName = stringResource(item.taste.labelRes())
                val benefits = benefitsFor(item.deviceProfile, item.recommendedMode, item.taste)

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ComponentShapes.CardShape,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = ComponentShapes.MenuItemShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Icon(
                                    imageVector = AuraWaveIcons.Outlined.Equalizer,
                                    contentDescription = null,
                                    modifier = Modifier.padding(8.dp).size(20.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(Res.string.smart_audio_subtitle_format, item.deviceLabel, tasteName),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Turn on $modeName for this output?",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            benefits.forEach { res ->
                                Text(
                                    text = "• ${stringResource(res)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    haptics.perform(HapticEvent.CONFIRM)
                                    onTurnOn(item)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = stringResource(Res.string.smart_audio_turn_on),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    haptics.perform(HapticEvent.PRESS)
                                    onExploreModes()
                                },
                            ) {
                                Text(
                                    text = stringResource(Res.string.smart_audio_explore_modes),
                                    maxLines = 1,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.dismissalCount >= SmartAudioAdvisor.DISMISSALS_BEFORE_MUTE_OPTION) {
                                TextButton(
                                    onClick = {
                                        haptics.perform(HapticEvent.PRESS)
                                        onDismiss(item, true)
                                    },
                                ) {
                                    Text(stringResource(Res.string.smart_audio_dont_ask_device))
                                }
                                Spacer(Modifier.size(4.dp))
                            }
                            TextButton(
                                onClick = {
                                    haptics.perform(HapticEvent.PRESS)
                                    onDismiss(item, false)
                                },
                            ) {
                                Text(stringResource(Res.string.smart_audio_not_now))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun AudioModeSelection.displayLabelRes(): StringResource =
    when (this) {
        AudioModeSelection.AUTO -> Res.string.audio_mode_auto
        AudioModeSelection.CRYSTAL -> Res.string.audio_mode_crystal
        AudioModeSelection.PURE_DIRECT -> Res.string.pure_direct_short
        AudioModeSelection.CONCERT_HALL -> Res.string.ultra_profile_concert_hall
        AudioModeSelection.VOCAL -> Res.string.ultra_profile_clarity
        AudioModeSelection.BASS -> Res.string.ultra_profile_bass
        AudioModeSelection.FLAT -> Res.string.ultra_profile_flat
    }

private fun ListeningTaste.labelRes(): StringResource =
    when (this) {
        ListeningTaste.BASS_DRIVEN -> Res.string.smart_audio_taste_bass
        ListeningTaste.VOCAL_ACOUSTIC -> Res.string.smart_audio_taste_vocal
        ListeningTaste.LIVE_WIDE_STAGE -> Res.string.smart_audio_taste_live
        ListeningTaste.NIGHT_LISTENING -> Res.string.smart_audio_taste_night
        ListeningTaste.BALANCED -> Res.string.smart_audio_taste_balanced
    }

private fun benefitsFor(
    deviceProfile: AdvisorDeviceProfile,
    mode: AudioModeSelection,
    taste: ListeningTaste,
): List<StringResource> {
    val primary =
        when (mode) {
            AudioModeSelection.BASS ->
                listOf(Res.string.smart_audio_benefit_bass_tight, Res.string.smart_audio_benefit_bass_headroom)
            AudioModeSelection.VOCAL ->
                listOf(Res.string.smart_audio_benefit_vocal_clear, Res.string.smart_audio_benefit_vocal_detail)
            AudioModeSelection.CONCERT_HALL ->
                listOf(Res.string.smart_audio_benefit_stage_wide, Res.string.smart_audio_benefit_stage_air)
            AudioModeSelection.PURE_DIRECT ->
                listOf(Res.string.smart_audio_benefit_direct_pure, Res.string.smart_audio_benefit_direct_headroom)
            AudioModeSelection.CRYSTAL ->
                listOf(Res.string.smart_audio_benefit_crystal_crisp, Res.string.smart_audio_benefit_crystal_balance)
            AudioModeSelection.AUTO,
            AudioModeSelection.FLAT,
            ->
                if (taste == ListeningTaste.NIGHT_LISTENING) {
                    listOf(Res.string.smart_audio_benefit_night_gentle, Res.string.smart_audio_benefit_night_smooth)
                } else {
                    listOf(Res.string.smart_audio_benefit_auto_smart, Res.string.smart_audio_benefit_auto_safe)
                }
        }
    val extra =
        when (deviceProfile) {
            AdvisorDeviceProfile.CAR_AUDIO -> Res.string.smart_audio_benefit_car_road
            AdvisorDeviceProfile.PHONE_SPEAKER -> Res.string.smart_audio_benefit_speaker_body
            else -> null
        }
    return if (extra != null) primary + extra else primary
}
