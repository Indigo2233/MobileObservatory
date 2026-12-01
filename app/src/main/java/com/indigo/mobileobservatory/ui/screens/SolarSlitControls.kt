package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarSlitModeRecord
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import kotlin.math.abs

@Composable
internal fun SolarSlitControls(
    mode: SolarSlitMode,
    history: List<SolarSlitReport>,
    busy: Boolean,
    scanning: Boolean,
    tracking: SolarSlitModeRecord? = null,
    onSelect: (SolarSlitMode) -> Unit
) {
    if (scanning && mode == SolarSlitMode.OFF) return
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.solar_slit_selector, stringResource(mode.label()))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (scanning) {
            SolarSlitRunMode(tracking ?: SolarSlitModeRecord(mode), history.lastOrNull()?.status)
        } else {
            Box {
                OutlinedButton(
                    onClick = { menu = true }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("solar-slit-mode")
                ) {
                    Text(label, Modifier.weight(1f))
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(expanded = menu && !busy, onDismissRequest = { menu = false }) {
                    SolarSlitMode.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(stringResource(option.label())) }, onClick = {
                            menu = false
                            onSelect(option)
                        })
                    }
                }
            }
        }
        if (mode != SolarSlitMode.OFF) {
            if (history.isEmpty()) {
                Text(stringResource(if (mode == SolarSlitMode.AUTO) R.string.solar_slit_auto_hint
                    else R.string.solar_slit_monitor_hint), style = MaterialTheme.typography.bodySmall)
            }
            if (!scanning && tracking != null) SolarSlitDowngrade(tracking, history.lastOrNull()?.status)
            SolarSlitDiagnostics(history)
        }
    }
}

private fun SolarSlitMode.label(): Int = when (this) {
    SolarSlitMode.OFF -> R.string.solar_slit_off
    SolarSlitMode.MONITOR -> R.string.solar_slit_monitor
    SolarSlitMode.AUTO -> R.string.solar_slit_auto
}

@Composable
internal fun SolarSlitRunMode(tracking: SolarSlitModeRecord, latestStatus: SolarSlitStatus?) {
    if (tracking.requested == SolarSlitMode.OFF) return
    val mode = tracking.effective
    val title = if (mode == null) stringResource(R.string.solar_slit_mode_unrecorded,
        stringResource(tracking.requested.label()))
    else stringResource(R.string.solar_slit_selector, stringResource(mode.label()))
    Text(title, style = MaterialTheme.typography.titleSmall)
    SolarSlitDowngrade(tracking, latestStatus)
}

