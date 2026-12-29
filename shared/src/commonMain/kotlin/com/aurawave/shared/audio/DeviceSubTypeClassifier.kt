/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class DeviceSubType {
    CAR_ANDROID_AUTO,
    BT_CAR_HIGH_CONF,
    BT_SOUNDBAR_HIGH_CONF,
    BT_HEADPHONES,
    WIRED_HEADPHONES,
    HOME_AUDIO_ARC,
    USB_DAC,
    SPEAKER_STEREO,
    SPEAKER_MONO,
    BT_GENERIC,
}

enum class DeviceAudioChoice {
    AUTO,
    CRYSTAL_ON,
    CRYSTAL_OFF,
    CONCERT_HALL,
    PURE_DIRECT,
    FLAT,
    VOCAL,
    BASS,
}

@Serializable
data class DeviceAudioMemoryEntry(
    val key: String,
    val choice: String,
    val crystalIntensity: String? = null,
    val autoEqProfile: SavedDeviceEqProfile? = null,
    val autoEqEnabled: Boolean = true,
    val roomEqProfile: SavedDeviceEqProfile? = null,
    val roomEqEnabled: Boolean = true,
)

private val HEADPHONE_REGEX =
    Regex(
        """(\b(buds\w*|airpods\w*|galaxy\s+buds\w*|pods\w*|ear|earbuds?\w*|earphones?\w*|headphones?\w*|headset\w*|quietcomfort|qc35|qc45|nc\s*700|tws|airdopes\w*|nirvana\w*|rockerz\w*|neckband|iem|xm[3456])\b|\bw[hf]-)""",
        RegexOption.IGNORE_CASE,
    )

private val BT_CAR_REGEX =
    Regex(
        """\b(car\s+audio|carplay|android\s+auto|handsfree\s+link|myford|ford\s+sync|uconnect|mychevy|hyundai|maruti|suzuki|tata|mahindra|kia|honda|toyota|skoda|volkswagen|mg\s+motor|bmw|mercedes|audi|nissan|renault)\b""",
        RegexOption.IGNORE_CASE,
    )

private val EARBUD_REGEX =
    Regex(
        """(\b(buds\w*|airpods\w*|pods\w*|earbuds?\w*|earphones?\w*|tws|airdopes\w*|neckband|iem)\b|\bwf-)""",
        RegexOption.IGNORE_CASE,
    )

private val OVER_EAR_HEADPHONE_REGEX =
    Regex(
        """(\b(airpods\s+max|headphones?\w*|headset\w*|quietcomfort|qc35|qc45|nc\s*700|over[\s-]?ear|on[\s-]?ear)\b|\bwh-)""",
        RegexOption.IGNORE_CASE,
    )

private val BT_SOUNDBAR_REGEX =
    Regex(
        """(\b(soundbar|sound\s+bar|juke\s*bar|gosurround|mivi\s+fort|cinema\s+sb\w*|bose\s+soundbar|bose\s+smart|jbl\s+bar|lg\s+sn\w*|lg\s+sp\w*|lg\s+s\d\w*|hw-[qsb]\w*|sonos|ht-[sa]\w*|harman\s+kardon\s+soundsticks|harman\s+kardon\s+aura|marshall|partybox|boombox|home\s+theater|avr|bar\s+\d{3,4}\w*)\b|\bsony\s+ht-|\bbar\s+[59]\.)""",
        RegexOption.IGNORE_CASE,
    )

const val DEVICE_CLASS_SOUNDBAR = 0
const val DEVICE_CLASS_EARBUDS = 1
const val DEVICE_CLASS_OVER_EAR = 2
const val DEVICE_CLASS_CAR = 3
const val DEVICE_CLASS_WIRED_DAC = 4
const val DEVICE_CLASS_PHONE_SPEAKER = 5
const val DEVICE_CLASS_BT_GENERIC = 6

