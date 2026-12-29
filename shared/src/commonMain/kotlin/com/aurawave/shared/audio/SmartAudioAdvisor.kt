/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.audio

import com.aurawave.shared.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class AdvisorDeviceProfile {
    BLUETOOTH_SOUNDBAR,
    TWS_EARBUDS,
    OVER_EAR_HEADPHONES,
    WIRED_OR_USB_DAC,
    CAR_AUDIO,
    PHONE_SPEAKER,
}

enum class ListeningTaste {
    BASS_DRIVEN,
    VOCAL_ACOUSTIC,
    LIVE_WIDE_STAGE,
    NIGHT_LISTENING,
    BALANCED,
}

data class SmartAudioSuggestion(
    val deviceKey: String,
    val deviceLabel: String,
    val deviceProfile: AdvisorDeviceProfile,
    val taste: ListeningTaste,
    val recommendedMode: AudioModeSelection,
    val dismissalCount: Int,
)

data class SmartAudioNotice(
    val deviceLabel: String,
    val mode: AudioModeSelection,
)

data class SmartAudioAdvisorUiState(
    val activeSuggestion: SmartAudioSuggestion? = null,
    val activeNotice: SmartAudioNotice? = null,
)

@Serializable
data class AdvisorDevicePreference(
    val deviceKey: String,
    val approvedMode: String? = null,
    val dismissals: Int = 0,
    val muted: Boolean = false,
)

/**
 * Pure-KMP offline, zero-PII audio recommendation engine.
 * Classifies connected devices into 6 listening profiles, observes passive playback time /
 * spectral hints (~15 s or 2 tracks), recommends a loudness-matched mode with anti-spam
 * cooldowns, and auto-applies approved per-device profiles silently on reconnect.
 */
object SmartAudioAdvisor {
    const val MIN_OBSERVATION_MS: Long = 15_000L
    const val MIN_OBSERVATION_TRACKS: Int = 2
    const val MAX_STORED_DEVICES: Int = 32
    const val DISMISSALS_BEFORE_MUTE_OPTION: Int = 2
    const val LOW_VOLUME_NIGHT_THRESHOLD: Float = 0.28f

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _uiState = MutableStateFlow(SmartAudioAdvisorUiState())
    val uiState: StateFlow<SmartAudioAdvisorUiState> = _uiState.asStateFlow()

    private var observedDeviceKey: String = ""
    private var observedMs: Long = 0L
    private var observedSongIds = LinkedHashSet<String>()
    private var bassVotes: Int = 0
    private var vocalVotes: Int = 0
    private var liveVotes: Int = 0
    private var nightVotes: Int = 0
    private var totalTicks: Int = 0
    private var lastAutoAppliedKey: String = ""
    private val dismissedThisSession = mutableSetOf<String>()

    fun classifyDeviceProfile(route: ActiveAudioRoute): AdvisorDeviceProfile =
        when (route.subType) {
            DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
            DeviceSubType.HOME_AUDIO_ARC,
            -> AdvisorDeviceProfile.BLUETOOTH_SOUNDBAR

            DeviceSubType.BT_HEADPHONES,
            DeviceSubType.BT_GENERIC,
            -> {
                val lower = route.label.lowercase()
                val looksOverEar =
                    lower.contains("over-ear") ||
                        lower.contains("wh-1000") ||
                        lower.contains("quietcomfort") ||
                        lower.contains("qc35") ||
                        lower.contains("qc45") ||
                        lower.contains("nc 700") ||
                        lower.contains("studio") ||
                        lower.contains("hd 6") ||
                        lower.contains("hd6") ||
                        lower.contains("sundara") ||
                        lower.contains("headphone")
                if (looksOverEar) AdvisorDeviceProfile.OVER_EAR_HEADPHONES else AdvisorDeviceProfile.TWS_EARBUDS
            }

            DeviceSubType.WIRED_HEADPHONES,
            DeviceSubType.USB_DAC,
            -> AdvisorDeviceProfile.WIRED_OR_USB_DAC

            DeviceSubType.CAR_ANDROID_AUTO,
            DeviceSubType.BT_CAR_HIGH_CONF,
            -> AdvisorDeviceProfile.CAR_AUDIO

            DeviceSubType.SPEAKER_STEREO,
            DeviceSubType.SPEAKER_MONO,
            -> AdvisorDeviceProfile.PHONE_SPEAKER
        }

