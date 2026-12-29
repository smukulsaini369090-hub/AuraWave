/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.audio

import com.aurawave.shared.model.SongItem
import com.aurawave.shared.model.isLive
import com.aurawave.shared.model.isPodcast
import com.aurawave.shared.settings.AudioClarityMode
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.settings.StudioDspPreset
import com.aurawave.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AudioRouteCategory {
    CAR_AUTO,
    USB_DAC,
    HOME_AUDIO,
    BLUETOOTH,
    WIRED,
    SPEAKER,
}

data class ActiveAudioRoute(
    val category: AudioRouteCategory = AudioRouteCategory.SPEAKER,
    val label: String = "",
    val deviceKey: String = buildStableDeviceKey(category, label),
    val usbBitPerfectActive: Boolean = false,
    val subType: DeviceSubType = defaultSubTypeForCategory(category),
)

enum class SongAcousticProfile {
    PODCAST_SPEECH,
    LIVE_ACOUSTIC,
    BASS_HEAVY,
    LOSSLESS_MASTER,
    STUDIO_BALANCED,
}

enum class AudioModeSelection {
    AUTO,
    CRYSTAL,
    PURE_DIRECT,
    CONCERT_HALL,
    VOCAL,
    BASS,
    FLAT,
}

fun AudioModeSelection.toDspModeId(): Int =
    when (this) {
        AudioModeSelection.AUTO -> 0
        AudioModeSelection.CRYSTAL -> 1
        AudioModeSelection.PURE_DIRECT -> 2
        AudioModeSelection.CONCERT_HALL -> 3
        AudioModeSelection.VOCAL -> 4
        AudioModeSelection.BASS -> 5
        AudioModeSelection.FLAT -> 6
    }

fun audioModeSelectionFromDspModeId(modeId: Int): AudioModeSelection =
    when (modeId) {
        1 -> AudioModeSelection.CRYSTAL
        2 -> AudioModeSelection.PURE_DIRECT
        3 -> AudioModeSelection.CONCERT_HALL
        4 -> AudioModeSelection.VOCAL
        5 -> AudioModeSelection.BASS
        6 -> AudioModeSelection.FLAT
        else -> AudioModeSelection.AUTO
    }

data class AutopilotDecision(
    val pureDirect: Boolean = false,
    val dspEnabled: Boolean = false,
    val preset: StudioDspPreset = StudioDspPreset.REFERENCE_FLAT,
    val songProfile: SongAcousticProfile = SongAcousticProfile.STUDIO_BALANCED,
    val concertHallParams: ConcertHallParams = ConcertHallParams.DISABLED,
    val crystalClarityParams: CrystalClarityParams = CrystalClarityParams.DISABLED,
    val bs2bParams: Bs2bParams = Bs2bParams.DISABLED,
)

private data class ManualSessionOverride(
    val deviceKey: String,
    val pureDirect: Boolean,
    val dspEnabled: Boolean,
    val preset: StudioDspPreset,
)

data class AudiophileAutopilotState(
    val autopilotEnabled: Boolean = true,
    val activeRoute: ActiveAudioRoute = ActiveAudioRoute(),
    val songProfile: SongAcousticProfile = SongAcousticProfile.STUDIO_BALANCED,
    val decision: AutopilotDecision = AutopilotDecision(),
    val concertHallParams: ConcertHallParams = ConcertHallParams.DISABLED,
    val crystalClarityParams: CrystalClarityParams = CrystalClarityParams.DISABLED,
    val bs2bParams: Bs2bParams = Bs2bParams.DISABLED,
    val crystalIntensity: CrystalIntensity = CrystalIntensity.STUDIO,
    val isCrystalManualOverride: Boolean = false,
    val isManualOverride: Boolean = false,
    val playbackSpeed: Float = 1f,
    val playbackPitch: Float = 1f,
) {
    val isBitPerfectEligible: Boolean
        get() =
            decision.pureDirect &&
                !crystalClarityParams.enabled &&
                activeRoute.category == AudioRouteCategory.USB_DAC &&
                playbackSpeed == 1f &&
                playbackPitch == 1f
}

private val PODCAST_KEYWORDS =
    Regex(
        """\b(podcast|interview|audiobook|talk\s*show|news|lecture|episode|commentary|monologue|stand[- ]?up)\b""",
        RegexOption.IGNORE_CASE,
    )

private val LIVE_ACOUSTIC_KEYWORDS =
    Regex(
        """\b(live|unplugged|acoustic|concert|session|symphony|orchestra|classical|piano|violin|cello|jazz|ghazal|qawwali|sufi|bhajan|devotional|kirtan|mantra|aarti|shabad|stotra|instrumental|strings|choir|opera|lofi|lo[\s-]?fi|tabla|sitar|flute|ambient|meditation|chants|ballad|soft\s*rock|indie\s*folk)\b""",
        RegexOption.IGNORE_CASE,
    )

private val BASS_HEAVY_KEYWORDS =
    Regex(
        """\b(bass|bass[\s-]?boosted|phonk|edm|trap|dubstep|dub|hip[\s-]?hop|rap|drill|boom\s*bap|techno|house|trance|club|remix|dj|dnb|drum\s*(?:&|and)\s*bass|bhangra|dhol|party|dance|808|sub[\s-]?bass|hardstyle|workout|gym|rave|electronic|synthwave|funk|afrobeat)\b""",
        RegexOption.IGNORE_CASE,
    )

/**
 * Zero-config song-aware + hardware-aware audio autopilot.
 * Automatically picks the optimal DSP preset, Pure Direct bypass, and peak-limiter protection
 * for every track and output route, while allowing instant temporary overrides or custom AuraEq curves.
 */
object AudiophileAutopilot {
    private val _state =
        MutableStateFlow(
            AudiophileAutopilotState(
                autopilotEnabled = runCatching { Settings.shared.audiophileAutopilotEnabled }.getOrDefault(true),
                crystalIntensity = readCrystalIntensitySafe(),
            ),
        )
    val state: StateFlow<AudiophileAutopilotState> = _state.asStateFlow()

    private var currentSong: SongItem? = null
    private var currentResource: PlaybackResource? = null
    private var manualOverride: ManualSessionOverride? = null
    private var playbackSpeed: Float = 1f
    private var playbackPitch: Float = 1f

    @kotlin.concurrent.Volatile
    private var audioModeChangeListener: ((AudioModeSelection) -> Unit)? = null