/**
 * Maps an [ActiveAudioRoute] to SoundBrain's `DeviceAcousticClass` ordinal (`0..6`).
 * Purely acoustic/form-factor classification with zero model/brand hardcoding.
 */
fun ActiveAudioRoute.toSoundBrainDeviceClassId(): Int = toSoundBrainDeviceClassId(subType, label)

fun toSoundBrainDeviceClassId(
    subType: DeviceSubType,
    rawProductName: String,
): Int =
    when (subType) {
        DeviceSubType.BT_SOUNDBAR_HIGH_CONF,
        DeviceSubType.HOME_AUDIO_ARC,
        -> DEVICE_CLASS_SOUNDBAR

        DeviceSubType.BT_HEADPHONES -> {
            val clean = normalizeDeviceName(rawProductName)
            when {
                clean.contains("airpods max") -> DEVICE_CLASS_OVER_EAR
                EARBUD_REGEX.containsMatchIn(clean) -> DEVICE_CLASS_EARBUDS
                OVER_EAR_HEADPHONE_REGEX.containsMatchIn(clean) -> DEVICE_CLASS_OVER_EAR
                else -> DEVICE_CLASS_EARBUDS
            }
        }

        DeviceSubType.CAR_ANDROID_AUTO,
        DeviceSubType.BT_CAR_HIGH_CONF,
        -> DEVICE_CLASS_CAR

        DeviceSubType.USB_DAC,
        DeviceSubType.WIRED_HEADPHONES,
        -> DEVICE_CLASS_WIRED_DAC

        DeviceSubType.SPEAKER_STEREO,
        DeviceSubType.SPEAKER_MONO,
        -> DEVICE_CLASS_PHONE_SPEAKER

        DeviceSubType.BT_GENERIC -> DEVICE_CLASS_BT_GENERIC
    }

private val WHITESPACE_REGEX = Regex("""\s+""")
private val CONTROL_CHARS_REGEX = Regex("""[\u0000-\u001F\u007F]""")

fun defaultSubTypeForCategory(category: AudioRouteCategory): DeviceSubType =
    when (category) {
        AudioRouteCategory.CAR_AUTO -> DeviceSubType.CAR_ANDROID_AUTO
        AudioRouteCategory.HOME_AUDIO -> DeviceSubType.HOME_AUDIO_ARC
        AudioRouteCategory.USB_DAC -> DeviceSubType.USB_DAC
        AudioRouteCategory.WIRED -> DeviceSubType.WIRED_HEADPHONES
        AudioRouteCategory.SPEAKER -> DeviceSubType.SPEAKER_STEREO
        AudioRouteCategory.BLUETOOTH -> DeviceSubType.BT_GENERIC
    }

/**
 * Pure-KMP zero-permission device sub-type classifier.
 *
 * Strict Bluetooth precedence prevents misclassifying headphones as speakers/cars:
 *  1. Headphone allow-list / block-list FIRST (e.g. "Bose QC45" -> BT_HEADPHONES).
 *  2. High-confidence BT Car tokens SECOND (never bare "bose"/"harman").
 *  3. High-confidence BT Soundbar / speaker tokens THIRD.
 *  4. Ambiguous/blank names safely fall back to BT_GENERIC.
 */
