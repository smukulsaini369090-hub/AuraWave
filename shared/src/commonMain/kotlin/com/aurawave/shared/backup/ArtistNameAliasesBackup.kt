package com.aurawave.shared.backup

import com.aurawave.shared.constants.ArtistNameAliasesJsonKey
import com.aurawave.shared.settings.ArtistNameAliases
import com.aurawave.shared.settings.PortableSetting
import com.aurawave.shared.settings.PortableSettings
import com.aurawave.shared.settings.SettingType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun PortableSettings?.withLegacyArtistNameAliases(serialized: String): PortableSettings {
    val aliases = ArtistNameAliases.deserialize(serialized)
    val settings = this ?: PortableSettings(entries = emptyList())
    return settings.copy(
        entries =
            settings.entries.filterNot { it.key == ArtistNameAliasesJsonKey } +
                PortableSetting(ArtistNameAliasesJsonKey, SettingType.STRING, Json.encodeToString(aliases)),
    )
}
