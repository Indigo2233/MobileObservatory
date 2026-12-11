@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.indigo.mobileobservatory.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.mount.MountCoordinates
import com.indigo.mobileobservatory.sequence.catalog.SequenceCatalog
import com.indigo.mobileobservatory.sequence.SessionFrame
import com.indigo.mobileobservatory.sequence.SimpleSequenceDraft
import com.indigo.mobileobservatory.sequence.SequenceEditorMode
import com.indigo.mobileobservatory.sequence.SequencePhase
import com.indigo.mobileobservatory.sequence.SimpleExposureRow
import com.indigo.mobileobservatory.sequence.catalog.SequenceHardwareSnapshot
import com.indigo.mobileobservatory.sequence.catalog.SequenceIssue
import com.indigo.mobileobservatory.sequence.catalog.validateSequence
import com.indigo.mobileobservatory.sequence.plannedFrames
import com.indigo.mobileobservatory.sequence.targetAltitudeCurve
import com.indigo.mobileobservatory.sequence.toNinaSequence
import com.indigo.mobileobservatory.sequence.tonightWindow
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SequenceProgressStrip(
    title: String,
    detail: String,
    paused: Boolean,
    canResume: Boolean,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onOpen, modifier = Modifier.weight(1f)) {
            Column {
                Text(sequenceCommandTitle(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (paused) TextButton(onClick = onResume, enabled = canResume) { Text(stringResource(R.string.resume)) }
        else TextButton(onClick = onPause) { Text(stringResource(R.string.pause)) }
        TextButton(onClick = onStop) { Text(stringResource(R.string.sequence_stop)) }
    }
}

@Composable
fun SequenceScreen(
    viewModel: CameraViewModel,
    redNightMode: Boolean,
    onOpenGuiding: () -> Unit,
    onOpenAccessories: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtime = viewModel.sequenceRuntime
    val state by runtime.state.collectAsStateWithPageLifecycle()
    val mode by runtime.mode.collectAsStateWithPageLifecycle()
    val draft by runtime.draft.collectAsStateWithPageLifecycle()
    val document by runtime.document.collectAsStateWithPageLifecycle()
    val frames by runtime.frames.collectAsStateWithPageLifecycle()
    val autofocus by runtime.autofocus.collectAsStateWithPageLifecycle()
    val sensorTemp by viewModel.sensorTempTenths.collectAsStateWithPageLifecycle()
    val coolerOn by viewModel.coolerOn.collectAsStateWithPageLifecycle()
    val coordinates by viewModel.mountCoordinates.collectAsStateWithPageLifecycle()
    val site by viewModel.mountSite.collectAsStateWithPageLifecycle()
    val tracking by viewModel.mountTrackingEnabled.collectAsStateWithPageLifecycle()
    val guideRms by viewModel.guideTotalRmsPx.collectAsStateWithPageLifecycle()
    val guideRunning by viewModel.guideRunning.collectAsStateWithPageLifecycle()
    val wheelConnected by viewModel.filterWheelConnected.collectAsStateWithPageLifecycle()
    val filterNames by viewModel.filterWheelSlotNames.collectAsStateWithPageLifecycle()
    val skyTarget by viewModel.sequenceSkyPick.collectAsStateWithPageLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val mountConnection by viewModel.mountConnectionState.collectAsStateWithPageLifecycle()
    val eafConnected by viewModel.eafConnected.collectAsStateWithPageLifecycle()
    val coverConnected by viewModel.coverConnected.collectAsStateWithPageLifecycle()
    val calibratorMaxBrightness by viewModel.calibratorMaxBrightness.collectAsStateWithPageLifecycle()
    val heaterSupported by viewModel.heaterSupported.collectAsStateWithPageLifecycle()
    val heaterMaxLevel by viewModel.heaterMaxLevel.collectAsStateWithPageLifecycle()
    val rotatorConnected by viewModel.rotatorConnected.collectAsStateWithPageLifecycle()
    val sequenceSettings by viewModel.sequenceSettings.collectAsStateWithPageLifecycle()
    val guideConnection by viewModel.guideConnectionState.collectAsStateWithPageLifecycle()
    val coolingInfo by viewModel.coolingInfo.collectAsStateWithPageLifecycle()
    val usbBandwidthRange by viewModel.usbBandwidthRange.collectAsStateWithPageLifecycle()
    val virtualStatus by viewModel.virtualSequenceStatus.collectAsStateWithPageLifecycle()
    var startIssues by remember { mutableStateOf<List<SequenceIssue>?>(null) }
    var page by rememberSaveable { mutableStateOf("edit") }
    var templateName by rememberSaveable { mutableStateOf("") }
    val showSavedDraft by runtime.showSavedDraft.collectAsStateWithPageLifecycle()
    LaunchedEffect(showSavedDraft) {
        if (showSavedDraft) {
            page = "edit"
            templateName = ""
            runtime.savedDraftShown()
        }
    }
    var fileMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportJson by remember { mutableStateOf<String?>(null) }
    val running = state.phase == SequencePhase.Running || state.phase == SequencePhase.Paused
    val chartColor = if (redNightMode) Color(0xFFE53935) else MaterialTheme.colorScheme.primary
    val realHardware = SequenceHardwareSnapshot(
        cameraConnected = connection is ConnectionState.Connected,
        coolingCapable = coolingInfo != null,
        usbBandwidthCapable = usbBandwidthRange != null,
        dewHeater = heaterSupported && heaterMaxLevel > 0,
        filterWheelConnected = wheelConnected,
        focuserConnected = eafConnected,
        guiderConnected = guideConnection is ConnectionState.Connected,
        mountConnected = mountConnection is MountConnectionState.Connected,
        coverConnected = coverConnected,
        rotatorConnected = rotatorConnected,
        flatPanelConnected = coverConnected && calibratorMaxBrightness > 0,
        filterNames = filterNames.filter { it.isNotBlank() }
    )
    val hardware = viewModel.virtualSequenceHardwareSnapshot ?: realHardware
    val displayCoordinates = virtualStatus?.let { MountCoordinates(it.raHours, it.decDeg) } ?: coordinates
    val displayTracking = virtualStatus?.tracking ?: tracking
    val displaySensorTemp = virtualStatus?.sensorTemperatureTenths ?: sensorTemp
    val displayCoolerOn = virtualStatus?.coolerOn ?: coolerOn
    val displayGuideRms = virtualStatus?.guideRmsPx ?: guideRms
    val displayGuideRunning = virtualStatus?.guiding ?: guideRunning
    val displayFilterNames = viewModel.virtualSequenceHardwareSnapshot?.filterNames ?: filterNames
    val remainingDraft by runtime.remainingDraft.collectAsStateWithPageLifecycle()
    val unconfirmedExposure by runtime.unconfirmedExposure.collectAsStateWithPageLifecycle()
    var confirmFullRestart by remember { mutableStateOf(false) }
    var checkingRecovery by remember(runtime) { mutableStateOf(true) }
    var restartAfterPreflight by remember { mutableStateOf(false) }
    var saveTemplate by rememberSaveable { mutableStateOf(false) }
    val plannedFrameCount = if (mode == SequenceEditorMode.Simple) {
        draft.plannedFrames()
    } else {
        document?.plannedFrames()
    }
    fun requestStart(confirmRestart: Boolean = false) {
        if (checkingRecovery || viewModel.sequenceStartBlockedByAutofocus()) return
        if (state.phase == SequencePhase.Interrupted && !confirmRestart) {
            confirmFullRestart = true
            return
        }
        val root = if (mode == SequenceEditorMode.Simple) draft.toNinaSequence() else runtime.document.value
        val issues = root?.let { validateSequence(it, hardware) }.orEmpty()
        if (issues.isEmpty()) runtime.start(sequenceSettings, confirmRestart = confirmRestart)
        else {
            restartAfterPreflight = confirmRestart
            startIssues = issues
        }
    }
    val fileErrorText = stringResource(R.string.sequence_file_error)
    val fileAction: (() -> Unit) -> Unit = { action ->
        try {
            action()
            fileMessage = null
        } catch (error: Exception) {
            fileMessage = fileErrorText.format(error.message.orEmpty())
        }
    }
    val fileImportedText = stringResource(R.string.sequence_file_imported)
    val fileExportedText = stringResource(R.string.sequence_file_exported)
    val fileSharedText = stringResource(R.string.sequence_file_shared)
    val shareTitle = stringResource(R.string.sequence_share_file)
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = runCatching {
                val name = withContext(Dispatchers.IO) { sequenceDisplayName(context, uri) ?: uri.lastPathSegment }
                val json = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    } ?: error("open")
                }
                runtime.importJson(name, json)
                templateName = name?.substringBeforeLast('.', missingDelimiterValue = name)
                    ?.takeIf { it.isNotBlank() }
                    ?: runtime.suggestedFileName().substringBeforeLast('.')
                page = "edit"
                name ?: runtime.suggestedFileName()
            }
            fileMessage = result.fold(
                onSuccess = { fileImportedText.format(it) },
                onFailure = { fileErrorText.format(it.message.orEmpty()) }
            )
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val json = pendingExportJson
        pendingExportJson = null
        if (uri == null || json == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("open")
                }
            }
            fileMessage = result.fold(
                onSuccess = { fileExportedText },
                onFailure = { fileErrorText.format(it.message.orEmpty()) }
            )
        }
    }

    LaunchedEffect(runtime) {
        try {
            if (runtime.restoreInterruptedSession()) page = "status"
        } catch (error: java.io.IOException) {
            fileMessage = fileErrorText.format(error.message.orEmpty())
        } catch (error: org.json.JSONException) {
            fileMessage = fileErrorText.format(error.message.orEmpty())
        } catch (error: IllegalArgumentException) {
            fileMessage = fileErrorText.format(error.message.orEmpty())
        } finally {
            checkingRecovery = false
        }
    }
    LaunchedEffect(state.phase) {
        if (running || state.phase == SequencePhase.Interrupted) page = "status"
    }

    Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (virtualStatus != null) {
            Text(
                stringResource(R.string.sequence_virtual_devices_banner),
                color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.labelMedium
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = page == "edit", onClick = { page = "edit" }, label = { Text(stringResource(R.string.sequence_edit)) })
            FilterChip(selected = page == "status", onClick = { page = "status" }, label = { Text(stringResource(R.string.sequence_status)) })
        }
        if (page == "edit") {
            val runningReadonly = running
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (runningReadonly) {
                    Text(stringResource(R.string.sequence_running_readonly))
                    TextButton(onClick = { page = "status" }) { Text(stringResource(R.string.sequence_open_status)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == SequenceEditorMode.Simple,
                        onClick = { runtime.setMode(SequenceEditorMode.Simple) },
                        enabled = !running,
                        label = { Text(stringResource(R.string.sequence_simple)) }
                    )
                    FilterChip(
                        selected = mode == SequenceEditorMode.Advanced,
                        onClick = { runtime.setMode(SequenceEditorMode.Advanced) },
                        enabled = !running,
                        label = { Text(stringResource(R.string.sequence_advanced)) }
                    )
                    SequenceFileActions(
                        enabled = !running,
                        onSave = if (mode == SequenceEditorMode.Simple) { { saveTemplate = true } } else null,
                        onConvert = if (mode == SequenceEditorMode.Simple) { { runtime.importSimpleDraft() } } else null,
                        onImport = { importLauncher.launch(arrayOf("application/json", "text/json", "text/plain", "*/*")) },
                        onExport = {
                            pendingExportJson = runtime.exportJson()
                            exportLauncher.launch(runtime.suggestedFileName())
                        },
                        onShare = {
                            scope.launch {
                                val result = runCatching {
                                    val file = withContext(Dispatchers.IO) { runtime.shareFile() }
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/json"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, file.name)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, shareTitle))
                                }
                                fileMessage = result.fold(
                                    onSuccess = { fileSharedText },
                                    onFailure = { fileErrorText.format(it.message.orEmpty()) }
                                )
                            }
                        }
                    )
                }
                fileMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (mode == SequenceEditorMode.Simple) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SimpleEditor(
                            draft = draft,
                            enabled = !running,
                            rotatorConnected = hardware.rotatorConnected,
                            skyTarget = skyTarget,
                            filterNames = hardware.filterNames
                        ) { runtime.updateDraft(it) }
                    }
                } else {
                    SequenceAdvancedEditor(
                        runtime = runtime,
                        fileAction = fileAction,
                        enabled = !running,
                        hardware = hardware,
                        latitudeDeg = site?.latitudeDeg,
                        longitudeDeg = site?.longitudeDeg,
                        chartColor = chartColor,
                        skyTarget = skyTarget,
                        pointingRaHours = displayCoordinates?.raHours,
                        pointingDecDeg = displayCoordinates?.decDeg,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (checkingRecovery) stringResource(R.string.seq_check_last_run)
                        else plannedFrameCount?.let { stringResource(R.string.seq_planned_frames, it) }.orEmpty(),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        modifier = Modifier.testTag("sequence_start_plan"),
                        onClick = { requestStart() },
                        enabled = !checkingRecovery && !running && (mode != SequenceEditorMode.Simple || draft.plannedFrames() > 0)
                    ) { Text(stringResource(R.string.sequence_start)) }
                }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.phase == SequencePhase.Interrupted) {
                    Text(stringResource(R.string.sequence_interrupted))
                    state.message?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    if (unconfirmedExposure) Text(stringResource(R.string.seq_unconfirmed_exposure))
                    remainingDraft?.let { remainder ->
                        Button(onClick = { if (runtime.prepareRemainingDraft()) page = "edit" }) {
                            Text(stringResource(R.string.seq_prepare_remaining, remainder.plannedFrames()))
                        }
                    }
                } else {
                    val phaseText = when (state.phase) {
                        SequencePhase.Idle -> R.string.seq_idle
                        SequencePhase.Running -> R.string.running
                        SequencePhase.Paused -> R.string.seq_paused
                        SequencePhase.Completed -> R.string.seq_completed
                        SequencePhase.Stopped -> R.string.seq_stopped
                        SequencePhase.Failed -> R.string.seq_failed
                        SequencePhase.Interrupted -> R.string.sequence_interrupted
                    }
                    Text(listOfNotNull(stringResource(phaseText), state.currentClassName?.let { sequenceCommandTitle(it) })
                        .joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                    state.message?.takeIf { it.isNotBlank() }?.let { Text(it) }
                }
                Text(sequenceFrameProgress(state.framesDone, plannedFrameCount))
                if (running) SequenceNotificationOption()
                if (running) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = runtime::skip, enabled = running, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.sequence_skip))
                    }
                    Button(onClick = runtime::skipToEnd, enabled = running, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.sequence_skip_to_end))
                    }
                }
                if (frames.isNotEmpty()) SequenceFrameHistory(frames, chartColor)
                SequenceDisclosure(stringResource(R.string.seq_observing_details)) {
                    virtualStatus?.let { status ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.sequence_virtual_device_status))
                                Text(stringResource(
                                    R.string.sequence_virtual_accessory_status,
                                    if (status.dewHeaterOn) 1 else 0,
                                    status.usbLimit
                                ))
                                Text(stringResource(
                                    R.string.sequence_virtual_flat_status,
                                    if (status.flatLightOn) 1 else 0,
                                    status.flatBrightness
                                ))
                                Text(stringResource(
                                    R.string.sequence_virtual_duration_status,
                                    status.lastCoolingDurationMinutes,
                                    status.lastWarmingDurationMinutes
                                ))
                                Text(stringResource(
                                    R.string.sequence_virtual_guiding_status,
                                    if (status.guideForceCalibration) 1 else 0
                                ))
                            }
                        }
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.sequence_mount_attitude))
                            Text("RA ${displayCoordinates?.formatRa().orEmpty()}  Dec ${displayCoordinates?.formatDec().orEmpty()}")
                            Text(if (displayTracking == null) stringResource(R.string.tracking_unknown)
                                else stringResource(R.string.sequence_tracking, if (displayTracking) 1 else 0))
                            Text(stringResource(R.string.sequence_camera_temp, displaySensorTemp / 10.0, if (displayCoolerOn) 1 else 0))
                            Text(stringResource(R.string.sequence_guide_rms, displayGuideRms, if (displayGuideRunning) 1 else 0))
                            Text(displayFilterNames.joinToString())
                            Row {
                                TextButton(onClick = onOpenGuiding) { Text(stringResource(R.string.guiding)) }
                                TextButton(onClick = onOpenAccessories) { Text(stringResource(R.string.tab_accessories)) }
                            }
                        }
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.sequence_target_altitude))
                            val curve = if (site != null) {
                                val window = tonightWindow(Instant.now())
                                targetAltitudeCurve(
                                    raHours = draft.raHours,
                                    decDeg = draft.decDegrees,
                                    latitudeDeg = site!!.latitudeDeg,
                                    longitudeDeg = site!!.longitudeDeg,
                                    from = window.first,
                                    until = window.second
                                ).map { it.altitudeDeg }
                            } else {
                                emptyList()
                            }
                            MetricChart(curve, chartColor, Modifier.fillMaxWidth().height(120.dp))
                        }
                    }
                    if (autofocus.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(stringResource(R.string.sequence_autofocus_history))
                            autofocus.forEach { run ->
                                Text("${run.position}  HFR ${run.hfr}  ${run.filter.orEmpty()}  ${run.temperatureC ?: "-"}")
                                MetricChart(run.curve.map { it.second }, chartColor, Modifier.fillMaxWidth().height(80.dp))
                            }
                        }
                    }
                }
            }
            if (running) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.phase == SequencePhase.Paused) {
                    Button(onClick = runtime::resume, enabled = !runtime.control.requiresSkip, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.resume))
                    }
                } else {
                    Button(
                        onClick = runtime::pause,
                        enabled = state.phase == SequencePhase.Running,
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.pause)) }
                }
                Button(onClick = runtime::stop, enabled = running, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.sequence_stop))
                }
            }
        }
    }
    if (saveTemplate) {
        var saveName by rememberSaveable { mutableStateOf(templateName.ifBlank { draft.title }) }
        AlertDialog(
            onDismissRequest = { saveTemplate = false },
            title = { Text(stringResource(R.string.sequence_save_as_template)) },
            text = {
                OutlinedTextField(value = saveName, onValueChange = { saveName = it },
                    singleLine = true, label = { Text(stringResource(R.string.sequence_template)) })
            },
            confirmButton = {
                TextButton(enabled = saveName.isNotBlank(), onClick = {
                    saveTemplate = false
                    fileAction {
                        runtime.save(saveName)
                        templateName = saveName
                    }
                }) { Text(stringResource(R.string.sequence_save)) }
            },
            dismissButton = { TextButton(onClick = { saveTemplate = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (confirmFullRestart) {
        AlertDialog(
            onDismissRequest = { confirmFullRestart = false },
            title = { Text(stringResource(R.string.seq_restart_title)) },
            text = { Text(stringResource(R.string.seq_restart_detail)) },
            confirmButton = { TextButton(onClick = { confirmFullRestart = false; requestStart(true) }) {
                Text(stringResource(R.string.seq_restart_full))
            } },
            dismissButton = { TextButton(onClick = { confirmFullRestart = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    val pendingIssues = startIssues
    if (pendingIssues != null) {
        AlertDialog(
            onDismissRequest = { startIssues = null },
            title = { Text(stringResource(R.string.sequence_preflight_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    pendingIssues.forEach { issue ->
                        val chinese = context.resources.configuration.locales[0].language == "zh"
                        Text("${sequenceCommandTitle(issue.className)} · ${if (chinese) issue.messageZh else issue.messageEn}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !checkingRecovery, onClick = {
                    startIssues = null
                    if (!viewModel.sequenceStartBlockedByAutofocus()) {
                        runtime.start(sequenceSettings, confirmRestart = restartAfterPreflight)
                    }
                }) {
                    Text(stringResource(R.string.sequence_preflight_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { startIssues = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
internal fun SequenceFrameHistory(frames: List<SessionFrame>, chartColor: Color) {
    val latest = frames.lastOrNull() ?: return
    SequenceDisclosure(stringResource(R.string.sequence_history), latest.name) {
        val pageSize = 12
        var endAt by rememberSaveable { mutableStateOf<Int?>(null) }
        val end = endAt?.coerceIn(1, frames.size) ?: frames.size
        val start = (end - pageSize).coerceAtLeast(0)
        val pageFrames = frames.subList(start, end)
        if (frames.size > pageSize) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { endAt = start }, enabled = start > 0) {
                    Text(stringResource(R.string.seq_earlier))
                }
                Text(stringResource(R.string.seq_frame_range, start + 1, end, frames.size))
                TextButton(onClick = {
                    endAt = (end + pageSize).takeIf { it < frames.size }
                }, enabled = end < frames.size) { Text(stringResource(R.string.seq_newer)) }
            }
        }
        pageFrames.asReversed().forEach { frame ->
            Text("${frame.name}  ${frame.filter.orEmpty()}  ${simpleNumber(frame.exposureSeconds)} s  HFR ${frame.hfr ?: "–"}")
            frame.starCount?.let { Text(stringResource(R.string.seq_stars, it), style = MaterialTheme.typography.bodySmall) }
        }
        val hfr = remember(frames) { sessionHfrPoints(frames) }
        if (hfr.isNotEmpty()) {
            Text(stringResource(R.string.seq_session_hfr), style = MaterialTheme.typography.labelMedium)
            MetricChart(hfr, frames.size, chartColor, Modifier.fillMaxWidth().height(100.dp))
        }
    }
}

@Composable
private fun sequenceCommandTitle(className: String): String {
    val spec = SequenceCatalog.specByClass(className) ?: return className
    return if (LocalConfiguration.current.locales[0].language == "zh") spec.titleZh else spec.titleEn
}

@Composable
private fun SequenceFileActions(
    enabled: Boolean,
    onSave: (() -> Unit)?,
    onConvert: (() -> Unit)?,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onShare: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) {
            Text(stringResource(R.string.seq_file))
            Icon(Icons.Default.ExpandMore, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val actions = listOfNotNull(
                onSave?.let { R.string.sequence_save_as_template to it },
                R.string.sequence_import_file to onImport,
                R.string.sequence_export_file to onExport,
                R.string.sequence_share_file to onShare,
                onConvert?.let { R.string.sequence_convert_advanced to it }
            )
            actions.forEach { (label, action) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { expanded = false; action() })
            }
        }
    }
}

@Composable
private fun SequenceDisclosure(title: String, summary: String = "", content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(title)
            if (summary.isNotBlank()) {
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = stringResource(if (expanded) R.string.seq_collapse else R.string.seq_expand))
    }
    if (expanded) content()
}

private fun sequenceDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        } else {
            null
        }
    }

@Composable
internal fun SimpleEditor(
    draft: SimpleSequenceDraft,
    enabled: Boolean,
    rotatorConnected: Boolean,
    skyTarget: com.indigo.mobileobservatory.sequence.SequenceSkyTarget? = null,
    filterNames: List<String> = emptyList(),
    onChange: (com.indigo.mobileobservatory.sequence.SimpleSequenceDraft) -> Unit
) {
    OutlinedTextField(
        value = draft.title,
        onValueChange = { onChange(draft.copy(title = it)) },
        enabled = enabled,
        label = { Text(stringResource(R.string.sequence_target_name)) },
        modifier = Modifier.fillMaxWidth()
    )
    skyTarget?.let { sky ->
        TextButton(onClick = {
            onChange(draft.copy(title = sky.name, raHours = sky.raHours,
                decDegrees = sky.decDeg, positionAngleDeg = sky.positionAngleDeg))
        }, enabled = enabled && draft.targets.isEmpty()) {
            Text(stringResource(R.string.sequence_from_star_map, sky.name))
        }
    }
    SequenceDisclosure(stringResource(R.string.seq_coordinates),
        if (draft.slewBefore || draft.centerBefore) stringResource(R.string.sequence_sky_target_summary,
            draft.raHours, draft.decDegrees, draft.positionAngleDeg) else "") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecimalInputField(
                value = draft.raHours,
                onValueChange = { onChange(draft.copy(raHours = it)) },
                enabled = enabled,
                label = { Text("RA") },
                modifier = Modifier.weight(1f)
            )
            DecimalInputField(
                value = draft.decDegrees,
                onValueChange = { onChange(draft.copy(decDegrees = it)) },
                enabled = enabled,
                label = { Text("Dec") },
                modifier = Modifier.weight(1f)
            )
            if (rotatorConnected || draft.rotateBefore) {
                DecimalInputField(
                    value = draft.positionAngleDeg,
                    onValueChange = { onChange(draft.copy(positionAngleDeg = it)) },
                    enabled = enabled,
                    label = { Text(stringResource(R.string.sequence_position_angle)) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
    if (draft.targets.isNotEmpty()) {
        SequenceDisclosure(stringResource(R.string.sequence_mosaic_panel_summary,
            draft.targets.count { it.enabled }, draft.targets.size)) {
            draft.targets.forEachIndexed { index, target ->
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = target.enabled,
                                onClick = {
                                    if (enabled) {
                                        onChange(
                                            draft.copy(
                                                targets = draft.targets.mapIndexed { targetIndex, current ->
                                                    if (targetIndex == index) {
                                                        current.copy(enabled = !current.enabled)
                                                    } else {
                                                        current
                                                    }
                                                }
                                            )
                                        )
                                    }
                                },
                                enabled = enabled,
                                label = { Text(target.name) }
                            )
                            TextButton(
                                onClick = {
                                    onChange(
                                        draft.copy(
                                            targets = draft.targets.mapIndexed { targetIndex, current ->
                                                current.copy(enabled = targetIndex == index)
                                            }
                                        )
                                    )
                                },
                                enabled = enabled
                            ) {
                                Text(stringResource(R.string.sequence_only_this_panel))
                            }
                        }
                        Text(
                            stringResource(
                                R.string.sequence_mosaic_panel_coordinates,
                                target.panelRow ?: 1,
                                target.panelColumn ?: 1,
                                target.raHours,
                                target.decDegrees
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    if (index > 0) {
                                        val reordered = draft.targets.toMutableList()
                                        val item = reordered.removeAt(index)
                                        reordered.add(index - 1, item)
                                        onChange(draft.copy(targets = reordered))
                                    }
                                },
                                enabled = enabled && index > 0
                            ) { Text(stringResource(R.string.sequence_move_up)) }
                            TextButton(
                                onClick = {
                                    if (index < draft.targets.lastIndex) {
                                        val reordered = draft.targets.toMutableList()
                                        val item = reordered.removeAt(index)
                                        reordered.add(index + 1, item)
                                        onChange(draft.copy(targets = reordered))
                                    }
                                },
                                enabled = enabled && index < draft.targets.lastIndex
                            ) { Text(stringResource(R.string.sequence_move_down)) }
                        }
                    }
                }
            }
        }
    }
    draft.rows.forEachIndexed { index, row ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecimalInputField(
                        value = row.exposureSeconds,
                        onValueChange = { updateRow(draft, index, row.copy(exposureSeconds = it), onChange) },
                        enabled = enabled && row.enabled,
                        label = { Text(stringResource(R.string.sequence_exposure)) },
                        modifier = Modifier.weight(1f)
                    )
                    IntegerInputField(
                        value = row.count,
                        onValueChange = { updateRow(draft, index, row.copy(count = it), onChange) },
                        enabled = enabled && row.enabled,
                        label = { Text(stringResource(R.string.sequence_count)) },
                        modifier = Modifier.weight(1f)
                    )
                }
                val rowSummary = listOfNotNull(
                    row.filterName, row.imageType.takeUnless { it == "LIGHT" },
                    stringResource(R.string.sequence_disabled).takeUnless { row.enabled },
                    "Bin ${row.binX}×${row.binY}".takeUnless { row.binX == 1 && row.binY == 1 }
                ).joinToString(" · ")
                SequenceDisclosure(stringResource(R.string.seq_exposure_options, index + 1), rowSummary) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = row.enabled,
                            onClick = {
                                if (enabled) updateRow(draft, index, row.copy(enabled = !row.enabled), onChange)
                            },
                            enabled = enabled,
                            label = {
                                Text(stringResource(if (row.enabled) R.string.sequence_enabled else R.string.sequence_disabled))
                            }
                        )
                        TextButton(
                            onClick = {
                                onChange(draft.copy(rows = draft.rows.filterIndexed { rowIndex, _ -> rowIndex != index }))
                            },
                            enabled = enabled
                        ) { Text(stringResource(R.string.sequence_remove)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SimpleChoiceField(
                            value = row.filterName.orEmpty(),
                            options = listOf("", row.filterName.orEmpty()) + filterNames,
                            optionLabel = { it.ifBlank { stringResource(R.string.sequence_camera_default) } },
                            onSelect = { updateRow(draft, index, row.copy(filterName = it.ifBlank { null }), onChange) },
                            enabled = enabled && row.enabled,
                            label = stringResource(R.string.sequence_filter),
                            modifier = Modifier.weight(1f)
                        )
                        SimpleChoiceField(
                            value = row.imageType,
                            options = listOf("LIGHT", "FLAT", "DARK", "BIAS", "SNAPSHOT"),
                            onSelect = { updateRow(draft, index, row.copy(imageType = it), onChange) },
                            enabled = enabled && row.enabled,
                            label = stringResource(R.string.sequence_image_type),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    IntegerInputField(
                        value = row.binX,
                        onValueChange = {
                            val bin = it.coerceAtLeast(1)
                            updateRow(draft, index, row.copy(binX = bin, binY = bin), onChange)
                        },
                        enabled = enabled && row.enabled,
                        label = { Text(stringResource(R.string.sequence_binning)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OptionalIntegerInputField(
                            value = row.gain.takeIf { it >= 0 },
                            onValueChange = { updateRow(draft, index, row.copy(gain = it ?: -1), onChange) },
                            enabled = enabled && row.enabled,
                            label = { Text(stringResource(R.string.gain)) },
                            modifier = Modifier.weight(1f)
                        )
                        OptionalIntegerInputField(
                            value = row.offset.takeIf { it >= 0 },
                            onValueChange = { updateRow(draft, index, row.copy(offset = it ?: -1), onChange) },
                            enabled = enabled && row.enabled,
                            label = { Text(stringResource(R.string.sequence_offset)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
    TextButton(onClick = {
        if (enabled) onChange(draft.copy(rows = draft.rows + SimpleExposureRow(null, 30.0, -1, -1, 1)))
    }, enabled = enabled) { Text(stringResource(R.string.sequence_add_row)) }
    val context = LocalContext.current
    val preparation = listOfNotNull(
        R.string.sequence_cool.takeIf { draft.coolToC != null },
        R.string.sequence_slew.takeIf { draft.slewBefore },
        R.string.sequence_center.takeIf { draft.centerBefore },
        R.string.sequence_rotate_to_angle.takeIf { draft.rotateBefore },
        R.string.sequence_guide.takeIf { draft.guideBefore },
        R.string.sequence_autofocus_before.takeIf { draft.autofocusBefore }
    ).joinToString(" · ") { context.getString(it) }
    SequenceDisclosure(stringResource(R.string.seq_before), preparation) {
        ToggleLine(stringResource(R.string.sequence_slew), draft.slewBefore, enabled) { onChange(draft.copy(slewBefore = it)) }
        ToggleLine(stringResource(R.string.sequence_center), draft.centerBefore, enabled) { onChange(draft.copy(centerBefore = it)) }
        if (rotatorConnected || draft.rotateBefore) {
            ToggleLine(stringResource(R.string.sequence_rotate_to_angle), draft.rotateBefore, enabled) {
                onChange(draft.copy(rotateBefore = it))
            }
        }
        ToggleLine(stringResource(R.string.sequence_guide), draft.guideBefore, enabled) { onChange(draft.copy(guideBefore = it)) }
        ToggleLine(stringResource(R.string.sequence_autofocus_before), draft.autofocusBefore, enabled) { onChange(draft.copy(autofocusBefore = it)) }
        OptionalDecimalInputField(
            value = draft.coolToC,
            onValueChange = { onChange(draft.copy(coolToC = it)) },
            enabled = enabled,
            label = { Text(stringResource(R.string.sequence_cool)) },
            modifier = Modifier.fillMaxWidth()
        )
    }
    SequenceDisclosure(stringResource(R.string.seq_while), draft.ditherEvery?.let {
        stringResource(R.string.seq_every_frames, it)
    }.orEmpty()) {
        OptionalIntegerInputField(
            value = draft.ditherEvery,
            onValueChange = { onChange(draft.copy(ditherEvery = it)) },
            enabled = enabled,
            label = { Text(stringResource(R.string.sequence_dither_every)) },
            modifier = Modifier.fillMaxWidth()
        )
        DecimalInputField(
            value = draft.ditherPixels,
            onValueChange = { onChange(draft.copy(ditherPixels = it)) },
            enabled = enabled && draft.ditherEvery != null,
            label = { Text(stringResource(R.string.sequence_dither_pixels)) },
            modifier = Modifier.fillMaxWidth()
        )
    }
    val finish = listOfNotNull(
        R.string.sequence_altitude_end.takeIf { draft.altitudeEndDeg != null },
        R.string.sequence_end_guide.takeIf { draft.endStopGuide },
        R.string.sequence_end_warm.takeIf { draft.endWarm },
        R.string.sequence_end_tracking.takeIf { draft.endStopTracking },
        R.string.sequence_end_home.takeIf { draft.endGoHome },
        R.string.sequence_end_cover.takeIf { draft.endCloseCover }
    ).joinToString(" · ") { context.getString(it) }
    SequenceDisclosure(stringResource(R.string.seq_finish), finish) {
        OptionalDecimalInputField(
            value = draft.altitudeEndDeg,
            onValueChange = { onChange(draft.copy(altitudeEndDeg = it)) },
            enabled = enabled,
            label = { Text(stringResource(R.string.sequence_altitude_end)) },
            modifier = Modifier.fillMaxWidth()
        )
        ToggleLine(stringResource(R.string.sequence_end_guide), draft.endStopGuide, enabled) { onChange(draft.copy(endStopGuide = it)) }
        ToggleLine(stringResource(R.string.sequence_end_warm), draft.endWarm, enabled) { onChange(draft.copy(endWarm = it)) }
        ToggleLine(stringResource(R.string.sequence_end_tracking), draft.endStopTracking, enabled) { onChange(draft.copy(endStopTracking = it)) }
        ToggleLine(stringResource(R.string.sequence_end_home), draft.endGoHome, enabled) { onChange(draft.copy(endGoHome = it)) }
        ToggleLine(stringResource(R.string.sequence_end_cover), draft.endCloseCover, enabled) { onChange(draft.copy(endCloseCover = it)) }
    }
}

@Composable
private fun DecimalInputField(
    value: Double,
    onValueChange: (Double) -> Unit,
    enabled: Boolean,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var text by rememberSaveable { mutableStateOf(simpleNumber(value)) }
    val parsed = text.toDoubleOrNull()?.takeIf { it.isFinite() }
    LaunchedEffect(value) {
        if (text.toDoubleOrNull()?.takeIf { it.isFinite() } != value) text = simpleNumber(value)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.toDoubleOrNull()?.takeIf { it.isFinite() }?.let(onValueChange)
        },
        enabled = enabled,
        label = label,
        isError = text.isNotBlank() && parsed == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun OptionalDecimalInputField(
    value: Double?,
    onValueChange: (Double?) -> Unit,
    enabled: Boolean,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var text by rememberSaveable { mutableStateOf(value?.let(::simpleNumber).orEmpty()) }
    val valid = text.isBlank() || text.toDoubleOrNull()?.isFinite() == true
    LaunchedEffect(value) {
        val current = text.toDoubleOrNull()?.takeIf { it.isFinite() }
        if ((text.isBlank() && value != null) || (text.isNotBlank() && current != value)) {
            text = value?.let(::simpleNumber).orEmpty()
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            if (next.isBlank()) onValueChange(null)
            else next.toDoubleOrNull()?.takeIf { it.isFinite() }?.let(onValueChange)
        },
        enabled = enabled,
        label = label,
        isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun IntegerInputField(
    value: Int,
    onValueChange: (Int) -> Unit,
    enabled: Boolean,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var text by rememberSaveable { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) text = value.toString()
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.toIntOrNull()?.let(onValueChange)
        },
        enabled = enabled,
        label = label,
        isError = text.isNotBlank() && text.toIntOrNull() == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun OptionalIntegerInputField(
    value: Int?,
    onValueChange: (Int?) -> Unit,
    enabled: Boolean,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var text by rememberSaveable { mutableStateOf(value?.toString().orEmpty()) }
    LaunchedEffect(value) {
        val current = text.toIntOrNull()
        if ((text.isBlank() && value != null) || (text.isNotBlank() && current != value)) {
            text = value?.toString().orEmpty()
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            if (next.isBlank()) onValueChange(null) else next.toIntOrNull()?.let(onValueChange)
        },
        enabled = enabled,
        label = label,
        isError = text.isNotBlank() && text.toIntOrNull() == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = modifier
    )
}

@Composable
private fun SimpleChoiceField(
    value: String,
    options: List<String>,
    onSelect: (String) -> Unit,
    enabled: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    optionLabel: @Composable (String) -> String = { it }
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onSelect,
            enabled = enabled,
            label = { Text(label) },
            placeholder = {
                if (value.isBlank()) Text(optionLabel(value))
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            singleLine = true,
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.distinct().forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    }
                )
            }
        }
    }
}

private fun simpleNumber(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

@Composable
private fun ToggleLine(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(selected = checked, enabled = enabled, onClick = { onChange(!checked) }, label = { Text(label) })
}

private fun updateRow(
    draft: com.indigo.mobileobservatory.sequence.SimpleSequenceDraft,
    index: Int,
    row: SimpleExposureRow,
    onChange: (com.indigo.mobileobservatory.sequence.SimpleSequenceDraft) -> Unit
) {
    onChange(draft.copy(rows = draft.rows.mapIndexed { rowIndex, current -> if (rowIndex == index) row else current }))
}

/** Keep each time bucket's extremes at their actual frame indices, including narrow HFR spikes. */
internal fun sessionHfrPoints(frames: List<SessionFrame>): List<Pair<Int, Double>> = buildList {
    if (frames.isEmpty()) return@buildList
    frames.first().hfr?.takeIf { it.isFinite() }?.let { add(0 to it) }
    val stride = 1 + (frames.size - 1) / 96
    for (start in 1 until frames.lastIndex step stride) {
        val end = start + minOf(stride, frames.lastIndex - start)
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        var lowIndex = -1
        var highIndex = -1
        for (index in start until end) {
            val value = frames[index].hfr ?: continue
            if (!value.isFinite()) continue
            if (value < low) { low = value; lowIndex = index }
            if (value >= high) { high = value; highIndex = index }
        }
        if (lowIndex < 0) continue
        if (highIndex < lowIndex) add(highIndex to high)
        add(lowIndex to low)
        if (highIndex > lowIndex) add(highIndex to high)
    }
    if (frames.size > 1) frames.last().hfr?.takeIf { it.isFinite() }?.let { add(frames.lastIndex to it) }
}

@Composable
private fun MetricChart(values: List<Double?>, color: Color, modifier: Modifier) {
    val points = values.mapIndexedNotNull { index, value -> value?.let { index to it } }
    MetricChart(points, values.size, color, modifier)
}

@Composable
private fun MetricChart(points: List<Pair<Int, Double>>, sampleCount: Int, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val min = points.minOf { it.second }
        val max = points.maxOf { it.second }
        val span = (max - min).takeIf { it > 1e-6 } ?: 1.0
        val path = Path()
        points.forEachIndexed { drawn, (index, value) ->
            val x = size.width * index / (sampleCount - 1).coerceAtLeast(1)
            val y = size.height - ((value - min) / span).toFloat() * size.height
            if (drawn == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 3f))
        points.forEach { (index, value) ->
            val x = size.width * index / (sampleCount - 1).coerceAtLeast(1)
            val y = size.height - ((value - min) / span).toFloat() * size.height
            drawCircle(color, radius = 4f, center = Offset(x, y))
        }
    }
}
