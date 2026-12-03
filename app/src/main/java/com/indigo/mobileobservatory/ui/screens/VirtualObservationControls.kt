package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlinx.coroutines.delay

@Composable
fun VirtualObservationEntry(vm: CameraViewModel) {
    val session by vm.virtualObservation.collectAsStateWithPageLifecycle()
    val busy by vm.virtualObservationBusy.collectAsStateWithPageLifecycle()
    val message by vm.virtualObservationMessage.collectAsStateWithPageLifecycle()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.virtual_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.virtual_description), style = MaterialTheme.typography.bodySmall)
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::startVirtualObservation, enabled = session == null && !busy,
                modifier = Modifier.testTag("virtual-start")) { Text(stringResource(if (busy) R.string.connecting else R.string.virtual_start)) }
        }
    }
}

@Composable
fun VirtualObservationBar(vm: CameraViewModel, captureOverlay: Boolean = false, expansion: MutableState<Boolean>? = null) {
    VirtualObservationControls(vm, if (captureOverlay) VirtualControlsPlacement.OVERLAY else VirtualControlsPlacement.BAR, expansion)
}

@Composable
internal fun VirtualObservationMenu(vm: CameraViewModel) {
    VirtualObservationControls(vm, VirtualControlsPlacement.MENU)
}

private enum class VirtualControlsPlacement { BAR, OVERLAY, MENU }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VirtualObservationControls(vm: CameraViewModel, placement: VirtualControlsPlacement, expansion: MutableState<Boolean>? = null) {
    val captureOverlay = placement == VirtualControlsPlacement.OVERLAY
    val inMenu = placement == VirtualControlsPlacement.MENU
    val session by vm.virtualObservation.collectAsStateWithPageLifecycle()
    session?.let { active ->
        val expandedState: MutableState<Boolean> = expansion ?: remember(active, placement) { mutableStateOf(inMenu) }
        var expanded by expandedState
        var fine by remember(active) { mutableStateOf(false) }
        var visible by remember(active) { mutableStateOf(active.model.starsVisible) }
        var backlash by remember(active) { mutableStateOf(active.model.decBacklashMs) }
        var failureQueued by remember(active) { mutableStateOf(false) }
        var largePoleOffset by remember(active) { mutableStateOf(false) }
        var errors by remember(active) { mutableStateOf(active.model.poleError()) }
        LaunchedEffect(active, expanded) {
            if (expanded) while (true) {
                errors = active.model.poleError()
                failureQueued = active.model.failedSolvesRemaining > 0
                delay(500)
            }
        }
        BackHandler(enabled = captureOverlay && expanded) { expanded = false }
        Surface(color = MaterialTheme.colorScheme.secondaryContainer,
            shape = if (captureOverlay) MaterialTheme.shapes.medium else androidx.compose.ui.graphics.RectangleShape,
            modifier = Modifier.testTag("virtual-banner")) {
            Column(if (captureOverlay) Modifier.widthIn(max = 340.dp) else Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                if (captureOverlay) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { expanded = !expanded },
                            modifier = Modifier.weight(1f, fill = false).testTag("virtual-controls"),
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.sim_camera_compact_badge), Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(if (expanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                                stringResource(R.string.virtual_controls), Modifier.size(18.dp))
                        }
                        IconButton(onClick = vm::stopVirtualObservation, modifier = Modifier.testTag("virtual-stop")) {
                            Icon(Icons.Default.Close, stringResource(R.string.sim_camera_stop), Modifier.size(18.dp))
                        }
                    }
                } else if (inMenu) {
                    TextButton(onClick = vm::stopVirtualObservation, modifier = Modifier.testTag("virtual-stop")) {
                        Text(stringResource(R.string.sim_camera_stop))
                    }
                } else BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compact = maxWidth < 320.dp * LocalDensity.current.fontScale
                    val controls = stringResource(R.string.virtual_controls)
                    val exit = stringResource(R.string.sim_camera_stop)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.virtual_badge), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                            maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                        if (compact) {
                            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("virtual-controls")) {
                                Icon(Icons.Default.Tune, controls)
                            }
                            IconButton(onClick = vm::stopVirtualObservation, modifier = Modifier.testTag("virtual-stop")) {
                                Icon(Icons.Default.Close, exit)
                            }
                        } else {
                            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("virtual-controls")) { Text(controls) }
                            TextButton(onClick = vm::stopVirtualObservation, modifier = Modifier.testTag("virtual-stop")) { Text(exit) }
                        }
                    }
                }
                if (expanded) Column(if (captureOverlay) Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)
                    else Modifier) {
                    Text(stringResource(R.string.virtual_errors, errors.first * 60, errors.second * 60), style = MaterialTheme.typography.labelSmall)
                    val step = if (fine) 1.0 / 60 else .1
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            largePoleOffset = !largePoleOffset
                            active.model.setPoleError(
                                if (largePoleOffset) .8 else com.indigo.mobileobservatory.simulation.VirtualObservatory.DEFAULT_AZIMUTH_ERROR_DEG,
                                if (largePoleOffset) .6 else com.indigo.mobileobservatory.simulation.VirtualObservatory.DEFAULT_ALTITUDE_ERROR_DEG)
                            errors = active.model.poleError()
                        }, modifier = Modifier.testTag("virtual-polar-preset")) {
                            Text(stringResource(if (largePoleOffset) R.string.virtual_small_polar_offset else R.string.virtual_large_polar_offset))
                        }
                        listOf(Triple(R.string.virtual_east, step, 0.0), Triple(R.string.virtual_west, -step, 0.0),
                            Triple(R.string.virtual_up, 0.0, step), Triple(R.string.virtual_down, 0.0, -step)).forEachIndexed { i, action ->
                            OutlinedButton(onClick = { active.model.adjustPole(action.second, action.third); errors = active.model.poleError() },
                                modifier = Modifier.testTag("virtual-adjust-$i")) { Text(stringResource(action.first)) }
                        }
                        TextButton(onClick = { fine = !fine }) { Text(stringResource(R.string.virtual_step, if (fine) 1 else 6)) }
                        TextButton(onClick = { visible = !active.model.starsVisible; active.model.starsVisible = visible }, modifier = Modifier.testTag("virtual-stars")) {
                            Text(stringResource(if (visible) R.string.virtual_hide_stars else R.string.virtual_show_stars))
                        }
                        TextButton(onClick = { active.model.failedSolvesRemaining = 2; failureQueued = true }, modifier = Modifier.testTag("virtual-fail-solve")) {
                            Text(stringResource(if (failureQueued) R.string.virtual_failure_queued else R.string.virtual_fail_solve))
                        }
                        TextButton(onClick = { backlash = if (backlash == 1800) 3000 else 1800; active.model.decBacklashMs = backlash }) {
                            Text(stringResource(R.string.virtual_backlash, backlash))
                        }
                    }
                }
            }
        }
    }
}
