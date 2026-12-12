@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.indigo.mobileobservatory.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.recording.SerEndianConvention
import com.indigo.mobileobservatory.recording.MediaLibrary
import com.indigo.mobileobservatory.camera.AutoExposureMode
import com.indigo.mobileobservatory.stacking.*
import com.indigo.mobileobservatory.ui.components.NoticeTone
import com.indigo.mobileobservatory.ui.components.ObservatoryNotice
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StackingScreen(viewModel: CameraViewModel, mode: StackMode, onBack: () -> Unit,
    onCamera: () -> Unit = onBack, onOpenResult: (File?) -> Unit = {}) {
    val coordinator = viewModel.stacking
    val task = coordinator.task.collectAsStateWithPageLifecycle().value
    val rendering by coordinator.rendering.collectAsStateWithPageLifecycle()
    val live = coordinator.live.state.collectAsStateWithPageLifecycle().value
    val rendered by coordinator.preview.collectAsStateWithPageLifecycle()
    val sourcePreview by coordinator.sourcePreview.collectAsStateWithPageLifecycle()
    val cameraFrame by viewModel.previewBitmap.collectAsStateWithPageLifecycle()
    val showStack by coordinator.showLiveStack.collectAsStateWithPageLifecycle()
    val parameters by coordinator.processing.collectAsStateWithPageLifecycle()
    val backgroundWarning by coordinator.backgroundWarning.collectAsStateWithPageLifecycle()
    val liveTarget by coordinator.liveTarget.collectAsStateWithPageLifecycle()
    val offlineTarget by coordinator.offlineTarget.collectAsStateWithPageLifecycle()
    val target = if (mode == StackMode.LIVE) liveTarget else offlineTarget
    val calibrationState by coordinator.calibration.state.collectAsStateWithPageLifecycle()
    val targetSelectionEnabled = !calibrationState.busy && task.phase != StackTaskPhase.EXPORTING &&
        !(mode == StackMode.LIVE && task.busy)
    var previousTarget by rememberSaveable(mode) { mutableStateOf(target) }
    var pendingTarget by rememberSaveable(mode) { mutableStateOf<StackTarget?>(null) }
    var drawRoi by rememberSaveable { mutableStateOf(false) }
    var drawnRoi by remember { mutableStateOf<PixelRoi?>(null) }
    var selectedRegion by remember { mutableStateOf<PixelRoi?>(null) }
    // A finished result describes one region/Bin/algorithm combination. Changing any of them
    // must not keep that image on screen as if it answered the current settings.
    var offlineResultStale by remember(mode, task.source?.identity) { mutableStateOf(false) }
    var pendingDiscard by remember(mode, target, task.source?.identity) { mutableStateOf<(() -> Unit)?>(null) }
    val confirmDiscard: (() -> Unit) -> Unit = { action ->
        if (task.histogram.isNotEmpty() || coordinator.hasResult(StackMode.PLANETARY)) pendingDiscard = action
        else action()
    }
    pendingDiscard?.let { action ->
        StackDiscardDialog(live = false, enabled = !task.busy && !calibrationState.busy,
            onCancel = { pendingDiscard = null }, onConfirm = { pendingDiscard = null; action() })
    }
    LaunchedEffect(task.source?.identity) {
        drawRoi = false; drawnRoi = null; selectedRegion = null
    }
    var browseRecordings by rememberSaveable { mutableStateOf(false) }
    var observingOnly by rememberSaveable { mutableStateOf(false) }
    // The full-screen picture viewer sits above the workspace.
    var fullscreenImage by remember { mutableStateOf(false) }
    // The viewer takes the whole screen, so the workspace chrome steps aside.
    com.indigo.mobileobservatory.ui.components.ReportObservatoryPictureFullScreen(fullscreenImage)
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var editBackground by rememberSaveable { mutableStateOf(false) }
    var editCalibration by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(mode, target) {
        // Re-entering composition after recreation is not a user-requested target switch.
        if (previousTarget != target) {
            drawRoi = false; drawnRoi = null; editBackground = false
            previousTarget = target
        }
    }
    pendingTarget?.let { choice ->
        AlertDialog(onDismissRequest = { pendingTarget = null },
            title = { Text(stringResource(R.string.stack_change_target_title, stackTargetLabel(choice))) },
            text = { Text(stringResource(R.string.stack_change_target_body)) },
            confirmButton = { TextButton(enabled = targetSelectionEnabled, onClick = {
                val changed = if (mode == StackMode.LIVE) {
                    viewModel.setLiveStackTarget(choice, resetConfirmed = true)
                } else {
                    coordinator.setTarget(mode, choice, resetConfirmed = true)
                }
                if (changed) pendingTarget = null
            }) { Text(stringResource(R.string.stack_change_target_confirm)) } },
            dismissButton = { TextButton(onClick = { pendingTarget = null }) { Text(stringResource(R.string.cancel)) } })
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) confirmDiscard { coordinator.importFiles(uris) }
    }
    val navigateBack: () -> Unit = {
        when {
            fullscreenImage -> fullscreenImage = false
            editBackground -> editBackground = false
            editCalibration -> { coordinator.calibration.discardChoices(); editCalibration = false }
            browseRecordings -> browseRecordings = false
            drawRoi -> drawRoi = false
            observingOnly -> observingOnly = false
            else -> onBack()
        }
    }
    BackHandler(onBack = navigateBack)
    if (editCalibration) CalibrationPanel(viewModel, onDismiss = { editCalibration = false }, onCamera = onCamera,
        fitsChoices = mode == StackMode.PLANETARY && target == StackTarget.DEEP_SKY)
    if (browseRecordings) AppRecordingPicker(viewModel,
        onDismiss = { browseRecordings = false },
        onSelect = { file -> browseRecordings = false; confirmDiscard { viewModel.openPlanetaryStack(file) } },
        onCamera = { browseRecordings = false; onCamera() },
        onSelectFits = { files -> browseRecordings = false; confirmDiscard { coordinator.loadFitsFiles(files) } },
        deepSkyLights = target == StackTarget.DEEP_SKY)

    val bitmap = if (mode == StackMode.LIVE && (!showStack || rendered == null)) cameraFrame
        else if (mode == StackMode.PLANETARY && (drawRoi || offlineResultStale || !coordinator.hasResult(mode))) sourcePreview else rendered
    if (editBackground) BackgroundEditor(rendered, parameters.background,
        onDismiss = { editBackground = false },
        onApply = { background ->
            coordinator.updateProcessing(parameters.copy(background = background))
            editBackground = false
        })
    // The controls keep one composition position; adaptation is only a measurement change.
    val controls: @Composable () -> Unit = {
        if (mode == StackMode.LIVE) CalibrationEntry(viewModel, onOpen = { editCalibration = true })
        if (offlineResultStale && !drawRoi) Text(stringResource(R.string.stack_offline_stale_result),
            color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
        if (task.exportedFiles.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.stack_saved_easy), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.stack_saved_library), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenResult(task.exportedFiles.firstOrNull { it.endsWith(".png", true) }?.let(::File)) }) {
                            Text(stringResource(R.string.stack_view_saved))
                        }
                        task.exportedFiles.firstOrNull { it.endsWith(".fits", true) || it.endsWith(".fit", true) }?.let { linear ->
                            OutlinedButton(onClick = { onOpenResult(File(linear)) }) { Text(stringResource(R.string.stack_edit_linear)) }
                        }
                        TextButton(onClick = { onOpenResult(null) }) { Text(stringResource(R.string.stack_all_results)) }
                    }
                }
            }
        }
        if (mode == StackMode.LIVE) {
            LiveStackControls(viewModel, live, showStack, target, onCamera)
        } else {
            Text(stringResource(if (target == StackTarget.PLANETARY) R.string.stack_planetary_steps else R.string.stack_deep_sky_steps), style = MaterialTheme.typography.bodySmall)
            OfflineStackControls(coordinator, task, drawnRoi, target,
                onChoose = { documentPicker.launch(arrayOf("*/*")) },
                onBrowse = { browseRecordings = true },
                calibrationEntry = { CalibrationEntry(viewModel, onOpen = { editCalibration = true }) },
                onRegionChange = { selectedRegion = it },
                onStaleChange = { offlineResultStale = it }, confirmDiscard = confirmDiscard,
                onDrawRoi = { drawRoi = true })
        }
        if (task.message.isNotEmpty()) {
            Text(stackMessage(task.message), color = if (task.phase == StackTaskPhase.FAILED)
                MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (task.busy) {
            Text(stackTaskPhase(task.phase), style = MaterialTheme.typography.titleSmall)
            if (task.total > 0) {
                LinearProgressIndicator(progress = (task.completed.toDouble() / task.total).toFloat().coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                Text("${task.completed} / ${task.total}")
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = { coordinator.cancel() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
        }
        if (rendering && !task.busy) {
            Text(stringResource(R.string.stack_rendering))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = coordinator::cancelRendering, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
        }
        if (coordinator.hasResult(mode)) {
            ProcessingControls(coordinator, parameters, onBackground = { editBackground = true })
            if (backgroundWarning.isNotEmpty() && backgroundWarning != "DISABLED") {
                Text(stringResource(R.string.stack_bg_warning, stackMessage(backgroundWarning)), color = MaterialTheme.colorScheme.tertiary)
            }
            Text(stringResource(R.string.stack_export_hint), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { showDetails = !showDetails }) { Text(stringResource(if (showDetails) R.string.stack_hide_details else R.string.stack_show_details)) }
        if (showDetails) {
        Text(stringResource(R.string.stack_heap_budget, coordinator.heapLimitBytes / 1024 / 1024,
            coordinator.memoryBudgetBytes / 1048576.0), style = MaterialTheme.typography.bodySmall)
        if (task.exportedFiles.isNotEmpty()) task.exportedFiles.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(stringResource(R.string.stack_limits, coordinator.memoryBudgetBytes / 1024 / 1024), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.stack_foreground), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.stack_precision), style = MaterialTheme.typography.bodySmall)
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = navigateBack) { Icon(Icons.Default.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(if (mode == StackMode.LIVE) R.string.stack_live else R.string.stack_offline_title),
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = coordinator::export, enabled = coordinator.hasResult(mode) && !task.busy) {
                Icon(Icons.Default.Save, null); Spacer(Modifier.width(4.dp))
                Text(stringResource(if (offlineResultStale) R.string.stack_save_last else R.string.stack_export))
            }
        }
        StackTargetTabs(target, enabled = targetSelectionEnabled) { choice ->
            if (choice != target) {
                if (coordinator.targetChangeNeedsReset(mode)) pendingTarget = choice
                else {
                    if (mode == StackMode.LIVE) viewModel.setLiveStackTarget(choice)
                    else coordinator.setTarget(mode, choice)
                }
            }
        }
        if (mode == StackMode.LIVE) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (rendered == null || !showStack) stringResource(R.string.stack_eaa_single_hint)
                    else stringResource(R.string.stack_eaa_summary, live.accepted, live.exposureSeconds), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { observingOnly = !observingOnly }) {
                    Text(stringResource(if (observingOnly) R.string.stack_show_controls else R.string.stack_observe_large))
                }
            }
        }
        // A magnify control opens the picture full screen. The full-screen viewer
        // owns the pinch zoom, the drag and the rotation.
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { fullscreenImage = true }, enabled = bitmap != null,
                modifier = Modifier.testTag("stack-fullscreen-open")) {
                Icon(Icons.Default.Fullscreen, stringResource(R.string.stack_fullscreen_open))
            }
        }
        if (drawRoi) Text(stringResource(R.string.stack_offline_drag_hint), Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.primary)
        val preview: @Composable (Modifier) -> Unit = { modifier ->
            val masks = if (mode == StackMode.PLANETARY && (drawRoi || offlineResultStale || !coordinator.hasResult(mode)))
                selectedRegion?.let { r -> task.source?.let { s -> listOf(TargetMask(r.left.toDouble()/s.width,
                    r.top.toDouble()/s.height, r.right.toDouble()/s.width, r.bottom.toDouble()/s.height)) } }.orEmpty()
                else parameters.background.targetMasks
            StackImage(bitmap, masks, drawRoi, modifier,
                onOpenFullscreen = if (bitmap != null && !drawRoi) ({ fullscreenImage = true }) else null) { rectangle ->
                task.source?.let { source ->
                    val x = (rectangle.left * source.width).toInt().coerceIn(0, source.width - 1)
                    val y = (rectangle.top * source.height).toInt().coerceIn(0, source.height - 1)
                    drawnRoi = PixelRoi(x, y, (ceil(rectangle.right * source.width).toInt() - x).coerceAtLeast(1),
                        (ceil(rectangle.bottom * source.height).toInt() - y).coerceAtLeast(1))
                }
                drawRoi = false
            }
        }
        val compact = observingOnly && mode == StackMode.LIVE
        Layout(modifier = Modifier.weight(1f).fillMaxWidth(), content = {
            preview(Modifier.fillMaxSize())
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) { controls() }
            if (compact) {
                LiveStackDock(viewModel, live, showStack)
            }
        }) { children, constraints ->
            val w = constraints.maxWidth; val h = constraints.maxHeight
            if (compact) {
                val bar = children[2].measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h))
                val picture = children[0].measure(Constraints.fixed(w, (h-bar.height).coerceAtLeast(0)))
                layout(w,h) { picture.placeRelative(0,0); bar.placeRelative(0,picture.height) }
            } else if (w >= 720.dp.roundToPx()) {
                val controlsWidth = 340.dp.roundToPx().coerceAtMost(w)
                val picture = children[0].measure(Constraints.fixed(w-controlsWidth,h))
                val panel = children[1].measure(Constraints.fixed(controlsWidth,h))
                layout(w,h) { picture.placeRelative(0,0); panel.placeRelative(picture.width,0) }
            } else {
                val pictureHeight = (h*.42f).roundToInt().coerceAtMost(300.dp.roundToPx()).coerceAtMost(h)
                val picture = children[0].measure(Constraints.fixed(w,pictureHeight))
                val panel = children[1].measure(Constraints.fixed(w,h-pictureHeight))
                layout(w,h) { picture.placeRelative(0,0); panel.placeRelative(0,pictureHeight) }
            }
        }
    }
    // The viewer covers the whole workspace; the system back button closes it.
    if (fullscreenImage) {
        bitmap?.let { picture ->
            com.indigo.mobileobservatory.ui.components.FullscreenImageViewer(
                bitmap = picture,
                onDismiss = { fullscreenImage = false },
                modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun StackDiscardDialog(live: Boolean, enabled: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onCancel,
        title = { Text(stringResource(if (live) R.string.stack_reset else R.string.stack_discard_title)) },
        text = { Text(stringResource(if (live) R.string.stack_discard_live else R.string.stack_discard_offline)) },
        confirmButton = { TextButton(onClick = onConfirm, enabled = enabled) { Text(stringResource(R.string.media_edit_discard)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } })
}

private val LiveStackState.atCaptureLimit get() = phase == LiveStackPhase.PAUSED &&
    reason == LiveStackSession.CAPTURE_LIMIT_REASON

@Composable
private fun LiveLimitActions(vm: CameraViewModel, state: LiveStackState) {
    val limit by vm.recordLimit.collectAsStateWithPageLifecycle()
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.indigo.mobileobservatory.ui.components.RecordLimitSelector(limit, vm::setRecordLimit,
            state.accepted.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), state.exposureSeconds,
            limitPaused = false, onContinueWithoutLimit = vm::continueLiveStackAfterCaptureLimit) { open ->
            OutlinedButton(onClick = open) { Text(stringResource(R.string.stack_change_limit)) }
        }
        Button(onClick = vm::continueLiveStackAfterCaptureLimit) { Text(stringResource(R.string.capture_limit_continue)) }
    }
}

@Composable
private fun LiveStackControls(vm: CameraViewModel, state: LiveStackState, showStack: Boolean, target: StackTarget, onCamera: () -> Unit) {
    var confirmReset by remember(state.generation) { mutableStateOf(false) }
    if (confirmReset) StackDiscardDialog(live = true, enabled = true,
        onCancel = { confirmReset = false }, onConfirm = { confirmReset = false; vm.stacking.resetLive() })
    var roiPlanner by rememberSaveable { mutableStateOf(false) }
    if (roiPlanner) com.indigo.mobileobservatory.ui.components.StackRoiDialog(vm) { roiPlanner = false }
    val c = vm.stacking
    val calibration by c.calibration.state.collectAsStateWithPageLifecycle()
    val task by c.task.collectAsStateWithPageLifecycle()
    val algorithm by c.demosaicAlgorithm.collectAsStateWithPageLifecycle()
    val captureFormat by vm.liveStackPixelFormat.collectAsStateWithPageLifecycle()
    val scienceReady by vm.scienceCaptureReady.collectAsStateWithPageLifecycle()
    val rendering by c.rendering.collectAsStateWithPageLifecycle()
    var readiness by remember { mutableStateOf(vm.liveStackStartIssue()) }
    var suggestedBin by remember { mutableStateOf(vm.recommendedLiveStackBin()) }
    var suggestedRoi by remember { mutableStateOf(vm.recommendedLiveStackRoi()) }
    var diagnostic by remember { mutableStateOf(vm.liveStackDiagnostic()) }
    LaunchedEffect(vm, scienceReady, state.phase) { while (true) {
        readiness = vm.liveStackStartIssue()
        suggestedBin = vm.recommendedLiveStackBin()
        suggestedRoi = vm.recommendedLiveStackRoi()
        diagnostic = vm.liveStackDiagnostic()
        delay(500)
    } }
    val recording by vm.isRecording.collectAsStateWithPageLifecycle()
    val recordedFrames by vm.recordingFrameCount.collectAsStateWithPageLifecycle()
    var details by rememberSaveable { mutableStateOf(false) }
    val blocked = readiness != null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (state.phase == LiveStackPhase.EMPTY) stackLivePhase(state.phase)
                        else stringResource(R.string.stack_eaa_summary, state.accepted, state.exposureSeconds),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        state.atCaptureLimit -> stringResource(R.string.capture_limit_paused_hint)
                        readiness != null -> stackMessage(readiness!!)
                        state.phase == LiveStackPhase.RUNNING -> stackLivePhase(state.phase)
                        else -> stringResource(R.string.stack_eaa_ready)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (blocked && !state.atCaptureLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    maxLines = if (state.atCaptureLimit) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (recording) Text(
                stringResource(R.string.stack_recording_parallel, recordedFrames),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (state.atCaptureLimit) LiveLimitActions(vm, state)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            when (state.phase) {
                LiveStackPhase.EMPTY -> Button(onClick = vm::startLiveStack, enabled = !blocked && !calibration.busy,
                    modifier = Modifier.weight(1.35f), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.stack_start), maxLines = 1)
                }
                LiveStackPhase.RUNNING -> Button(onClick = { c.live.pause() },
                    modifier = Modifier.weight(1.35f), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Default.Pause, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.stack_pause), maxLines = 1)
                }
                LiveStackPhase.PAUSED -> if (!state.atCaptureLimit) Button(onClick = vm::startLiveStack,
                    modifier = Modifier.weight(1.35f), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.stack_resume), maxLines = 1)
                }
                else -> Unit
            }
            FilterChip(selected = !showStack, onClick = { if (showStack) c.toggleLiveDisplay() },
                label = { Text(stringResource(R.string.stack_single), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            FilterChip(selected = showStack, onClick = { if (!showStack) c.toggleLiveDisplay() },
                label = { Text(stringResource(R.string.stack_accumulated), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            if (state.phase != LiveStackPhase.EMPTY) OutlinedButton(onClick = {
                if (state.accepted > 0 || c.hasResult(StackMode.LIVE)) confirmReset = true else c.resetLive()
            },
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(stringResource(R.string.stack_reset), maxLines = 1)
            }
        }
        TextButton(onClick = { details = !details }, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.stack_quality_details))
            Icon(if (details) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(18.dp))
        }
    }
    if (details) {
        // The surrounding control panel scrolls. A second vertical viewport here
        // can leave an enabled action below the outer clip after scrolling to it.
        Column(Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (target == StackTarget.PLANETARY) R.string.stack_live_planetary_intro else R.string.stack_eaa_intro),
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (state.phase == LiveStackPhase.EMPTY || state.phase == LiveStackPhase.PAUSED) {
                suggestedBin?.let { bin -> OutlinedButton(onClick = vm::useRecommendedLiveStackBin,
                    enabled = !recording && !task.busy) { Text(stringResource(R.string.stack_use_hardware_bin, bin)) } }
                suggestedRoi?.let { roi -> OutlinedButton(onClick = vm::useRecommendedLiveStackRoi,
                    enabled = !recording && !task.busy) { Text(stringResource(R.string.stack_use_roi, roi.width, roi.height)) } }
                when (readiness) {
                    "disable_auto_exposure" -> OutlinedButton(onClick = { vm.setAutoExposureMode(AutoExposureMode.OFF) }) {
                        Text(stringResource(R.string.stack_disable_ae))
                    }
                    "capture_paused" -> OutlinedButton(onClick = vm::resumeCaptureForStacking) {
                        Text(stringResource(R.string.stack_resume_capture))
                    }
                }
            }
            OutlinedButton(onClick = { roiPlanner = true }, modifier = Modifier.fillMaxWidth().testTag("stack-roi-open")) {
                Text(stringResource(R.string.stack_roi_title))
            }
            TextButton(onClick = onCamera) { Text(stringResource(R.string.stack_camera_settings)) }
            if ((state.key?.format ?: captureFormat)?.isBayer == true) {
                DemosaicSelector(algorithm, enabled = state.phase == LiveStackPhase.EMPTY && !task.busy && !calibration.busy && !rendering,
                    requiresResetConfirmation = c.hasResult(StackMode.PLANETARY) || task.histogram.isNotEmpty(), onSelect = c::setDemosaicAlgorithm)
                if (state.phase != LiveStackPhase.EMPTY)
                    Text(stringResource(R.string.stack_debayer_live_locked), style = MaterialTheme.typography.bodySmall)
            }
            if (task.busy || c.hasResult(StackMode.PLANETARY)) {
                Text(stackMessage("finish_offline_first"), color = MaterialTheme.colorScheme.tertiary)
                TextButton(onClick = { c.open(StackMode.PLANETARY) }) { Text(stringResource(R.string.stack_offline_title)) }
            }
            Text(if (target == StackTarget.DEEP_SKY) stringResource(R.string.stack_live_stats, state.received, state.accepted,
                state.rejected, state.dropped, state.exposureSeconds, state.stars, state.rmsPixels, state.rotationDegrees)
                else stringResource(R.string.stack_live_planetary_stats, state.received, state.accepted, state.rejected, state.dropped),
                style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.stack_perf, state.processingMs, state.javaPeakBytes / 1048576,
                state.nativePeakBytes / 1048576), style = MaterialTheme.typography.bodySmall)
            if (state.reason.isNotEmpty() && !state.atCaptureLimit) Text(
                if (state.reason == com.indigo.mobileobservatory.stacking.LiveStackSession.CAPTURE_LIMIT_REASON)
                    stringResource(R.string.capture_limit_paused_hint)
                else stackMessage(state.reason),
                color = MaterialTheme.colorScheme.tertiary
            )
            diagnostic?.takeIf { !it.startable && (readiness == "memory_budget" || readiness == "input_budget") }?.let {
                Text(stringResource(R.string.stack_live_budget_detail, it.workingBytes / 1048576,
                    it.budgetBytes / 1048576, it.totalBytes / 1048576, it.systemBudgetBytes / 1048576), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.phase == LiveStackPhase.RESET_REQUIRED && state.reason != "REFERENCE_RESTART_REQUIRED")
                Text(stringResource(R.string.stack_reset_required))
        }
    }
}