fun classifyDeviceSubType(
    category: AudioRouteCategory,
    rawProductName: String,
    speakerIsMono: Boolean = false,
): DeviceSubType =
    when (category) {
        AudioRouteCategory.CAR_AUTO -> DeviceSubType.CAR_ANDROID_AUTO
        AudioRouteCategory.HOME_AUDIO -> DeviceSubType.HOME_AUDIO_ARC
        AudioRouteCategory.USB_DAC -> DeviceSubType.USB_DAC
        AudioRouteCategory.WIRED -> DeviceSubType.WIRED_HEADPHONES
        AudioRouteCategory.SPEAKER -> if (speakerIsMono) DeviceSubType.SPEAKER_MONO else DeviceSubType.SPEAKER_STEREO
        AudioRouteCategory.BLUETOOTH -> {
            val clean = normalizeDeviceName(rawProductName)
            when {
                clean.isBlank() -> DeviceSubType.BT_GENERIC
                HEADPHONE_REGEX.containsMatchIn(clean) -> DeviceSubType.BT_HEADPHONES
                BT_CAR_REGEX.containsMatchIn(clean) -> DeviceSubType.BT_CAR_HIGH_CONF
                BT_SOUNDBAR_REGEX.containsMatchIn(clean) -> DeviceSubType.BT_SOUNDBAR_HIGH_CONF
                else -> DeviceSubType.BT_GENERIC
            }
        }
    }

fun normalizeDeviceName(rawProductName: String): String =
    rawProductName
        .replace(CONTROL_CHARS_REGEX, " ")
        .trim()
        .lowercase()
        .replace(WHITESPACE_REGEX, " ")

/**
 * Produces a stable, reconnect-safe device key without ever using ephemeral `AudioDeviceInfo.id`.
 */
fun buildStableDeviceKey(
    category: AudioRouteCategory,
    rawProductName: String,
): String {
    if (category == AudioRouteCategory.SPEAKER) return "${category.name}:default"
    val normalized = normalizeDeviceName(rawProductName).take(MAX_DEVICE_KEY_NAME_LEN).trim()
    return if (normalized.isNotBlank()) {
        "${category.name}:$normalized"
    } else {
        "${category.name}:default"
    }
}

private const val MAX_DEVICE_KEY_NAME_LEN = 40
const val MAX_DEVICE_MEMORY_ENTRIES = 32

private val deviceMemoryJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

/**
 * Pure-KMP LRU-capped (max 32 entries) per-device audio preference store serialized as JSON
 * inside DataStore (zero Room migrations). Oldest entry sits at index 0; most-recently-used at the end.
 */
