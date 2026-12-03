@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.indigo.mobileobservatory.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.stacking.*
import com.indigo.mobileobservatory.ui.components.NoticeTone
import com.indigo.mobileobservatory.ui.components.ObservatoryNotice
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel

@Composable
internal fun CalibrationEntry(vm: CameraViewModel, onOpen: () -> Unit) {
    val state by vm.stacking.calibration.state.collectAsStateWithPageLifecycle()
    OutlinedButton(onClick = onOpen, modifier = Modifier.fillMaxWidth().testTag("stack-calibration-open")) {
        val labels = CalibrationType.values().filter { it in state.selectedIds }.map { calibrationShortLabel(it) }
        Text(stringResource(R.string.stack_cal_entry, labels.joinToString(" + ").ifEmpty { stringResource(R.string.stack_cal_none) }))
    }
}

/** A compact library first; each type exposes its own short capture guide on demand. */
@Composable
internal fun CalibrationPanel(vm: CameraViewModel, onDismiss: () -> Unit, onCamera: () -> Unit, fitsChoices: Boolean = false) {
    val coordinator = vm.stacking
    val library = coordinator.calibration
    val state by library.state.collectAsStateWithPageLifecycle()
    val task by coordinator.task.collectAsStateWithPageLifecycle()
    val recording by vm.isRecording.collectAsStateWithPageLifecycle()
    var typeName by rememberSaveable { mutableStateOf<String?>(null) }
    val type = typeName?.let(CalibrationType::valueOf)
    var guideStep by rememberSaveable { mutableIntStateOf(-1) }
    var masterCfa by rememberSaveable { mutableStateOf(SerCfaInterpretation.AUTO) }
    var browse by rememberSaveable { mutableStateOf(false) }
    var selectionMenu by rememberSaveable { mutableStateOf<String?>(null) }
    var fitsType by rememberSaveable { mutableStateOf<CalibrationType?>(null) }
    var browseFits by rememberSaveable { mutableStateOf(false) }
    var applyingFits by rememberSaveable { mutableStateOf(false) }
    val dismiss = { library.discardChoices(); onDismiss() }
    fun chooseStored(category: CalibrationType, id: String?) {
        if (fitsChoices) library.stageChoice(category, CalibrationChoice.Stored(id))
        else library.selectMaster(category, id)
    }
    LaunchedEffect(applyingFits, state.busy, state.pendingChoices, state.message) {
        if (applyingFits && !state.busy) {
            if (state.pendingChoices.isEmpty() && state.message.isEmpty()) onDismiss()
            if (state.pendingChoices.isEmpty() || state.message.isNotEmpty()) applyingFits = false
        }
    }
    val fitsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        fitsType?.let { if (uris.isNotEmpty()) library.stageFits(it, uris) }
        fitsType = null
    }
    if (browseFits) {
        AppRecordingPicker(vm, onDismiss = { browseFits = false }, onCamera = onCamera, fitsOnly = true,
            onSelect = { file -> fitsType?.let { library.stageFits(it, listOf(Uri.fromFile(file))) }; browseFits = false },
            onSelectFits = { files -> fitsType?.let { library.stageFits(it, files.map(Uri::fromFile)) }; browseFits = false })
        return
    }
    var resetConfirmation by remember { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    val latestType by rememberUpdatedState(type)
    val latestCfa by rememberUpdatedState(masterCfa)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val category = latestType
        if (uri != null && category != null) library.importMaster(category, uri, latestCfa)
    }
    if (browse && type != null) {
        AppRecordingPicker(vm, onDismiss = { browse = false },
            onSelect = { file -> browse = false; library.createMaster(type, file, masterCfa) },
            onCamera = { browse = false; onDismiss(); onCamera() })
        return
    }
    if (resetConfirmation) AlertDialog(onDismissRequest = { resetConfirmation = false },
        title = { Text(stringResource(R.string.stack_cal_reset)) },
        text = { Text(stringResource(R.string.stack_cal_reset_hint)) },
        confirmButton = { TextButton(onClick = {
            coordinator.resetLive(); coordinator.clearPlanetary(); resetConfirmation = false
        }) { Text(stringResource(R.string.stack_cal_reset)) } },
        dismissButton = { TextButton(onClick = { resetConfirmation = false }) { Text(stringResource(R.string.cancel)) } })
    deleteId?.let { id ->
        AlertDialog(onDismissRequest = { deleteId = null },
            title = { Text(stringResource(R.string.stack_cal_delete)) },
            text = { Text(stringResource(R.string.stack_cal_delete_hint)) },
            confirmButton = { TextButton(onClick = { library.deleteMaster(id); deleteId = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.cancel)) } })
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().fillMaxHeight(.94f).padding(16.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (type != null) TextButton(onClick = { if (guideStep >= 0) guideStep = -1 else typeName = null }) { Text(stringResource(if (guideStep >= 0) R.string.stack_cal_library_back else R.string.back)) }
                    Text(if (type == null) stringResource(R.string.stack_cal_title) else calibrationTypeLabel(type),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = dismiss) { Text(stringResource(if (state.pendingChoices.isEmpty() || state.busy)
                        R.string.stack_cal_done else R.string.cancel)) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.busy) {
                        Text(stringResource(R.string.stack_cal_working))
                        if (state.total > 0) {
                            LinearProgressIndicator((state.completed.toDouble()/state.total).toFloat().coerceIn(0f,1f), Modifier.fillMaxWidth())
                            Text("${state.completed} / ${state.total}")
                        } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = library::cancel) { Text(stringResource(R.string.cancel)) }
                    }
                    if (state.message.isNotEmpty()) ObservatoryNotice(
                        title = stringResource(R.string.stack_cal_title),
                        body = stackMessage(state.message),
                        tone = calibrationMessageTone(state.message)
                    )
                    if (state.locked) {
                        Text(stringResource(R.string.stack_cal_locked), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { resetConfirmation = true }, enabled = !state.busy && !task.busy) {
                            Text(stringResource(R.string.stack_cal_reset))
                        }
                    }
                    if (type == null) {
                        Text(stringResource(R.string.stack_cal_optional), style = MaterialTheme.typography.bodySmall)
                        CalibrationType.values().forEach { category ->
                            val selected = state.masters.firstOrNull { it.id == state.selectedIds[category] }
                            val pending = state.pendingChoices[category]
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = {
                                    if (fitsChoices && state.initialized && !state.locked && !state.busy) selectionMenu = category.name
                                    else { typeName = category.name; guideStep = -1; library.clearMessage() }
                                },
                                    modifier = Modifier.weight(1f)) {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(calibrationTypeLabel(category), style = MaterialTheme.typography.titleSmall)
                                        val label = when (pending) {
                                            is CalibrationChoice.Fits -> stringResource(R.string.stack_cal_fits_count, pending.files.size)
                                            is CalibrationChoice.Stored -> state.masters.firstOrNull { it.id == pending.id }?.name
                                            null -> selected?.name
                                        }
                                        Text(label ?: stringResource(R.string.stack_cal_none), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                Box {
                                    TextButton(
                                        onClick = { selectionMenu = category.name },
                                        enabled = state.initialized && !state.locked && !state.busy &&
                                            (fitsChoices || state.masters.any { it.type == category } || selected != null),
                                        modifier = Modifier.testTag("calibration-select-${category.name}")
                                    ) { Text(stringResource(R.string.stack_cal_select)) }
                                    DropdownMenu(
                                        expanded = selectionMenu == category.name,
                                        onDismissRequest = { selectionMenu = null }
                                    ) {
                                        if (fitsChoices) {
                                            DropdownMenuItem(text = { Text(stringResource(R.string.stack_cal_local_fits)) },
                                                onClick = { selectionMenu = null; fitsType = category; browseFits = true })
                                            DropdownMenuItem(text = { Text(stringResource(R.string.stack_cal_external_fits)) },
                                                onClick = { selectionMenu = null; fitsType = category; fitsPicker.launch(arrayOf("*/*")) })
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.stack_cal_use_none)) },
                                            onClick = {
                                                chooseStored(category, null)
                                                selectionMenu = null
                                            }
                                        )
                                        state.masters.filter { it.type == category }.forEach { master ->
                                            DropdownMenuItem(
                                                text = { Text(master.name) },
                                                onClick = {
                                                    chooseStored(category, master.id)
                                                    selectionMenu = null
                                                }
                                            )
                                        }
                                        if (fitsChoices) DropdownMenuItem(text = { Text(stringResource(R.string.stack_cal_guide)) },
                                            onClick = { selectionMenu = null; typeName = category.name; guideStep = 0 })
                                    }
                                }
                            }
                        }
                        if (state.selectedIds.isNotEmpty() && state.pendingChoices.isEmpty()) TextButton(onClick = {
                            if (fitsChoices) state.selectedIds.keys.forEach { chooseStored(it, null) }
                            else library.clearSelection()
                        },
                            enabled = state.initialized && !state.locked && !state.busy) {
                            Text(stringResource(R.string.stack_cal_clear_all))
                        }
                    } else if (guideStep >= 0) {
                        Text(stringResource(R.string.stack_cal_step, guideStep+1), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(when (guideStep) {
                            0 -> when (type) {
                                CalibrationType.BIAS -> R.string.stack_cal_bias_prepare
                                CalibrationType.DARK -> R.string.stack_cal_dark_prepare
                                CalibrationType.FLAT -> R.string.stack_cal_flat_prepare
                            }
                            1 -> when (type) {
                                CalibrationType.BIAS -> R.string.stack_cal_bias_settings
                                CalibrationType.DARK -> R.string.stack_cal_dark_settings
                                CalibrationType.FLAT -> if (fitsChoices) R.string.stack_cal_fits_flat_settings else R.string.stack_cal_flat_settings
                            }
                            else -> if (fitsChoices) R.string.stack_cal_fits_record_steps else R.string.stack_cal_record_steps
                        }))
                        if (guideStep == 2) {
                            OutlinedButton(onClick = {
                                vm.setRecordFormat(if (fitsChoices) "FITS" else "SER")
                                vm.setCaptureFrameType(type)
                                dismiss()
                                onCamera()
                            },
                                enabled = !recording && !state.locked && !state.busy, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(if (fitsChoices) R.string.stack_cal_go_fits_camera else R.string.stack_cal_go_camera))
                            }
                            TextButton(onClick = {
                                guideStep = -1
                                if (fitsChoices) { fitsType = type; typeName = null; browseFits = true } else browse = true
                            }, enabled = !state.locked && !state.busy) {
                                Text(stringResource(if (fitsChoices) R.string.stack_cal_local_fits else R.string.stack_cal_already_recorded))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (guideStep > 0) TextButton(onClick = { guideStep-- }) { Text(stringResource(R.string.stack_cal_previous)) }
                            if (guideStep < 2) Button(onClick = { guideStep++ }) { Text(stringResource(R.string.stack_cal_next)) }
                        }
                    } else {
                        OutlinedButton(onClick = { guideStep = 0 }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_cal_guide)) }
                        TextButton(onClick = { chooseStored(type, null); if (fitsChoices) typeName = null }, enabled = !state.locked && !state.busy) {
                            Text(stringResource(R.string.stack_cal_use_none))
                        }
                        state.masters.filter { it.type == type }.forEach { master ->
                            val selected = state.selectedIds[type] == master.id
                            OutlinedButton(onClick = { chooseStored(type, master.id); if (fitsChoices) typeName = null },
                                enabled = !state.locked && !state.busy, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(if (selected) stringResource(R.string.stack_cal_selected, master.name) else master.name)
                                    Text("${master.geometry.width} × ${master.geometry.height} · ${master.geometry.layout} · ${master.frameCount} " + stringResource(R.string.stack_cal_frames), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            TextButton(onClick = { deleteId = master.id }, enabled = !selected && !state.locked && !state.busy) {
                                Text(stringResource(R.string.stack_cal_delete))
                            }
                        }
                        if (state.masters.none { it.type == type }) Text(stringResource(R.string.stack_cal_library_empty), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.stack_cfa_master), style = MaterialTheme.typography.labelMedium)
                        SerCfaSelector(masterCfa, enabled = !state.locked && !state.busy, onSelect = { masterCfa = it })
                        Button(onClick = { browse = true }, enabled = !state.locked && !state.busy,
                            modifier = Modifier.fillMaxWidth().testTag("calibration-create-from-recording")) {
                            Text(stringResource(R.string.stack_cal_from_recording))
                        }
                        TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !state.locked && !state.busy) { Text(stringResource(R.string.stack_cal_import_ser)) }
                    }
                }
                if (type == null && fitsChoices && state.pendingChoices.isNotEmpty()) {
                    Button(onClick = { applyingFits = true; library.applyChoices() },
                        enabled = !state.busy && !state.locked, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.stack_cal_apply_fits))
                    }
                }
            }
        }
    }
}

private fun calibrationMessageTone(message: String): NoticeTone =
    when (message.substringBefore(':')) {
        "calibration_master_created", "calibration_busy", "calibration_cancelled" -> NoticeTone.INFO
        "calibration_reset_required" -> NoticeTone.WARNING
        else -> NoticeTone.ERROR
    }

@Composable
internal fun calibrationTypeLabel(type: CalibrationType) = stringResource(when (type) {
    CalibrationType.BIAS -> R.string.stack_cal_bias
    CalibrationType.DARK -> R.string.stack_cal_dark
    CalibrationType.FLAT -> R.string.stack_cal_flat
})

@Composable
internal fun calibrationShortLabel(type: CalibrationType) = stringResource(when (type) {
    CalibrationType.BIAS -> R.string.capture_target_bias
    CalibrationType.DARK -> R.string.capture_target_dark
    CalibrationType.FLAT -> R.string.capture_target_flat
})