/** Compact observing-only dock. It keeps the stack running while exposing only the
 * controls needed from the full-screen work area. */
@Composable
private fun LiveStackDock(vm: CameraViewModel, state: LiveStackState, showStack: Boolean) {
    if (state.atCaptureLimit) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.capture_limit_paused_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
            LiveLimitActions(vm, state)
        }
        return
    }
    val c = vm.stacking
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = !showStack, onClick = { if (showStack) c.toggleLiveDisplay() },
            label = { Text(stringResource(R.string.stack_single), maxLines = 1) })
        FilterChip(selected = showStack, onClick = { if (!showStack) c.toggleLiveDisplay() },
            label = { Text(stringResource(R.string.stack_accumulated), maxLines = 1) })
        Text(
            text = if (state.phase == LiveStackPhase.EMPTY) stackLivePhase(state.phase)
                else stringResource(R.string.stack_eaa_summary, state.accepted, state.exposureSeconds),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (state.phase == LiveStackPhase.RUNNING) Button(onClick = { c.live.pause() }) {
            Icon(Icons.Default.Pause, null, Modifier.size(18.dp))
        } else if (state.phase == LiveStackPhase.PAUSED) Button(onClick = vm::startLiveStack) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun OfflineStackControls(c: StackingCoordinator, task: StackingTaskState, drawn: PixelRoi?, target: StackTarget,
    onChoose: () -> Unit, onBrowse: () -> Unit, calibrationEntry: @Composable () -> Unit, onRegionChange: (PixelRoi?) -> Unit,
    onStaleChange: (Boolean) -> Unit, confirmDiscard: (() -> Unit) -> Unit, onDrawRoi: () -> Unit) {
    val sourcePreview by c.sourcePreview.collectAsStateWithPageLifecycle()
    val live by c.live.state.collectAsStateWithPageLifecycle()
    val algorithm by c.demosaicAlgorithm.collectAsStateWithPageLifecycle()
    val interpretation by c.serCfaInterpretation.collectAsStateWithPageLifecycle()
    val calibration by c.calibration.state.collectAsStateWithPageLifecycle()
    val rendering by c.rendering.collectAsStateWithPageLifecycle()
    val source = task.source
    var roiX by rememberSaveable(source?.identity) { mutableStateOf("0") }
    var roiY by rememberSaveable(source?.identity) { mutableStateOf("0") }
    var roiW by rememberSaveable(source?.identity) { mutableStateOf(source?.width?.toString().orEmpty()) }
    var roiH by rememberSaveable(source?.identity) { mutableStateOf(source?.height?.toString().orEmpty()) }
    var local by rememberSaveable { mutableStateOf(true) }
    var softwareBin by rememberSaveable(source?.identity) { mutableIntStateOf(1) }
    var exactRange by rememberSaveable(source?.identity) { mutableStateOf(false) }
    var percent by rememberSaveable { mutableStateOf("25") }
    var count by rememberSaveable { mutableStateOf("") }
    val result = task.resultInputs
    val region = source?.let { runCatching { PixelRoi(roiX.toInt(), roiY.toInt(), roiW.toInt(), roiH.toInt()).checked(it.width, it.height) }.getOrNull() }
    val currentConfig = if (source == null || region == null) null else OfflineStackInputs(
        source.identity, region, softwareBin, calibration.selectedIds,
        local.takeIf { target == StackTarget.PLANETARY })
    val selection = if (target == StackTarget.PLANETARY) {
        val p = percent.toDoubleOrNull()
        val n = count.toLongOrNull()
        if (p != null && p.isFinite() && p > 0 && p <= 100 && (count.isBlank() || (n != null && n > 0)))
            PlanetarySelection(p, n) else null
    } else null
    val plan = region?.let { c.offlinePlan(it, softwareBin) }
    val fits = source?.fitsFiles?.isNotEmpty() == true
    val systemBudget = c.planningSystemBudget
    val issue = plan?.issue(c.memoryBudgetBytes, systemBudget)
    LaunchedEffect(region, source?.identity) { onRegionChange(region) }
    LaunchedEffect(drawn) { drawn?.let { roiX = it.left.toString(); roiY = it.top.toString(); roiW = it.width.toString(); roiH = it.height.toString() } }
    SideEffect {
        onStaleChange(result != null && c.hasResult(StackMode.PLANETARY) &&
            result != currentConfig?.copy(selection = selection))
    }
    if (live.phase != LiveStackPhase.EMPTY) {
        Text(stackMessage("reset_live_first"), color = MaterialTheme.colorScheme.tertiary)
        TextButton(onClick = { c.open(StackMode.LIVE) }) { Text(stringResource(R.string.stack_eaa_title)) }
    }
    if (source == null && task.message.substringBefore(':') == "cfa_unknown_header") {
        Column(Modifier.testTag("offline-cfa-recovery")) {
            Text(stringResource(R.string.stack_decode_settings), style = MaterialTheme.typography.titleSmall)
            SerCfaSelector(interpretation,
                enabled = !task.busy && !calibration.busy && !rendering && live.phase == LiveStackPhase.EMPTY,
                requiresResetConfirmation = false,
                onSelect = c::setSerCfaInterpretation)
        }
    }
    Button(onClick = onBrowse, enabled = !task.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (target == StackTarget.DEEP_SKY) R.string.stack_pick_lights else R.string.stack_local_files))
    }
    OutlinedButton(onClick = onChoose, enabled = !task.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (target == StackTarget.DEEP_SKY) R.string.stack_import_lights else R.string.stack_import_other))
    }
    if (source == null) Text(stringResource(R.string.stack_fits_library_hint), style = MaterialTheme.typography.bodySmall)
    calibrationEntry()
    Text(if (task.phase == StackTaskPhase.READY && target == StackTarget.DEEP_SKY)
        stringResource(R.string.stack_lights_ready) else stackTaskPhase(task.phase), style = MaterialTheme.typography.titleSmall)
    if (source != null) {
        val name = if (source.fitsFiles.size > 1 && source.file == source.fitsFiles.first())
            stringResource(R.string.stack_fits_files) else source.file.name
        Text(stringResource(R.string.stack_source, name, source.width, source.height, source.bits, source.frames))
        val effectiveLayout = if (fits || interpretation == SerCfaInterpretation.AUTO) source.effectiveLayout else interpretation.name
        val layoutLabel = if (effectiveLayout == "MONO") stringResource(R.string.stack_cfa_mono) else effectiveLayout
        Text(if (fits || source.canOverrideCfa) stringResource(R.string.stack_cfa_detected, layoutLabel)
            else stringResource(R.string.stack_cfa_rgb), style = MaterialTheme.typography.bodySmall)
        var decodeExpanded by rememberSaveable(source.identity) { mutableStateOf(false) }
        if (!fits || source.isBayer) TextButton(onClick = { decodeExpanded = !decodeExpanded }) {
            Text(stringResource(if (decodeExpanded) R.string.stack_decode_hide_settings else R.string.stack_decode_settings))
        }
        if (decodeExpanded) {
            if (source.canOverrideCfa) SerCfaSelector(interpretation,
                enabled = !task.busy && !calibration.busy && !rendering && live.phase == LiveStackPhase.EMPTY,
                requiresResetConfirmation = task.histogram.isNotEmpty() || c.hasResult(StackMode.PLANETARY),
                onSelect = c::setSerCfaInterpretation)
            if (source.isBayer) DemosaicSelector(algorithm,
                enabled = !task.busy && !calibration.busy && !rendering && live.phase == LiveStackPhase.EMPTY,
                requiresResetConfirmation = task.histogram.isNotEmpty() || c.hasResult(StackMode.PLANETARY),
                onSelect = c::setDemosaicAlgorithm)
            if (!fits) {
            Text(stringResource(R.string.stack_cfa_effective, layoutLabel, source.headerColorId),
                style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.stack_decode_hint), style = MaterialTheme.typography.bodySmall)
            val canDecode = !task.busy && !calibration.busy && !rendering && live.phase == LiveStackPhase.EMPTY
            SerEndianConvention.values().forEach { convention ->
                FilterChip(selected = c.endianConvention == convention, enabled = canDecode,
                    onClick = { if (convention != c.endianConvention) confirmDiscard { c.setDecodeOptions(convention, c.sampleAlignment) } },
                    label = { Text(stringResource(if (convention == SerEndianConvention.COMPATIBILITY) R.string.stack_endian_compat else R.string.stack_endian_spec)) })
            }
            Text(stringResource(R.string.stack_alignment))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(SampleAlignment.RIGHT, SampleAlignment.LEFT).forEach { alignment ->
                    FilterChip(selected = c.sampleAlignment == alignment, enabled = canDecode,
                        onClick = { if (alignment != c.sampleAlignment) confirmDiscard { c.setDecodeOptions(c.endianConvention, alignment) } },
                        label = { Text(stringResource(when (alignment) { SampleAlignment.AUTO -> R.string.stack_auto; SampleAlignment.RIGHT -> R.string.stack_right; SampleAlignment.LEFT -> R.string.stack_left })) })
                }
            }
            }
        }
        Text(stringResource(R.string.stack_offline_region), style = MaterialTheme.typography.titleSmall)
        if (region == null) Text(stackMessage("invalid_roi"), color = MaterialTheme.colorScheme.error)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.stack_offline_bin), Modifier.align(Alignment.CenterVertically))
            (1..4).forEach { value -> FilterChip(selected = softwareBin == value, enabled = !task.busy,
                onClick = { softwareBin = value }, modifier = Modifier.testTag("offline-bin-$value"), label = { Text("$value×") }) }
        }
        if (plan != null) {
            if (issue == null) {
                Text(stringResource(R.string.stack_offline_estimate, plan.width, plan.height,
                    plan.workingBytes / 1048576.0, c.memoryBudgetBytes / 1048576.0,
                        plan.workingSet().totalBytes / 1048576.0, systemBudget / 1048576.0),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("offline-budget"), style = MaterialTheme.typography.bodySmall)
            } else {
                val suggestedBin = (1..4).firstOrNull {
                    it > softwareBin && plan.copy(softwareBin = it).issue(c.memoryBudgetBytes, systemBudget) == null
                }
                val suggested = plan.suggested(c.memoryBudgetBytes, systemBudget)
                ObservatoryNotice(
                    title = stringResource(R.string.stack_offline_memory_title),
                    body = stringResource(R.string.stack_offline_estimate, plan.width, plan.height,
                        plan.workingBytes / 1048576.0, c.memoryBudgetBytes / 1048576.0,
                        plan.workingSet().totalBytes / 1048576.0, systemBudget / 1048576.0),
                    tone = NoticeTone.ERROR,
                    modifier = Modifier.testTag("offline-budget"),
                    primaryAction = if (suggestedBin != null) {
                        @Composable {
                            Button(onClick = { softwareBin = suggestedBin }, enabled = !task.busy,
                                modifier = Modifier.testTag("offline-bin-suggested")) {
                                Text(stringResource(R.string.stack_offline_use_bin, suggestedBin))
                            }
                        }
                    } else null,
                    secondaryAction = if (suggested != null) {
                        @Composable {
                            TextButton(enabled = !task.busy,
                                modifier = Modifier.testTag("offline-roi-suggested"),
                                onClick = {
                                    roiX = suggested.left.toString(); roiY = suggested.top.toString()
                                    roiW = suggested.width.toString(); roiH = suggested.height.toString()
                                }) {
                                Text(stringResource(R.string.stack_offline_use_roi, suggested.width, suggested.height))
                            }
                        }
                    } else null
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { roiX = "0"; roiY = "0"; roiW = source.width.toString(); roiH = source.height.toString() }, enabled = !task.busy) { Text(stringResource(R.string.stack_full_frame)) }
            OutlinedButton(onClick = onDrawRoi, enabled = !task.busy && sourcePreview != null) { Text(stringResource(R.string.stack_draw_roi)) }
        }
        TextButton(onClick = { exactRange = !exactRange }) {
            Text(stringResource(if (exactRange) R.string.stack_offline_hide_exact_range else R.string.stack_offline_exact_range))
        }
        if (exactRange) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(roiX, { roiX = it }, R.string.stack_roi_x, Modifier.weight(1f), !task.busy)
                NumberField(roiY, { roiY = it }, R.string.stack_roi_y, Modifier.weight(1f), !task.busy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(roiW, { roiW = it }, R.string.stack_roi_w, Modifier.weight(1f), !task.busy)
                NumberField(roiH, { roiH = it }, R.string.stack_roi_h, Modifier.weight(1f), !task.busy)
            }
        }
        if (target == StackTarget.PLANETARY) {
        SwitchLine(R.string.stack_local_alignment, local, !task.busy) { local = it }
        Button(onClick = {
            if (region == null) c.report("invalid_roi") else c.analyze(region, local, softwareBin)
        }, enabled = !task.busy && region != null && issue == null && !calibration.busy,
            modifier = Modifier.fillMaxWidth().testTag("offline-analyze")) { Text(stringResource(R.string.stack_analyze)) }
        if (task.histogram.isNotEmpty()) {
            Text(stringResource(R.string.stack_quality, task.qualityFrames, task.referenceFrame + 1))
            QualityHistogram(task.histogram)
            Text(stringResource(R.string.stack_keep), style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 25, 50).forEach { value -> FilterChip(selected = percent == "$value" && count.isBlank(),
                    onClick = { percent = "$value"; count = "" }, label = { Text("$value%") }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(percent, { percent = it }, R.string.stack_percent, Modifier.weight(1f), !task.busy)
                NumberField(count, { count = it }, R.string.stack_count, Modifier.weight(1f), !task.busy)
            }
            Text(stringResource(R.string.stack_selection_hint), style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                if (selection == null) c.report("invalid_selection") else c.stack(selection)
            }, enabled = !task.busy && !calibration.busy && currentConfig != null &&
                task.analysisInputs == currentConfig, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_align)) }
        }
        task.stats?.let { stats ->
            Text(stringResource(R.string.stack_offline_stats, stats.selectedFrames, stats.stackedFrames, stats.alignmentPoints,
                stats.meanCorrelation, stats.elapsedMillis, stats.estimatedPeakBytes / 1024 / 1024))
            val modes = stats.modeCounts.entries.map { entry ->
                stringResource(when (entry.key) {
                    PlanetaryRegistrationMode.GLOBAL -> R.string.stack_mode_global
                    PlanetaryRegistrationMode.MULTIPOINT -> R.string.stack_mode_local
                    PlanetaryRegistrationMode.GLOBAL_LOW_TEXTURE, PlanetaryRegistrationMode.GLOBAL_LOCAL_FALLBACK -> R.string.stack_mode_fallback
                }) + ": ${entry.value}"
            }.joinToString()
            val rejected = stats.rejectionCounts.entries.map { stackMessage(it.key.name) + ": ${it.value}" }.joinToString()
            Text(stringResource(R.string.stack_modes, modes), style = MaterialTheme.typography.bodySmall)
            if (rejected.isNotEmpty()) Text(stringResource(R.string.stack_rejections, rejected), style = MaterialTheme.typography.bodySmall)
            if (stats.framesWithUnknownExposure > 0) Text(stringResource(R.string.stack_unknown_exposure, stats.framesWithUnknownExposure), style = MaterialTheme.typography.bodySmall)
        }
        } else {
            Button(onClick = { c.stackDeepSky(region, softwareBin) }, enabled = !task.busy && region != null && issue == null &&
                !calibration.busy && live.phase == LiveStackPhase.EMPTY,
                modifier = Modifier.fillMaxWidth().testTag("stack-deep-sky-start")) {
                Text(stringResource(R.string.stack_deep_sky_start))
            }
            task.deepSkyStats?.let { stats ->
                Text(stringResource(R.string.stack_deep_sky_stats, stats.stack.accepted, stats.stack.rejected,
                    stats.stack.exposureSeconds), style = MaterialTheme.typography.titleSmall)
                stats.referenceQuality?.let { quality ->
                    Text(stringResource(R.string.stack_deep_sky_reference, stats.referenceFrame + 1,
                        quality.starCount, quality.elongation, quality.registrationSuccess * 100.0),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (stats.unknownExposureFrames > 0) Text(stringResource(R.string.stack_unknown_exposure,
                    stats.unknownExposureFrames), style = MaterialTheme.typography.bodySmall)
                if (stats.rejectionCounts.isNotEmpty()) Text(stringResource(R.string.stack_rejections,
                    stats.rejectionCounts.entries.map { "${stackMessage(it.key.name)}: ${it.value}" }.joinToString()), style = MaterialTheme.typography.bodySmall)
            }
        }
        OutlinedButton(onClick = { confirmDiscard { c.clearPlanetary() } }, enabled = !task.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_clear_offline)) }
    }
}

