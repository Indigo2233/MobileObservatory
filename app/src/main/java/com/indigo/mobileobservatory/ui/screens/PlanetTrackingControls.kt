package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import com.indigo.mobileobservatory.ui.viewmodel.PlanetCaptureUi
import com.indigo.mobileobservatory.ui.viewmodel.PlanetPhase

private fun PlanetTrackingMode.label() = when (this) {
    PlanetTrackingMode.OFF -> R.string.planet_track_off
    PlanetTrackingMode.SOFTWARE -> R.string.planet_track_soft
    PlanetTrackingMode.CONTINUOUS -> R.string.planet_track_continuous
    PlanetTrackingMode.EDGE -> R.string.planet_track_edge
}

private fun PlanetPhase.label() = when (this) {
    PlanetPhase.OFF -> R.string.planet_track_off
    PlanetPhase.SEARCH -> R.string.planet_track_search
    PlanetPhase.TOO_LARGE -> R.string.planet_track_too_large
    PlanetPhase.SOFTWARE -> R.string.planet_track_following
    PlanetPhase.ARM -> R.string.planet_track_needs_calibration
    PlanetPhase.CALIBRATING -> R.string.planet_track_calibrating
    PlanetPhase.READY -> R.string.planet_track_ready
    PlanetPhase.RETURNING -> R.string.planet_track_returning
    PlanetPhase.FAILED -> R.string.planet_track_failed
}

@Composable internal fun PlanetTrackingBadge(ui: PlanetCaptureUi, recording: Boolean, open: () -> Unit) {
    if (ui.mode == PlanetTrackingMode.OFF) return
    val paused = recording && ui.phase != PlanetPhase.READY && ui.phase != PlanetPhase.SOFTWARE
    Surface(onClick = open, shape = MaterialTheme.shapes.small, color = if (paused)
        MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant) {
        val text = stringResource(ui.phase.label())
        Text(if (paused) stringResource(R.string.planet_track_paused, text) else text,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PlanetTrackingDialog(
    ui: PlanetCaptureUi, recording: Boolean, mountAvailable: Boolean,
    select: (PlanetTrackingMode, Double) -> Unit, arm: () -> Unit, close: () -> Unit
) {
    var details by rememberSaveable { mutableStateOf(false) }
    val mountMode = ui.mode == PlanetTrackingMode.CONTINUOUS || ui.mode == PlanetTrackingMode.EDGE
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.planet_track_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PlanetTrackingMode.entries.forEach { mode ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !recording) { select(mode, ui.fraction) }
                        .heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == ui.mode, enabled = !recording, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(mode.label()))
                    }
                }
                if (ui.mode != PlanetTrackingMode.OFF) {
                    Text(stringResource(when (ui.mode) {
                        PlanetTrackingMode.EDGE -> R.string.planet_track_edge_hint
                        PlanetTrackingMode.CONTINUOUS -> R.string.planet_track_continuous_hint
                        else -> R.string.planet_track_soft_hint
                    }), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    if (mountMode && !mountAvailable && ui.phase != PlanetPhase.READY &&
                        ui.phase != PlanetPhase.RETURNING && ui.phase != PlanetPhase.CALIBRATING) {
                        Text(stringResource(R.string.planet_track_mount_required), color = MaterialTheme.colorScheme.error)
                    } else Text(stringResource(ui.phase.label()), style = MaterialTheme.typography.labelLarge)
                    if (mountMode && (ui.phase == PlanetPhase.ARM || ui.phase == PlanetPhase.FAILED)) {
                        Button(onClick = arm, enabled = mountAvailable && ui.target != null) {
                            Text(stringResource(R.string.planet_track_arm))
                        }
                    }
                    TextButton(onClick = { details = !details }) {
                        Text(stringResource(R.string.planet_track_window))
                        Icon(if (details) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                    }
                    if (details) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1.0 / 3 to "⅓", 0.5 to "½", 2.0 / 3 to "⅔",
                                1.0 to stringResource(R.string.planet_track_full)).forEach { (size, label) ->
                                FilterChip(selected = ui.fraction == size, onClick = { select(ui.mode, size) },
                                    enabled = !recording, label = { Text(label) })
                            }
                        }
                        ui.crop?.let { Text(stringResource(R.string.planet_track_dimensions, it.width, it.height, it.x, it.y)) }
                        val diagnostic = ui.diagnostics
                        diagnostic.axis?.let { axis ->
                            val ra = axis == com.indigo.mobileobservatory.guide.GuideCalibrationPhase.WEST ||
                                axis == com.indigo.mobileobservatory.guide.GuideCalibrationPhase.EAST
                            Text(stringResource(R.string.planet_track_axis, if (ra) "RA" else "DEC", diagnostic.step))
                        }
                        diagnostic.destination?.let { dest ->
                            Text(stringResource(R.string.planet_track_destination, dest.x, dest.y))
                        }
                        val before = diagnostic.beforePx
                        val after = diagnostic.afterPx
                        if (before != null && after != null) Text(stringResource(R.string.planet_track_residual,
                            diagnostic.corrections, before, after))
                        if (ui.detail.isNotBlank()) Text(ui.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.planet_track_done)) } })
}
