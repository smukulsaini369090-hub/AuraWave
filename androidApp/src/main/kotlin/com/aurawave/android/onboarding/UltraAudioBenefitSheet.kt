/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.aurawave.android.onboarding

import android.content.Context
import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.audio.MirrorRegistrySyncer
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.ultra_sheet_activate
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_cache_desc
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_cache_title
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_hardware_desc
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_hardware_title
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_lossless_desc
import com.aurawave.shared.generated.resources.ultra_sheet_benefit_lossless_title
import com.aurawave.shared.generated.resources.ultra_sheet_skip
import com.aurawave.shared.generated.resources.ultra_sheet_subtitle
import com.aurawave.shared.generated.resources.ultra_sheet_title
import com.aurawave.shared.settings.Settings
import com.aurawave.shared.ui.components.ModalBottomSheet
import com.aurawave.shared.ui.components.rememberModalSheetState
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.icons.AuraWaveIcons
import com.aurawave.shared.ui.theme.ComponentShapes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform
import timber.log.Timber

private const val TAG = "UltraAudioActivation"
private const val TWENTY_GB_BYTES = 20L * 1024L * 1024L * 1024L
private const val EIGHT_GB_BYTES = 8L * 1024L * 1024L * 1024L

internal suspend fun applyStorageAwareCacheSize(context: Context) {
    if (Settings.shared.userCustomizedSongCacheSize) return
    val targetMb =
        withContext(Dispatchers.IO) {
            runCatching {
                val stat = StatFs(context.filesDir.absolutePath)
                val freeBytes = stat.availableBytes
                when {
                    freeBytes >= TWENTY_GB_BYTES -> 5120
                    freeBytes >= EIGHT_GB_BYTES -> 2048
                    else -> 1024
                }
            }.getOrNull()
        } ?: return
    Settings.shared.maxSongCacheSize = targetMb
    Timber.tag(TAG).i("Auto-sized song cache to %d MB based on available storage", targetMb)
}

internal suspend fun runUltraAudioActivation(context: Context) {
    AudiophileAutopilot.activateUltraAudio()
    applyStorageAwareCacheSize(context.applicationContext)
    withContext(Dispatchers.IO) {
        runCatching {
            KoinPlatform.getKoinOrNull()?.getOrNull<MirrorRegistrySyncer>()?.syncIfStale()
        }.onFailure { error ->
            Timber.tag(TAG).d(error, "Silent mirror registry warm-up skipped")
        }
    }
}

/**
 * Clean 1-tap theme-native benefit sheet shown once during onboarding.
 * Adapts automatically to Light, Dark, Pure Black (OLED), and Dynamic Color.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UltraAudioBenefitSheet(
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberAuraWaveHaptics()
    val sheetState = rememberModalSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

    ModalBottomSheet(
        onDismissRequest = {
            AudiophileAutopilot.skipUltraAudio()
            onFinished()
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(Res.string.ultra_sheet_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(Res.string.ultra_sheet_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                UltraBenefitRow(
                    icon = AuraWaveIcons.Outlined.MusicNote,
                    title = stringResource(Res.string.ultra_sheet_benefit_lossless_title),
                    description = stringResource(Res.string.ultra_sheet_benefit_lossless_desc),
                )
                UltraBenefitRow(
                    icon = AuraWaveIcons.Outlined.Headphones,
                    title = stringResource(Res.string.ultra_sheet_benefit_hardware_title),
                    description = stringResource(Res.string.ultra_sheet_benefit_hardware_desc),
                )
                UltraBenefitRow(
                    icon = AuraWaveIcons.Outlined.Download,
                    title = stringResource(Res.string.ultra_sheet_benefit_cache_title),
                    description = stringResource(Res.string.ultra_sheet_benefit_cache_desc),
                )
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    haptics.perform(HapticEvent.CONFIRM)
                    val appContext = context.applicationContext
                    activationScope.launch { runUltraAudioActivation(appContext) }
                    onFinished()
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(text = stringResource(Res.string.ultra_sheet_activate))
            }

            TextButton(
                onClick = {
                    haptics.perform(HapticEvent.PRESS)
                    AudiophileAutopilot.skipUltraAudio()
                    onFinished()
                },
                modifier = Modifier.align(Alignment.CenterHorizontally),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(
                    text = stringResource(Res.string.ultra_sheet_skip),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val activationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

@Composable
private fun UltraBenefitRow(
    icon: ImageVector,
    title: String,
    description: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = ComponentShapes.ThumbnailShape,
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.padding(9.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
