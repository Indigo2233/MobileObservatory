package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.guide.GuideCalibrationPhase
import com.indigo.mobileobservatory.planet.PlanetFraming
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import com.indigo.mobileobservatory.ui.viewmodel.PlanetCaptureUi
import com.indigo.mobileobservatory.ui.viewmodel.PlanetPhase

private fun PlanetPhase.label(recording: Boolean) = when (this) {
    PlanetPhase.OFF -> R.string.planet_track_title
    PlanetPhase.SEARCH -> if (recording) R.string.planet_track_holding else R.string.planet_track_search
    PlanetPhase.TOO_LARGE -> if (recording) R.string.planet_track_clipped else R.string.planet_track_too_large
    PlanetPhase.SOFTWARE -> R.string.planet_track_following
    PlanetPhase.ARM -> R.string.planet_track_needs_calibration
    PlanetPhase.CALIBRATING -> R.string.planet_track_calibrating
    PlanetPhase.READY -> R.string.planet_track_ready
    PlanetPhase.FAILED -> R.string.planet_track_failed
}

@Composable
internal fun PlanetTrackingBadge(ui: PlanetCaptureUi, recording: Boolean, open: () -> Unit) {
    if (ui.mode == PlanetTrackingMode.OFF) return
    val attention = ui.phase == PlanetPhase.FAILED || ui.phase == PlanetPhase.TOO_LARGE ||
        (recording && ui.phase == PlanetPhase.SEARCH)
    Surface(onClick = open, shape = MaterialTheme.shapes.small, color = if (attention)
        MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant) {
        Text(stringResource(ui.phase.label(recording)), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun PlanetTrackingDialog(
    ui: PlanetCaptureUi,
    recording: Boolean,
    settingsLocked: Boolean,
    mountAvailable: Boolean,
    select: (PlanetTrackingMode, Double, Int) -> Unit,
    arm: () -> Unit,
    editReadout: (() -> Unit)?,
    motionStopButton: @Composable () -> Unit,
    close: () -> Unit
) {
    val enabled = ui.mode != PlanetTrackingMode.OFF
    val mountSelected = ui.mode == PlanetTrackingMode.CONTINUOUS
    val driving = ui.phase == PlanetPhase.CALIBRATING || ui.phase == PlanetPhase.READY
    var advanced by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.planet_track_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TrackingSwitch(stringResource(R.string.planet_track_soft), enabled, !settingsLocked) { follow ->
                    select(if (follow) PlanetTrackingMode.SOFTWARE else PlanetTrackingMode.OFF, ui.fraction, ui.detectionIntervalMs)
                }
                Text(stringResource(R.string.planet_track_soft_hint), style = MaterialTheme.typography.bodySmall)
                if (enabled) {
                    Text(stringResource(ui.phase.label(recording)), style = MaterialTheme.typography.labelLarge,
                        color = if (ui.phase == PlanetPhase.FAILED || ui.phase == PlanetPhase.TOO_LARGE)
                            MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    if (ui.width > 0 && ui.height > 0) {
                        val size = PlanetFraming.size(ui.width, ui.height, ui.fraction, ui.outputBin)
                        Text(stringResource(R.string.planet_track_sizes, ui.width, ui.height,
                            size.width / ui.outputBin, size.height / ui.outputBin),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Divider(Modifier.padding(vertical = 4.dp))
                    TrackingSwitch(stringResource(R.string.planet_track_continuous), mountSelected, !settingsLocked) { center ->
                        select(if (center) PlanetTrackingMode.CONTINUOUS else PlanetTrackingMode.SOFTWARE,
                            ui.fraction, ui.detectionIntervalMs)
                    }
                    if (mountSelected && !driving) {
                        if (!mountAvailable) {
                            Text(stringResource(R.string.planet_track_mount_required), color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall)
                        } else if (!settingsLocked && (ui.phase == PlanetPhase.ARM || ui.phase == PlanetPhase.FAILED)) {
                            if (!ui.hasFreshMountTarget) {
                                Text(stringResource(R.string.planet_track_mount_wait), style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(onClick = arm, enabled = ui.hasFreshMountTarget) {
                                Text(stringResource(R.string.planet_track_arm))
                            }
                        }
                    }
                    val disclosureState = stringResource(if (advanced) R.string.wfc_expanded else R.string.wfc_collapsed)
                    TextButton(onClick = { advanced = !advanced }, modifier = Modifier.semantics { stateDescription = disclosureState }) {
                        Text(stringResource(R.string.wfc_advanced))
                        Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (advanced) {
                        if (!settingsLocked && driving) Text(stringResource(R.string.planet_track_motion_locked),
                            style = MaterialTheme.typography.bodySmall)
                        PlanetTrackingSettings(ui, !settingsLocked && !driving, select, editReadout)
                    }
                }
                if (settingsLocked) Text(stringResource(R.string.planet_track_record_locked),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = motionStopButton,
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.planet_track_done)) } })
}

@Composable
private fun TrackingSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun PlanetTrackingSettings(ui: PlanetCaptureUi, editable: Boolean,
    select: (PlanetTrackingMode, Double, Int) -> Unit, editReadout: (() -> Unit)?) {
    Text(stringResource(R.string.planet_track_window), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1.0 / 3 to "⅓", .5 to "½", 2.0 / 3 to "⅔",
            1.0 to stringResource(R.string.planet_track_full)).forEach { (fraction, label) ->
            FilterChip(selected = ui.fraction == fraction, enabled = editable,
                onClick = { select(ui.mode, fraction, ui.detectionIntervalMs) }, label = { Text(label) })
        }
    }
    Text(stringResource(R.string.planet_track_window_hint), style = MaterialTheme.typography.bodySmall)
    if (editReadout != null) TextButton(onClick = editReadout, enabled = editable) {
        Text(stringResource(R.string.planet_track_readout))
    }
    Text(stringResource(R.string.planet_track_detection), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(100, 200, 500).forEach { interval ->
            FilterChip(selected = ui.detectionIntervalMs == interval, enabled = editable,
                onClick = { select(ui.mode, ui.fraction, interval) },
                label = { Text(stringResource(R.string.planet_track_interval, interval)) })
        }
    }
    Text(stringResource(R.string.planet_track_interval_hint), style = MaterialTheme.typography.bodySmall)
    val diagnostics = ui.diagnostics
    diagnostics.axis?.let { axis ->
        val ra = axis == GuideCalibrationPhase.WEST || axis == GuideCalibrationPhase.EAST
        Text(stringResource(R.string.planet_track_axis, if (ra) "RA" else "DEC", diagnostics.step))
    }
    val before = diagnostics.beforePx
    val after = diagnostics.afterPx
    if (before != null && after != null) Text(stringResource(R.string.planet_track_residual,
        diagnostics.corrections, before, after), style = MaterialTheme.typography.bodySmall)
    if (ui.detail.isNotBlank()) Text(ui.detail, style = MaterialTheme.typography.bodySmall)
}