@Composable
private fun ProcessingControls(c: StackingCoordinator, p: StackProcessingParameters, onBackground: () -> Unit) {
    val task by c.task.collectAsStateWithPageLifecycle()
    var advanced by rememberSaveable { mutableStateOf(false) }
    Divider()
    Text(stringResource(R.string.stack_compare), style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ProcessingPreset.values().forEach { preset -> FilterChip(selected = p.preset == preset,
            onClick = { c.selectPreset(preset) }, label = { Text(stringResource(when (preset) {
                ProcessingPreset.RAW -> R.string.stack_raw; ProcessingPreset.NATURAL -> R.string.stack_natural; ProcessingPreset.INTENSE -> R.string.stack_intense
            })) }) }
    }
    OutlinedButton(onClick = c::autoStretch, enabled = !task.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.stack_auto_stretch))
    }
    Text(stringResource(R.string.stack_auto_stretch_hint), style = MaterialTheme.typography.bodySmall)
    if (p.preset != ProcessingPreset.RAW && p.stretchEnabled)
        StackSlider(R.string.stack_brightness, p.brightness, .05..8.0) { c.updateProcessing(p.copy(brightness = it)) }
    if (p.preset != ProcessingPreset.RAW && p.whiteBalanceEnabled)
        SwitchLine(R.string.stack_auto_wb, p.autoWhiteBalance) { c.updateProcessing(p.copy(autoWhiteBalance = it)) }
    if (p.preset != ProcessingPreset.RAW) OutlinedButton(onClick = onBackground, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.stack_bg_entry, backgroundModeLabel(p.background)))
    }
    Text(stringResource(R.string.stack_processing_reset_note), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { advanced = !advanced }) { Text(stringResource(if (advanced) R.string.stack_hide_advanced else R.string.stack_show_advanced)) }
    if (advanced && p.preset != ProcessingPreset.RAW) {
        SwitchLine(R.string.stack_stretch_enabled, p.stretchEnabled) { c.updateProcessing(p.copy(stretchEnabled = it)) }
        if (p.stretchEnabled) {
        StackSlider(R.string.stack_black, p.blackPoint, 0.0..min(.99, p.whitePoint - .001)) { c.updateProcessing(p.copy(blackPoint = it)) }
        StackSlider(R.string.stack_white, p.whitePoint, max(.001, p.blackPoint + .001)..1.0) { c.updateProcessing(p.copy(whitePoint = it)) }
        StackSlider(R.string.stack_midtone, p.midtone, .01.. .99) { c.updateProcessing(p.copy(midtone = it)) }
        StackSlider(R.string.stack_curve, p.curve, 0.0..200.0) { c.updateProcessing(p.copy(curve = it)) }
        StackSlider(R.string.stack_highlights, p.highlightCompression, 0.0..1.0) { c.updateProcessing(p.copy(highlightCompression = it)) }
        }
        SwitchLine(R.string.stack_contrast, p.localContrast > 0) { c.updateProcessing(p.copy(localContrast = if (it) .15 else 0.0)) }
        if (p.localContrast > 0) StackSlider(R.string.stack_contrast, p.localContrast, 0.0..1.0) { c.updateProcessing(p.copy(localContrast = it)) }
        SwitchLine(R.string.stack_sharpen, p.sharpening > 0) { c.updateProcessing(p.copy(sharpening = if (it) .5 else 0.0)) }
        if (p.sharpening > 0) StackSlider(R.string.stack_sharpen, p.sharpening, 0.0..2.0) { c.updateProcessing(p.copy(sharpening = it)) }
        SwitchLine(R.string.stack_wb_enabled, p.whiteBalanceEnabled) { c.updateProcessing(p.copy(whiteBalanceEnabled = it)) }
        if (p.whiteBalanceEnabled) {
        StackSlider(R.string.stack_red, p.redBalance, .25..4.0) { c.updateProcessing(p.copy(redBalance = it)) }
        StackSlider(R.string.stack_blue, p.blueBalance, .25..4.0) { c.updateProcessing(p.copy(blueBalance = it)) }
        }
        SwitchLine(R.string.stack_saturation_enabled, p.saturationEnabled) { c.updateProcessing(p.copy(saturationEnabled = it)) }
        if (p.saturationEnabled) StackSlider(R.string.stack_saturation, p.saturation, 0.0..2.0) { c.updateProcessing(p.copy(saturation = it)) }
    }
    OutlinedButton(onClick = c::resetProcessing, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_reset_recipe)) }
}