object DeviceAudioMemoryStore {
    fun decode(rawJson: String): List<DeviceAudioMemoryEntry> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            deviceMemoryJson
                .decodeFromString<List<DeviceAudioMemoryEntry>>(rawJson)
                .filter { entry ->
                    entry.key.isNotBlank() && DeviceAudioChoice.entries.any { it.name == entry.choice }
                }.takeLast(MAX_DEVICE_MEMORY_ENTRIES)
        }.getOrDefault(emptyList())
    }

    fun encode(entries: List<DeviceAudioMemoryEntry>): String =
        runCatching {
            deviceMemoryJson.encodeToString(entries.takeLast(MAX_DEVICE_MEMORY_ENTRIES))
        }.getOrDefault("[]")

    fun lookup(
        rawJson: String,
        deviceKey: String,
    ): DeviceAudioChoice? {
        if (deviceKey.isBlank()) return null
        val match = decode(rawJson).lastOrNull { it.key == deviceKey } ?: return null
        return DeviceAudioChoice.entries.firstOrNull { it.name == match.choice }
    }

    fun lookupCrystalIntensity(
        rawJson: String,
        deviceKey: String,
    ): CrystalIntensity? {
        if (deviceKey.isBlank()) return null
        val raw = decode(rawJson).lastOrNull { it.key == deviceKey }?.crystalIntensity ?: return null
        return CrystalIntensity.entries.firstOrNull { it.name == raw }
    }

    fun lookupEntry(
        rawJson: String,
        deviceKey: String,
    ): DeviceAudioMemoryEntry? {
        if (deviceKey.isBlank()) return null
        return decode(rawJson).lastOrNull { it.key == deviceKey }
    }

    fun upsert(
        rawJson: String,
        deviceKey: String,
        choice: DeviceAudioChoice,
        crystalIntensity: CrystalIntensity? = null,
        maxEntries: Int = MAX_DEVICE_MEMORY_ENTRIES,
    ): String {
        if (deviceKey.isBlank()) return rawJson
        val limit = maxEntries.coerceAtLeast(1)
        val decoded = decode(rawJson)
        val existing = decoded.lastOrNull { it.key == deviceKey }
        val filtered = decoded.filterNot { it.key == deviceKey }.toMutableList()
        filtered.add(
            DeviceAudioMemoryEntry(
                key = deviceKey,
                choice = choice.name,
                crystalIntensity = (crystalIntensity?.name ?: existing?.crystalIntensity),
                autoEqProfile = existing?.autoEqProfile,
                autoEqEnabled = existing?.autoEqEnabled ?: true,
                roomEqProfile = existing?.roomEqProfile,
                roomEqEnabled = existing?.roomEqEnabled ?: true,
            ),
        )
        val trimmed = if (filtered.size > limit) filtered.takeLast(limit) else filtered
        return encode(trimmed)
    }

    fun upsertCrystalIntensity(
        rawJson: String,
        deviceKey: String,
        intensity: CrystalIntensity,
        maxEntries: Int = MAX_DEVICE_MEMORY_ENTRIES,
    ): String {
        if (deviceKey.isBlank()) return rawJson
        val limit = maxEntries.coerceAtLeast(1)
        val decoded = decode(rawJson)
        val existing = decoded.lastOrNull { it.key == deviceKey }
        val existingChoice = existing?.choice ?: DeviceAudioChoice.AUTO.name
        val filtered = decoded.filterNot { it.key == deviceKey }.toMutableList()
        filtered.add(
            DeviceAudioMemoryEntry(
                key = deviceKey,
                choice = existingChoice,
                crystalIntensity = intensity.name,
                autoEqProfile = existing?.autoEqProfile,
                autoEqEnabled = existing?.autoEqEnabled ?: true,
                roomEqProfile = existing?.roomEqProfile,
                roomEqEnabled = existing?.roomEqEnabled ?: true,
            ),
        )
        val trimmed = if (filtered.size > limit) filtered.takeLast(limit) else filtered
        return encode(trimmed)
    }

    fun upsertAutoEq(
        rawJson: String,
        deviceKey: String,
        profile: SavedDeviceEqProfile?,
        enabled: Boolean = true,
        maxEntries: Int = MAX_DEVICE_MEMORY_ENTRIES,
    ): String =
        updateEntry(rawJson, deviceKey, maxEntries) { existing ->
            existing.copy(autoEqProfile = profile, autoEqEnabled = enabled)
        }

    fun upsertRoomEq(
        rawJson: String,
        deviceKey: String,
        profile: SavedDeviceEqProfile?,
        enabled: Boolean = true,
        maxEntries: Int = MAX_DEVICE_MEMORY_ENTRIES,
    ): String =
        updateEntry(rawJson, deviceKey, maxEntries) { existing ->
            existing.copy(roomEqProfile = profile, roomEqEnabled = enabled)
        }

    private fun updateEntry(
        rawJson: String,
        deviceKey: String,
        maxEntries: Int,
        transform: (DeviceAudioMemoryEntry) -> DeviceAudioMemoryEntry,
    ): String {
        if (deviceKey.isBlank()) return rawJson
        val limit = maxEntries.coerceAtLeast(1)
        val decoded = decode(rawJson)
        val existing =
            decoded.lastOrNull { it.key == deviceKey }
                ?: DeviceAudioMemoryEntry(key = deviceKey, choice = DeviceAudioChoice.AUTO.name)
        val filtered = decoded.filterNot { it.key == deviceKey }.toMutableList()
        filtered.add(transform(existing))
        val trimmed = if (filtered.size > limit) filtered.takeLast(limit) else filtered
        return encode(trimmed)
    }
}

/**
 * Reactive KMP state of the active device's AutoEQ & Room EQ correction layers.
 * Read lock-free from [com.aurawave.android.playback.EqualizerAudioProcessor] without touching DataStore per PCM block.
 */