    fun setAudioModeChangeListener(listener: ((AudioModeSelection) -> Unit)?) {
        audioModeChangeListener = listener
    }

    fun updatePlaybackParameters(
        speed: Float,
        pitch: Float,
    ) {
        if (playbackSpeed == speed && playbackPitch == pitch) return
        playbackSpeed = speed
        playbackPitch = pitch
        publish()
    }

    fun activateUltraAudio() {
        manualOverride = null
        Settings.shared.audiophileAutopilotEnabled = true
        Settings.shared.audioClarityMode = AudioClarityMode.UNBEATABLE
        Settings.shared.audioQuality = "HIGH"
        Settings.shared.pureDirectMode = false
        Settings.shared.crystalClarityOverride = CRYSTAL_OVERRIDE_AUTO
        Settings.shared.ultraAutopilotConfigured = true
        publish()
    }

    fun skipUltraAudio() {
        manualOverride = null
        Settings.shared.audiophileAutopilotEnabled = false
        Settings.shared.crystalClarityOverride = CRYSTAL_OVERRIDE_AUTO
        Settings.shared.ultraAutopilotConfigured = true
        publish()
    }

    fun updateRoute(route: ActiveAudioRoute) {
        val currentRouteKey = _state.value.activeRoute.deviceKey
        val routeChanged = currentRouteKey != route.deviceKey
        val currentOverride = manualOverride
        if (currentOverride != null && currentOverride.deviceKey != route.deviceKey) {
            manualOverride = null
        }
        if (routeChanged) {
            val memoryJson = runCatching { Settings.shared.deviceAudioMemoryJson }.getOrDefault("")
            val savedChoice =
                runCatching {
                    DeviceAudioMemoryStore.lookup(memoryJson, route.deviceKey)
                }.getOrNull()
            val savedIntensity =
                runCatching {
                    DeviceAudioMemoryStore.lookupCrystalIntensity(memoryJson, route.deviceKey)
                }.getOrNull()
            if (savedIntensity != null) {
                setCrystalIntensityPrefSafe(savedIntensity)
            }
            applyRestoredDeviceChoice(route.deviceKey, savedChoice)
            DeviceCalibrationStore.syncForDevice(route.deviceKey, route.label, memoryJson)
        } else {
            val memoryJson = runCatching { Settings.shared.deviceAudioMemoryJson }.getOrDefault("")
            DeviceCalibrationStore.syncForDevice(route.deviceKey, route.label, memoryJson)
        }
        publish(route = route)
    }

    private fun applyRestoredDeviceChoice(
        deviceKey: String,
        choice: DeviceAudioChoice?,
    ) {
        when (choice) {
            DeviceAudioChoice.CRYSTAL_ON -> {
                manualOverride = null
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_ON)
            }

            DeviceAudioChoice.CRYSTAL_OFF -> {
                manualOverride = null
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_OFF)
            }

            DeviceAudioChoice.CONCERT_HALL -> {
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
                manualOverride = ManualSessionOverride(deviceKey, pureDirect = false, dspEnabled = true, preset = StudioDspPreset.CONCERT_HALL)
            }

            DeviceAudioChoice.PURE_DIRECT -> {
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
                manualOverride = ManualSessionOverride(deviceKey, pureDirect = true, dspEnabled = false, preset = StudioDspPreset.REFERENCE_FLAT)
            }

            DeviceAudioChoice.FLAT -> {
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
                manualOverride = ManualSessionOverride(deviceKey, pureDirect = false, dspEnabled = false, preset = StudioDspPreset.REFERENCE_FLAT)
            }

            DeviceAudioChoice.VOCAL -> {
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
                manualOverride = ManualSessionOverride(deviceKey, pureDirect = false, dspEnabled = true, preset = StudioDspPreset.STUDIO_VOCAL_CLARITY)
            }

            DeviceAudioChoice.BASS -> {
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
                manualOverride = ManualSessionOverride(deviceKey, pureDirect = false, dspEnabled = true, preset = StudioDspPreset.DEEP_SUB_BASS)
            }

