/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.shared.ui.settings

import androidx.compose.runtime.Composable
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.settings_home_section_dynamic
import com.aurawave.shared.generated.resources.settings_home_section_items
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.ui.screens.HomeShelfBuilder
import com.aurawave.shared.ui.screens.homeContentText
import com.aurawave.shared.viewmodels.HomeViewModel.HomeUiState
import org.jetbrains.compose.resources.stringResource

@Composable
fun settingsHomeSections(state: HomeUiState): List<SettingsHomeSection> =
    HomeShelfBuilder.build(state, homeContentText(), includeHidden = true).map { section ->
        SettingsHomeSection(
            id = section.key,
            preferenceKey = section.visibilityKey,
            title = section.title,
            description =
                if (section.items.isNotEmpty()) {
                    stringResource(Res.string.settings_home_section_items, section.items.size)
                } else {
                    stringResource(Res.string.settings_home_section_dynamic)
                },
            visible = Settings.shared.shouldShowHomeSection(section.visibilityKey, section.title, section.legacyVisibilityKey),
        )
    }