data class ActiveDeviceCalibration(
    val deviceKey: String = "",
    val deviceLabel: String = "",
    val autoEqProfile: SavedDeviceEqProfile? = null,
    val autoEqEnabled: Boolean = true,
    val roomEqProfile: SavedDeviceEqProfile? = null,
    val roomEqEnabled: Boolean = true,
) {
    val hasActiveCorrection: Boolean
        get() = (autoEqEnabled && autoEqProfile != null && autoEqProfile.bands.isNotEmpty()) ||
            (roomEqEnabled && roomEqProfile != null && roomEqProfile.bands.isNotEmpty())

    val activeProfileCount: Int
        get() =
            (if (autoEqEnabled && autoEqProfile != null) 1 else 0) +
                (if (roomEqEnabled && roomEqProfile != null) 1 else 0)
}

object DeviceCalibrationStore {
    private val _state = MutableStateFlow(ActiveDeviceCalibration())
    val state: StateFlow<ActiveDeviceCalibration> = _state.asStateFlow()

    @kotlin.concurrent.Volatile
    private var cachedComposite: Pair<ActiveDeviceCalibration, com.aurawave.shared.equalizer.EqualizerProfile?> =
        ActiveDeviceCalibration() to null

    fun syncForDevice(
        deviceKey: String,
        deviceLabel: String,
        rawMemoryJson: String,
    ) {
        val entry = DeviceAudioMemoryStore.lookupEntry(rawMemoryJson, deviceKey)
        val next =
            ActiveDeviceCalibration(
                deviceKey = deviceKey,
                deviceLabel = deviceLabel.ifBlank { deviceKey },
                autoEqProfile = entry?.autoEqProfile,
                autoEqEnabled = entry?.autoEqEnabled ?: true,
                roomEqProfile = entry?.roomEqProfile,
                roomEqEnabled = entry?.roomEqEnabled ?: true,
            )
        if (_state.value != next) {
            _state.value = next
        }
    }

    /**
     * Returns the composed per-device EqualizerProfile (Room EQ speaker correction + AutoEQ curve)
     * with safe combined preamp clamped to `[-18, +6] dB`, or `null` if bypassed/empty.
     * Cached by reference so audio threads allocate zero objects in steady state.
     */
    fun activeCompositeProfile(): com.aurawave.shared.equalizer.EqualizerProfile? {
        val snap = _state.value
        val cached = cachedComposite
        if (cached.first === snap) return cached.second
        val room = snap.roomEqProfile?.takeIf { snap.roomEqEnabled && it.bands.isNotEmpty() }
        val auto = snap.autoEqProfile?.takeIf { snap.autoEqEnabled && it.bands.isNotEmpty() }
        val composed =
            when {
                room == null && auto == null -> null
                else -> {
                    val bands =
                        buildList {
                            room?.bands?.forEach { add(it.toParametricBand()) }
                            auto?.bands?.forEach { add(it.toParametricBand()) }
                        }
                    val combinedPreamp =
                        ((room?.preampDb ?: 0.0) + (auto?.preampDb ?: 0.0))
                            .coerceIn(MIN_AUTOEQ_PREAMP_DB, MAX_AUTOEQ_PREAMP_DB)
                    val label =
                        listOfNotNull(room?.name, auto?.name)
                            .joinToString(" + ")
                            .ifBlank { "Device EQ" }
                    com.aurawave.shared.equalizer.EqualizerProfile(
                        id = "device_cal_${snap.deviceKey}",
                        name = label,
                        bands = bands,
                        preamp = combinedPreamp,
                        source = if (room != null && auto != null) "Room+AutoEQ" else (room?.source ?: auto?.source ?: "DeviceEQ"),
                        outputGainDb = 0.0,
                    )
                }
            }
        cachedComposite = snap to composed
        return composed
    }
}