    fun inferTaste(
        profile: SongAcousticProfile,
        volumeFraction: Float,
        telemetry: FloatArray?,
    ): ListeningTaste {
        if (volumeFraction in 0.01f..LOW_VOLUME_NIGHT_THRESHOLD) {
            return ListeningTaste.NIGHT_LISTENING
        }
        // Check lightweight DSP telemetry if available: [0]=inPeak, [1]=tp, [3]=lufsM, [10]=subGR, [14]=phaseCorr
        val subGr = telemetry?.getOrNull(10) ?: 0f
        val vocalGr = telemetry?.getOrNull(12) ?: 0f
        val phaseCorr = telemetry?.getOrNull(14) ?: 1f
        return when {
            profile == SongAcousticProfile.BASS_HEAVY || subGr < -4.5f -> ListeningTaste.BASS_DRIVEN
            profile == SongAcousticProfile.LIVE_ACOUSTIC || (phaseCorr < 0.55f && phaseCorr >= -1f) ->
                ListeningTaste.LIVE_WIDE_STAGE
            profile == SongAcousticProfile.PODCAST_SPEECH || vocalGr < -4.0f -> ListeningTaste.VOCAL_ACOUSTIC
            else -> ListeningTaste.BALANCED
        }
    }

    fun recommendMode(
        deviceProfile: AdvisorDeviceProfile,
        taste: ListeningTaste,
    ): AudioModeSelection =
        when (deviceProfile) {
            AdvisorDeviceProfile.WIRED_OR_USB_DAC ->
                when (taste) {
                    ListeningTaste.LIVE_WIDE_STAGE -> AudioModeSelection.CONCERT_HALL
                    ListeningTaste.BASS_DRIVEN -> AudioModeSelection.BASS
                    else -> AudioModeSelection.PURE_DIRECT
                }

            AdvisorDeviceProfile.BLUETOOTH_SOUNDBAR ->
                when (taste) {
                    ListeningTaste.BASS_DRIVEN -> AudioModeSelection.BASS
                    ListeningTaste.LIVE_WIDE_STAGE -> AudioModeSelection.CONCERT_HALL
                    ListeningTaste.VOCAL_ACOUSTIC -> AudioModeSelection.VOCAL
                    ListeningTaste.NIGHT_LISTENING -> AudioModeSelection.AUTO
                    ListeningTaste.BALANCED -> AudioModeSelection.CRYSTAL
                }

            AdvisorDeviceProfile.CAR_AUDIO ->
                when (taste) {
                    ListeningTaste.BASS_DRIVEN -> AudioModeSelection.BASS
                    else -> AudioModeSelection.VOCAL
                }

            AdvisorDeviceProfile.OVER_EAR_HEADPHONES ->
                when (taste) {
                    ListeningTaste.LIVE_WIDE_STAGE -> AudioModeSelection.CONCERT_HALL
                    ListeningTaste.BASS_DRIVEN -> AudioModeSelection.BASS
                    ListeningTaste.VOCAL_ACOUSTIC -> AudioModeSelection.VOCAL
                    else -> AudioModeSelection.CRYSTAL
                }

            AdvisorDeviceProfile.TWS_EARBUDS ->
                when (taste) {
                    ListeningTaste.BASS_DRIVEN -> AudioModeSelection.BASS
                    ListeningTaste.VOCAL_ACOUSTIC -> AudioModeSelection.VOCAL
                    ListeningTaste.LIVE_WIDE_STAGE -> AudioModeSelection.CONCERT_HALL
                    else -> AudioModeSelection.CRYSTAL
                }

            AdvisorDeviceProfile.PHONE_SPEAKER ->
                when (taste) {
                    ListeningTaste.VOCAL_ACOUSTIC -> AudioModeSelection.VOCAL
                    else -> AudioModeSelection.CRYSTAL
                }
        }