@Composable
internal fun AppRecordingPicker(vm: CameraViewModel, onDismiss: () -> Unit,
    onSelect: (File) -> Unit, onCamera: () -> Unit, onSelectFits: ((List<File>) -> Unit)? = null,
    fitsOnly: Boolean = false, deepSkyLights: Boolean = false) {
    var refresh by remember { mutableIntStateOf(0) }
    val recording by vm.isRecording.collectAsStateWithPageLifecycle()
    val finalizing by vm.recordingFinalizing.collectAsStateWithPageLifecycle()
    val recordings = vm.getRecordingsDir()
    val captures = vm.getCapturesDir()
    var loading by remember { mutableStateOf(true) }
    var chooseStills by rememberSaveable { mutableStateOf(deepSkyLights) }
    var selectedPaths by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val files by produceState(emptyList<VideoFileInfo>(), refresh, recording, finalizing, chooseStills, onSelectFits != null, fitsOnly) {
        loading = true
        value = withContext(Dispatchers.IO) {
            val excluded = vm.getActiveRecordingFile()
            when {
                chooseStills -> MediaLibrary.browse(recordings, captures, MediaCategory.PHOTOS, excluded)
                    .filter { it.file.isFitsImage() }
                    .sortedWith(compareBy<VideoFileInfo> { it.name.lowercase() }.thenBy { it.file.absolutePath })
                fitsOnly -> MediaLibrary.list(recordings, captures, MediaCategory.FITS, excluded).filter { it.file.isDirectory }
                onSelectFits != null -> MediaLibrary.browse(recordings, captures, MediaCategory.VIDEOS, excluded)
                    .filter { it.format != "MP4" }
                else -> MediaLibrary.list(recordings, captures, MediaCategory.SER_PSER, excluded)
            }
        }
        loading = false
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stack_local_files)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onSelectFits == null) Text(stringResource(R.string.stack_library_hint))
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !chooseStills, onClick = { chooseStills = false },
                        label = { Text(stringResource(when {
                            fitsOnly -> R.string.stack_cal_fits_sequences
                            deepSkyLights -> R.string.stack_light_sequences
                            else -> R.string.wf_videos
                        })) })
                    FilterChip(selected = chooseStills, onClick = { chooseStills = true },
                        label = { Text(stringResource(R.string.stack_fits_files)) })
                }
                if (recording || finalizing) Text(stringResource(R.string.stack_recording_excluded), color = MaterialTheme.colorScheme.tertiary)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (files.isEmpty()) {
                    Text(stringResource(when {
                        chooseStills || fitsOnly -> R.string.stack_fits_empty
                        deepSkyLights -> R.string.stack_light_sequences_empty
                        else -> R.string.stack_no_recordings
                    }))
                    if (deepSkyLights) OutlinedButton(onClick = {
                        vm.setCaptureFrameType(null); vm.setRecordFormat("FITS"); onCamera()
                    }, enabled = !recording && !finalizing) { Text(stringResource(R.string.stack_cal_go_fits_camera)) }
                    else if (!chooseStills && !fitsOnly) OutlinedButton(onClick = { vm.setRecordFormat("SER"); onCamera() }, enabled = !recording && !finalizing) {
                        Text(stringResource(R.string.stack_prepare_ser))
                    }
                } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(files, key = { it.file.absolutePath }) { entry ->
                        val path = entry.file.absolutePath
                        OutlinedButton(onClick = {
                            if (chooseStills) selectedPaths = if (path in selectedPaths) selectedPaths - path else selectedPaths + path
                            else onSelect(entry.file)
                        }, modifier = Modifier.fillMaxWidth()) {
                            if (chooseStills) Checkbox(checked = path in selectedPaths, onCheckedChange = null)
                            Column(Modifier.fillMaxWidth()) {
                                Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                                Text("${entry.format} · ${"%.1f".format(entry.size / 1024.0 / 1024.0)} MiB", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (chooseStills && onSelectFits != null) {
                val selected = files.filter { it.file.absolutePath in selectedPaths }.map { it.file }
                TextButton(onClick = { onSelectFits(selected) }, enabled = !loading && selected.isNotEmpty()) {
                    Text(stringResource(R.string.stack_load_fits_files, selected.size))
                }
            } else TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.stack_refresh_library)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
internal fun StackSlider(label: Int, value: Double, range: ClosedFloatingPointRange<Double>, change: (Double) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
            Text("%.3f".format(value), style = MaterialTheme.typography.bodyMedium)
        }
        Slider(value = value.toFloat().coerceIn(range.start.toFloat(), range.endInclusive.toFloat()),
            onValueChange = { change(it.toDouble()) }, valueRange = range.start.toFloat()..range.endInclusive.toFloat())
    }
}

@Composable
private fun SwitchLine(label: Int, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f)); Switch(checked, change, enabled = enabled)
    }
}

