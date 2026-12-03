package com.indigo.mobileobservatory.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.accessories.focuser.AutofocusIssue
import com.indigo.mobileobservatory.accessories.focuser.AutofocusPhase
import com.indigo.mobileobservatory.accessories.focuser.AutofocusProgress
import com.indigo.mobileobservatory.accessories.focuser.AutofocusSettings
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel

@Composable
internal fun FocuserAutofocus(viewModel: CameraViewModel, travelConfigured: Boolean, moving: Boolean) {
    val progress by viewModel.autofocusProgress.collectAsStateWithPageLifecycle()
    val camera by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val science by viewModel.recordsLiveViewAsScience.collectAsStateWithPageLifecycle()
    val format by viewModel.pixelFormat.collectAsStateWithPageLifecycle()
    val recording by viewModel.isRecording.collectAsStateWithPageLifecycle()
    val finalizing by viewModel.recordingFinalizing.collectAsStateWithPageLifecycle()
    val blocked = when {
        camera !is ConnectionState.Connected -> R.string.autofocus_connect_camera
        !science || format.isRgb -> R.string.autofocus_raw_required
        !travelConfigured -> R.string.focuser_travel_unavailable
        moving -> R.string.autofocus_focuser_busy
        recording || finalizing -> R.string.autofocus_capture_busy
        else -> null
    }
    AutofocusCard(viewModel.autofocusSettings(), progress, blocked,
        onStart = viewModel::startStandaloneAutofocus, onStop = viewModel::stopStandaloneAutofocus)
}

@Composable
internal fun AutofocusCard(
    initial: AutofocusSettings,
    progress: AutofocusProgress,
    blocked: Int?,
    onStart: (AutofocusSettings) -> Unit,
    onStop: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var exposure by rememberSaveable { mutableStateOf(initial.exposureSeconds.toString()) }
    var steps by rememberSaveable { mutableStateOf(initial.stepSize.toString()) }
    var offsets by rememberSaveable { mutableStateOf(initial.offsetSteps.toString()) }
    var frames by rememberSaveable { mutableStateOf(initial.framesPerPosition.toString()) }
    val settings = AutofocusSettings(exposure.trim().replace(',', '.').toDoubleOrNull() ?: Double.NaN,
        steps.trim().toIntOrNull() ?: 0, offsets.trim().toIntOrNull() ?: 0, frames.trim().toIntOrNull() ?: 0)
    val colors = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.autofocus_title), style = MaterialTheme.typography.titleLarge)
            if (!progress.running && blocked != null) {
                Text(stringResource(blocked), style = MaterialTheme.typography.bodySmall)
            }
            if (progress.running) {
                OutlinedButton(onClick = onStop, enabled = progress.phase != AutofocusPhase.STOPPING,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.autofocus_stop))
                }
            } else {
                Button(onClick = { onStart(settings) }, enabled = blocked == null && settings.valid,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.autofocus_start))
                }
            }
            if (progress.phase != AutofocusPhase.IDLE) AutofocusResult(progress)
            Divider(color = colors.outline.copy(alpha = 0.4f))
            val expansionState = stringResource(if (expanded) R.string.autofocus_expanded else R.string.autofocus_collapsed)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = expansionState }
                .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.autofocus_parameters), style = MaterialTheme.typography.titleSmall)
                    if (settings.valid) {
                        Text(stringResource(R.string.autofocus_summary, settings.exposureSeconds, settings.stepSize,
                            settings.offsetSteps, settings.framesPerPosition),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    } else {
                        Text(stringResource(R.string.autofocus_invalid_parameters), color = colors.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AutofocusField(exposure, { exposure = it }, R.string.autofocus_exposure, R.string.autofocus_exposure_range,
                        settings.exposureSeconds in 0.001..120.0, !progress.running, KeyboardType.Decimal)
                    AutofocusField(steps, { steps = it }, R.string.autofocus_step_size, R.string.autofocus_step_range,
                        settings.stepSize in 1..100_000, !progress.running)
                    AutofocusField(offsets, { offsets = it }, R.string.autofocus_offsets, R.string.autofocus_offset_range,
                        settings.offsetSteps in 2..8, !progress.running)
                    AutofocusField(frames, { frames = it }, R.string.autofocus_frames, R.string.autofocus_frame_range,
                        settings.framesPerPosition in 1..5, !progress.running)
                }
            }
        }
    }
}