    fun onRouteChanged(
        route: ActiveAudioRoute,
        storedJson: String = readStoredJsonSafe(),
        onAutoApplyMode: ((AudioModeSelection) -> Unit)? = null,
    ) {
        if (observedDeviceKey != route.deviceKey) {
            observedDeviceKey = route.deviceKey
            observedMs = 0L
            observedSongIds.clear()
            bassVotes = 0
            vocalVotes = 0
            liveVotes = 0
            nightVotes = 0
            totalTicks = 0
            _uiState.value = _uiState.value.copy(activeSuggestion = null)
        }
        val pref = loadPrefs(storedJson)[route.deviceKey]
        val savedMode = pref?.approvedMode?.let { name -> AudioModeSelection.entries.firstOrNull { it.name == name } }
        if (savedMode != null && lastAutoAppliedKey != route.deviceKey) {
            lastAutoAppliedKey = route.deviceKey
            onAutoApplyMode?.invoke(savedMode)
            val label = route.label.ifBlank { defaultLabelFor(classifyDeviceProfile(route)) }
            _uiState.value = SmartAudioAdvisorUiState(
                activeSuggestion = null,
                activeNotice = SmartAudioNotice(deviceLabel = label, mode = savedMode),
            )
        } else if (savedMode == null) {
            lastAutoAppliedKey = ""
        }
    }

    fun recordPlaybackObservation(
        route: ActiveAudioRoute,
        songId: String?,
        songProfile: SongAcousticProfile,
        volumeFraction: Float,
        deltaMs: Long,
        telemetry: FloatArray? = null,
        storedJson: String = readStoredJsonSafe(),
    ): SmartAudioSuggestion? {
        if (deltaMs <= 0L) return null
        if (observedDeviceKey != route.deviceKey) {
            onRouteChanged(route, storedJson)
        }
        if (route.deviceKey in dismissedThisSession) return null
        val pref = loadPrefs(storedJson)[route.deviceKey]
        if (pref?.approvedMode != null || pref?.muted == true) return null

        observedMs += deltaMs
        if (!songId.isNullOrBlank()) {
            observedSongIds.add(songId)
        }
        when (inferTaste(songProfile, volumeFraction, telemetry)) {
            ListeningTaste.BASS_DRIVEN -> bassVotes++
            ListeningTaste.VOCAL_ACOUSTIC -> vocalVotes++
            ListeningTaste.LIVE_WIDE_STAGE -> liveVotes++
            ListeningTaste.NIGHT_LISTENING -> nightVotes++
            ListeningTaste.BALANCED -> Unit
        }
        totalTicks++

        val ready = observedMs >= MIN_OBSERVATION_MS || observedSongIds.size >= MIN_OBSERVATION_TRACKS
        if (!ready) return null
        if (_uiState.value.activeSuggestion?.deviceKey == route.deviceKey) {
            return _uiState.value.activeSuggestion
        }

        val deviceProfile = classifyDeviceProfile(route)
        val taste = dominantTaste()
        val suggestion =
            SmartAudioSuggestion(
                deviceKey = route.deviceKey,
                deviceLabel = route.label.ifBlank { defaultLabelFor(deviceProfile) },
                deviceProfile = deviceProfile,
                taste = taste,
                recommendedMode = recommendMode(deviceProfile, taste),
                dismissalCount = pref?.dismissals ?: 0,
            )
        _uiState.value = _uiState.value.copy(activeSuggestion = suggestion)
        return suggestion
    }

    fun approveSuggestion(
        suggestion: SmartAudioSuggestion,
        storedJson: String = readStoredJsonSafe(),
        onPersistJson: (String) -> Unit = ::writeStoredJsonSafe,
        onEnableEnhancedEngine: () -> Unit = {
            runCatching { Settings.shared.routeAudioToSoundBrain = true }.onFailure { }
        },
        onApplyMode: (AudioModeSelection) -> Unit = AudiophileAutopilot::selectAudioMode,
    ) {
        val map = LinkedHashMap(loadPrefs(storedJson))
        map.remove(suggestion.deviceKey)
        map[suggestion.deviceKey] =
            AdvisorDevicePreference(
                deviceKey = suggestion.deviceKey,
                approvedMode = suggestion.recommendedMode.name,
                dismissals = 0,
                muted = false,
            )
        trimToLimit(map)
        onPersistJson(encodePrefs(map))
        dismissedThisSession.remove(suggestion.deviceKey)
        lastAutoAppliedKey = suggestion.deviceKey
        onEnableEnhancedEngine()
        onApplyMode(suggestion.recommendedMode)
        _uiState.value =
            SmartAudioAdvisorUiState(
                activeSuggestion = null,
                activeNotice = SmartAudioNotice(suggestion.deviceLabel, suggestion.recommendedMode),
            )
    }

