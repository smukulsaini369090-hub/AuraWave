package com.aurawave.android.ui.menu

import androidx.compose.runtime.Composable
import com.aurawave.shared.db.MusicDatabase
import com.aurawave.shared.model.YTItem
import com.aurawave.shared.ui.menu.SpeedDialToggle
import org.koin.compose.koinInject
import com.aurawave.shared.ui.menu.rememberSpeedDialToggle as rememberSharedSpeedDialToggle

@Composable
internal fun rememberSpeedDialToggle(item: YTItem): SpeedDialToggle = rememberSharedSpeedDialToggle(item, koinInject<MusicDatabase>())