@Composable
private fun SolarSlitDowngrade(tracking: SolarSlitModeRecord, latestStatus: SolarSlitStatus?) {
    tracking.downgradedAtLeg?.let { leg ->
        val transition = if (leg == 0) stringResource(R.string.solar_slit_monitor_from_probe)
            else stringResource(R.string.solar_slit_monitor_after_leg, leg)
        Text(transition, style = MaterialTheme.typography.bodySmall)
        tracking.downgradeReason?.takeIf { it != latestStatus }?.let {
            Text(stringResource(it.label()), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun SolarSlitDiagnostics(history: List<SolarSlitReport>) {
    val latest = history.lastOrNull() ?: return
    var details by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val index = selected?.coerceIn(history.indices) ?: history.lastIndex
    val report = history[index]
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SlitOutcome(latest)
        TextButton(onClick = {
            selected = null
            details = !details
        }, modifier = Modifier.testTag("solar-slit-details")) {
            Text(stringResource(R.string.solar_slit_details))
            Icon(if (details) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
        }
        if (details) {
            val direction = stringResource(when (report.direction) {
                SolarScanDirection.A_TO_B -> R.string.solar_slit_west
                SolarScanDirection.B_TO_A -> R.string.solar_slit_east
                SolarScanDirection.UNKNOWN -> R.string.solar_slit_unknown_direction
            })
            Text(if (report.leg > 0) stringResource(R.string.solar_slit_leg, report.leg, direction)
                else stringResource(R.string.solar_slit_trial, direction), style = MaterialTheme.typography.titleSmall)
            if (index != history.lastIndex) SlitOutcome(report)
            if (report.referencePx.isNotEmpty() || report.measuredPx.isNotEmpty()) {
                SlitProfileChart(report.referencePx, report.measuredPx)
            }
            if (report.samples > 0 || report.leg > 0) {
                Text(stringResource(R.string.solar_slit_points, report.samples), style = MaterialTheme.typography.bodySmall)
            }
            report.northArcsec?.takeIf { it.isFinite() && it != 0.0 }?.let { north ->
                Text(stringResource(if (north > 0) R.string.solar_slit_north else R.string.solar_slit_south, abs(north)),
                    style = MaterialTheme.typography.bodySmall)
            }
            report.sourceName?.let { name ->
                SelectionContainer {
                    Text(stringResource(R.string.solar_slit_source, name), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (history.size > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selected = index - 1 }, enabled = index > 0) {
                        Text(stringResource(R.string.calibration_prev))
                    }
                    Text(stringResource(R.string.solar_slit_record, index + 1, history.size))
                    TextButton(onClick = { selected = if (index + 1 >= history.lastIndex) null else index + 1 },
                        enabled = index < history.lastIndex) {
                        Text(stringResource(R.string.calibration_next))
                    }
                }
            }
        }
    }
}

@Composable
private fun SlitOutcome(report: SolarSlitReport) {
    val warning = when (report.status) {
        SolarSlitStatus.INSUFFICIENT, SolarSlitStatus.UNSTABLE, SolarSlitStatus.CLIPPED,
        SolarSlitStatus.LOW_SIGNAL, SolarSlitStatus.RESPONSE_UNCERTAIN, SolarSlitStatus.RETURN_UNCONFIRMED,
        SolarSlitStatus.LIMIT, SolarSlitStatus.NO_IMPROVEMENT, SolarSlitStatus.TRACK_LOST -> true
        else -> false
    }
    Text(stringResource(report.status.label()), style = MaterialTheme.typography.bodyMedium,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    report.offsetPx?.takeIf(Double::isFinite)?.let {
        Text(stringResource(R.string.solar_slit_offset, it), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SlitProfileChart(reference: List<Double?>, measured: List<Double?>) {
    val values = (reference + measured).filterNotNull().filter(Double::isFinite)
    if (values.isEmpty()) return
    val minimum = values.min()
    val maximum = values.max()
    val halfRange = ((maximum - minimum) / 2).coerceAtLeast(1.0)
    val mid = (minimum + maximum) / 2
    val trialColor = MaterialTheme.colorScheme.secondary
    val measuredColor = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val phaseCount = maxOf(reference.size, measured.size)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.solar_slit_chart_title), style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("○ " + stringResource(R.string.solar_slit_chart_ref), color = trialColor,
                style = MaterialTheme.typography.labelSmall)
            Text("● " + stringResource(R.string.solar_slit_chart_actual), color = measuredColor,
                style = MaterialTheme.typography.labelSmall)
            Text(stringResource(R.string.solar_slit_chart_range, mid - halfRange, mid + halfRange),
                style = MaterialTheme.typography.labelSmall)
        }
        Canvas(Modifier.fillMaxWidth().height(80.dp).testTag("solar-slit-profile")) {
            val pad = 5.dp.toPx()
            for (y in listOf(pad, size.height / 2, size.height - pad)) {
                drawLine(grid, Offset(pad, y), Offset(size.width - pad, y))
            }
            fun trace(samples: List<Double?>, color: Color, trial: Boolean) {
                var previous: Offset? = null
                val dash = if (trial) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())) else null
                samples.forEachIndexed { phase, center ->
                    if (center == null || !center.isFinite()) {
                        previous = null
                    } else {
                        val point = Offset(
                            pad + (size.width - 2 * pad) * phase / (phaseCount - 1).coerceAtLeast(1),
                            pad + ((mid + halfRange - center) / (2 * halfRange)).toFloat() * (size.height - 2 * pad)
                        )
                        previous?.let { drawLine(color, it, point, 1.5.dp.toPx(), pathEffect = dash) }
                        if (trial) drawCircle(color, 4.dp.toPx(), point, style = Stroke(width = 1.5.dp.toPx()))
                        else drawCircle(color, 2.dp.toPx(), point)
                        previous = point
                    }
                }
            }
            trace(reference, trialColor, true)
            trace(measured, measuredColor, false)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.solar_slit_chart_enter), style = MaterialTheme.typography.labelSmall)
            Text(stringResource(R.string.solar_slit_chart_exit), style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun SolarSlitStatus.label(): Int = when (this) {
    SolarSlitStatus.REFERENCE -> R.string.solar_slit_reference
    SolarSlitStatus.PROBING -> R.string.solar_slit_probing
    SolarSlitStatus.CALIBRATED -> R.string.solar_slit_calibrated
    SolarSlitStatus.MONITORING -> R.string.solar_slit_monitoring
    SolarSlitStatus.IN_DEADBAND -> R.string.solar_slit_in_deadband
    SolarSlitStatus.CORRECTED -> R.string.solar_slit_corrected
    SolarSlitStatus.FINAL -> R.string.solar_slit_final
    SolarSlitStatus.INSUFFICIENT -> R.string.solar_slit_insufficient
    SolarSlitStatus.UNSTABLE -> R.string.solar_slit_unstable
    SolarSlitStatus.CLIPPED -> R.string.solar_slit_clipped
    SolarSlitStatus.LOW_SIGNAL -> R.string.solar_slit_low_signal
    SolarSlitStatus.RESPONSE_UNCERTAIN -> R.string.solar_slit_response_uncertain
    SolarSlitStatus.RETURN_UNCONFIRMED -> R.string.solar_slit_return_unconfirmed
    SolarSlitStatus.LIMIT -> R.string.solar_slit_limit
    SolarSlitStatus.NO_IMPROVEMENT -> R.string.solar_slit_no_improvement
    SolarSlitStatus.TRACK_LOST -> R.string.solar_slit_track_lost
}
