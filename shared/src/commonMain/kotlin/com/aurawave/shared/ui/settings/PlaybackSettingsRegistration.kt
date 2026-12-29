/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@file:Suppress("FunctionName", "ktlint:standard:no-wildcard-imports")

package com.aurawave.shared.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.AudioModeSelection
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.audio.AutoEqParametricParser
import com.aurawave.shared.audio.AutoEqParseResult
import com.aurawave.shared.audio.CrystalIntensity
import com.aurawave.shared.audio.DeviceCalibrationStore
import com.aurawave.shared.audio.DeviceSubType
import com.aurawave.shared.audio.SongAcousticProfile
import com.aurawave.shared.audio.parseLosslessMirrorUrls
import com.aurawave.shared.generated.resources.*
import com.aurawave.shared.playback.automix.Automix
import com.aurawave.shared.settings.AudioClarityMode
import com.aurawave.shared.settings.KeepScreenOnMode
import com.aurawave.shared.settings.LoudnessLevel
import com.aurawave.shared.settings.ResumeOnOpenMode
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.settings.StudioDspPreset
import com.aurawave.shared.ui.components.mixingTitle
import com.aurawave.shared.ui.equalizer.LocalAutoEqProfilePicker
import com.aurawave.shared.ui.equalizer.LocalRoomCalibrationHost
import com.aurawave.shared.ui.equalizer.LocalSoundBrainBridgeHost
import com.aurawave.shared.ui.equalizer.RoomCalibrationSheet
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.utils.formatPlaybackPitch
import com.aurawave.shared.utils.formatPlaybackSpeed
import com.aurawave.shared.utils.playbackPitchToSemitones
import com.aurawave.shared.utils.semitonesToPlaybackPitch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun SettingsUiRegistryBuilder.registerPlaybackSettings(host: SharedSettingsHost) {
    val settings = Settings.shared
    var confirmAutomixMobileData by remember { mutableStateOf(false) }

    val audioQualityChoices =
        listOf(
            SettingsChoice("LOW", stringResource(Res.string.audio_quality_low)),
            SettingsChoice("AUTO", stringResource(Res.string.audio_quality_auto)),
            SettingsChoice("HIGH", stringResource(Res.string.audio_quality_high)),
        )
    val autopilotState by AudiophileAutopilot.state.collectAsState()
    val audioModeChoices =
        listOf(
            SettingsChoice(AudioModeSelection.AUTO.name, stringResource(Res.string.audio_mode_auto)),
            SettingsChoice(AudioModeSelection.CRYSTAL.name, stringResource(Res.string.audio_mode_crystal)),
            SettingsChoice(AudioModeSelection.PURE_DIRECT.name, stringResource(Res.string.pure_direct_short)),
            SettingsChoice(AudioModeSelection.CONCERT_HALL.name, stringResource(Res.string.ultra_profile_concert_hall)),
            SettingsChoice(AudioModeSelection.VOCAL.name, stringResource(Res.string.ultra_profile_clarity)),
            SettingsChoice(AudioModeSelection.BASS.name, stringResource(Res.string.ultra_profile_bass)),
            SettingsChoice(AudioModeSelection.FLAT.name, stringResource(Res.string.ultra_profile_flat)),
        )
    val selectedAudioMode = AudiophileAutopilot.currentAudioMode(autopilotState)
    val selectedAudioModeId = selectedAudioMode.name
    val crystalStrengthChoices =
        listOf(
            SettingsChoice(CrystalIntensity.LIGHT.name, stringResource(Res.string.crystal_strength_light)),
            SettingsChoice(CrystalIntensity.STUDIO.name, stringResource(Res.string.crystal_strength_studio)),
            SettingsChoice(CrystalIntensity.EXTREME.name, stringResource(Res.string.crystal_strength_extreme)),
        )
    val audioClarityChoices =
        listOf(
            SettingsChoice(AudioClarityMode.UNBEATABLE.name, stringResource(Res.string.audio_clarity_unbeatable)),
            SettingsChoice(AudioClarityMode.LOSSLESS_CD.name, stringResource(Res.string.audio_clarity_lossless_cd)),
            SettingsChoice(AudioClarityMode.HIGH_EFFICIENCY.name, stringResource(Res.string.audio_clarity_high_efficiency)),
        )
    val studioDspPresetChoices =
        listOf(
            SettingsChoice(StudioDspPreset.REFERENCE_FLAT.name, stringResource(Res.string.studio_dsp_preset_flat)),
            SettingsChoice(StudioDspPreset.STUDIO_VOCAL_CLARITY.name, stringResource(Res.string.studio_dsp_preset_vocal)),
            SettingsChoice(StudioDspPreset.DEEP_SUB_BASS.name, stringResource(Res.string.studio_dsp_preset_bass)),
            SettingsChoice(StudioDspPreset.CONCERT_HALL.name, stringResource(Res.string.studio_dsp_preset_concert_hall)),
            SettingsChoice(StudioDspPreset.CUSTOM.name, stringResource(Res.string.studio_dsp_preset_custom)),
        )
    val invalidMirrorError = stringResource(Res.string.lossless_mirrors_invalid)
    val configuredMirrorsCount = parseLosslessMirrorUrls(settings.losslessMirrorUrlsJson)?.size ?: 0
    val loudnessLevelChoices =
        LoudnessLevel.entries.map { level ->
            SettingsChoice(
                level.name,
                stringResource(
                    when (level) {
                        LoudnessLevel.AGGRESSIVE -> Res.string.loudness_level_aggressive
                        LoudnessLevel.LOUD -> Res.string.loudness_level_loud
                        LoudnessLevel.BALANCED -> Res.string.loudness_level_balanced
                        LoudnessLevel.QUIET -> Res.string.loudness_level_quiet
                    },
                ),
            )
        }
    val outputChoices =
        buildList {
            add(SettingsChoice("", stringResource(Res.string.audio_output_system_default)))
            host.audioOutputDevices.mapTo(this) { SettingsChoice(it.id, it.name) }
            // Playback returns to a disconnected device when it comes back, so keep it as the visible choice.
            if (none { it.id == settings.audioOutputDevice }) {
                val name = settings.audioOutputDeviceName.ifEmpty { settings.audioOutputDevice }
                add(SettingsChoice(settings.audioOutputDevice, stringResource(Res.string.audio_output_disconnected, name)))
            }
        }
    page(
        id = SettingsPageId.PLAYER,
        title = stringResource(Res.string.player_settings_title),
        subtitle = stringResource(Res.string.settings_player_audio_description),
        icon = AuraWaveIcons.Outlined.PlayArrow,
        tone = SettingsTone.ROSE,
    ) {
        group("cast", stringResource(Res.string.settings_cast_title)) {
            switch(
                id = "castEnabled",
                title = stringResource(Res.string.settings_cast_title),
                description = stringResource(Res.string.cast_description),
                checked = settings.castEnabled,
            ) {
                settings.castEnabled = it
            }
            if (host.platform == SettingsPlatform.ANDROID) {
                inlineSlider(
                    id = "castVolumeStep",
                    title = stringResource(Res.string.cast_volume_step),
                    description = stringResource(Res.string.cast_volume_step_description),
                    valueLabel = "${settings.castVolumeStep}${stringResource(Res.string.percent_symbol)}",
                    value = settings.castVolumeStep.toFloat(),
                    defaultValue = settings.defaultValue(settings::castVolumeStep).toFloat(),
                    range = 1f..10f,
                    steps = 8,
                    enabled = settings.castEnabled,
                ) { settings.castVolumeStep = it.roundToInt() }
            }
        }

        group("audio", stringResource(Res.string.general)) {
            if (settings.devtoolsUnlocked) {
                choice(
                    id = "audioClarityMode",
                    title = stringResource(Res.string.audio_clarity_mode),
                    valueLabel = audioClarityChoices.first { it.id == settings.audioClarityMode.name }.label,
                    choices = audioClarityChoices,
                    selectedChoiceId = settings.audioClarityMode.name,
                    description = stringResource(Res.string.audio_clarity_mode_summary),
                ) {
                    settings.audioClarityMode = AudioClarityMode.valueOf(it)
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                text(
                    id = "losslessMirrorUrls",
                    title = stringResource(Res.string.lossless_mirrors_title),
                    description =
                        if (configuredMirrorsCount > 0) {
                            stringResource(Res.string.lossless_mirrors_count, configuredMirrorsCount)
                        } else {
                            stringResource(Res.string.lossless_mirrors_summary)
                        },
                    value = settings.losslessMirrorUrlsJson,
                    placeholder = stringResource(Res.string.lossless_mirrors_hint),
                    multiline = true,
                    textError = { candidate ->
                        if (parseLosslessMirrorUrls(candidate) == null) invalidMirrorError else null
                    },
                ) { updated ->
                    if (parseLosslessMirrorUrls(updated) != null) {
                        settings.losslessMirrorUrlsJson = updated.trim()
                    }
                }
            }
            choice(
                id = "audioQuality",
                title = stringResource(Res.string.audio_quality),
                valueLabel = audioQualityChoices.firstOrNull { it.id == settings.audioQuality }?.label,
                choices = audioQualityChoices,
                selectedChoiceId = settings.audioQuality,
                description = stringResource(Res.string.settings_audio_quality_summary),
            ) {
                settings.audioQuality = it
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
            if (host.platform == SettingsPlatform.DESKTOP) {
                choice(
                    id = "audioOutputDevice",
                    title = stringResource(Res.string.audio_output_device),
                    valueLabel = outputChoices.first { it.id == settings.audioOutputDevice }.label,
                    choices = outputChoices,
                    selectedChoiceId = settings.audioOutputDevice,
                ) { id ->
                    // A disconnected device keeps the name it had when it was chosen.
                    host.audioOutputDevices.find { it.id == id }?.let { settings.audioOutputDeviceName = it.name }
                    settings.audioOutputDevice = id
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
            }
            switch(
                id = "sponsorBlockEnabled",
                title = stringResource(Res.string.sponsorblock_podcasts),
                description = stringResource(Res.string.sponsorblock_podcasts_description),
                checked = settings.sponsorBlockEnabled,
            ) { settings.sponsorBlockEnabled = it }
            switch(
                id = "skipSilence",
                title = stringResource(Res.string.skip_silence),
                description = stringResource(Res.string.skip_silence_desc),
                checked = settings.skipSilence,
            ) {
                settings.skipSilence = it
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
            if (host.platform != SettingsPlatform.IOS) {
                switch(
                    id = "skipSilenceInstant",
                    title = stringResource(Res.string.skip_silence_instant),
                    description =
                        if (settings.skipSilence) {
                            stringResource(Res.string.skip_silence_instant_desc)
                        } else {
                            stringResource(Res.string.settings_requires_enabled, stringResource(Res.string.skip_silence))
                        },
                    checked = settings.skipSilenceInstant,
                    enabled = settings.skipSilence,
                ) {
                    settings.skipSilenceInstant = it
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
            }
            switch(
                id = "keepPausedOnSongChange",
                title = stringResource(Res.string.keep_paused_on_song_change),
                description = stringResource(Res.string.keep_paused_on_song_change_description),
                checked = settings.keepPausedOnSongChange,
            ) { settings.keepPausedOnSongChange = it }
            if (host.platform == SettingsPlatform.ANDROID) {
                switch(
                    id = "playAlongsideOtherApps",
                    title = stringResource(Res.string.play_alongside_other_apps),
                    description = stringResource(Res.string.play_alongside_other_apps_description),
                    checked = settings.playAlongsideOtherApps,
                ) { settings.playAlongsideOtherApps = it }
            }
            switch(
                id = "autoSkipOnError",
                title = stringResource(Res.string.auto_skip_next_on_error),
                description = stringResource(Res.string.auto_skip_next_on_error_desc),
                checked = settings.autoSkipNextOnError,
            ) { settings.autoSkipNextOnError = it }
            inlineSlider(
                id = "seekDuration",
                title = stringResource(Res.string.seek_duration),
                description =
                    stringResource(
                        when (host.platform) {
                            SettingsPlatform.DESKTOP -> Res.string.seek_duration_description
                            SettingsPlatform.ANDROID -> Res.string.seek_duration_description_android
                            SettingsPlatform.IOS -> Res.string.seek_duration_description_skip_controls
                        },
                    ),
                valueLabel = stringResource(Res.string.settings_seconds_value, settings.seekDurationSeconds),
                value = settings.seekDurationSeconds.toFloat(),
                defaultValue = settings.defaultValue(settings::seekDurationSeconds).toFloat(),
                range = 5f..30f,
                steps = 4,
            ) { settings.seekDurationSeconds = it.roundToInt() }
            if (host.platform != SettingsPlatform.DESKTOP) {
                switch(
                    id = "seekExtraSeconds",
                    title = stringResource(Res.string.seek_seconds_addup),
                    description = stringResource(Res.string.seek_seconds_addup_desc),
                    checked = settings.seekExtraSeconds,
                ) { settings.seekExtraSeconds = it }
            }
            switch(
                id = "varispeed",
                title = stringResource(Res.string.varispeed),
                description = stringResource(Res.string.varispeed_description),
                checked = settings.varispeed,
            ) { enabled ->
                settings.varispeed = enabled
                if (enabled) {
                    settings.playbackPitch = settings.playbackSpeed
                    host.onFloatSettingChanged(SettingsChangeEffect.PLAYBACK_PITCH, settings.playbackPitch)
                }
            }
            if (host.platform == SettingsPlatform.ANDROID) {
                switch(
                    id = "audioTrackPlaybackParams",
                    title = stringResource(Res.string.audio_track_playback_params),
                    description = stringResource(Res.string.audio_track_playback_params_description),
                    checked = settings.audioTrackPlaybackParams,
                ) { settings.audioTrackPlaybackParams = it }
            }
            if (host.platform == SettingsPlatform.DESKTOP) {
                val playbackSpeed = host.playbackSpeedOverride ?: settings.playbackSpeed
                inlineSlider(
                    id = "playbackSpeed",
                    title = stringResource(Res.string.playback_speed),
                    description = host.playbackSpeedDescription,
                    valueLabel = stringResource(Res.string.playback_speed_value, formatPlaybackSpeed(playbackSpeed)),
                    value = playbackSpeed.coerceIn(0.5f, 2f),
                    defaultValue = settings.defaultValue(settings::playbackSpeed),
                    range = 0.5f..2f,
                    steps = 29,
                    enabled = host.playbackSpeedEnabled,
                ) { value ->
                    val rounded = (value * 20).roundToInt() / 20f
                    settings.playbackSpeed = rounded
                    host.onFloatSettingChanged(SettingsChangeEffect.PLAYBACK_SPEED, rounded)
                    if (settings.varispeed) {
                        settings.playbackPitch = rounded
                        host.onFloatSettingChanged(SettingsChangeEffect.PLAYBACK_PITCH, rounded)
                    }
                }
                if (!settings.varispeed) {
                    val playbackPitchSemitones = playbackPitchToSemitones(settings.playbackPitch)
                    inlineSlider(
                        id = "playbackPitch",
                        title = stringResource(Res.string.playback_pitch),
                        valueLabel = formatPlaybackPitch(playbackPitchSemitones),
                        value = playbackPitchSemitones,
                        defaultValue = playbackPitchToSemitones(settings.defaultValue(settings::playbackPitch)),
                        range = -12f..12f,
                        steps = 479,
                    ) { value ->
                        val semitones = (value * 20).roundToInt() / 20f
                        settings.playbackPitch = semitonesToPlaybackPitch(semitones)
                        host.onFloatSettingChanged(SettingsChangeEffect.PLAYBACK_PITCH, settings.playbackPitch)
                    }
                }
            }
        }
        group("sound", stringResource(Res.string.settings_sound)) {
            choice(
                id = "ultraSoundMode",
                title = stringResource(Res.string.audio_mode_title),
                valueLabel = audioModeChoices.first { it.id == selectedAudioModeId }.label,
                choices = audioModeChoices,
                selectedChoiceId = selectedAudioModeId,
                description = stringResource(Res.string.audio_mode_summary),
            ) { choiceId ->
                AudiophileAutopilot.selectAudioMode(AudioModeSelection.valueOf(choiceId))
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
            if (selectedAudioMode == AudioModeSelection.CRYSTAL) {
                choice(
                    id = "crystalStrength",
                    title = stringResource(Res.string.crystal_strength_title),
                    valueLabel = crystalStrengthChoices.first { it.id == autopilotState.crystalIntensity.name }.label,
                    choices = crystalStrengthChoices,
                    selectedChoiceId = autopilotState.crystalIntensity.name,
                ) { choiceId ->
                    AudiophileAutopilot.setCrystalIntensity(CrystalIntensity.valueOf(choiceId), enableIfDisabled = true)
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
            }
            custom(
                id = "activeAudioDeviceCard",
                title = stringResource(Res.string.audio_active_device_title),
            ) { _ ->
                ActiveAudioDeviceSettingsCard(activeMode = selectedAudioMode)
            }
            if (host.platform == SettingsPlatform.ANDROID) {
                val soundBrainHost = LocalSoundBrainBridgeHost.current
                val soundBrainConnected = soundBrainHost?.connected?.collectAsState()?.value == true
                switch(
                    id = "routeAudioToSoundBrain",
                    title = stringResource(Res.string.route_audio_to_soundbrain_title),
                    description =
                        stringResource(
                            when {
                                !settings.routeAudioToSoundBrain -> Res.string.route_audio_to_soundbrain_summary
                                soundBrainConnected -> Res.string.route_audio_to_soundbrain_connected
                                else -> Res.string.route_audio_to_soundbrain_waiting
                            },
                        ),
                    checked = settings.routeAudioToSoundBrain,
                ) { enabled ->
                    settings.routeAudioToSoundBrain = enabled
                    soundBrainHost?.onToggleChanged(enabled)
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                if (soundBrainHost != null) {
                    action(
                        id = "openSoundBrain",
                        title = stringResource(Res.string.open_soundbrain_action),
                        description = stringResource(Res.string.open_soundbrain_action_summary),
                        onClick = soundBrainHost::openSoundBrainApp,
                    )
                }
            }
            if (settings.devtoolsUnlocked) {
                switch(
                    id = "pureDirectMode",
                    title = stringResource(Res.string.pure_direct_mode),
                    checked = settings.pureDirectMode,
                    enabled = !settings.audiophileAutopilotEnabled,
                    description = stringResource(Res.string.pure_direct_mode_summary),
                ) {
                    settings.pureDirectMode = it
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                switch(
                    id = "studioDspEnabled",
                    title = stringResource(Res.string.studio_dsp_title),
                    checked = settings.studioDspEnabled,
                    enabled = !settings.audiophileAutopilotEnabled && !settings.pureDirectMode,
                    description = stringResource(Res.string.studio_dsp_summary),
                ) {
                    settings.studioDspEnabled = it
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                choice(
                    id = "studioDspPreset",
                    title = stringResource(Res.string.studio_dsp_preset),
                    valueLabel = studioDspPresetChoices.first { it.id == settings.studioDspPreset.name }.label,
                    choices = studioDspPresetChoices,
                    selectedChoiceId = settings.studioDspPreset.name,
                    enabled = !settings.audiophileAutopilotEnabled && !settings.pureDirectMode && settings.studioDspEnabled,
                ) {
                    settings.studioDspPreset = StudioDspPreset.valueOf(it)
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                switch(
                    "audioNormalization",
                    stringResource(Res.string.audio_normalization),
                    checked = settings.audioNormalization,
                    enabled = !settings.audiophileAutopilotEnabled && !settings.pureDirectMode,
                    description = stringResource(Res.string.settings_normalization_summary),
                ) {
                    settings.audioNormalization = it
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
                choice(
                    id = "loudnessLevel",
                    title = stringResource(Res.string.loudness_level),
                    valueLabel = loudnessLevelChoices.first { it.id == settings.loudnessLevel.name }.label,
                    choices = loudnessLevelChoices,
                    selectedChoiceId = settings.loudnessLevel.name,
                    enabled = settings.audioNormalization,
                    description = stringResource(Res.string.settings_loudness_target_summary),
                ) {
                    settings.loudnessLevel = LoudnessLevel.valueOf(it)
                    host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
                }
            }
            if (SettingsPageId.EQUALIZER in host.availablePages) {
                navigation(
                    "equalizer",
                    stringResource(Res.string.auraeq),
                    SettingsPageId.EQUALIZER,
                    description = stringResource(Res.string.settings_equalizer_overview),
                )
            }
            switch(
                id = "crossfadeEnabled",
                title = stringResource(Res.string.crossfade),
                description = stringResource(Res.string.track_transition_fade_desc),
                checked = settings.crossfadeEnabled,
            ) {
                settings.crossfadeEnabled = it
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
            inlineSlider(
                id = "crossfadeDuration",
                title = stringResource(Res.string.crossfade_duration),
                valueLabel =
                    pluralStringResource(
                        Res.plurals.seconds,
                        settings.crossfadeDuration.roundToInt(),
                        settings.crossfadeDuration.roundToInt(),
                    ),
                value = settings.crossfadeDuration,
                defaultValue = settings.defaultValue(settings::crossfadeDuration),
                range = 1f..15f,
                steps = 13,
                enabled = settings.crossfadeEnabled,
            ) {
                settings.crossfadeDuration = it.roundToInt().toFloat()
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
            switch(
                id = "crossfadeGapless",
                title = stringResource(Res.string.crossfade_gapless),
                description = stringResource(Res.string.crossfade_gapless_desc),
                checked = settings.crossfadeGapless,
                enabled = settings.crossfadeEnabled,
            ) {
                settings.crossfadeGapless = it
                host.onSettingChanged(SettingsChangeEffect.AUDIO, null)
            }
        }
        group("queue", stringResource(Res.string.queue)) {
            switch(
                id = "legacyShuffle",
                title = stringResource(Res.string.legacy_shuffle),
                description = stringResource(Res.string.legacy_shuffle_desc),
                checked = settings.useLegacyShuffle,
            ) { settings.useLegacyShuffle = it }
            switch(
                id = "persistentQueue",
                title = stringResource(Res.string.persistent_queue),
                description = stringResource(Res.string.persistent_queue_desc),
                checked = settings.persistentQueue,
            ) { settings.persistentQueue = it }
            if (settings.persistentQueue) {
                val resumeChoices =
                    listOf(
                        SettingsChoice(ResumeOnOpenMode.NOTHING.name, stringResource(Res.string.resume_on_open_nothing)),
                        SettingsChoice(ResumeOnOpenMode.CONTINUE.name, stringResource(Res.string.resume_on_open_continue)),
                        SettingsChoice(ResumeOnOpenMode.ASK.name, stringResource(Res.string.prompt_continue_playback)),
                    )
                choice(
                    id = "resumeOnOpenMode",
                    title = stringResource(Res.string.resume_on_open_title),
                    valueLabel = resumeChoices.first { it.id == settings.resumeOnOpenMode.name }.label,
                    choices = resumeChoices,
                    selectedChoiceId = settings.resumeOnOpenMode.name,
                    description = stringResource(Res.string.settings_resume_prompt_summary),
                ) { settings.resumeOnOpenMode = ResumeOnOpenMode.valueOf(it) }
            }
            switch(
                id = "persistentShuffle",
                title = stringResource(Res.string.persistent_shuffle_title),
                description = stringResource(Res.string.persistent_shuffle_desc),
                checked = settings.persistentShuffleAcrossQueues,
            ) { settings.persistentShuffleAcrossQueues = it }
            switch(
                id = "addToQueueBeforeUpcoming",
                title = stringResource(Res.string.add_to_queue_before_upcoming),
                description = stringResource(Res.string.add_to_queue_before_upcoming_desc),
                checked = settings.addToQueueBeforeUpcoming,
            ) { settings.addToQueueBeforeUpcoming = it }
            switch(
                id = "preventDuplicates",
                title = stringResource(Res.string.prevent_duplicate_tracks_in_queue),
                description = stringResource(Res.string.prevent_duplicate_tracks_in_queue_desc),
                checked = settings.preventDuplicateTracksInQueue,
            ) { settings.preventDuplicateTracksInQueue = it }
            switch(
                id = "autoLoadMore",
                title = stringResource(Res.string.auto_load_more),
                description = stringResource(Res.string.auto_load_more_desc),
                checked = settings.autoLoadMore,
            ) { settings.autoLoadMore = it }
            switch(
                id = "classicRecommendations",
                title = stringResource(Res.string.classic_recommendations),
                description =
                    stringResource(
                        if (host.platform == SettingsPlatform.DESKTOP) {
                            Res.string.classic_recommendations_desc_desktop
                        } else {
                            Res.string.classic_recommendations_desc
                        },
                    ),
                checked = settings.classicRecommendations,
            ) { settings.classicRecommendations = it }
            switch(
                id = "rememberShuffleRepeat",
                title = stringResource(Res.string.remember_shuffle_and_repeat),
                description = stringResource(Res.string.remember_shuffle_and_repeat_desc),
                checked = settings.rememberShuffleAndRepeat,
            ) { settings.rememberShuffleAndRepeat = it }
            switch(
                id = "autoDownloadOnLike",
                title = stringResource(Res.string.auto_download_on_like),
                checked = settings.autoDownloadOnLike,
            ) { enabled ->
                if (host.platform == SettingsPlatform.ANDROID) {
                    host.onSettingChanged(SettingsChangeEffect.AUTO_DOWNLOAD_ON_LIKE, enabled)
                } else {
                    settings.autoDownloadOnLike = enabled
                }
            }
            if (host.platform != SettingsPlatform.IOS) {
                switch(
                    id = "autoDownloadSavedCollections",
                    title = stringResource(Res.string.auto_download_saved_collections),
                    checked = settings.autoDownloadSavedCollections,
                ) { enabled ->
                    if (host.platform == SettingsPlatform.ANDROID) {
                        host.onSettingChanged(SettingsChangeEffect.AUTO_DOWNLOAD_SAVED_COLLECTIONS, enabled)
                    } else {
                        settings.autoDownloadSavedCollections = enabled
                    }
                }
            }
            switch(
                id = "autoDownloadPlaylistAdditions",
                title = stringResource(Res.string.auto_download_playlist_additions),
                description = stringResource(Res.string.auto_download_playlist_additions_desc),
                checked = settings.autoDownloadPlaylistAdditions,
            ) { enabled ->
                if (host.platform == SettingsPlatform.ANDROID) {
                    host.onSettingChanged(SettingsChangeEffect.AUTO_DOWNLOAD_PLAYLIST_ADDITIONS, enabled)
                } else {
                    settings.autoDownloadPlaylistAdditions = enabled
                }
            }
        }
        if (Automix.isSupported) {
            group("mix", mixingTitle()) {
                info("mixAbout", stringResource(Res.string.settings_mix_about), stringResource(Res.string.settings_mix_about_desc))
                info("mixTurnOn", stringResource(Res.string.settings_mix_turn_on), stringResource(Res.string.settings_mix_turn_on_desc))
                info(
                    "mixEdit",
                    stringResource(Res.string.settings_mix_edit),
                    stringResource(
                        Res.string.settings_mix_edit_desc,
                        stringResource(Res.string.mixing_transition_auto),
                        stringResource(Res.string.mixing_transition_custom),
                    ),
                )
                info("mixSkipped", stringResource(Res.string.settings_mix_skipped), stringResource(Res.string.settings_mix_skipped_desc))
                // Desktop networks are never reported as mobile data.
                if (host.platform != SettingsPlatform.DESKTOP) {
                    switch(
                        id = "automixMobileData",
                        title = stringResource(Res.string.automix_mobile_data),
                        checked = settings.automixMobileData,
                    ) {
                        if (it) confirmAutomixMobileData = true else settings.automixMobileData = false
                    }
                }
            }
        }
        group("device", stringResource(Res.string.appearance_misc)) {
            if (host.platform == SettingsPlatform.ANDROID) {
                switch(
                    "stopOnTaskClear",
                    stringResource(Res.string.stop_music_on_task_clear),
                    checked = settings.stopMusicOnTaskClear,
                    description = stringResource(Res.string.settings_stop_on_close_summary),
                ) {
                    settings.stopMusicOnTaskClear = it
                }
                switch(
                    id = "podcastSeekOnSkip",
                    title = stringResource(Res.string.podcast_seek_on_skip),
                    description = stringResource(Res.string.podcast_seek_on_skip_desc),
                    checked = settings.podcastSeekOnSkip,
                ) { settings.podcastSeekOnSkip = it }
                switch(
                    id = "replaceSystemPreviousWithLike",
                    title = stringResource(Res.string.replace_system_previous_with_like),
                    description = stringResource(Res.string.replace_system_previous_with_like_desc),
                    checked = settings.replaceSystemPreviousWithLike,
                ) { settings.replaceSystemPreviousWithLike = it }
            }
            if (host.platform != SettingsPlatform.DESKTOP) {
                switch(
                    id = "resumeOnBluetoothConnect",
                    title = stringResource(Res.string.resume_on_bluetooth_connect),
                    description = stringResource(Res.string.resume_on_bluetooth_connect_desc),
                    checked = settings.resumeOnBluetoothConnect,
                ) { settings.resumeOnBluetoothConnect = it }
                switch(
                    id = "pauseOnMute",
                    title = stringResource(Res.string.pause_music_when_media_is_muted),
                    description = stringResource(Res.string.pause_music_when_media_is_muted_desc),
                    checked = settings.pauseOnMute,
                ) { settings.pauseOnMute = it }
            }
            val choices =
                listOf(
                    SettingsChoice(KeepScreenOnMode.NEVER.name, stringResource(Res.string.none)),
                    SettingsChoice(KeepScreenOnMode.PLAYER.name, stringResource(Res.string.appearance_player)),
                    SettingsChoice(KeepScreenOnMode.LYRICS.name, stringResource(Res.string.lyrics)),
                    SettingsChoice(
                        KeepScreenOnMode.PLAYER_AND_LYRICS.name,
                        stringResource(
                            Res.string.keep_screen_on_both,
                            stringResource(Res.string.lyrics),
                            stringResource(Res.string.appearance_player),
                        ),
                    ),
                )
            choice(
                id = "keepScreenOnMode",
                title = stringResource(Res.string.keep_screen_on),
                valueLabel = choices.first { it.id == settings.keepScreenOnMode.name }.label,
                choices = choices,
                selectedChoiceId = settings.keepScreenOnMode.name,
                description = stringResource(Res.string.settings_screen_awake_summary),
            ) { settings.keepScreenOnMode = KeepScreenOnMode.valueOf(it) }
        }
    }
    if (confirmAutomixMobileData) {
        SettingsConfirmDialog(
            title = stringResource(Res.string.automix_mobile_data),
            message = stringResource(Res.string.automix_mobile_data_confirm),
            confirmLabel = stringResource(Res.string.continue_action),
            onConfirm = { settings.automixMobileData = true },
            onDismiss = { confirmAutomixMobileData = false },
        )
    }
}

@Composable
private fun ActiveAudioDeviceSettingsCard(activeMode: AudioModeSelection) {
    val autopilotState by AudiophileAutopilot.state.collectAsState()
    val calibration by DeviceCalibrationStore.state.collectAsState()
    val pickerHost = LocalAutoEqProfilePicker.current
    val calibrationHost = LocalRoomCalibrationHost.current
    val haptics = rememberAuraWaveHaptics()
    var showRoomSheet by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf(false) }
    val isPureDirect = activeMode == AudioModeSelection.PURE_DIRECT

    val launchPicker =
        pickerHost?.rememberLauncher { fileName, content ->
            when (val result = AutoEqParametricParser.parse(content, profileName = fileName)) {
                is AutoEqParseResult.Success -> {
                    AudiophileAutopilot.setDeviceAutoEq(result.profile, enabled = true)
                    importError = false
                }

                is AutoEqParseResult.Failure -> {
                    importError = true
                }
            }
        }

    val route = autopilotState.activeRoute
    val deviceLabel = route.label.ifBlank { stringResource(Res.string.device_precision_default_device) }
    val statusText =
        when (activeMode) {
            AudioModeSelection.PURE_DIRECT -> stringResource(Res.string.audio_device_pure_direct_status)
            AudioModeSelection.AUTO ->
                stringResource(
                    when (route.subType) {
                        DeviceSubType.CAR_ANDROID_AUTO,
                        DeviceSubType.BT_CAR_HIGH_CONF,
                        -> Res.string.audio_device_class_car

                        DeviceSubType.BT_SOUNDBAR_HIGH_CONF -> Res.string.audio_device_class_soundbar
                        DeviceSubType.HOME_AUDIO_ARC -> Res.string.audio_device_class_home_audio
                        DeviceSubType.BT_HEADPHONES -> Res.string.audio_device_class_bt_headphones
                        DeviceSubType.BT_GENERIC -> Res.string.audio_device_class_bt_generic
                        DeviceSubType.WIRED_HEADPHONES -> Res.string.audio_device_class_wired
                        DeviceSubType.USB_DAC -> Res.string.audio_device_class_usb_dac
                        DeviceSubType.SPEAKER_STEREO,
                        DeviceSubType.SPEAKER_MONO,
                        -> Res.string.audio_device_class_speaker
                    },
                )

            AudioModeSelection.CRYSTAL ->
                stringResource(Res.string.audio_device_manual_mode_status, stringResource(Res.string.audio_mode_crystal))

            AudioModeSelection.CONCERT_HALL ->
                stringResource(Res.string.audio_device_manual_mode_status, stringResource(Res.string.ultra_profile_concert_hall))

            AudioModeSelection.VOCAL ->
                stringResource(Res.string.audio_device_manual_mode_status, stringResource(Res.string.ultra_profile_clarity))

            AudioModeSelection.BASS ->
                stringResource(Res.string.audio_device_manual_mode_status, stringResource(Res.string.ultra_profile_bass))

            AudioModeSelection.FLAT ->
                stringResource(Res.string.audio_device_manual_mode_status, stringResource(Res.string.ultra_profile_flat))
        }
    val hasRoomActive = calibration.roomEqEnabled && calibration.roomEqProfile?.bands?.isNotEmpty() == true
    val hasAutoEqActive = calibration.autoEqEnabled && calibration.autoEqProfile?.bands?.isNotEmpty() == true
    val songVoicingLabel =
        stringResource(
            when (autopilotState.songProfile) {
                SongAcousticProfile.PODCAST_SPEECH -> Res.string.audio_voicing_podcast
                SongAcousticProfile.LIVE_ACOUSTIC -> Res.string.audio_voicing_acoustic
                SongAcousticProfile.BASS_HEAVY -> Res.string.audio_voicing_bass
                SongAcousticProfile.LOSSLESS_MASTER -> Res.string.audio_voicing_lossless
                SongAcousticProfile.STUDIO_BALANCED -> Res.string.audio_voicing_balanced
            },
        )
    val fullStatusText = if (isPureDirect) statusText else "$statusText · $songVoicingLabel"

    // Rendered directly inside SharedSettingsScreen's connectedShape/settingsRowContainerColor() Surface
    // so Light, Dark, Dynamic Color, and Pure Black OLED stay 100% seamless with zero nested cutout.
    Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = deviceLabel,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = fullStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AnimatedVisibility(visible = !isPureDirect && (hasRoomActive || hasAutoEqActive)) {
                val activeBadge =
                    listOfNotNull(
                        if (hasRoomActive) stringResource(Res.string.audio_device_room_active) else null,
                        if (hasAutoEqActive) stringResource(Res.string.audio_device_headphone_eq_active) else null,
                    ).joinToString(" · ")
                Text(
                    text = activeBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        AnimatedVisibility(visible = importError) {
            Text(
                text = stringResource(Res.string.audio_device_eq_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (calibrationHost != null || launchPicker != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (calibrationHost != null) {
                    FilledTonalButton(
                        onClick = {
                            haptics.perform(HapticEvent.PRESS)
                            showRoomSheet = true
                        },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(
                            text = stringResource(Res.string.room_cal_calibrate_cta),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (launchPicker != null) {
                    OutlinedButton(
                        onClick = {
                            haptics.perform(HapticEvent.PRESS)
                            launchPicker()
                        },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(
                            text = stringResource(Res.string.autoeq_import_txt),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (showRoomSheet) {
        RoomCalibrationSheet(
            calibration = calibration,
            onDismiss = { showRoomSheet = false },
        )
    }
}