@Composable
private fun NumberField(value: String, change: (String) -> Unit, label: Int, modifier: Modifier, enabled: Boolean) {
    OutlinedTextField(value, change, modifier, label = { Text(stringResource(label)) }, singleLine = true,
        enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun QualityHistogram(values: List<Long>) {
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.stack_keep)
    Canvas(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = description }) {
        val max = values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val bin = size.width / values.size.coerceAtLeast(1)
        values.forEachIndexed { index, count ->
            val h = (count.toDouble() / max * size.height).toFloat()
            drawRect(color, Offset(index * bin, size.height - h), Size((bin - 1).coerceAtLeast(1f), h))
        }
    }
}

@Composable
internal fun StackImage(bitmap: Bitmap?, masks: List<TargetMask>, selecting: Boolean, modifier: Modifier,
    points: List<BackgroundSamplePoint> = emptyList(), sampleRadius: Double = .025,
    candidatePoint: BackgroundSamplePoint? = null,
    onPoint: ((BackgroundSamplePoint) -> Unit)? = null,
    onOpenFullscreen: (() -> Unit)? = null, selected: (TargetMask) -> Unit) {
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }
    val maskColor = MaterialTheme.colorScheme.tertiary
    val candidateColor = MaterialTheme.colorScheme.primary
    val latestPoint by rememberUpdatedState(onPoint)
    val latestSelected by rememberUpdatedState(selected)
    val latestOpenFullscreen by rememberUpdatedState(onOpenFullscreen)
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (bitmap == null) Text(stringResource(R.string.stack_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            Image(bitmap.asImageBitmap(), stringResource(R.string.stack_accumulated),
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            // The canvas owns the pointer gestures. A click on the picture opens the
            // full-screen viewer, which offers the pinch zoom and the rotation.
            Canvas(Modifier.fillMaxSize().testTag("stack-sample-surface").pointerInput(bitmap.width, bitmap.height, selecting, onPoint != null, onOpenFullscreen != null) {
                fun normalized(point: Offset): Offset {
                    val scale = min(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
                    val w = bitmap.width * scale; val h = bitmap.height * scale
                    return Offset(((point.x - (size.width - w) / 2) / w).coerceIn(0f, 1f),
                        ((point.y - (size.height - h) / 2) / h).coerceIn(0f, 1f))
                }
                if (selecting) detectDragGestures(onDragStart = { dragStart = normalized(it); dragEnd = dragStart },
                    onDragCancel = { dragStart = null; dragEnd = null }, onDragEnd = {
                        val a = dragStart; val b = dragEnd
                        if (a != null && b != null && abs(a.x - b.x) > .005 && abs(a.y - b.y) > .005)
                            latestSelected(TargetMask(min(a.x, b.x).toDouble(), min(a.y, b.y).toDouble(), max(a.x, b.x).toDouble(), max(a.y, b.y).toDouble()))
                        dragStart = null; dragEnd = null
                    }) { change, _ -> change.consume(); dragEnd = normalized(change.position) }
                else detectTapGestures { position ->
                    val scale = min(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
                    val w = bitmap.width * scale; val h = bitmap.height * scale
                    val ox = (size.width - w) / 2; val oy = (size.height - h) / 2
                    // Letterboxing is not a sample location.
                    if (position.x !in ox..(ox+w) || position.y !in oy..(oy+h)) return@detectTapGestures
                    val p = normalized(position)
                    if (latestPoint != null) {
                        latestPoint?.invoke(BackgroundSamplePoint(p.x.toDouble(), p.y.toDouble()))
                    } else {
                        latestOpenFullscreen?.invoke()
                    }
                }
            }) {
                val scale = min(size.width / bitmap.width, size.height / bitmap.height)
                val w = bitmap.width * scale; val h = bitmap.height * scale
                val ox = (size.width - w) / 2; val oy = (size.height - h) / 2
                fun rectangle(mask: TargetMask) = drawRect(maskColor, Offset(ox + (mask.left * w).toFloat(), oy + (mask.top * h).toFloat()),
                    Size(((mask.right - mask.left) * w).toFloat(), ((mask.bottom - mask.top) * h).toFloat()), style = Stroke(2.dp.toPx()))
                masks.forEach { rectangle(it) }
                points.forEach { point ->
                    val center = Offset(ox + (point.x * w).toFloat(), oy + (point.y * h).toFloat())
                    drawCircle(maskColor, (sampleRadius * min(w, h)).toFloat(), center, style = Stroke(2.dp.toPx()))
                    drawCircle(maskColor, 2.dp.toPx(), center)
                }
                candidatePoint?.let { point ->
                    val center = Offset(ox + (point.x * w).toFloat(), oy + (point.y * h).toFloat())
                    drawCircle(candidateColor, (sampleRadius * min(w, h)).toFloat(), center, style = Stroke(2.dp.toPx()))
                }
                val a = dragStart; val b = dragEnd
                if (a != null && b != null) rectangle(TargetMask(min(a.x, b.x).toDouble(), min(a.y, b.y).toDouble(), max(a.x, b.x).toDouble(), max(a.y, b.y).toDouble()))
            }
        }
    }
}

@Composable
private fun stackLivePhase(phase: LiveStackPhase) = stringResource(when (phase) {
    LiveStackPhase.EMPTY -> R.string.stack_phase_empty; LiveStackPhase.RUNNING -> R.string.stack_phase_running
    LiveStackPhase.PAUSING -> R.string.stack_phase_pausing; LiveStackPhase.PAUSED -> R.string.stack_phase_paused
    LiveStackPhase.RESET_REQUIRED -> R.string.stack_phase_reset_required; LiveStackPhase.FAILED -> R.string.stack_phase_failed
    LiveStackPhase.CLOSED -> R.string.stack_phase_closed
})

@Composable
private fun stackTaskPhase(phase: StackTaskPhase) = stringResource(when (phase) {
    StackTaskPhase.EMPTY -> R.string.stack_phase_empty; StackTaskPhase.READING -> R.string.stack_phase_reading
    StackTaskPhase.READY -> R.string.stack_phase_ready
    StackTaskPhase.REFERENCE_SELECTION -> R.string.stack_phase_reference_selection
    StackTaskPhase.ANALYZING -> R.string.stack_phase_analyzing
    StackTaskPhase.ANALYZED -> R.string.stack_phase_analyzed; StackTaskPhase.REGISTERING -> R.string.stack_phase_registering
    StackTaskPhase.STACKING -> R.string.stack_phase_stacking; StackTaskPhase.PROCESSING -> R.string.stack_phase_processing
    StackTaskPhase.EXPORTING -> R.string.stack_phase_exporting; StackTaskPhase.COMPLETE -> R.string.stack_phase_complete
    StackTaskPhase.CANCELLED -> R.string.stack_phase_cancelled; StackTaskPhase.FAILED -> R.string.stack_phase_failed
})

@Composable
internal fun stackMessage(code: String): String {
    val resource = when (code.substringBefore(':')) {
        "stack_export_busy" -> R.string.stack_export_busy
        "REFERENCE_WARMUP" -> R.string.stack_planetary_reference_warmup
        "REFERENCE_RESTART_REQUIRED" -> R.string.stack_planetary_reference_reset
        "QUALITY_THRESHOLD" -> R.string.stack_planetary_quality_threshold
        "stack_target_changed" -> R.string.stack_target_changed
        "deep_sky_no_accepted_frames" -> R.string.stack_deep_sky_no_frames
        "deep_sky_frame_count" -> R.string.stack_deep_sky_frame_limit
        "stack_selecting_reference" -> R.string.stack_selecting_reference
        "source_geometry_changed" -> R.string.stack_reason_source
        "stack_fits_invalid" -> R.string.stack_fits_invalid
        "stack_fits_empty" -> R.string.stack_fits_empty
        "stack_fits_layout" -> R.string.stack_fits_layout
        "stack_fits_float_scale" -> R.string.stack_fits_float_scale
        "stack_fits_display_only" -> R.string.stack_fits_display_only
        "stack_fits_only_import" -> R.string.stack_fits_only_import
        "calibration_fits_raw" -> R.string.stack_cal_fits_raw
        "calibration_fits_light" -> R.string.stack_cal_fits_light
        "calibration_fits_single_master" -> R.string.stack_cal_fits_single_master
        "calibration_invalid_source" -> R.string.stack_cal_fits_signal
        "source_unreadable" -> R.string.stack_cal_unreadable
        "calibration_fits_type" -> return stringResource(R.string.stack_cal_fits_wrong_type,
            calibrationShortLabel(CalibrationType.valueOf(code.substringAfter(':'))))
        "calibration_geometry_mismatch" -> R.string.stack_cal_fits_geometry
        "calibration_settings_mismatch" -> if ("exposureUs" in code) R.string.stack_cal_dark_exposure else R.string.stack_cal_mismatch
        "calibration_busy" -> R.string.stack_cal_working
        "calibration_cancelled" -> R.string.stack_phase_cancelled
        "calibration_reset_required" -> R.string.stack_cal_locked
        "calibration_type_mismatch" -> R.string.stack_cal_mismatch
        "calibration_clipped_flat", "calibration_invalid_flat_response" -> R.string.stack_cal_invalid_flat
        "calibration_ser_required", "calibration_source_format" -> R.string.stack_cal_ser_required
        "calibration_capture_changed" -> R.string.stack_cal_changed
        "calibration_changed_analyze_again", "demosaic_changed_analyze_again" -> R.string.stack_reason_analyze
        "demosaic_busy" -> R.string.stack_debayer_busy
        "demosaic_changed" -> R.string.stack_debayer_changed
        "cfa_rgb_not_raw" -> R.string.stack_cfa_rgb_not_raw
        "cfa_unknown_header" -> R.string.stack_cfa_unknown
        "calibration_selection_unavailable", "calibration_master_missing", "calibration_read_failed",
        "calibration_corrupt_master", "calibration_truncated_master", "calibration_invalid_master" -> R.string.stack_cal_unavailable
        "calibration_master_created" -> R.string.stack_cal_created
        "calibration_master_in_use" -> R.string.stack_cal_in_use
        "memory_budget", "input_budget", "MEMORY_BUDGET" -> R.string.stack_reason_memory
        "FRAME_LIMIT" -> R.string.stack_frame_limit
        "offline_memory_budget" -> R.string.stack_offline_memory
        "processing_size", "PIXEL_BUDGET" -> R.string.stack_reason_processing_size
        "calibration_dimensions" -> R.string.stack_reason_invalid_dimensions
        "settings_changed", "GEOMETRY" -> R.string.stack_reason_settings
        "camera_disconnected" -> R.string.stack_reason_disconnect
        "TOO_FEW_STARS" -> R.string.stack_reason_stars
        "TRAILING" -> R.string.stack_reason_trailing; "CLOUD" -> R.string.stack_reason_cloud
        "REGISTRATION", "GLOBAL_MATCH" -> R.string.stack_reason_registration
        "background_paused" -> R.string.stack_reason_background; "background_cancelled" -> R.string.stack_reason_background_cancel
        "workspace_left" -> R.string.stack_reason_workspace_left
        "connect_camera" -> R.string.stack_reason_camera; "disable_auto_exposure" -> R.string.stack_reason_ae
        "preview_only_camera" -> R.string.stack_reason_preview; "software_exposure_unknown" -> R.string.stack_reason_software
        "unknown_science_layout" -> R.string.stack_reason_layout
        "bayer_hardware_bin" -> R.string.stack_reason_binning; "settings_busy", "filter_moving" -> R.string.stack_reason_busy
        "wait_frame" -> R.string.stack_reason_wait; "reset_live_first" -> R.string.stack_reason_reset_live
        "high_bit_science_required" -> R.string.stack_reason_high_bit_science
        "capture_paused" -> R.string.stack_capture_paused
        "recording_active" -> R.string.stack_recording_excluded
        "auto_stretch_unavailable" -> R.string.stack_auto_stretch_unavailable
        "finish_offline_first" -> R.string.stack_reason_reset_offline; "storage_full", "storage_unavailable" -> R.string.stack_reason_storage
        "source_changed" -> R.string.stack_reason_source; "choose_source" -> R.string.stack_reason_choose
        "analyze_first" -> R.string.stack_reason_analyze; "invalid_roi" -> R.string.stack_reason_roi
        "invalid_selection" -> R.string.stack_reason_selection; "no_result" -> R.string.stack_reason_no_result
        "export_success" -> R.string.stack_reason_export; "cancelled" -> R.string.stack_phase_cancelled
        "LOW_SIGNAL" -> R.string.stack_quality_bad; "SATURATION" -> R.string.stack_quality_saturated
        "OUT_OF_FRAME" -> R.string.stack_quality_out; "NOISE" -> R.string.stack_quality_noise
        "LOCAL_MATCH" -> R.string.stack_quality_local; "FOLDED_WARP" -> R.string.stack_quality_fold
        "EDGE_MISMATCH" -> R.string.stack_quality_edge
        "INSUFFICIENT_UNMASKED_BACKGROUND" -> R.string.stack_bg_insufficient
        "INVALID_BACKGROUND_POINTS", "DUPLICATE_BACKGROUND_POINTS" -> R.string.stack_dbe_invalid
        "INSUFFICIENT_BACKGROUND_POINTS" -> R.string.stack_dbe_need_points
        "EXTENDED_SIGNAL_OR_POOR_BACKGROUND_COVERAGE", "UNBALANCED_BACKGROUND_COVERAGE" -> R.string.stack_bg_extended
        "SINGULAR_BACKGROUND_MODEL", "IRREGULAR_BACKGROUND_MODEL", "UNSAFE_MODEL_EXTRAPOLATION" -> R.string.stack_bg_unreliable
        "CORRECTION_WOULD_CRUSH_SHADOWS" -> R.string.stack_bg_shadows
        else -> null
    }
    return if (resource != null) stringResource(resource) else stringResource(R.string.stack_reject_detail, code)
}