@Composable
private fun AutofocusField(
    value: String, update: (String) -> Unit, label: Int, limit: Int, valid: Boolean, enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Number
) {
    OutlinedTextField(value, { if (it.length <= 12) update(it) }, Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(stringResource(label)) }, singleLine = true, isError = !valid,
        supportingText = if (!valid) ({ Text(stringResource(limit)) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}

@Composable
private fun AutofocusResult(progress: AutofocusProgress) {
    val phase = progress.phase
    val status = when (phase) {
        AutofocusPhase.IDLE -> return
        AutofocusPhase.BASELINE -> R.string.autofocus_baseline
        AutofocusPhase.SWEEP -> R.string.autofocus_sweep
        AutofocusPhase.VERIFY -> R.string.autofocus_verify
        AutofocusPhase.RETURNING -> R.string.autofocus_returning
        AutofocusPhase.STOPPING -> R.string.autofocus_stopping
        AutofocusPhase.COMPLETE -> R.string.autofocus_complete
        AutofocusPhase.FAILED -> R.string.autofocus_failed
        AutofocusPhase.STOPPED -> R.string.autofocus_stopped
    }
    Text(if (phase == AutofocusPhase.SWEEP) stringResource(status, progress.sampledPositions, progress.plannedPositions)
        else stringResource(status), style = MaterialTheme.typography.titleSmall,
        color = if (phase == AutofocusPhase.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    if (phase == AutofocusPhase.SWEEP && progress.plannedPositions > 0) {
        LinearProgressIndicator(progress.sampledPositions.toFloat() / progress.plannedPositions, Modifier.fillMaxWidth())
    } else if (progress.running) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (progress.samples.isNotEmpty()) AutofocusPlot(progress)
    progress.baseline?.let { initial ->
        Text(stringResource(R.string.autofocus_initial_hfr, initial.hfr, initial.stars), style = MaterialTheme.typography.bodySmall)
    }
    val validation = progress.validation
    val position = progress.target
    if (validation != null && position != null) {
        Text(stringResource(R.string.autofocus_result, position, validation.hfr, validation.stars),
            style = MaterialTheme.typography.bodyMedium)
    } else if (position != null) {
        Text(stringResource(R.string.autofocus_candidate, position), style = MaterialTheme.typography.bodySmall)
    } else {
        progress.samples.lastOrNull()?.let { sample ->
            Text(stringResource(R.string.autofocus_result, sample.position, sample.measurement.hfr, sample.measurement.stars),
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (phase == AutofocusPhase.FAILED) {
        val reason = when (progress.issue) {
            AutofocusIssue.TRAVEL -> R.string.autofocus_travel
            AutofocusIssue.TOO_FEW_STARS -> R.string.autofocus_no_stars
            AutofocusIssue.POOR_FIT -> R.string.autofocus_poor_fit
            AutofocusIssue.VALIDATION -> R.string.autofocus_validation_failed
            null -> null
        }
        reason?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        if (progress.positionRestored) {
            Text(stringResource(R.string.autofocus_origin_restored), style = MaterialTheme.typography.bodySmall)
        }
        progress.detail?.takeIf { it != progress.issue?.name && it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
    } else if (!progress.running) {
        progress.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun AutofocusPlot(progress: AutofocusProgress) {
    val colors = MaterialTheme.colorScheme
    val plotLabel = stringResource(R.string.autofocus_plot)
    val samples = progress.samples
    val low = samples.minOf { it.position }
    val high = samples.maxOf { it.position }
    val fit = progress.fit
    val floor = minOf(samples.minOf { it.measurement.hfr - it.measurement.uncertainty },
        fit?.valueAt(fit.bestPosition) ?: Double.POSITIVE_INFINITY).coerceAtLeast(0.0)
    val ceiling = maxOf(samples.maxOf { it.measurement.hfr + it.measurement.uncertainty },
        fit?.let { maxOf(it.valueAt(low.toDouble()), it.valueAt(high.toDouble())) } ?: 0.0, floor + 0.5)
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surface) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.autofocus_hfr_axis), style = MaterialTheme.typography.labelSmall)
                Text(stringResource(R.string.autofocus_plot_top, ceiling), style = MaterialTheme.typography.labelSmall)
            }
            Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = plotLabel }) {
                val inset = 6.dp.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(1f)
                val height = size.height - 2 * inset
                fun x(position: Double): Float = if (high == low) size.width / 2 else
                    inset + ((position - low) / (high.toDouble() - low) * width).toFloat()
                fun y(hfr: Double): Float = inset + ((1 - (hfr - floor) / (ceiling - floor)) * height).toFloat()
                for (i in 0..4) {
                    val y = inset + height * i / 4
                    drawLine(colors.outlineVariant, Offset(inset, y), Offset(inset + width, y))
                }
                if (fit != null) {
                    val path = Path()
                    for (i in 0..48) {
                        val position = low + (high.toDouble() - low) * i / 48
                        val point = Offset(x(position), y(fit.valueAt(position)))
                        if (i == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                    }
                    drawPath(path, colors.primary, style = Stroke(2.dp.toPx()))
                    val target = x(fit.bestPosition)
                    drawLine(colors.tertiary, Offset(target, inset), Offset(target, inset + height), 1.dp.toPx())
                }
                for ((position, metric) in samples) {
                    val x = x(position.toDouble())
                    drawLine(colors.secondary, Offset(x, y(metric.hfr + metric.uncertainty)),
                        Offset(x, y((metric.hfr - metric.uncertainty).coerceAtLeast(floor))), 1.dp.toPx())
                    drawCircle(colors.secondary, 3.dp.toPx(), Offset(x, y(metric.hfr)))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(low.toString(), style = MaterialTheme.typography.labelSmall)
                Text(stringResource(R.string.autofocus_position_axis), style = MaterialTheme.typography.labelSmall)
                Text(high.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