    fun dismissSuggestion(
        deviceKey: String,
        neverAskAgain: Boolean = false,
        storedJson: String = readStoredJsonSafe(),
        onPersistJson: (String) -> Unit = ::writeStoredJsonSafe,
    ) {
        dismissedThisSession.add(deviceKey)
        val map = LinkedHashMap(loadPrefs(storedJson))
        val prev = map.remove(deviceKey)
        val nextDismissals = (prev?.dismissals ?: 0) + 1
        map[deviceKey] =
            AdvisorDevicePreference(
                deviceKey = deviceKey,
                approvedMode = prev?.approvedMode,
                dismissals = nextDismissals,
                muted = neverAskAgain || (prev?.muted == true),
            )
        trimToLimit(map)
        onPersistJson(encodePrefs(map))
        if (_uiState.value.activeSuggestion?.deviceKey == deviceKey) {
            _uiState.value = _uiState.value.copy(activeSuggestion = null)
        }
    }

    fun dismissNotice() {
        _uiState.value = _uiState.value.copy(activeNotice = null)
    }

    fun clearSessionStateForTest() {
        observedDeviceKey = ""
        observedMs = 0L
        observedSongIds.clear()
        bassVotes = 0
        vocalVotes = 0
        liveVotes = 0
        nightVotes = 0
        totalTicks = 0
        lastAutoAppliedKey = ""
        dismissedThisSession.clear()
        _uiState.value = SmartAudioAdvisorUiState()
    }

    fun loadPrefs(raw: String): LinkedHashMap<String, AdvisorDevicePreference> {
        val out = LinkedHashMap<String, AdvisorDevicePreference>()
        if (raw.isBlank()) return out
        val decoded = runCatching { json.decodeFromString<List<AdvisorDevicePreference>>(raw) }.getOrNull() ?: return out
        decoded.takeLast(MAX_STORED_DEVICES).forEach { entry ->
            if (entry.deviceKey.isNotBlank()) out[entry.deviceKey] = entry
        }
        return out
    }

    fun encodePrefs(map: Map<String, AdvisorDevicePreference>): String =
        json.encodeToString(map.values.toList())

    private fun trimToLimit(map: MutableMap<String, AdvisorDevicePreference>) {
        while (map.size > MAX_STORED_DEVICES) {
            val first = map.entries.iterator().next().key
            map.remove(first)
        }
    }

    private fun dominantTaste(): ListeningTaste {
        val maxVote = maxOf(bassVotes, vocalVotes, liveVotes, nightVotes)
        if (maxVote == 0 || totalTicks == 0) return ListeningTaste.BALANCED
        return when (maxVote) {
            nightVotes -> ListeningTaste.NIGHT_LISTENING
            bassVotes -> ListeningTaste.BASS_DRIVEN
            liveVotes -> ListeningTaste.LIVE_WIDE_STAGE
            else -> ListeningTaste.VOCAL_ACOUSTIC
        }
    }

    private fun defaultLabelFor(profile: AdvisorDeviceProfile): String =
        when (profile) {
            AdvisorDeviceProfile.BLUETOOTH_SOUNDBAR -> "Bluetooth Soundbar"
            AdvisorDeviceProfile.TWS_EARBUDS -> "TWS Earbuds"
            AdvisorDeviceProfile.OVER_EAR_HEADPHONES -> "Headphones"
            AdvisorDeviceProfile.WIRED_OR_USB_DAC -> "Wired Audio"
            AdvisorDeviceProfile.CAR_AUDIO -> "Car Audio"
            AdvisorDeviceProfile.PHONE_SPEAKER -> "Phone Speaker"
        }

    private fun readStoredJsonSafe(): String =
        runCatching { Settings.shared.smartAudioAdvisorJson }.getOrDefault("")

    private fun writeStoredJsonSafe(encoded: String) {
        runCatching { Settings.shared.smartAudioAdvisorJson = encoded }.onFailure { }
    }
}
