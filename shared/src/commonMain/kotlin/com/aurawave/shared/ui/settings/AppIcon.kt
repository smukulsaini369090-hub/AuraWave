package com.aurawave.shared.ui.settings

import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.app_icon_original
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.StringResource

/** Standalone launcher icon definition for AuraWave. */
enum class AppIcon(
    val label: StringResource,
    val isPalestineVariant: Boolean = false,
) {
    ORIGINAL(Res.string.app_icon_original),
    ;

    private fun isInSeason(
        @Suppress("UNUSED_PARAMETER") date: LocalDate,
    ): Boolean = true

    companion object {
        fun fromPreference(value: String): AppIcon = entries.firstOrNull { it.name == value } ?: ORIGINAL

        fun available(
            @Suppress("UNUSED_PARAMETER") regionRestricted: Boolean,
            @Suppress("UNUSED_PARAMETER") selected: AppIcon,
        ): List<AppIcon> = entries.toList()
    }
}
