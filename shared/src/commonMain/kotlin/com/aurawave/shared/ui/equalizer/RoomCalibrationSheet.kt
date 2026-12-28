/*
 * AuraWave Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.aurawave.shared.ui.equalizer

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurawave.shared.audio.ActiveDeviceCalibration
import com.aurawave.shared.audio.AudiophileAutopilot
import com.aurawave.shared.audio.RoomCalibrationConfidence
import com.aurawave.shared.audio.RoomCalibrationResult
import com.aurawave.shared.generated.resources.Res
import com.aurawave.shared.generated.resources.close
import com.aurawave.shared.generated.resources.delete
import com.aurawave.shared.generated.resources.room_cal_after_legend
import com.aurawave.shared.generated.resources.room_cal_analyzing
import com.aurawave.shared.generated.resources.room_cal_before_legend
import com.aurawave.shared.generated.resources.room_cal_bypass
import com.aurawave.shared.generated.resources.room_cal_cancel
import com.aurawave.shared.generated.resources.room_cal_confidence_fair
import com.aurawave.shared.generated.resources.room_cal_confidence_good
import com.aurawave.shared.generated.resources.room_cal_confidence_retry
import com.aurawave.shared.generated.resources.room_cal_error_title
import com.aurawave.shared.generated.resources.room_cal_listening_noise
import com.aurawave.shared.generated.resources.room_cal_mic_disclaimer
import com.aurawave.shared.generated.resources.room_cal_on
import com.aurawave.shared.generated.resources.room_cal_open_settings
import com.aurawave.shared.generated.resources.room_cal_permission_denied
import com.aurawave.shared.generated.resources.room_cal_playing_sweep
import com.aurawave.shared.generated.resources.room_cal_preflight_body
import com.aurawave.shared.generated.resources.room_cal_preflight_title
import com.aurawave.shared.generated.resources.room_cal_recalibrate
import com.aurawave.shared.generated.resources.room_cal_retry
import com.aurawave.shared.generated.resources.room_cal_saved_summary
import com.aurawave.shared.generated.resources.room_cal_start_button
import com.aurawave.shared.generated.resources.room_cal_title
import com.aurawave.shared.generated.resources.room_cal_tuned_for_device
import com.aurawave.shared.ui.components.ExpressiveSwitch
import com.aurawave.shared.ui.components.ModalBottomSheet
import com.aurawave.shared.ui.components.rememberModalSheetState
import com.aurawave.shared.ui.haptics.HapticEvent
import com.aurawave.shared.ui.haptics.rememberAuraWaveHaptics
import com.aurawave.shared.ui.settings.settingsRowContainerColor
import com.aurawave.shared.ui.theme.ComponentShapes
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.ln

@Composable
fun RoomCalibrationSheet(
    calibration: ActiveDeviceCalibration,
    onDismiss: () -> Unit,
) {
    val host = LocalRoomCalibrationHost.current
    val haptics = rememberAuraWaveHaptics()
    val uiState =
        if (host != null) {
            host.state.collectAsState().value
        } else {
            RoomCalibrationUiState()
        }
    val sheetState = rememberModalSheetState()
    val savedRoom = calibration.roomEqProfile
    val cardColor = MaterialTheme.colorScheme.settingsRowContainerColor()

    ModalBottomSheet(
        onDismissRequest = {
            host?.cancel()
            onDismiss()
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.room_cal_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (calibration.deviceLabel.isNotBlank()) {
                        Text(
                            text = calibration.deviceLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    onClick = {
                        host?.cancel()
                        onDismiss()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.close))
                }
            }

            AnimatedContent(
                targetState = uiState.phase,
                label = "roomCalibrationPhase",
            ) { phase ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (phase) {
                        RoomCalibrationPhase.MEASURING_NOISE_FLOOR,
                        RoomCalibrationPhase.PLAYING_SWEEP,
                        RoomCalibrationPhase.ANALYZING,
                        -> {
                            val statusLabel =
                                when (phase) {
                                    RoomCalibrationPhase.MEASURING_NOISE_FLOOR -> stringResource(Res.string.room_cal_listening_noise)
                                    RoomCalibrationPhase.PLAYING_SWEEP -> stringResource(Res.string.room_cal_playing_sweep)
                                    else -> stringResource(Res.string.room_cal_analyzing)
                                }
                            Surface(
                                shape = ComponentShapes.CardShape,
                                color = cardColor,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(statusLabel, style = MaterialTheme.typography.titleMedium)
                                    LinearProgressIndicator(
                                        progress = { uiState.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            haptics.perform(HapticEvent.PRESS)
                                            host?.cancel()
                                        },
                                        modifier = Modifier.align(Alignment.End),
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.room_cal_cancel))
                                    }
                                }
                            }
                        }

                        RoomCalibrationPhase.PERMISSION_DENIED -> {
                            Surface(
                                shape = ComponentShapes.CardShape,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.room_cal_permission_denied),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (uiState.permissionPermanentlyDenied) {
                                            FilledTonalButton(
                                                onClick = {
                                                    haptics.perform(HapticEvent.PRESS)
                                                    host?.openAppSettings()
                                                },
                                                shapes = ButtonDefaults.shapes(),
                                            ) {
                                                Text(stringResource(Res.string.room_cal_open_settings))
                                            }
                                        } else {
                                            FilledTonalButton(
                                                onClick = {
                                                    haptics.perform(HapticEvent.PRESS)
                                                    host?.startOrRequestPermission(
                                                        calibration.deviceKey,
                                                        calibration.deviceLabel,
                                                    )
                                                },
                                                shapes = ButtonDefaults.shapes(),
                                            ) {
                                                Text(stringResource(Res.string.room_cal_retry))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        RoomCalibrationPhase.ERROR -> {
                            Surface(
                                shape = ComponentShapes.CardShape,
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.room_cal_error_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    if (uiState.errorMessage.isNotBlank()) {
                                        Text(
                                            text = uiState.errorMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            haptics.perform(HapticEvent.PRESS)
                                            host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                                        },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.room_cal_retry))
                                    }
                                }
                            }
                        }

                        RoomCalibrationPhase.COMPLETED -> {
                            val result = uiState.lastResult
                            if (result != null) {
                                RoomCalibrationResultView(
                                    result = result,
                                    deviceLabel = calibration.deviceLabel,
                                    enabled = calibration.roomEqEnabled,
                                    onToggleEnabled = { AudiophileAutopilot.setDeviceRoomEqEnabled(it) },
                                    onRecalibrate = {
                                        haptics.perform(HapticEvent.PRESS)
                                        host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                                    },
                                    onDelete = {
                                        haptics.perform(HapticEvent.REJECT)
                                        AudiophileAutopilot.setDeviceRoomEq(null, enabled = false)
                                        host?.reset()
                                    },
                                )
                            }
                        }

                        RoomCalibrationPhase.IDLE -> {
                            if (savedRoom != null && savedRoom.bands.isNotEmpty()) {
                                Surface(
                                    shape = ComponentShapes.CardShape,
                                    color = cardColor,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(Res.string.room_cal_saved_summary),
                                                    style = MaterialTheme.typography.titleSmall,
                                                )
                                                Text(
                                                    text =
                                                        if (calibration.roomEqEnabled) {
                                                            stringResource(Res.string.room_cal_on)
                                                        } else {
                                                            stringResource(Res.string.room_cal_bypass)
                                                        },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            ExpressiveSwitch(
                                                checked = calibration.roomEqEnabled,
                                                onCheckedChange = { AudiophileAutopilot.setDeviceRoomEqEnabled(it) },
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilledTonalButton(
                                                onClick = {
                                                    haptics.perform(HapticEvent.PRESS)
                                                    host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                                                },
                                                enabled = host != null,
                                                shapes = ButtonDefaults.shapes(),
                                            ) {
                                                Text(stringResource(Res.string.room_cal_recalibrate))
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    haptics.perform(HapticEvent.REJECT)
                                                    AudiophileAutopilot.setDeviceRoomEq(null, enabled = false)
                                                    host?.reset()
                                                },
                                                shapes = ButtonDefaults.shapes(),
                                            ) {
                                                Text(stringResource(Res.string.delete))
                                            }
                                        }
                                    }
                                }
                            }

                            Surface(
                                shape = ComponentShapes.CardShape,
                                color = cardColor,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.room_cal_preflight_title),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        text = stringResource(Res.string.room_cal_preflight_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    haptics.perform(HapticEvent.CONFIRM)
                                    host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                                },
                                enabled = host != null,
                                modifier = Modifier.fillMaxWidth(),
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.room_cal_start_button))
                            }
                        }
                    }
                }
            }

            Text(
                text = stringResource(Res.string.room_cal_mic_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RoomCalibrationResultView(
    result: RoomCalibrationResult,
    deviceLabel: String,
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onRecalibrate: () -> Unit,
    onDelete: () -> Unit,
) {
    val confidenceText =
        when (result.confidence) {
            RoomCalibrationConfidence.GOOD,
            RoomCalibrationConfidence.FAIR,
            -> {
                if (deviceLabel.isNotBlank()) {
                    stringResource(Res.string.room_cal_tuned_for_device, deviceLabel)
                } else {
                    stringResource(Res.string.room_cal_confidence_good)
                }
            }

            RoomCalibrationConfidence.LOW_SNR_RETRY -> stringResource(Res.string.room_cal_confidence_retry)
        }
    val badgeColor =
        when (result.confidence) {
            RoomCalibrationConfidence.GOOD -> MaterialTheme.colorScheme.primaryContainer
            RoomCalibrationConfidence.FAIR -> MaterialTheme.colorScheme.secondaryContainer
            RoomCalibrationConfidence.LOW_SNR_RETRY -> MaterialTheme.colorScheme.errorContainer
        }
    val badgeFg =
        when (result.confidence) {
            RoomCalibrationConfidence.GOOD -> MaterialTheme.colorScheme.onPrimaryContainer
            RoomCalibrationConfidence.FAIR -> MaterialTheme.colorScheme.onSecondaryContainer
            RoomCalibrationConfidence.LOW_SNR_RETRY -> MaterialTheme.colorScheme.onErrorContainer
        }

    Surface(
        shape = ComponentShapes.CardShape,
        color = badgeColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = confidenceText,
            style = MaterialTheme.typography.titleSmall,
            color = badgeFg,
            modifier = Modifier.padding(14.dp),
        )
    }

    RoomCurveCanvas(
        hz = result.rawCurveHz,
        beforeDb = result.rawCurveDb,
        afterDb = result.correctedCurveDb,
        beforeColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        afterColor = MaterialTheme.colorScheme.primary,
        gridColor = MaterialTheme.colorScheme.outlineVariant,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendSwatchRow(
            color = MaterialTheme.colorScheme.primary,
            dashed = false,
            label = stringResource(Res.string.room_cal_after_legend),
        )
        LegendSwatchRow(
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            dashed = true,
            label = stringResource(Res.string.room_cal_before_legend),
        )
    }

    if (result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text =
                    if (enabled) {
                        stringResource(Res.string.room_cal_on)
                    } else {
                        stringResource(Res.string.room_cal_bypass)
                    },
                style = MaterialTheme.typography.titleSmall,
            )
            ExpressiveSwitch(checked = enabled, onCheckedChange = onToggleEnabled)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilledTonalButton(
            onClick = onRecalibrate,
            modifier = Modifier.weight(1f),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(Res.string.room_cal_recalibrate))
        }
        if (result.confidence != RoomCalibrationConfidence.LOW_SNR_RETRY) {
            OutlinedButton(
                onClick = onDelete,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.delete))
            }
        }
    }
}

@Composable
private fun LegendSwatchRow(
    color: Color,
    dashed: Boolean,
    label: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(modifier = Modifier.width(18.dp).height(4.dp)) {
            val cy = size.height / 2f
            drawLine(
                color = color,
                start = Offset(0f, cy),
                end = Offset(size.width, cy),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect =
                    if (dashed) {
                        PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                    } else {
                        null
                    },
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RoomCurveCanvas(
    hz: List<Double>,
    beforeDb: List<Double>,
    afterDb: List<Double>,
    beforeColor: Color,
    afterColor: Color,
    gridColor: Color,
) {
    val maxAbsDb =
        maxOf(
            12.0,
            beforeDb.maxOfOrNull { abs(it) } ?: 0.0,
            afterDb.maxOfOrNull { abs(it) } ?: 0.0,
        )
    val yRangeDb = ((((maxAbsDb + 2.0) / 6.0).toInt() + 1) * 6).coerceIn(12, 30)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val chartDescription = stringResource(Res.string.room_cal_title)
    val fMin = hz.firstOrNull() ?: 50.0
    val fMax = hz.lastOrNull() ?: 10_000.0
    val logSpan = ln(fMax / fMin).coerceAtLeast(1e-6)

    Surface(
        shape = ComponentShapes.CardShape,
        color = MaterialTheme.colorScheme.settingsRowContainerColor(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(148.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End,
                ) {
                    Text("+$yRangeDb dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
                    Text("0 dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
                    Text("-$yRangeDb dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
                }
                Canvas(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { contentDescription = chartDescription },
                ) {
                    if (hz.size < 2 || beforeDb.size != hz.size || afterDb.size != hz.size) return@Canvas
                    val yRange = yRangeDb.toFloat()

                    fun xOf(freq: Double): Float = ((ln(freq / fMin) / logSpan) * size.width).toFloat()

                    fun yOf(db: Double): Float = ((yRange - db.toFloat().coerceIn(-yRange, yRange)) / (2f * yRange)) * size.height

                    val half = yRangeDb / 2.0
                    for (g in listOf(-yRangeDb.toDouble(), -half, 0.0, half, yRangeDb.toDouble())) {
                        val py = yOf(g)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, py),
                            end = Offset(size.width, py),
                            strokeWidth = if (g == 0.0) 1.5.dp.toPx() else 0.75.dp.toPx(),
                        )
                    }

                    for (f in listOf(100.0, 1_000.0, 10_000.0)) {
                        if (f in fMin..fMax) {
                            val px = xOf(f)
                            drawLine(
                                color = gridColor.copy(alpha = 0.65f),
                                start = Offset(px, 0f),
                                end = Offset(px, size.height),
                                strokeWidth = 0.75.dp.toPx(),
                            )
                        }
                    }

                    val beforePath = Path()
                    val afterPath = Path()
                    hz.indices.forEach { i ->
                        val px = xOf(hz[i])
                        val by = yOf(beforeDb[i])
                        val ay = yOf(afterDb[i])
                        if (i == 0) {
                            beforePath.moveTo(px, by)
                            afterPath.moveTo(px, ay)
                        } else {
                            beforePath.lineTo(px, by)
                            afterPath.lineTo(px, ay)
                        }
                    }

                    drawPath(
                        path = beforePath,
                        color = beforeColor,
                        style =
                            Stroke(
                                width = 1.75.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                            ),
                    )
                    drawPath(
                        path = afterPath,
                        color = afterColor,
                        style = Stroke(width = 2.25.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            // Align X-axis labels cleanly to the exact log-spaced vertical grid lines.
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.width(46.dp))
                BoxWithConstraints(modifier = Modifier.weight(1f)) {
                    val width = maxWidth
                    val refs = listOf(100.0 to "100 Hz", 1_000.0 to "1 kHz", 10_000.0 to "10 kHz")
                    refs.forEachIndexed { idx, (freq, text) ->
                        if (freq in fMin..fMax) {
                            val frac = (ln(freq / fMin) / logSpan).toFloat().coerceIn(0f, 1f)
                            val approxLabelWidth = if (idx == 2) 38.dp else 34.dp
                            val rawOffset = width * frac - if (idx == 2) approxLabelWidth else approxLabelWidth / 2
                            val clamped = rawOffset.coerceIn(0.dp, (width - approxLabelWidth).coerceAtLeast(0.dp))
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelSmall,
                                color = labelColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.offset(x = clamped),
                            )
                        }
                    }
                }
            }
        }
    }
}
