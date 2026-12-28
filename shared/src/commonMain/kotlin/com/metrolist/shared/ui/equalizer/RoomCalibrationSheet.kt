/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.shared.ui.equalizer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metrolist.shared.audio.ActiveDeviceCalibration
import com.metrolist.shared.audio.AudiophileAutopilot
import com.metrolist.shared.audio.RoomCalibrationConfidence
import com.metrolist.shared.audio.RoomCalibrationResult
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.room_cal_after_legend
import com.metrolist.shared.generated.resources.room_cal_analyzing
import com.metrolist.shared.generated.resources.room_cal_before_legend
import com.metrolist.shared.generated.resources.room_cal_bypass
import com.metrolist.shared.generated.resources.room_cal_cancel
import com.metrolist.shared.generated.resources.room_cal_confidence_fair
import com.metrolist.shared.generated.resources.room_cal_confidence_good
import com.metrolist.shared.generated.resources.room_cal_confidence_retry
import com.metrolist.shared.generated.resources.room_cal_error_title
import com.metrolist.shared.generated.resources.room_cal_listening_noise
import com.metrolist.shared.generated.resources.room_cal_mic_disclaimer
import com.metrolist.shared.generated.resources.room_cal_mic_source
import com.metrolist.shared.generated.resources.room_cal_on
import com.metrolist.shared.generated.resources.room_cal_open_settings
import com.metrolist.shared.generated.resources.room_cal_permission_denied
import com.metrolist.shared.generated.resources.room_cal_playing_sweep
import com.metrolist.shared.generated.resources.room_cal_preflight_body
import com.metrolist.shared.generated.resources.room_cal_preflight_title
import com.metrolist.shared.generated.resources.room_cal_recalibrate
import com.metrolist.shared.generated.resources.room_cal_retry
import com.metrolist.shared.generated.resources.room_cal_saved_summary
import com.metrolist.shared.generated.resources.room_cal_start_button
import com.metrolist.shared.generated.resources.room_cal_title
import com.metrolist.shared.ui.components.ExpressiveSwitch
import com.metrolist.shared.ui.components.ModalBottomSheet
import com.metrolist.shared.ui.components.rememberModalSheetState
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun RoomCalibrationSheet(
    calibration: ActiveDeviceCalibration,
    onDismiss: () -> Unit,
) {
    val host = LocalRoomCalibrationHost.current
    val uiState =
        if (host != null) {
            host.state.collectAsState().value
        } else {
            RoomCalibrationUiState()
        }
    val sheetState = rememberModalSheetState()
    val savedRoom = calibration.roomEqProfile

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
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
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
                        fontWeight = FontWeight.SemiBold,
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

            when (uiState.phase) {
                RoomCalibrationPhase.MEASURING_NOISE_FLOOR,
                RoomCalibrationPhase.PLAYING_SWEEP,
                RoomCalibrationPhase.ANALYZING,
                -> {
                    val statusLabel =
                        when (uiState.phase) {
                            RoomCalibrationPhase.MEASURING_NOISE_FLOOR -> stringResource(Res.string.room_cal_listening_noise)
                            RoomCalibrationPhase.PLAYING_SWEEP -> stringResource(Res.string.room_cal_playing_sweep)
                            else -> stringResource(Res.string.room_cal_analyzing)
                        }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                            if (uiState.micSource.isNotBlank()) {
                                Text(
                                    text = stringResource(Res.string.room_cal_mic_source, uiState.micSource),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = { host?.cancel() },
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
                        shape = RoundedCornerShape(16.dp),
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
                                        onClick = { host?.openAppSettings() },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.room_cal_open_settings))
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = {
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
                        shape = RoundedCornerShape(16.dp),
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
                            enabled = calibration.roomEqEnabled,
                            onToggleEnabled = { AudiophileAutopilot.setDeviceRoomEqEnabled(it) },
                            onRecalibrate = {
                                host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                            },
                            onDelete = {
                                AudiophileAutopilot.setDeviceRoomEq(null, enabled = false)
                                host?.reset()
                            },
                        )
                    }
                }

                RoomCalibrationPhase.IDLE -> {
                    if (savedRoom != null && savedRoom.bands.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                                            text =
                                                stringResource(
                                                    Res.string.room_cal_saved_summary,
                                                    savedRoom.bands.size,
                                                    formatSignedOneDecimal(savedRoom.preampDb),
                                                ),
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
                                            host?.startOrRequestPermission(calibration.deviceKey, calibration.deviceLabel)
                                        },
                                        enabled = host != null,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.room_cal_recalibrate))
                                    }
                                    OutlinedButton(
                                        onClick = {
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
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.room_cal_preflight_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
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
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onRecalibrate: () -> Unit,
    onDelete: () -> Unit,
) {
    val confidenceText =
        when (result.confidence) {
            RoomCalibrationConfidence.GOOD -> stringResource(Res.string.room_cal_confidence_good)
            RoomCalibrationConfidence.FAIR -> stringResource(Res.string.room_cal_confidence_fair)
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
        shape = RoundedCornerShape(16.dp),
        color = badgeColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = confidenceText,
                style = MaterialTheme.typography.titleSmall,
                color = badgeFg,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text =
                    "SNR ${formatOneDecimal(result.snrDb)} dB · Latency ${formatOneDecimal(result.detectedLatencyMs)} ms · " +
                        "${result.profile.bands.size} bands · Preamp ${formatSignedOneDecimal(result.profile.preampDb)} dB",
                style = MaterialTheme.typography.bodySmall,
                color = badgeFg,
            )
            Text(
                text = stringResource(Res.string.room_cal_mic_source, result.micSource),
                style = MaterialTheme.typography.labelSmall,
                color = badgeFg.copy(alpha = 0.85f),
            )
        }
    }

    RoomCurveCanvas(
        hz = result.rawCurveHz,
        beforeDb = result.rawCurveDb,
        afterDb = result.correctedCurveDb,
        beforeColor = MaterialTheme.colorScheme.outline,
        afterColor = MaterialTheme.colorScheme.primary,
        gridColor = MaterialTheme.colorScheme.outlineVariant,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "— ${stringResource(Res.string.room_cal_after_legend)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "- - ${stringResource(Res.string.room_cal_before_legend)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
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
    // Auto-scale in clean 6 dB steps (12, 18, 24, 30 dB) so heavy room boom never flat-clips.
    val yRangeDb = ((((maxAbsDb + 2.0) / 6.0).toInt() + 1) * 6).coerceIn(12, 30)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("+$yRangeDb dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
                Text("0 dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
                Text("-$yRangeDb dB", style = MaterialTheme.typography.labelSmall, color = labelColor)
            }
            Canvas(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(140.dp),
            ) {
                if (hz.size < 2 || beforeDb.size != hz.size || afterDb.size != hz.size) return@Canvas
                val fMin = hz.first()
                val fMax = hz.last()
                val logSpan = ln(fMax / fMin).coerceAtLeast(1e-6)
                val yRange = yRangeDb.toFloat()

                fun xOf(freq: Double): Float = ((ln(freq / fMin) / logSpan) * size.width).toFloat()

                fun yOf(db: Double): Float = ((yRange - db.toFloat().coerceIn(-yRange, yRange)) / (2f * yRange)) * size.height

                // Horizontal dB grid lines: -half, 0, +half, and bounds.
                val half = yRangeDb / 2.0
                for (g in listOf(-yRangeDb.toDouble(), -half, 0.0, half, yRangeDb.toDouble())) {
                    val py = yOf(g)
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, py),
                        end = Offset(size.width, py),
                        strokeWidth = if (g == 0.0) 2.2f else 1f,
                    )
                }

                // Vertical frequency reference guides: 100 Hz, 1 kHz, 10 kHz.
                for (f in listOf(100.0, 1_000.0, 10_000.0)) {
                    if (f in fMin..fMax) {
                        val px = xOf(f)
                        drawLine(
                            color = gridColor.copy(alpha = 0.65f),
                            start = Offset(px, 0f),
                            end = Offset(px, size.height),
                            strokeWidth = 1f,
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
                            width = 3f,
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                        ),
                )
                drawPath(
                    path = afterPath,
                    color = afterColor,
                    style = Stroke(width = 4f, cap = StrokeCap.Round),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("100 Hz", style = MaterialTheme.typography.labelSmall, color = labelColor)
                Text("1 kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
                Text("10 kHz", style = MaterialTheme.typography.labelSmall, color = labelColor)
            }
        }
    }
}

private fun formatOneDecimal(value: Double): String {
    val scaled = (value * 10.0).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val a = abs(scaled)
    return "$sign${a / 10}.${a % 10}"
}

private fun formatSignedOneDecimal(value: Double): String {
    val scaled = (value * 10.0).roundToInt()
    val sign = if (scaled > 0) "+" else if (scaled < 0) "-" else ""
    val a = abs(scaled)
    return "$sign${a / 10}.${a % 10}"
}