            DeviceAudioChoice.AUTO,
            null,
            -> {
                manualOverride = null
                setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
            }
        }
    }

    private fun setCrystalOverrideSafe(value: String) {
        runCatching {
            Settings.shared.crystalClarityOverride = value
        }.onFailure { }
    }

    private fun readCrystalIntensitySafe(): CrystalIntensity =
        runCatching {
            val raw = Settings.shared.crystalIntensity
            CrystalIntensity.entries.firstOrNull { it.name == raw } ?: CrystalIntensity.STUDIO
        }.getOrDefault(CrystalIntensity.STUDIO)

    private fun setCrystalIntensityPrefSafe(intensity: CrystalIntensity) {
        runCatching {
            Settings.shared.crystalIntensity = intensity.name
        }.onFailure { }
    }

    private fun rememberDeviceChoiceSafe(
        deviceKey: String,
        choice: DeviceAudioChoice,
        intensity: CrystalIntensity? = null,
    ) {
        runCatching {
            Settings.shared.deviceAudioMemoryJson =
                DeviceAudioMemoryStore.upsert(
                    Settings.shared.deviceAudioMemoryJson,
                    deviceKey,
                    choice,
                    crystalIntensity = intensity,
                )
        }.onFailure { }
    }

    private fun rememberCrystalIntensitySafe(
        deviceKey: String,
        intensity: CrystalIntensity,
    ) {
        runCatching {
            Settings.shared.deviceAudioMemoryJson =
                DeviceAudioMemoryStore.upsertCrystalIntensity(
                    Settings.shared.deviceAudioMemoryJson,
                    deviceKey,
                    intensity,
                )
        }.onFailure { }
    }

    fun setDeviceAutoEq(
        profile: SavedDeviceEqProfile?,
        enabled: Boolean = true,
    ) {
        val route = _state.value.activeRoute
        val updated =
            runCatching {
                val nextJson =
                    DeviceAudioMemoryStore.upsertAutoEq(
                        Settings.shared.deviceAudioMemoryJson,
                        route.deviceKey,
                        profile,
                        enabled,
                    )
                Settings.shared.deviceAudioMemoryJson = nextJson
                nextJson
            }.getOrDefault("")
        DeviceCalibrationStore.syncForDevice(route.deviceKey, route.label, updated)
    }

    fun setDeviceAutoEqEnabled(enabled: Boolean) {
        val route = _state.value.activeRoute
        val existing = DeviceCalibrationStore.state.value.autoEqProfile ?: return
        setDeviceAutoEq(existing, enabled)
    }

    fun setDeviceRoomEq(
        profile: SavedDeviceEqProfile?,
        enabled: Boolean = true,
        targetDeviceKey: String? = null,
        targetDeviceLabel: String? = null,
    ) {
        val route = _state.value.activeRoute
        val key = targetDeviceKey?.takeIf { it.isNotBlank() } ?: route.deviceKey
        val label = targetDeviceLabel?.takeIf { it.isNotBlank() } ?: route.label
        val updated =
            runCatching {
                val nextJson =
                    DeviceAudioMemoryStore.upsertRoomEq(
                        Settings.shared.deviceAudioMemoryJson,
                        key,
                        profile,
                        enabled,
                    )
                Settings.shared.deviceAudioMemoryJson = nextJson
                nextJson
            }.getOrDefault("")
        if (key == route.deviceKey) {
            DeviceCalibrationStore.syncForDevice(route.deviceKey, label, updated)
        }
    }

    fun setDeviceRoomEqEnabled(enabled: Boolean) {
        val existing = DeviceCalibrationStore.state.value.roomEqProfile ?: return
        setDeviceRoomEq(existing, enabled)
    }

    fun updateUsbBitPerfectActive(active: Boolean) {
        val current = _state.value.activeRoute
        if (current.usbBitPerfectActive == active) return
        _state.update { it.copy(activeRoute = current.copy(usbBitPerfectActive = active)) }
    }

    fun updateTrack(
        song: SongItem?,
        resource: PlaybackResource?,
    ) {
        if (currentSong?.id == song?.id &&
            currentSong?.title == song?.title &&
            currentResource?.url == resource?.url &&
            currentResource?.sampleRate == resource?.sampleRate &&
            currentResource?.bitDepth == resource?.bitDepth &&
            currentResource?.mimeType == resource?.mimeType
        ) {
            return
        }
        currentSong = song
        currentResource = resource
        publish()
    }

    fun setManualOverride(
        pureDirect: Boolean,
        dspEnabled: Boolean,
        preset: StudioDspPreset,
    ) {
        if (pureDirect) {
            setPureDirect(true)
            return
        }
        val route = _state.value.activeRoute
        Settings.shared.audiophileAutopilotEnabled = true
        Settings.shared.pureDirectMode = false
        Settings.shared.equalizerEnabled = false
        Settings.shared.ultraAutopilotConfigured = true
        setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
        val choice =
            when {
                !dspEnabled -> DeviceAudioChoice.FLAT
                preset == StudioDspPreset.CONCERT_HALL -> DeviceAudioChoice.CONCERT_HALL
                preset == StudioDspPreset.STUDIO_VOCAL_CLARITY -> DeviceAudioChoice.VOCAL
                preset == StudioDspPreset.DEEP_SUB_BASS -> DeviceAudioChoice.BASS
                else -> DeviceAudioChoice.FLAT
            }
        rememberDeviceChoiceSafe(route.deviceKey, choice)
        manualOverride =
            ManualSessionOverride(
                deviceKey = route.deviceKey,
                pureDirect = false,
                dspEnabled = dspEnabled,
                preset = preset,
            )
        publish()
    }

    fun toggleCrystalClarity() {
        val route = _state.value.activeRoute
        val currentlyEnabled = effectiveCrystalClarityParams().enabled
        val nextOverride = if (currentlyEnabled) CRYSTAL_OVERRIDE_OFF else CRYSTAL_OVERRIDE_ON
        setCrystalOverrideSafe(nextOverride)
        rememberDeviceChoiceSafe(
            route.deviceKey,
            if (currentlyEnabled) DeviceAudioChoice.CRYSTAL_OFF else DeviceAudioChoice.CRYSTAL_ON,
            intensity = readCrystalIntensitySafe(),
        )
        publish()
    }

    fun setCrystalIntensity(
        intensity: CrystalIntensity,
        enableIfDisabled: Boolean = false,
    ) {
        val route = _state.value.activeRoute
        setCrystalIntensityPrefSafe(intensity)
        rememberCrystalIntensitySafe(route.deviceKey, intensity)
        if (enableIfDisabled && !effectiveCrystalClarityParams().enabled) {
            setCrystalOverrideSafe(CRYSTAL_OVERRIDE_ON)
            rememberDeviceChoiceSafe(route.deviceKey, DeviceAudioChoice.CRYSTAL_ON, intensity = intensity)
        }
        publish()
    }

    fun setCrystalClarityEnabled(enabled: Boolean) {
        val route = _state.value.activeRoute
        if (enabled) {
            manualOverride = null
            Settings.shared.audiophileAutopilotEnabled = true
            Settings.shared.pureDirectMode = false
            Settings.shared.equalizerEnabled = false
            Settings.shared.ultraAutopilotConfigured = true
        }
        val nextOverride = if (enabled) CRYSTAL_OVERRIDE_ON else CRYSTAL_OVERRIDE_OFF
        setCrystalOverrideSafe(nextOverride)
        rememberDeviceChoiceSafe(
            route.deviceKey,
            if (enabled) DeviceAudioChoice.CRYSTAL_ON else DeviceAudioChoice.CRYSTAL_OFF,
            intensity = readCrystalIntensitySafe(),
        )
        publish()
    }

    fun currentAudioMode(state: AudiophileAutopilotState = _state.value): AudioModeSelection =
        when {
            state.isCrystalManualOverride -> AudioModeSelection.CRYSTAL
            !state.autopilotEnabled && state.decision.pureDirect -> AudioModeSelection.PURE_DIRECT
            state.isManualOverride ->
                when {
                    state.decision.pureDirect -> AudioModeSelection.PURE_DIRECT
                    !state.decision.dspEnabled -> AudioModeSelection.FLAT
                    state.decision.preset == StudioDspPreset.CONCERT_HALL -> AudioModeSelection.CONCERT_HALL
                    state.decision.preset == StudioDspPreset.STUDIO_VOCAL_CLARITY -> AudioModeSelection.VOCAL
                    state.decision.preset == StudioDspPreset.DEEP_SUB_BASS -> AudioModeSelection.BASS
                    else -> AudioModeSelection.FLAT
                }
            else -> AudioModeSelection.AUTO
        }

    fun selectAudioMode(mode: AudioModeSelection) {
        when (mode) {
            AudioModeSelection.AUTO -> enableAuto()
            AudioModeSelection.CRYSTAL -> setCrystalClarityEnabled(true)
            AudioModeSelection.PURE_DIRECT -> setPureDirect(true)
            AudioModeSelection.CONCERT_HALL ->
                setManualOverride(pureDirect = false, dspEnabled = true, preset = StudioDspPreset.CONCERT_HALL)
            AudioModeSelection.VOCAL ->
                setManualOverride(pureDirect = false, dspEnabled = true, preset = StudioDspPreset.STUDIO_VOCAL_CLARITY)
            AudioModeSelection.BASS ->
                setManualOverride(pureDirect = false, dspEnabled = true, preset = StudioDspPreset.DEEP_SUB_BASS)
            AudioModeSelection.FLAT ->
                setManualOverride(pureDirect = false, dspEnabled = false, preset = StudioDspPreset.REFERENCE_FLAT)
        }
        audioModeChangeListener?.invoke(mode)
    }

    fun enableAuto() {
        val route = _state.value.activeRoute
        manualOverride = null
        Settings.shared.audiophileAutopilotEnabled = true
        Settings.shared.audioClarityMode = AudioClarityMode.UNBEATABLE
        Settings.shared.pureDirectMode = false
        Settings.shared.equalizerEnabled = false
        Settings.shared.ultraAutopilotConfigured = true
        setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
        rememberDeviceChoiceSafe(route.deviceKey, DeviceAudioChoice.AUTO)
        publish()
    }

    /**
     * Switches cleanly between the two top-level Zero-Touch modes:
     * `Pure Direct` (uncolored bypass of EQ/Crystal/Hall/BS2B) and `Auto` (full adaptive engine).
     * Persists in DataStore and LRU-32 per-device memory so the choice survives restarts and reconnects.
     */
    fun setPureDirect(enabled: Boolean) {
        if (!enabled) {
            enableAuto()
            return
        }
        val route = _state.value.activeRoute
        manualOverride = null
        Settings.shared.audiophileAutopilotEnabled = false
        Settings.shared.pureDirectMode = true
        Settings.shared.studioDspEnabled = false
        Settings.shared.equalizerEnabled = false
        Settings.shared.ultraAutopilotConfigured = true
        setCrystalOverrideSafe(CRYSTAL_OVERRIDE_AUTO)
        rememberDeviceChoiceSafe(route.deviceKey, DeviceAudioChoice.PURE_DIRECT)
        publish()
    }

    fun refresh() {
        if (!Settings.shared.audiophileAutopilotEnabled) {
            manualOverride = null
        }
        publish()
    }

    fun effectivePureDirect(): Boolean = _state.value.decision.pureDirect

    fun effectiveDspEnabled(): Boolean = _state.value.decision.dspEnabled

    fun effectivePreset(): StudioDspPreset = _state.value.decision.preset

    fun effectiveConcertHallParams(): ConcertHallParams = _state.value.concertHallParams

    fun effectiveCrystalClarityParams(): CrystalClarityParams = _state.value.crystalClarityParams

    fun effectiveCrystalIntensity(): CrystalIntensity = _state.value.crystalIntensity

    fun effectiveBs2bParams(): Bs2bParams = _state.value.bs2bParams

    fun effectiveBitPerfectEligible(): Boolean = _state.value.isBitPerfectEligible

    private fun publish(route: ActiveAudioRoute = _state.value.activeRoute) {
        val enabled = Settings.shared.audiophileAutopilotEnabled
        val profile = classifySong(currentSong, currentResource)
        val override = manualOverride
        val customEqActive = Settings.shared.equalizerEnabled
        val crystalOverride = runCatching { Settings.shared.crystalClarityOverride }.getOrDefault(CRYSTAL_OVERRIDE_AUTO)
        val intensity = readCrystalIntensitySafe()

        val (decision, isOverride, isCrystalManual) =
            when {
                // Priority #1: Explicit 1-tap Crystal Clarity ON overrides every route & bypasses Concert Hall.
                crystalOverride == CRYSTAL_OVERRIDE_ON -> {
                    val crystal =
                        resolveCrystalClarityParams(
                            route = route,
                            songProfile = profile,
                            crystalOverride = CRYSTAL_OVERRIDE_ON,
                            isAutoMode = false,
                            intensity = intensity,
                        )
                    Triple(
                        AutopilotDecision(
                            pureDirect = false,
                            dspEnabled = false,
                            preset = StudioDspPreset.REFERENCE_FLAT,
                            songProfile = profile,
                            concertHallParams = ConcertHallParams.DISABLED,
                            crystalClarityParams = crystal,
                        ),
                        override != null,
                        true,
                    )
                }

                override != null -> {
                    val hallParams =
                        resolveConcertHallParams(
                            route = route,
                            songProfile = profile,
                            pureDirect = override.pureDirect,
                            dspEnabled = override.dspEnabled,
                            preset = override.preset,
                            isAutoMode = false,
                        )
                    Triple(
                        AutopilotDecision(
                            pureDirect = override.pureDirect,
                            dspEnabled = override.dspEnabled,
                            preset = override.preset,
                            songProfile = profile,
                            concertHallParams = hallParams,
                            crystalClarityParams = CrystalClarityParams.DISABLED,
                        ),
                        true,
                        false,
                    )
                }

                !enabled -> {
                    val manualDirect = Settings.shared.pureDirectMode
                    val manualPreset =
                        if (customEqActive) StudioDspPreset.CUSTOM else Settings.shared.studioDspPreset
                    val manualDspEnabled = !manualDirect && (Settings.shared.studioDspEnabled || customEqActive)
                    val hallParams =
                        resolveConcertHallParams(
                            route = route,
                            songProfile = profile,
                            pureDirect = manualDirect,
                            dspEnabled = manualDspEnabled,
                            preset = manualPreset,
                            isAutoMode = false,
                        )
                    Triple(
                        AutopilotDecision(
                            pureDirect = manualDirect,
                            dspEnabled = manualDspEnabled,
                            preset = manualPreset,
                            songProfile = profile,
                            concertHallParams = hallParams,
                            crystalClarityParams = CrystalClarityParams.DISABLED,
                        ),
                        false,
                        false,
                    )
                }

                customEqActive -> {
                    // Respect the user's hand-tuned AuraEq curve whenever explicitly turned ON.
                    Triple(
                        AutopilotDecision(
                            pureDirect = false,
                            dspEnabled = true,
                            preset = StudioDspPreset.CUSTOM,
                            songProfile = profile,
                            concertHallParams = ConcertHallParams.DISABLED,
                            crystalClarityParams = CrystalClarityParams.DISABLED,
                        ),
                        false,
                        false,
                    )
                }

                else -> {
                    Triple(computeDecision(route, profile, crystalOverride, intensity), false, false)
                }
            }

        val sanitizedCrystal = decision.crystalClarityParams.sanitized()
        // Enforce strict mutual exclusion: Crystal Clarity always locks Concert Hall to DISABLED.
        val sanitizedHall =
            if (sanitizedCrystal.enabled) {
                ConcertHallParams.DISABLED
            } else {
                decision.concertHallParams.sanitized()
            }
        val sanitizedBs2b =
            resolveBs2bParams(
                subType = route.subType,
                pureDirect = decision.pureDirect,
                concertHallActive = sanitizedHall.enabled,
                songProfile = profile,
            ).sanitized()
        val normalizedDecision =
            if (sanitizedHall == decision.concertHallParams &&
                sanitizedCrystal == decision.crystalClarityParams &&
                sanitizedBs2b == decision.bs2bParams
            ) {
                decision
            } else {
                decision.copy(
                    concertHallParams = sanitizedHall,
                    crystalClarityParams = sanitizedCrystal,
                    bs2bParams = sanitizedBs2b,
                )
            }

        _state.value =
            AudiophileAutopilotState(
                autopilotEnabled = enabled,
                activeRoute = route,
                songProfile = profile,
                decision = normalizedDecision,
                concertHallParams = sanitizedHall,
                crystalClarityParams = sanitizedCrystal,
                bs2bParams = sanitizedBs2b,
                crystalIntensity = intensity,
                isCrystalManualOverride = isCrystalManual,
                isManualOverride = isOverride,
                playbackSpeed = playbackSpeed,
                playbackPitch = playbackPitch,
            )
    }

    fun classifySong(
        song: SongItem?,
        resource: PlaybackResource?,
    ): SongAcousticProfile {
        if (song?.isPodcast == true) return SongAcousticProfile.PODCAST_SPEECH
        val metadata =
            listOfNotNull(
                song?.title,
                song?.album?.name,
                song?.artists?.joinToString(" ") { it.name },
            ).joinToString(" ")

        if (metadata.isNotBlank() && PODCAST_KEYWORDS.containsMatchIn(metadata)) {
            return SongAcousticProfile.PODCAST_SPEECH
        }
        if (song?.isLive == true || (metadata.isNotBlank() && LIVE_ACOUSTIC_KEYWORDS.containsMatchIn(metadata))) {
            return SongAcousticProfile.LIVE_ACOUSTIC
        }
        if (metadata.isNotBlank() && BASS_HEAVY_KEYWORDS.containsMatchIn(metadata)) {
            return SongAcousticProfile.BASS_HEAVY
        }
        val isFlacOrHiRes =
            resource?.mimeType?.contains("flac", ignoreCase = true) == true ||
                resource?.codecs?.contains("flac", ignoreCase = true) == true ||
                (resource?.bitDepth ?: 0) >= 24 ||
                (resource?.sampleRate ?: 0) > 48_000
        if (isFlacOrHiRes) return SongAcousticProfile.LOSSLESS_MASTER
        return SongAcousticProfile.STUDIO_BALANCED
    }

    const val CRYSTAL_OVERRIDE_AUTO = "AUTO"
    const val CRYSTAL_OVERRIDE_ON = "ON"
    const val CRYSTAL_OVERRIDE_OFF = "OFF"

    fun computeDecision(
        route: ActiveAudioRoute,
        songProfile: SongAcousticProfile,
        crystalOverride: String = CRYSTAL_OVERRIDE_AUTO,
        intensity: CrystalIntensity = CrystalIntensity.STUDIO,
    ): AutopilotDecision {
        val crystalParams =
            resolveCrystalClarityParams(
                route = route,
                songProfile = songProfile,
                crystalOverride = crystalOverride,
                isAutoMode = true,
                intensity = intensity,
            )
        if (crystalParams.enabled) {
            return AutopilotDecision(
                pureDirect = false,
                dspEnabled = false,
                preset = StudioDspPreset.REFERENCE_FLAT,
                songProfile = songProfile,
                concertHallParams = ConcertHallParams.DISABLED,
                crystalClarityParams = crystalParams,
            )
        }

        val base =
            when (route.category) {
                AudioRouteCategory.CAR_AUTO -> {
                    // When user explicitly toggled Crystal OFF on Car, keep dry CAR_CABIN EQ without hall mud.
                    AutopilotDecision(
                        pureDirect = false,
                        dspEnabled = true,
                        preset =
                            if (songProfile == SongAcousticProfile.PODCAST_SPEECH) {
                                StudioDspPreset.STUDIO_VOCAL_CLARITY
                            } else {
                                StudioDspPreset.CAR_CABIN
                            },
                        songProfile = songProfile,
                    )
                }

                AudioRouteCategory.USB_DAC -> {
                    // Keep external DACs uncolored and bit-perfect, lifting only spoken podcasts.
                    if (songProfile == SongAcousticProfile.PODCAST_SPEECH) {
                        AutopilotDecision(
                            pureDirect = false,
                            dspEnabled = true,
                            preset = StudioDspPreset.STUDIO_VOCAL_CLARITY,
                            songProfile = songProfile,
                        )
                    } else {
                        AutopilotDecision(
                            pureDirect = true,
                            dspEnabled = false,
                            preset = StudioDspPreset.REFERENCE_FLAT,
                            songProfile = songProfile,
                        )
                    }
                }

                AudioRouteCategory.HOME_AUDIO -> {
                    // When user explicitly toggled Crystal OFF on soundbars/TVs, stay flat Pure Direct (podcasts lift vocals).
                    if (songProfile == SongAcousticProfile.PODCAST_SPEECH) {
                        AutopilotDecision(false, true, StudioDspPreset.STUDIO_VOCAL_CLARITY, songProfile)
                    } else {
                        AutopilotDecision(true, false, StudioDspPreset.REFERENCE_FLAT, songProfile)
                    }
                }

                AudioRouteCategory.WIRED -> {
                    when (songProfile) {
                        SongAcousticProfile.PODCAST_SPEECH -> {
                            AutopilotDecision(false, true, StudioDspPreset.STUDIO_VOCAL_CLARITY, songProfile)
                        }

                        SongAcousticProfile.BASS_HEAVY -> {
                            AutopilotDecision(false, true, StudioDspPreset.DEEP_SUB_BASS, songProfile)
                        }

                        SongAcousticProfile.LOSSLESS_MASTER,
                        SongAcousticProfile.LIVE_ACOUSTIC,
                        -> {
                            AutopilotDecision(true, false, StudioDspPreset.REFERENCE_FLAT, songProfile)
                        }

                        SongAcousticProfile.STUDIO_BALANCED -> {
                            AutopilotDecision(false, false, StudioDspPreset.REFERENCE_FLAT, songProfile)
                        }
                    }
                }

                AudioRouteCategory.BLUETOOTH -> {
                    when (songProfile) {
                        SongAcousticProfile.BASS_HEAVY -> {
                            AutopilotDecision(false, true, StudioDspPreset.DEEP_SUB_BASS, songProfile)
                        }

                        SongAcousticProfile.LOSSLESS_MASTER -> {
                            AutopilotDecision(false, false, StudioDspPreset.REFERENCE_FLAT, songProfile)
                        }

                        SongAcousticProfile.PODCAST_SPEECH,
                        SongAcousticProfile.LIVE_ACOUSTIC,
                        SongAcousticProfile.STUDIO_BALANCED,
                        -> {
                            // Subtle presence & air curve without harsh highs or dynamic compression.
                            AutopilotDecision(false, true, StudioDspPreset.STUDIO_VOCAL_CLARITY, songProfile)
                        }
                    }
                }

                AudioRouteCategory.SPEAKER -> {
                    when (songProfile) {
                        SongAcousticProfile.BASS_HEAVY -> {
                            AutopilotDecision(false, true, StudioDspPreset.DEEP_SUB_BASS, songProfile)
                        }

                        SongAcousticProfile.PODCAST_SPEECH,
                        SongAcousticProfile.LIVE_ACOUSTIC,
                        SongAcousticProfile.STUDIO_BALANCED,
                        -> {
                            // Clean low-mid mud cut + gentle presence + peak limiter for any phone/tablet speaker.
                            AutopilotDecision(false, true, StudioDspPreset.STUDIO_VOCAL_CLARITY, songProfile)
                        }

                        SongAcousticProfile.LOSSLESS_MASTER -> {
                            AutopilotDecision(false, false, StudioDspPreset.REFERENCE_FLAT, songProfile)
                        }
                    }
                }
            }
        val hallParams =
            if (crystalOverride == CRYSTAL_OVERRIDE_OFF && isHighPriorityCrystalSubType(route.subType)) {
                ConcertHallParams.DISABLED
            } else {
                resolveConcertHallParams(
                    route = route,
                    songProfile = songProfile,
                    pureDirect = base.pureDirect,
                    dspEnabled = base.dspEnabled,
                    preset = base.preset,
                    isAutoMode = true,
                )
            }
        val bs2b =
            resolveBs2bParams(
                subType = route.subType,
                pureDirect = base.pureDirect,
                concertHallActive = hallParams.enabled,
                songProfile = songProfile,
            )
        return base.copy(
            concertHallParams = hallParams,
            crystalClarityParams = CrystalClarityParams.DISABLED,
            bs2bParams = bs2b,
        )
    }

    private fun isHighPriorityCrystalSubType(subType: DeviceSubType): Boolean =
        subType == DeviceSubType.CAR_ANDROID_AUTO ||
            subType == DeviceSubType.HOME_AUDIO_ARC ||
            subType == DeviceSubType.BT_CAR_HIGH_CONF ||
            subType == DeviceSubType.BT_SOUNDBAR_HIGH_CONF

    /**
     * Strict BS2B headphone-only gate:
     * Enabled ONLY on verified BT_HEADPHONES and WIRED_HEADPHONES when not Pure Direct,
     * not running Concert Hall, and not spoken podcast content.
     */
    fun resolveBs2bParams(
        subType: DeviceSubType,
        pureDirect: Boolean,
        concertHallActive: Boolean,
        songProfile: SongAcousticProfile,
    ): Bs2bParams {
        val isHeadphone =
            subType == DeviceSubType.BT_HEADPHONES || subType == DeviceSubType.WIRED_HEADPHONES
        return if (isHeadphone && !pureDirect && !concertHallActive && songProfile != SongAcousticProfile.PODCAST_SPEECH) {
            Bs2bParams.HEADPHONE_SUBTLE
        } else {
            Bs2bParams.DISABLED
        }
    }

    /**
     * Resolves sanitized Crystal Clarity v2 DSP parameters:
     *  - Explicit `"ON"` engages on EVERY route.
     *  - Explicit `"OFF"` disables everywhere (until route changes).
     *  - `"AUTO"` in Auto mode gives top-most priority to `CAR_ANDROID_AUTO`, `HOME_AUDIO_ARC`,
     *    high-confidence `BT_CAR_HIGH_CONF`, and high-confidence `BT_SOUNDBAR_HIGH_CONF`.
     *  - Bluetooth A2DP routes automatically lock true-peak ceiling to `-1.0 dBTP` to prevent
     *    SBC/AAC encoder inter-sample clipping; wired/USB/speaker/HDMI ARC use `-0.3 dBTP`.
     */
    fun resolveCrystalClarityParams(
        route: ActiveAudioRoute,
        songProfile: SongAcousticProfile,
        crystalOverride: String,
        isAutoMode: Boolean,
        intensity: CrystalIntensity = CrystalIntensity.STUDIO,
    ): CrystalClarityParams {
        val shouldEnable =
            when {
                crystalOverride == CRYSTAL_OVERRIDE_ON -> true
                crystalOverride == CRYSTAL_OVERRIDE_OFF -> false
                isAutoMode && isHighPriorityCrystalSubType(route.subType) -> true
                else -> false
            }
        if (!shouldEnable) return CrystalClarityParams.DISABLED
        val isPodcast = songProfile == SongAcousticProfile.PODCAST_SPEECH
        val isMonoSpeaker = route.subType == DeviceSubType.SPEAKER_MONO
        val isBluetooth = route.category == AudioRouteCategory.BLUETOOTH
        val ceilingDbtp =
            if (isBluetooth) {
                CrystalClarityParams.BT_CEILING_DBTP
            } else {
                CrystalClarityParams.WIRED_CEILING_DBTP
            }
        val ceilingLin =
            if (isBluetooth) {
                CrystalClarityParams.BT_CEILING_LINEAR
            } else {
                CrystalClarityParams.MAX_CEILING_LINEAR
            }

        val mudScale =
            when (intensity) {
                CrystalIntensity.LIGHT -> 0.50f
                CrystalIntensity.STUDIO -> 0.90f
                CrystalIntensity.EXTREME -> 1.35f
            }
        val presScale =
            when (intensity) {
                CrystalIntensity.LIGHT -> 0.50f
                CrystalIntensity.STUDIO -> 0.85f
                CrystalIntensity.EXTREME -> 1.25f
            }
        val airScale =
            when (intensity) {
                CrystalIntensity.LIGHT -> 0.50f
                CrystalIntensity.STUDIO -> 0.90f
                CrystalIntensity.EXTREME -> 1.20f
            }
        val driveOffsetDb =
            when (intensity) {
                CrystalIntensity.LIGHT -> -2.0f
                CrystalIntensity.STUDIO -> -0.6f
                CrystalIntensity.EXTREME -> 2.1f
            }
        val midVocalLiftDb =
            when (intensity) {
                CrystalIntensity.LIGHT -> 0.8f
                CrystalIntensity.STUDIO -> 2.0f
                CrystalIntensity.EXTREME -> 3.8f
            }
        val sideVocalDuckDb =
            if (isMonoSpeaker) {
                0f
            } else {
                when (intensity) {
                    CrystalIntensity.LIGHT -> 0.0f
                    CrystalIntensity.STUDIO -> -1.6f
                    CrystalIntensity.EXTREME -> -4.0f
                }
            }
        val upwardCompMaxDb =
            when (intensity) {
                CrystalIntensity.LIGHT -> 1.4f
                CrystalIntensity.STUDIO -> 3.2f
                CrystalIntensity.EXTREME -> 6.8f
            }
        val harshnessMaxCutDb =
            when (intensity) {
                CrystalIntensity.LIGHT -> 1.5f
                CrystalIntensity.STUDIO -> 3.0f
                CrystalIntensity.EXTREME -> 4.5f
            }
        val deEsserMaxCutDb =
            when (intensity) {
                CrystalIntensity.LIGHT -> 2.4f
                CrystalIntensity.STUDIO -> 3.5f
                CrystalIntensity.EXTREME -> 4.8f
            }

        val raw =
            when (route.subType) {
                DeviceSubType.CAR_ANDROID_AUTO,
                DeviceSubType.BT_CAR_HIGH_CONF,
                ->
                    CrystalClarityParams(
                        enabled = true,
                        intensity = intensity,
                        subSonicCutHz = 40f,
                        mudCutHz = 210f,
                        mudCutDb = -3.0f * mudScale,
                        mudCutQ = 1.1f,
                        vocalCoreLowHz = 220f,
                        vocalCoreHighHz = 4500f,
                        midVocalLiftDb = midVocalLiftDb,
                        sideVocalDuckDb = sideVocalDuckDb,
                        upwardCompMaxDb = upwardCompMaxDb,
                        harshnessMaxCutDb = harshnessMaxCutDb,
                        midPresenceHz = 3200f,
                        midPresenceDb = 3.6f * presScale,
                        midPresenceQ = 0.95f,
                        sidePresenceDb = 1.0f * presScale,
                        airShelfHz = 10500f,
                        airShelfDb = 2.4f * airScale,
                        deEsserMaxCutDb = deEsserMaxCutDb,
                        makeupDriveDb = (if (isPodcast) 1.8f else 3.0f) + if (isPodcast) 0f else driveOffsetDb,
                        lookaheadMs = CrystalClarityParams.DEFAULT_LOOKAHEAD_MS,
                        truePeakCeilingDbtp = ceilingDbtp,
                        ceilingLinear = ceilingLin,
                    )

                DeviceSubType.HOME_AUDIO_ARC,
                DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
                ->
                    CrystalClarityParams(
                        enabled = true,
                        intensity = intensity,
                        subSonicCutHz = 38f,
                        mudCutHz = 230f,
                        mudCutDb = -2.4f * mudScale,
                        mudCutQ = 1.1f,
                        vocalCoreLowHz = 220f,
                        vocalCoreHighHz = 4500f,
                        midVocalLiftDb = midVocalLiftDb,
                        sideVocalDuckDb = sideVocalDuckDb,
                        upwardCompMaxDb = upwardCompMaxDb,
                        harshnessMaxCutDb = harshnessMaxCutDb,
                        midPresenceHz = 3000f,
                        midPresenceDb = 3.2f * presScale,
                        midPresenceQ = 0.95f,
                        sidePresenceDb = 1.0f * presScale,
                        airShelfHz = 10500f,
                        airShelfDb = 2.6f * airScale,
                        deEsserMaxCutDb = deEsserMaxCutDb,
                        makeupDriveDb = (if (isPodcast) 1.8f else 2.8f) + if (isPodcast) 0f else driveOffsetDb,
                        lookaheadMs = CrystalClarityParams.DEFAULT_LOOKAHEAD_MS,
                        truePeakCeilingDbtp = ceilingDbtp,
                        ceilingLinear = ceilingLin,
                    )

                DeviceSubType.SPEAKER_STEREO,
                DeviceSubType.SPEAKER_MONO,
                ->
                    CrystalClarityParams(
                        enabled = true,
                        intensity = intensity,
                        subSonicCutHz = 70f,
                        mudCutHz = 225f,
                        mudCutDb = -2.8f * mudScale,
                        mudCutQ = 1.1f,
                        vocalCoreLowHz = 220f,
                        vocalCoreHighHz = 4500f,
                        midVocalLiftDb = midVocalLiftDb,
                        sideVocalDuckDb = sideVocalDuckDb,
                        upwardCompMaxDb = upwardCompMaxDb,
                        harshnessMaxCutDb = harshnessMaxCutDb,
                        midPresenceHz = 3100f,
                        midPresenceDb = 3.4f * presScale,
                        midPresenceQ = 0.95f,
                        sidePresenceDb = if (isMonoSpeaker) 0f else 0.8f * presScale,
                        airShelfHz = 10500f,
                        airShelfDb = 2.2f * airScale,
                        deEsserMaxCutDb = deEsserMaxCutDb,
                        makeupDriveDb = (if (isPodcast) 1.8f else 2.8f) + if (isPodcast) 0f else driveOffsetDb,
                        lookaheadMs = CrystalClarityParams.DEFAULT_LOOKAHEAD_MS,
                        truePeakCeilingDbtp = ceilingDbtp,
                        ceilingLinear = ceilingLin,
                        speakerExcursionGuard = true,
                    )

                DeviceSubType.BT_HEADPHONES,
                DeviceSubType.WIRED_HEADPHONES,
                DeviceSubType.USB_DAC,
                DeviceSubType.BT_GENERIC,
                ->
                    CrystalClarityParams(
                        enabled = true,
                        intensity = intensity,
                        subSonicCutHz = 35f,
                        mudCutHz = 220f,
                        mudCutDb = -2.2f * mudScale,
                        mudCutQ = 1.1f,
                        vocalCoreLowHz = 220f,
                        vocalCoreHighHz = 4500f,
                        midVocalLiftDb = midVocalLiftDb,
                        sideVocalDuckDb = sideVocalDuckDb,
                        upwardCompMaxDb = upwardCompMaxDb,
                        harshnessMaxCutDb = harshnessMaxCutDb,
                        midPresenceHz = 3100f,
                        midPresenceDb = 2.8f * presScale,
                        midPresenceQ = 0.95f,
                        sidePresenceDb = 1.0f * presScale,
                        airShelfHz = 11000f,
                        airShelfDb = 2.2f * airScale,
                        deEsserMaxCutDb = deEsserMaxCutDb,
                        makeupDriveDb = (if (isPodcast) 1.8f else 2.4f) + if (isPodcast) 0f else driveOffsetDb,
                        lookaheadMs = CrystalClarityParams.DEFAULT_LOOKAHEAD_MS,
                        truePeakCeilingDbtp = ceilingDbtp,
                        ceilingLinear = ceilingLin,
                    )
            }
        return raw.sanitized()
    }

    /**
     * Resolves sanitized Concert Hall DSP parameters for the universal 6-route acoustic matrix.
     *
     * Global hard-bypass overrides (highest priority): Pure Direct active, spoken podcasts, or
     * explicit non-Hall manual presets always return [ConcertHallParams.DISABLED].
     */
    fun resolveConcertHallParams(
        route: ActiveAudioRoute,
        songProfile: SongAcousticProfile,
        pureDirect: Boolean,
        dspEnabled: Boolean,
        preset: StudioDspPreset,
        isAutoMode: Boolean,
    ): ConcertHallParams {
        if (pureDirect || songProfile == SongAcousticProfile.PODCAST_SPEECH) {
            return ConcertHallParams.DISABLED
        }
        val raw =
            if (isAutoMode) {
                when (route.category) {
                    AudioRouteCategory.CAR_AUTO ->
                        ConcertHallParams(
                            enabled = true,
                            wetMix = 0.12f,
                            bassCrossoverHz = 180f,
                            preDelayMs = 20f,
                            rt60Seconds = 0.9f,
                            dampingHz = 6500f,
                            earlyMix = 0.50f,
                        )

                    AudioRouteCategory.BLUETOOTH ->
                        ConcertHallParams(
                            enabled = true,
                            wetMix = 0.09f,
                            bassCrossoverHz = 160f,
                            preDelayMs = 22f,
                            rt60Seconds = 1.1f,
                            dampingHz = 7000f,
                            earlyMix = 0.45f,
                        )

                    AudioRouteCategory.WIRED ->
                        ConcertHallParams(
                            enabled = true,
                            wetMix = 0.08f,
                            bassCrossoverHz = 160f,
                            preDelayMs = 20f,
                            rt60Seconds = 1.0f,
                            dampingHz = 7200f,
                            earlyMix = 0.45f,
                        )

                    AudioRouteCategory.SPEAKER ->
                        ConcertHallParams(
                            enabled = true,
                            wetMix = 0.06f,
                            bassCrossoverHz = 200f,
                            preDelayMs = 18f,
                            rt60Seconds = 0.6f,
                            dampingHz = 6200f,
                            earlyMix = 0.70f,
                        )

                    AudioRouteCategory.HOME_AUDIO,
                    AudioRouteCategory.USB_DAC,
                    -> ConcertHallParams.DISABLED
                }
            } else {
                if (!dspEnabled || preset != StudioDspPreset.CONCERT_HALL) {
                    ConcertHallParams.DISABLED
                } else {
                    when (route.category) {
                        AudioRouteCategory.SPEAKER ->
                            ConcertHallParams(
                                enabled = true,
                                wetMix = 0.10f,
                                bassCrossoverHz = 195f,
                                preDelayMs = 22f,
                                rt60Seconds = 0.85f,
                                dampingHz = 6500f,
                                earlyMix = 0.45f,
                                midSideWidth = 1.12f,
                            )

                        AudioRouteCategory.CAR_AUTO ->
                            ConcertHallParams(
                                enabled = true,
                                wetMix = 0.14f,
                                bassCrossoverHz = 180f,
                                preDelayMs = 22f,
                                rt60Seconds = 1.1f,
                                dampingHz = 6500f,
                                earlyMix = 0.45f,
                                midSideWidth = 1.12f,
                            )

                        AudioRouteCategory.BLUETOOTH,
                        AudioRouteCategory.WIRED,
                        AudioRouteCategory.HOME_AUDIO,
                        AudioRouteCategory.USB_DAC,
                        ->
                            ConcertHallParams(
                                enabled = true,
                                wetMix = 0.16f,
                                bassCrossoverHz = 165f,
                                preDelayMs = 22f,
                                rt60Seconds = 1.4f,
                                dampingHz = 6500f,
                                earlyMix = 0.45f,
                                midSideWidth = 1.12f,
                            )
                    }
                }
            }
        val baseHall = raw.sanitized()
        return if (baseHall.enabled && route.subType == DeviceSubType.SPEAKER_MONO) {
            baseHall.copy(midSideWidth = 1.0f)
        } else {
            baseHall
        }
    }
}
