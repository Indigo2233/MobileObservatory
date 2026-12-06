package com.indigo.mobileobservatory.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.MountMotionType
import com.indigo.mobileobservatory.mount.MountSlewRate
import com.indigo.mobileobservatory.mount.MountTrackingRate
import com.indigo.mobileobservatory.mount.SolarSweepControl
import com.indigo.mobileobservatory.mount.SolarSweepRate
import com.indigo.mobileobservatory.solar.SOLAR_REPEAT_SWEEP_COUNTS
import com.indigo.mobileobservatory.solar.SolarOutputProduct
import com.indigo.mobileobservatory.solar.SolarDisplayTone
import com.indigo.mobileobservatory.solar.SolarLineSeed
import com.indigo.mobileobservatory.solar.SolarBandingAxis
import com.indigo.mobileobservatory.solar.SolarReconstructionSettings
import com.indigo.mobileobservatory.solar.SolarScanPhase
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarScanTaskRecord
import com.indigo.mobileobservatory.solar.SolarScanLegRecord
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanUiState
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.recording.VideoFileInfo
import com.indigo.mobileobservatory.ui.components.LivePreview
import com.indigo.mobileobservatory.ui.components.CaptureMountPad
import com.indigo.mobileobservatory.util.ImageUtils
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class SolarTab {
    HARDWARE,
    RECONSTRUCT,
    HISTORY
}

internal fun isSolarSourceBusy(selected: File?, recording: File?): Boolean =
    selected != null && recording != null && selected.absoluteFile == recording.absoluteFile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SolarScanScreen(
    viewModel: SolarScanViewModel,
    camera: CameraViewModel,
    onBack: () -> Unit,
    onOpenResult: (File) -> Unit,
    busySource: File? = null,
    selectedTab: SolarTab? = null,
    onTabSelected: (SolarTab) -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var demonstration by rememberSaveable { mutableStateOf(false) }
    var demoPhase by rememberSaveable { mutableStateOf(SolarDemoPhase.READY) }
    var chosenTab by rememberSaveable(selectedTab) { mutableStateOf(selectedTab) }
    val selectTab: (SolarTab) -> Unit = {
        if (it != SolarTab.HARDWARE) demoPhase = SolarDemoPhase.READY
        chosenTab = it
        onTabSelected(it)
    }
    val tabStates = rememberSaveableStateHolder()
    val tab = if (state.hardwareActive || state.manualTrialPreparing) SolarTab.HARDWARE
        else chosenTab ?: if (state.selectedFile != null) SolarTab.RECONSTRUCT else SolarTab.HARDWARE
    DisposableEffect(viewModel) { onDispose { viewModel.cancelHardware() } }
    val foreground = rememberPageForeground()
    BackHandler(enabled = foreground && state.manualTrialPreparing, onBack = viewModel::leaveManualTrialPreparation)
    BackHandler(enabled = foreground && state.hardwareActive, onBack = viewModel::cancelHardware)
    val exitDemo = {
        if (demoPhase == SolarDemoPhase.READY) demonstration = false
        demoPhase = SolarDemoPhase.READY
    }
    BackHandler(enabled = foreground && demonstration && tab == SolarTab.HARDWARE, onBack = exitDemo)
    val hostBack = when {
        state.hardwareActive -> viewModel::cancelHardware
        state.manualTrialPreparing -> viewModel::leaveManualTrialPreparation
        demonstration && tab == SolarTab.HARDWARE -> exitDemo
        else -> onBack
    }
    val host = LocalView.current
    DisposableEffect(host, state.hardwareActive) {
        val previous = host.keepScreenOn
        if (state.hardwareActive) host.keepScreenOn = true
        onDispose { if (state.hardwareActive) host.keepScreenOn = previous }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.solar_scan)) },
                navigationIcon = {
                    IconButton(onClick = hostBack) {
                        Icon(Icons.Default.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, enabled = !state.busy) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.solar_scan_refresh))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(selectedTabIndex = tab.ordinal) {
                SolarTab.entries.forEach { item ->
                    Tab(
                        selected = tab == item,
                        enabled = tab == item || !state.hardwareActive && !state.manualTrialPreparing,
                        onClick = { selectTab(item) },
                        text = { Text(stringResource(when (item) {
                            SolarTab.HARDWARE -> R.string.solar_hardware_tab
                            SolarTab.RECONSTRUCT -> R.string.solar_scan_reconstruct
                            SolarTab.HISTORY -> R.string.solar_history
                        })) }
                    )
                }
            }
            tabStates.SaveableStateProvider(tab.name) {
                when (tab) {
                    SolarTab.HARDWARE -> HardwareScanTab(state, viewModel, camera, demonstration, demoPhase,
                        onDemoPhase = { demoPhase = it }, onToggleDemo = {
                            demoPhase = SolarDemoPhase.READY
                            demonstration = !demonstration
                        }, onHistory = {
                        selectTab(SolarTab.HISTORY)
                    }) { file ->
                        viewModel.selectSource(file)
                        selectTab(SolarTab.RECONSTRUCT)
                    }
                    SolarTab.RECONSTRUCT -> ReconstructionTab(state, viewModel, onOpenResult, busySource)
                    SolarTab.HISTORY -> SolarHistoryTab(
                        state, onOpenResult = onOpenResult, onUpdate = viewModel::updateHistory
                    )
                }
            }
        }
    }
}

private enum class SolarDemoPhase { READY, PREPARE, RECORD, TIMED }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HardwareScanTab(
    state: SolarScanUiState,
    viewModel: SolarScanViewModel,
    camera: CameraViewModel,
    demonstration: Boolean,
    demoPhase: SolarDemoPhase,
    onDemoPhase: (SolarDemoPhase) -> Unit,
    onToggleDemo: () -> Unit,
    onHistory: () -> Unit,
    onReconstruct: (File) -> Unit
) {
    val cameraPreview by camera.previewBitmap.collectAsStateWithLifecycle()
    val roi by camera.roi.collectAsStateWithLifecycle()
    val cameraRate by camera.mountSlewRate.collectAsStateWithLifecycle()
    val motion by camera.mountMotionState.collectAsStateWithLifecycle()
    val mountBusy by camera.mountBusy.collectAsStateWithLifecycle()
    val cameraTrackingRate by camera.mountTrackingRate.collectAsStateWithLifecycle()
    val cameraConnection by camera.connectionState.collectAsStateWithLifecycle()
    val mountConnection by camera.mountConnectionState.collectAsStateWithLifecycle()
    val mountCapabilities by camera.mountPointingCapabilities.collectAsStateWithLifecycle()
    val mountRevision by camera.mountModelRevision.collectAsStateWithLifecycle()
    val paused by camera.previewPaused.collectAsStateWithLifecycle()
    val recording by camera.isRecording.collectAsStateWithLifecycle()
    val finalizing by camera.recordingFinalizing.collectAsStateWithLifecycle()
    val trials by viewModel.trials.collectAsStateWithLifecycle()
    var timedExpanded by rememberSaveable(demonstration) { mutableStateOf(false) }
    var padHidden by rememberSaveable(demonstration) { mutableStateOf(false) }
    var previewReset by rememberSaveable { mutableIntStateOf(0) }
    val foreground = rememberPageForeground()
    var demoRate by rememberSaveable { mutableStateOf(SolarSweepRate.FIND.mountRate) }
    var demoDirection by remember { mutableStateOf<MountDirection?>(null) }
    var demoX by rememberSaveable(demonstration) { mutableStateOf(0.65f) }
    var demoY by rememberSaveable(demonstration) { mutableStateOf(0f) }
    val demoBitmap = remember(demonstration, demoX, demoY) {
        if (demonstration) solarDemoSpectrum(demoX, demoY) else null
    }
    LaunchedEffect(demonstration, demoDirection, demoPhase, demoRate, foreground) {
        val direction = demoDirection ?: return@LaunchedEffect
        if (!demonstration || !foreground) return@LaunchedEffect
        val step = if (demoRate == SolarSweepRate.FAST.mountRate) 0.055f else 0.026f
        while (isActive) {
            delay(40)
            when (direction) {
                MountDirection.EAST -> demoX = (demoX + step).coerceAtMost(1.3f)
                MountDirection.WEST -> demoX = (demoX - step).coerceAtLeast(-1.3f)
                MountDirection.NORTH -> demoY = (demoY + step).coerceAtMost(0.7f)
                MountDirection.SOUTH -> demoY = (demoY - step).coerceAtLeast(-0.7f)
            }
            if (demoPhase == SolarDemoPhase.TIMED && abs(demoX) >= 1.3f) break
        }
    }
    LaunchedEffect(demoPhase, foreground) {
        if (demoPhase != SolarDemoPhase.TIMED || !foreground) demoDirection = null
    }
    val preview = if (demonstration) demoBitmap else cameraPreview
    val rate = if (demonstration) demoRate else cameraRate
    val trackingRate = if (demonstration) MountTrackingRate.SOLAR else cameraTrackingRate
    val mountAvailable = demonstration ||
        mountConnection is MountConnectionState.Connected && mountCapabilities.manualMove && camera.canSolarSweep
    val preparing = if (demonstration) demoPhase == SolarDemoPhase.PREPARE else state.manualTrialPreparing
    val manualRecording = if (demonstration) demoPhase == SolarDemoPhase.RECORD else state.manualTrialRecording
    val active = if (demonstration) manualRecording || demoPhase == SolarDemoPhase.TIMED else state.hardwareActive
    val solarTracking = trackingRate == MountTrackingRate.SOLAR
    val cameraBlocker = when {
        demonstration -> null
        cameraConnection !is ConnectionState.Connected -> R.string.solar_trial_camera_required
        paused || preview == null -> R.string.solar_trial_preview_required
        recording || finalizing -> R.string.solar_trial_recording_busy
        else -> null
    }
    val manualBlocker = cameraBlocker ?: R.string.solar_trial_task_busy.takeIf { state.busy }
    val mountSetupBlocker = when {
        !mountAvailable -> R.string.solar_trial_mount_required
        !solarTracking -> R.string.solar_hardware_tracking_required
        SolarSweepRate.entries.none { it.mountRate == rate } -> R.string.solar_trial_rate_required
        else -> null
    }
    val timedBlocker = manualBlocker ?: mountSetupBlocker ?: when {
        demonstration -> R.string.solar_trial_wait_for_stop.takeIf { demoDirection != null }
        mountBusy || motion.isActive -> R.string.mount_busy
        else -> null
    }
    val canSetRate = if (demonstration) demoDirection == null else mountAvailable && !state.busy && !mountBusy && !motion.isActive
    val mountSetup: @Composable () -> Unit = {
        SolarTrialMountSetup(mountAvailable, trackingRate, canSetRate, rate,
            onSolarTracking = { if (!demonstration) camera.setMountTrackingRate(MountTrackingRate.SOLAR) },
            onRateChange = { if (demonstration) demoRate = it else camera.setMountSlewRate(it) })
    }
    val positionMount: @Composable (Boolean, Boolean, Modifier) -> Unit = { manual, raOnly, modifier ->
        if (demonstration) {
            CaptureMountPad(rate, enabled = true,
                onMoveStart = { demoDirection = it }, onMoveStop = { if (demoDirection == it) demoDirection = null },
                onRateChange = null, raOnly = raOnly, modifier = modifier)
        } else if (mountSetupBlocker == null) key(mountRevision.connection) {
            val holds = remember { mutableMapOf<MountDirection, String>() }
            val ownMove = motion.type == MountMotionType.MANUAL && motion.ownerToken in holds.values
            val padEnabled = !mountBusy && !motion.isStopping && (!motion.isActive || ownMove)
            CaptureMountPad(rate, enabled = padEnabled,
                onMoveStart = { direction ->
                    val token = UUID.randomUUID().toString()
                    holds[direction] = token
                    viewModel.holdTrialMove(camera, direction, token, manual)
                },
                onMoveStop = { direction -> holds.remove(direction)?.let(camera::releaseSolarManualMove) },
                onRateChange = null, raOnly = raOnly, modifier = modifier)
        }
    }
    val manualControlsVisible = preparing || manualRecording
    val padRelevant = manualControlsVisible || timedExpanded && !active
    LaunchedEffect(padRelevant) { if (!padRelevant) padHidden = false }
    val manualRecordBlocker = manualBlocker ?: when {
        demonstration -> R.string.solar_trial_wait_for_stop.takeIf { demoDirection != null }
        motion.isStopping -> R.string.solar_scan_phase_stopping
        mountBusy || motion.isActive -> R.string.solar_trial_wait_for_stop
        else -> null
    }
    val failed = !demonstration && state.phase == SolarScanPhase.FAILED && !state.hardwareActive
    val pairOffset = if (trials.size == 2) trials[0].motion.pairOffset(trials[1].motion) else null
    val paired = pairOffset != null && trials[0].motion.pairsWith(trials[1].motion)
    var countText by rememberSaveable { mutableStateOf("2") }
    val count = countText.toIntOrNull()?.takeIf { it in SOLAR_REPEAT_SWEEP_COUNTS }
    val appTimedRepeat = paired && trials.first().sweepControl == SolarSweepControl.APP
    val slitModeBlocksRepeat = appTimedRepeat && state.slitMode == SolarSlitMode.AUTO
    val returnExceedsTime = paired && state.slitMode != SolarSlitMode.AUTO &&
        (!trials[0].motion.canReturnTo(trials[1].motion) || !trials[1].motion.canReturnTo(trials[0].motion))
    val canRepeat = timedBlocker == null && paired && count != null && !slitModeBlocksRepeat && !returnExceedsTime &&
        state.reconstructionSettings.hasRequiredDispersion
    var confirm by rememberSaveable { mutableStateOf(false) }
    var confirmCenter by rememberSaveable { mutableStateOf(false) }
    val setupScroll = rememberScrollState()
    val activeScroll = rememberScrollState()
    val landscapeSetupScroll = rememberScrollState()
    val landscapeActiveScroll = rememberScrollState()
    val inTrial = active || preparing
    LaunchedEffect(inTrial) {
        if (!inTrial) {
            activeScroll.scrollTo(0)
            landscapeActiveScroll.scrollTo(0)
        }
    }
    val livePreview: @Composable (Modifier, Boolean) -> Unit = { modifier, sideBySide ->
        Box(modifier.clipToBounds().background(Color.Black).testTag("solar-live-preview")) {
            LivePreview(
                bitmap = preview, proposedRoi = roi.takeUnless { demonstration }, sourceRoi = roi.takeUnless { demonstration },
                resetTrigger = previewReset, modifier = Modifier.fillMaxSize(), backResetEnabled = foreground
            )
            if (preview == null) Text(
                stringResource(cameraBlocker ?: R.string.solar_trial_preview_required),
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(12.dp)
            )
            Row(Modifier.align(if (sideBySide) Alignment.TopStart else Alignment.TopEnd).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (padRelevant && mountSetupBlocker == null) {
                    SolarPreviewButton(
                        if (padHidden) R.string.solar_show_direction_pad else R.string.solar_hide_direction_pad,
                        Icons.Default.Gamepad,
                        onClick = { padHidden = !padHidden }
                    )
                }
                SolarPreviewButton(R.string.fit_to_view, Icons.Default.FitScreen, enabled = preview != null) { previewReset++ }
            }
            if (foreground && padRelevant && !padHidden) positionMount(
                manualControlsVisible, manualRecording,
                Modifier.align(Alignment.BottomEnd).padding(6.dp)
            )
        }
    }
    val scanControls: @Composable () -> Unit = {
        if (demonstration) {
            Text(stringResource(R.string.solar_demo_notice), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall)
        }
        if (demonstration && demoPhase == SolarDemoPhase.TIMED) {
            Button(onClick = { onDemoPhase(SolarDemoPhase.READY) }) { Text(stringResource(R.string.solar_hardware_finish)) }
        } else if (state.hardwareActive && !manualRecording && !demonstration) {
            if (state.mountTesting) {
                Text(state.message ?: stringResource(if (state.phase == SolarScanPhase.PREFLIGHT)
                    R.string.solar_mount_test else solarPhaseLabel(state.phase)))
            } else {
                TaskStatusCard(state, hardware = true)
                state.message?.takeIf { state.phase == SolarScanPhase.MOVING_TO_START }?.let { Text(it) }
            }
            if (state.appTimedSweep) Text(stringResource(R.string.solar_trial_app_timing_notice))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::cancel) { Text(stringResource(R.string.solar_scan_stop)) }
                if (state.trialMoving) {
                    Button(onClick = viewModel::finishTrial) { Text(stringResource(R.string.solar_hardware_finish)) }
                }
            }
        }
        if (manualControlsVisible) {
            SolarManualTrialControls(
                recording = manualRecording,
                canUseArrows = mountSetupBlocker == null,
                startBlocker = manualRecordBlocker,
                onStart = {
                    if (demonstration) onDemoPhase(SolarDemoPhase.RECORD) else viewModel.startManualTrialRecording(camera)
                },
                onFinish = {
                    if (demonstration) onDemoPhase(SolarDemoPhase.READY) else viewModel.finishManualTrial()
                }
            ) {
                if (mountSetupBlocker != null && mountAvailable) {
                    Text(stringResource(mountSetupBlocker), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (preparing) {
            mountSetup()
        } else {
            if (!failed && !demonstration) state.message?.let { Text(it) }
            if (!active) {
                TextButton(onClick = onToggleDemo, enabled = !state.busy) {
                    Text(stringResource(if (demonstration) R.string.solar_demo_exit else R.string.solar_demo_open))
                }
            }
            if (!manualRecording && !demonstration) SolarSlitControls(state.slitMode, state.slitHistory, state.busy, state.hardwareActive,
                state.slitTracking, viewModel::setSlitMode)
            if (!active) {
                Text(stringResource(R.string.solar_hardware_instructions), style = MaterialTheme.typography.bodySmall)
                SolarTrialActions(
                    manualBlocker = manualBlocker, timedBlocker = timedBlocker, failure = state.message.takeIf { failed },
                    timedExpanded = timedExpanded, onToggleTimed = { timedExpanded = !timedExpanded },
                    onTrial = { direction ->
                        if (demonstration) {
                            demoX = if (direction == MountDirection.WEST) 1.2f else -1.2f
                            demoDirection = direction
                            onDemoPhase(SolarDemoPhase.TIMED)
                        } else viewModel.startTrial(camera, direction)
                    },
                    onPrepareManual = {
                        if (demonstration) onDemoPhase(SolarDemoPhase.PREPARE) else viewModel.prepareManualTrial()
                    },
                    timedSetup = {
                        mountSetup()
                        if (!demonstration) {
                            TextButton(onClick = { confirmCenter = true },
                                enabled = timedBlocker == null && mountCapabilities.sync) {
                                Text(stringResource(R.string.solar_center_action))
                            }
                        }
                    }
                )
                state.lastManualTrialFile?.takeUnless { demonstration }?.let { file ->
                    TextButton(onClick = { onReconstruct(file) }, enabled = !state.busy) {
                        Text(stringResource(R.string.solar_trial_reconstruct_recording))
                    }
                }
                if (timedExpanded && !demonstration) {
                    Text(stringResource(R.string.solar_mount_test), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.solar_mount_test_hint), style = MaterialTheme.typography.bodySmall)
                    if (recording || finalizing) {
                        Text(stringResource(R.string.solar_trial_recording_busy), style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val testEnabled = mountSetupBlocker == null && !state.busy && !mountBusy && !motion.isActive &&
                            !recording && !finalizing
                        TextButton(enabled = testEnabled, onClick = { viewModel.testMountMotion(camera, MountDirection.WEST) }) {
                            Text(stringResource(R.string.solar_mount_test_west))
                        }
                        TextButton(enabled = testEnabled, onClick = { viewModel.testMountMotion(camera, MountDirection.EAST) }) {
                            Text(stringResource(R.string.solar_mount_test_east))
                        }
                    }
                    trials.forEach { trial ->
                        Text(stringResource(
                            R.string.solar_hardware_trial_summary,
                            stringResource(if (trial.motion.direction == MountDirection.WEST) R.string.solar_hardware_west
                                else R.string.solar_hardware_east),
                            trial.motion.motionMs / 1_000.0,
                            trial.coverage.leftMargin,
                            trial.coverage.rightMargin
                        ))
                    }
                    if (!paired) Text(if (pairOffset == null) stringResource(R.string.solar_hardware_pair_required)
                        else stringResource(R.string.solar_trial_pair_offset, pairOffset.west / 60.0, pairOffset.north / 60.0))
                    if (paired && timedBlocker != null) Text(stringResource(timedBlocker), color = MaterialTheme.colorScheme.error)
                    val weakFrames = trials.sumOf { it.coverage.weakFrames }
                    if (weakFrames > 0) Text(stringResource(R.string.solar_trial_short_signal_note, weakFrames),
                        style = MaterialTheme.typography.bodySmall)
                    if (paired) {
                        OutlinedTextField(
                            value = countText,
                            onValueChange = { input ->
                                if (input.length <= SOLAR_REPEAT_SWEEP_COUNTS.last.toString().length &&
                                    input.all(Char::isDigit)
                                ) countText = input
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !state.busy,
                            singleLine = true,
                            isError = countText.isNotEmpty() && count == null,
                            label = { Text(stringResource(R.string.solar_hardware_count)) },
                            supportingText = {
                                Text(stringResource(
                                    R.string.solar_hardware_count_range,
                                    SOLAR_REPEAT_SWEEP_COUNTS.first,
                                    SOLAR_REPEAT_SWEEP_COUNTS.last
                                ))
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in listOf(2, 4, 6)) {
                                FilterChip(selected = count == option, onClick = { countText = option.toString() },
                                    enabled = !state.busy, label = { Text(option.toString()) })
                            }
                        }
                    }
                    if (!state.reconstructionSettings.hasRequiredDispersion) {
                        Text(stringResource(R.string.solar_reconstruct_doppler_hint), color = MaterialTheme.colorScheme.error)
                    }
                    if (slitModeBlocksRepeat) {
                        Text(stringResource(R.string.solar_trial_app_timing_slit_mode), color = MaterialTheme.colorScheme.error)
                    }
                    if (returnExceedsTime) {
                        Text(stringResource(R.string.solar_trial_pair_time), color = MaterialTheme.colorScheme.error)
                    }
                    Button(onClick = { confirm = true }, enabled = canRepeat) {
                        Text(stringResource(R.string.solar_hardware_auto))
                    }
                }
                if (!demonstration && state.phase == SolarScanPhase.COMPLETED && state.runs.isNotEmpty()) {
                    TextButton(onClick = onHistory) { Text(stringResource(R.string.solar_history)) }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 440.dp && maxHeight < 320.dp) {
            Row(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                livePreview(Modifier.weight(1f).fillMaxHeight(), true)
                Column(Modifier.weight(1f).fillMaxHeight()
                    .verticalScroll(if (inTrial) landscapeActiveScroll else landscapeSetupScroll),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    scanControls()
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(if (inTrial) activeScroll else setupScroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                livePreview(Modifier.fillMaxWidth().height(212.dp), false)
                scanControls()
            }
        }
    }
    if (confirmCenter) {
        AlertDialog(
            onDismissRequest = { confirmCenter = false },
            title = { Text(stringResource(R.string.solar_center_action)) },
            text = { Text(stringResource(R.string.solar_center_confirm)) },
            confirmButton = {
                TextButton(enabled = timedBlocker == null && mountCapabilities.sync, onClick = {
                    confirmCenter = false
                    viewModel.centerSun(camera)
                }) { Text(stringResource(R.string.solar_center_action)) }
            },
            dismissButton = { TextButton(onClick = { confirmCenter = false }) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
    if (confirm && count != null) {
        var deleteSer by rememberSaveable { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.solar_hardware_auto)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.solar_hardware_confirm, count))
                    if (appTimedRepeat) Text(stringResource(R.string.solar_trial_app_timing_notice))
                    if (state.slitMode == SolarSlitMode.AUTO) Text(stringResource(R.string.solar_slit_auto_hint))
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = deleteSer,
                            role = Role.Checkbox,
                            onValueChange = { deleteSer = it }
                        ).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Checkbox(checked = deleteSer, onCheckedChange = null)
                        Text(stringResource(R.string.solar_hardware_delete_ser))
                    }
                    if (deleteSer) Text(stringResource(R.string.solar_hardware_delete_ser_hint),
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = canRepeat, onClick = {
                    confirm = false
                    viewModel.startReciprocating(camera, count, deleteSerAfterReconstruction = deleteSer)
                }) { Text(stringResource(R.string.solar_hardware_start)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
}

private fun solarDemoSpectrum(ra: Float, dec: Float): Bitmap {
    val width = 320
    val height = 96
    val coverage = (1.35f - abs(ra)).coerceIn(0f, 0.8f)
    val center = (0.5f + dec * 0.25f) * width
    val halfWidth = width * coverage / 2
    val limb = FloatArray(width) { x -> ((halfWidth - abs(x - center)) / 10f).coerceIn(0f, 1f) }
    val band = FloatArray(height) { y ->
        val illumination = (1f - abs(y - 48f) / 48f).coerceIn(0f, 1f)
        val absorption = when (y) {
            in 48..51 -> 0.3f
            in 25..26, in 66..67 -> 0.65f
            else -> 1f
        }
        215f * illumination * absorption
    }
    val pixels = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        val level = (6 + limb[x] * band[y] + (x * 17 + y * 23) % 6).toInt()
        android.graphics.Color.rgb(level, level, level)
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SolarTrialMountSetup(
    available: Boolean,
    trackingRate: MountTrackingRate?,
    enabled: Boolean,
    rate: MountSlewRate,
    onSolarTracking: () -> Unit,
    onRateChange: (MountSlewRate) -> Unit
) {
    if (!available) return
    val rateLabel = when (trackingRate) {
        MountTrackingRate.OFF -> R.string.solar_hardware_tracking_off
        MountTrackingRate.SIDEREAL -> R.string.tracking_sidereal
        MountTrackingRate.LUNAR -> R.string.tracking_lunar
        MountTrackingRate.SOLAR -> R.string.tracking_solar
        null -> R.string.solar_hardware_tracking_unconfirmed
    }
    Text(stringResource(R.string.solar_hardware_tracking_status, stringResource(rateLabel)))
    if (trackingRate != MountTrackingRate.SOLAR) {
        Button(enabled = enabled, onClick = onSolarTracking) {
            Text(stringResource(R.string.solar_hardware_set_tracking))
        }
    }
    Text(stringResource(R.string.solar_trial_manual_rate), style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in SolarSweepRate.entries) {
            FilterChip(selected = rate == option.mountRate, enabled = enabled,
                onClick = { onRateChange(option.mountRate) },
                label = { Text(stringResource(if (option == SolarSweepRate.FIND) R.string.solar_hardware_find_rate
                    else R.string.solar_hardware_fast_rate)) })
        }
    }
}

@Composable
internal fun SolarManualTrialControls(
    recording: Boolean,
    canUseArrows: Boolean,
    startBlocker: Int?,
    onStart: () -> Unit,
    onFinish: () -> Unit,
    movement: @Composable (raOnly: Boolean) -> Unit
) {
    val instruction = when {
        recording && canUseArrows -> R.string.solar_trial_ra_hint
        recording -> R.string.solar_trial_handset_only
        canUseArrows -> R.string.solar_trial_prepare_arrows
        else -> R.string.solar_trial_prepare_handset
    }
    if (recording) {
        Button(onClick = onFinish) { Text(stringResource(R.string.solar_trial_finish_recording)) }
    } else {
        Button(enabled = startBlocker == null, onClick = onStart) {
            Text(stringResource(R.string.solar_trial_record_ser))
        }
        if (startBlocker != null) Text(stringResource(startBlocker), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
    }
    Text(stringResource(instruction), style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    movement(recording)
}

@Composable
internal fun SolarTrialActions(
    manualBlocker: Int?, timedBlocker: Int?, failure: String?,
    timedExpanded: Boolean, onToggleTimed: () -> Unit,
    onTrial: (MountDirection) -> Unit, onPrepareManual: () -> Unit,
    timedSetup: @Composable () -> Unit = {}
) {
    if (failure != null) {
        Text(failure, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error)
    }
    Button(onClick = onPrepareManual, enabled = manualBlocker == null) {
        Text(stringResource(R.string.solar_trial_prepare))
    }
    if (manualBlocker != null) Text(stringResource(manualBlocker), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
    val expandedLabel = stringResource(if (timedExpanded) R.string.solar_trial_options_expanded
        else R.string.solar_trial_options_collapsed)
    TextButton(onClick = onToggleTimed, modifier = Modifier
        .testTag("solar-timed-trial-options").semantics { stateDescription = expandedLabel }) {
        Text(stringResource(R.string.solar_trial_timed_options))
        Icon(if (timedExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null)
    }
    if (timedExpanded) {
        Text(stringResource(R.string.solar_trial_timed_hint), style = MaterialTheme.typography.bodySmall)
        timedSetup()
        if (timedBlocker != null && timedBlocker != manualBlocker) {
            Text(stringResource(timedBlocker), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = timedBlocker == null, onClick = { onTrial(MountDirection.WEST) }) {
                Text(stringResource(R.string.solar_hardware_west))
            }
            TextButton(enabled = timedBlocker == null, onClick = { onTrial(MountDirection.EAST) }) {
                Text(stringResource(R.string.solar_hardware_east))
            }
        }
    }
}

@Composable
private fun SolarPreviewButton(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

private fun solarPhaseLabel(phase: SolarScanPhase): Int = when (phase) {
    SolarScanPhase.IDLE -> R.string.solar_scan_phase_idle
    SolarScanPhase.PREFLIGHT -> R.string.solar_scan_phase_preflight
    SolarScanPhase.ANALYZING -> R.string.solar_scan_phase_analyzing
    SolarScanPhase.MOVING_TO_START -> R.string.solar_scan_phase_moving
    SolarScanPhase.RECORDING -> R.string.solar_scan_phase_recording
    SolarScanPhase.SETTLING -> R.string.solar_scan_phase_settling
    SolarScanPhase.RECONSTRUCTING -> R.string.solar_scan_phase_reconstructing
    SolarScanPhase.COMMITTING -> R.string.solar_scan_phase_committing
    SolarScanPhase.COMPLETED -> R.string.solar_scan_phase_completed
    SolarScanPhase.STOPPING -> R.string.solar_scan_phase_stopping
    SolarScanPhase.CANCELLED -> R.string.solar_scan_phase_cancelled
    SolarScanPhase.FAILED -> R.string.solar_scan_phase_failed
}

@Composable
private fun TaskStatusCard(state: SolarScanUiState, hardware: Boolean = false) {
    if (state.phase == SolarScanPhase.IDLE) return
    Card {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.busy) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(solarPhaseLabel(state.phase)),
                    style = MaterialTheme.typography.titleSmall
                )
                if (state.totalLegs > 0 && state.currentLeg > 0) {
                    Text(
                        stringResource(
                            R.string.solar_scan_leg_progress,
                            state.currentLeg.coerceAtLeast(1),
                            state.totalLegs,
                            state.completedLegs
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                state.currentDirection?.let { direction ->
                    Text(
                        stringResource(
                            when {
                                hardware && direction.flipVertical -> R.string.solar_hardware_east
                                hardware -> R.string.solar_hardware_west
                                direction.flipVertical -> R.string.solar_scan_direction_b_to_a
                                else -> R.string.solar_scan_direction_a_to_b
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
internal fun SolarResultProducts(leg: SolarScanLegRecord, onOpenResult: (File) -> Unit) {
    val result = leg.reconstruction ?: return
    val products = SolarOutputProduct.entries.mapNotNull { product ->
        val file = result.pathFor(product)?.let(::File)?.takeIf(File::isFile)
        file?.let { product to it }
    }
    products.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            row.forEach { (product, file) ->
                TextButton(onClick = { onOpenResult(file) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(solarProductLabel(product)))
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ReconstructionTab(
    state: SolarScanUiState,
    viewModel: SolarScanViewModel,
    onOpenResult: (File) -> Unit,
    busySource: File?
) {
    val selectedBusy = isSolarSourceBusy(state.selectedFile, busySource)
    val canAnalyze = !state.busy && !selectedBusy && state.selectedFile != null
    var panel by rememberSaveable { mutableStateOf<ReconstructionPanel?>(null) }
    val files = remember(state.files, busySource) {
        state.files.filterNot { it.file.absoluteFile == busySource?.absoluteFile }
    }
    val status = when {
        selectedBusy -> stringResource(R.string.solar_scan_source_busy)
        state.busy -> stringResource(solarPhaseLabel(state.phase))
        state.message != null -> state.message
        state.selectedFile == null -> stringResource(R.string.solar_spectrum_placeholder)
        state.preview == null -> stringResource(R.string.solar_spectrum_unavailable)
        !state.reconstructionSettings.hasRequiredDispersion -> stringResource(R.string.solar_reconstruct_doppler_hint)
        else -> null
    }
    val formScroll = rememberScrollState()
    val controls: @Composable (Modifier, Boolean) -> Unit = { modifier, showPreview ->
        Column(modifier) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(formScroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.selectedFile?.name ?: stringResource(R.string.solar_scan_source),
                        modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(enabled = !state.busy, onClick = { panel = ReconstructionPanel.SOURCE }) {
                        Text(stringResource(R.string.solar_choose_ser))
                    }
                }
                if (showPreview) SpectrumPreview(state, enabled = canAnalyze, onSelect = viewModel::analyzeSelected)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.solar_reconstruct_pick_line),
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = canAnalyze, onClick = { viewModel.analyzeSelected() }) {
                        Text(stringResource(R.string.solar_reconstruct_reset_line))
                    }
                }
                SolarNumberField(stringResource(R.string.solar_scan_offset),
                    state.reconstructionSettings.lineShiftPixels, Modifier.fillMaxWidth(), canAnalyze) { value ->
                    viewModel.updateReconstruction { it.copy(lineShiftPixels = value) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !state.busy, onClick = { panel = ReconstructionPanel.OPTIONS }) {
                        Text(stringResource(R.string.solar_reconstruction_options))
                    }
                    TextButton(enabled = state.lastReconstruction != null, onClick = { panel = ReconstructionPanel.RESULT }) {
                        Text(stringResource(R.string.solar_scan_open_result))
                    }
                }
                Text(stringResource(R.string.solar_scan_manual_keeps_source),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    LinearProgressIndicator(
                        progress = if (state.busy) state.progress.coerceIn(0f, 1f) else 0f,
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = if (state.busy) MaterialTheme.colorScheme.primary else Color.Transparent,
                        trackColor = Color.Transparent
                    )
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(status.orEmpty(), modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = status != null || state.analysis != null,
                            onClick = { panel = ReconstructionPanel.STATUS }) {
                            Text(stringResource(R.string.solar_reconstruction_status))
                        }
                    }
                    Button(
                        onClick = { if (state.busy) viewModel.cancel() else viewModel.reconstructSelected() },
                        enabled = state.busy || canAnalyze && state.preview != null &&
                            state.reconstructionSettings.hasRequiredDispersion,
                        modifier = Modifier.fillMaxWidth().testTag("solar-reconstruct-action")
                    ) {
                        Icon(if (state.busy) Icons.Default.Stop else Icons.Default.Image, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (state.busy) R.string.solar_scan_stop else R.string.solar_scan_reconstruct_action))
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 440.dp && maxHeight < 320.dp) {
            Row(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpectrumPreview(state, enabled = canAnalyze,
                    modifier = Modifier.weight(1f).fillMaxHeight(), onSelect = viewModel::analyzeSelected)
                controls(Modifier.weight(1f).fillMaxHeight(), false)
            }
        } else {
            controls(Modifier.fillMaxSize(), true)
        }
    }

    when (panel) {
        ReconstructionPanel.SOURCE -> SolarSourceDialog(files, state.selectedFile, onDismiss = { panel = null }) { file ->
            viewModel.selectSource(file)
            panel = null
        }
        ReconstructionPanel.OPTIONS -> Dialog(
            onDismissRequest = { panel = null }, properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(.94f).height(560.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.solar_reconstruction_options), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { panel = null }) { Text(stringResource(R.string.close)) }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        ReconstructionSettingsCard(state, viewModel)
                    }
                }
            }
        }
        ReconstructionPanel.RESULT -> state.lastReconstruction?.let { result ->
            SolarResultsDialog(listOf(result), { panel = null }) { file ->
                panel = null
                onOpenResult(file)
            }
        }
        ReconstructionPanel.STATUS -> AlertDialog(
            onDismissRequest = { panel = null },
            title = { Text(stringResource(R.string.solar_reconstruction_status)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    status?.let { Text(it) }
                    state.analysis?.let { analysis ->
                        Text("${stringResource(R.string.solar_scan_confidence)} · ${"%.1f".format(analysis.confidence * 100)}%")
                        Text("${stringResource(R.string.solar_scan_line_depth)} · ${"%.1f".format(analysis.lineDepth * 100)}%")
                        Text("${stringResource(R.string.solar_scan_valid_columns)} · ${analysis.validColumns}")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { panel = null }) { Text(stringResource(R.string.close)) } }
        )
        null -> Unit
    }
}

private enum class ReconstructionPanel { SOURCE, OPTIONS, RESULT, STATUS }

@Composable
private fun SolarSourceDialog(
    files: List<VideoFileInfo>,
    selected: File?,
    onDismiss: () -> Unit,
    onSelect: (File) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.solar_choose_ser)) },
        text = {
            if (files.isEmpty()) Text(stringResource(R.string.solar_scan_no_sources))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(files, key = { it.file.absolutePath }) { info ->
                    val active = selected?.absoluteFile == info.file.absoluteFile
                    Surface(
                        color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(info.file) }
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(info.name, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(ImageUtils.formatFileSize(info.size), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
internal fun SpectrumPreview(
    state: SolarScanUiState,
    enabled: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth().height(174.dp),
    onSelect: (SolarLineSeed) -> Unit
) {
    val bitmap = state.preview
    val width = state.sourceWidth.takeIf { it > 0 } ?: bitmap?.width ?: 1
    val height = state.sourceHeight.takeIf { it > 0 } ?: bitmap?.height ?: 1
    val source = state.selectedFile?.absolutePath
    var zoom by rememberSaveable(source, width, height) { mutableStateOf(1f) }
    var panX by rememberSaveable(source, width, height) { mutableStateOf(0f) }
    var panY by rememberSaveable(source, width, height) { mutableStateOf(0f) }
    val select by rememberUpdatedState(onSelect)

    Box(modifier.clipToBounds().background(Color.Black)
        .testTag("solar-spectrum-preview").semantics { stateDescription = "${(zoom * 100).roundToInt()}%" }) {
        if (bitmap == null) {
            Text(stringResource(when {
                state.busy -> solarPhaseLabel(state.phase)
                state.selectedFile != null -> R.string.solar_spectrum_unavailable
                else -> R.string.solar_spectrum_placeholder
            }), Modifier.align(Alignment.Center).padding(horizontal = 12.dp), color = Color.White)
        } else {
            Box(Modifier.fillMaxSize()
                .pointerInput(enabled, source, width, height) {
                    if (enabled) detectTapGestures { point ->
                        spectrumSourceAt(point, size, zoom, Offset(panX, panY), width, height)?.let(select)
                    }
                }
                .pointerInput(source, width, height) {
                    detectTransformGestures { centroid, drag, magnification, _ ->
                        val nextZoom = (zoom * magnification).coerceIn(1f, 10f)
                        val anchor = centroid - Offset(size.width / 2f, size.height / 2f)
                        val nextPan = anchor + (Offset(panX, panY) - anchor) * (nextZoom / zoom) + drag
                        val maxX = size.width * (nextZoom - 1f) / 2f
                        val maxY = size.height * (nextZoom - 1f) / 2f
                        zoom = nextZoom
                        panX = nextPan.x.coerceIn(-maxX, maxX)
                        panY = nextPan.y.coerceIn(-maxY, maxY)
                    }
                }
            ) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = panX
                    translationY = panY
                }) {
                    Image(bitmap.asImageBitmap(), stringResource(R.string.solar_reconstruct_spectrum),
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    val primary = MaterialTheme.colorScheme.primary
                    val secondary = MaterialTheme.colorScheme.tertiary
                    state.analysis?.let { analysis ->
                        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                            fun tracePath(offset: Double): Path = Path().apply {
                                for (x in 0 until analysis.trace.width) {
                                    val px = (x + 0.5f) / width * size.width
                                    val py = ((analysis.trace.rowAt(x) + offset + 0.5) / height * size.height).toFloat()
                                    if (x == 0) moveTo(px, py) else lineTo(px, py)
                                }
                            }
                            drawPath(tracePath(0.0), primary, style = Stroke(width = 2.5f / zoom))
                            val offset = state.reconstructionSettings.lineShiftPixels
                            if (offset != 0.0) drawPath(tracePath(offset), secondary, style = Stroke(width = 2.5f / zoom))
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            SolarPreviewButton(R.string.fit_to_view, Icons.Default.FitScreen, enabled = bitmap != null) {
                zoom = 1f
                panX = 0f
                panY = 0f
            }
        }
    }
}

internal fun spectrumSourceAt(
    point: Offset, viewport: IntSize, zoom: Float, pan: Offset, width: Int, height: Int
): SolarLineSeed? {
    if (viewport.width <= 0 || viewport.height <= 0) return null
    val center = Offset(viewport.width / 2f, viewport.height / 2f)
    val local = (point - center - pan) / zoom + center
    if (local.x < 0f || local.x >= viewport.width || local.y < 0f || local.y >= viewport.height) return null
    return SolarLineSeed((local.x * width / viewport.width).toInt(), (local.y * height / viewport.height).toInt())
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ReconstructionSettingsCard(
    state: SolarScanUiState,
    viewModel: SolarScanViewModel
) {
    val settings = state.reconstructionSettings
    val enabled = !state.busy
    var advanced by rememberSaveable { mutableStateOf(false) }
    var calibration by rememberSaveable { mutableStateOf(false) }
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SolarWavelengthSelector(settings.wavelengthAngstrom, enabled) { wavelength ->
                viewModel.updateReconstruction { it.copy(wavelengthAngstrom = wavelength) }
            }
            Text(stringResource(R.string.solar_scan_products), style = MaterialTheme.typography.titleMedium)
            SolarOutputProduct.entries.filter { it != SolarOutputProduct.SAMPLED_FITS }.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { product ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = product in settings.products, onCheckedChange = { checked ->
                                val next = if (checked) settings.products + product else settings.products - product
                                if (next.isNotEmpty()) viewModel.updateReconstruction { it.copy(products = next) }
                            }, enabled = enabled)
                            Text(stringResource(solarProductLabel(product)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (settings.products.any { it.usesClahe }) {
                SolarNumberField(
                    stringResource(R.string.solar_reconstruct_clahe_strength),
                    settings.claheStrength.toDouble(), Modifier.fillMaxWidth(), enabled
                ) { value ->
                    if (value in 0.0..100.0) viewModel.updateReconstruction {
                        it.copy(claheStrength = value.roundToInt())
                    }
                }
                Text(
                    stringResource(R.string.solar_reconstruct_clahe_hint),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (settings.products.any { it != SolarOutputProduct.LINEAR_FITS && it != SolarOutputProduct.LINEAR_PNG }) {
                var toneMenu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.solar_reconstruct_tone))
                    Box {
                        TextButton(enabled = enabled, onClick = { toneMenu = true }) {
                            Text(stringResource(solarToneLabel(settings.displayTone)))
                        }
                        DropdownMenu(expanded = toneMenu, onDismissRequest = { toneMenu = false }) {
                            SolarDisplayTone.entries.forEach { tone ->
                                DropdownMenuItem(text = { Text(stringResource(solarToneLabel(tone))) }, onClick = {
                                    toneMenu = false
                                    viewModel.updateReconstruction { it.copy(displayTone = tone) }
                                })
                            }
                        }
                    }
                }
            }
            val doppler = SolarOutputProduct.DOPPLER_PNG in settings.products
            TextButton(onClick = { calibration = !calibration }, enabled = !doppler) {
                Text(stringResource(R.string.solar_reconstruct_calibration))
                Text(if (calibration || doppler) " −" else " +")
            }
            if (calibration || doppler) {
                SolarNumberField(stringResource(R.string.solar_reconstruct_dispersion),
                    settings.dispersionAngstromPerPixel, Modifier.fillMaxWidth(), enabled) { value ->
                    viewModel.updateReconstruction { it.copy(dispersionAngstromPerPixel = value) }
                }
                if (doppler) {
                    SolarNumberField(stringResource(R.string.solar_reconstruct_wing_offset),
                        settings.wingOffsetPixels, Modifier.fillMaxWidth(), enabled) { value ->
                        if (value >= 0.5) viewModel.updateReconstruction { it.copy(wingOffsetPixels = value) }
                    }
                    Text(stringResource(R.string.solar_reconstruct_doppler_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = { advanced = !advanced }) {
                Text(stringResource(R.string.solar_scan_correction))
                Text(if (advanced) " −" else " +")
            }
            if (advanced) {
                SolarNumberField(stringResource(R.string.solar_scan_stretch), settings.frameStride.toDouble(),
                    Modifier.fillMaxWidth(), enabled) { value ->
                    if (value in 1.0..64.0 && value % 1.0 == 0.0) {
                        viewModel.updateReconstruction { it.copy(frameStride = value.toInt()) }
                    }
                }
                SolarNumberField(stringResource(R.string.solar_reconstruct_crop_factor), settings.cropFactor ?: 0.0,
                    Modifier.fillMaxWidth(), enabled) { value ->
                    if (value == 0.0 || value in 1.0..2.0) {
                        viewModel.updateReconstruction { it.copy(cropFactor = value.takeIf { it > 0 }) }
                    }
                }
                SolarNumberField(
                    stringResource(R.string.solar_reconstruct_rotation), settings.rotationDegrees.toDouble(),
                    Modifier.fillMaxWidth(), enabled
                ) { value ->
                    if (value in 0.0..270.0 && value % 90.0 == 0.0) {
                        viewModel.updateReconstruction { it.copy(rotationDegrees = value.toInt()) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = settings.correctDisk, enabled = enabled, onCheckedChange = { checked ->
                        viewModel.updateReconstruction { it.copy(correctDisk = checked) }
                    })
                    Text(stringResource(R.string.solar_reconstruct_correct_disk))
                }
                if (SolarOutputProduct.NEGATIVE_PNG in settings.products) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = settings.invertProminences, enabled = enabled, onCheckedChange = { checked ->
                            viewModel.updateReconstruction { it.copy(invertProminences = checked) }
                        })
                        Text(stringResource(R.string.solar_reconstruct_invert_prominences))
                    }
                    SolarNumberField(stringResource(R.string.solar_reconstruct_prominence_strength),
                        settings.prominenceStrength.toDouble(), enabled = enabled) { strength ->
                        if (strength in 1.0..100.0) viewModel.updateReconstruction {
                            it.copy(prominenceStrength = strength.toInt())
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.scanCorrection.bandingAxis == SolarBandingAxis.OFF,
                        onClick = {
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(
                                        bandingAxis = SolarBandingAxis.OFF,
                                        bandingWidthPixels = null
                                    )
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.solar_scan_banding_off)) },
                        enabled = enabled
                    )
                    FilterChip(
                        selected = settings.scanCorrection.bandingAxis == SolarBandingAxis.AUTO,
                        onClick = {
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(
                                        bandingAxis = SolarBandingAxis.AUTO
                                    )
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.solar_scan_banding_auto)) },
                        enabled = enabled
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.scanCorrection.bandingAxis == SolarBandingAxis.VERTICAL,
                        onClick = {
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(
                                        bandingAxis = SolarBandingAxis.VERTICAL
                                    )
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.solar_scan_banding_vertical)) },
                        enabled = enabled
                    )
                    FilterChip(
                        selected = settings.scanCorrection.bandingAxis == SolarBandingAxis.HORIZONTAL,
                        onClick = {
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(
                                        bandingAxis = SolarBandingAxis.HORIZONTAL
                                    )
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.solar_scan_banding_horizontal)) },
                        enabled = enabled
                    )
                }
                if (settings.scanCorrection.bandingAxis != SolarBandingAxis.OFF) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = settings.scanCorrection.bandingWidthPixels != null,
                            onCheckedChange = { custom ->
                                viewModel.updateReconstruction {
                                    it.copy(
                                        scanCorrection = it.scanCorrection.copy(
                                            bandingWidthPixels = if (custom) 15 else null
                                        )
                                    )
                                }
                            },
                            enabled = enabled
                        )
                        Text(stringResource(R.string.solar_scan_banding_width_custom))
                    }
                    settings.scanCorrection.bandingWidthPixels?.let { width ->
                        SolarNumberField(
                            stringResource(R.string.solar_scan_banding_width),
                            width.toDouble(),
                            Modifier.fillMaxWidth(),
                            enabled = enabled
                        ) { value ->
                            val pixels = value.roundToInt()
                            if (pixels in 7..51 && pixels % 2 == 1) {
                                viewModel.updateReconstruction {
                                    it.copy(
                                        scanCorrection = it.scanCorrection.copy(
                                            bandingWidthPixels = pixels
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.scanCorrection.alignScanRows,
                        onCheckedChange = { checked ->
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(alignScanRows = checked)
                                )
                            }
                        },
                        enabled = enabled
                    )
                    Text(stringResource(R.string.solar_scan_align_rows))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.scanCorrection.correctPeriodicOscillation,
                        onCheckedChange = { checked ->
                            viewModel.updateReconstruction {
                                it.copy(
                                    scanCorrection = it.scanCorrection.copy(
                                        correctPeriodicOscillation = checked
                                    )
                                )
                            }
                        },
                        enabled = enabled
                    )
                    Text(stringResource(R.string.solar_scan_periodic_oscillation))
                }
                Text(
                    stringResource(R.string.solar_scan_flat_correction),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.flat.synthetic,
                        onCheckedChange = { checked ->
                            viewModel.updateReconstruction {
                                it.copy(
                                    flat = it.flat.copy(
                                        synthetic = checked,
                                        physicalSourcePath = if (checked) null else it.flat.physicalSourcePath
                                    )
                                )
                            }
                        },
                        enabled = enabled
                    )
                    Text(stringResource(R.string.solar_scan_synthetic_flat))
                }
                if (settings.flat.synthetic) {
                    SolarNumberField(
                        stringResource(R.string.solar_scan_synthetic_strength),
                        settings.flat.syntheticStrength.toDouble(),
                        Modifier.fillMaxWidth(),
                        enabled = enabled
                    ) { value ->
                        val strength = value.roundToInt()
                        if (strength in 1..100) {
                            viewModel.updateReconstruction {
                                it.copy(flat = it.flat.copy(syntheticStrength = strength))
                            }
                        }
                    }
                }
                PhysicalFlatPicker(
                    state = state,
                    settings = settings,
                    enabled = enabled,
                    viewModel = viewModel
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.flipHorizontal,
                        onCheckedChange = { value -> viewModel.updateReconstruction {
                            it.copy(flipHorizontal = value)
                        } },
                        enabled = enabled
                    )
                    Text(stringResource(R.string.solar_scan_flip_horizontal))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.flipVertical,
                        onCheckedChange = { value -> viewModel.updateReconstruction {
                            it.copy(flipVertical = value)
                        } },
                        enabled = enabled
                    )
                    Text(stringResource(R.string.solar_scan_flip_vertical))
                }
            }
        }
    }
}

@Composable
private fun PhysicalFlatPicker(
    state: SolarScanUiState,
    settings: SolarReconstructionSettings,
    enabled: Boolean,
    viewModel: SolarScanViewModel
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedPath = settings.flat.physicalSourcePath
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.solar_scan_physical_flat))
            Text(
                selectedPath?.let { File(it).name } ?: stringResource(R.string.solar_scan_flat_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Box {
            TextButton(
                onClick = { expanded = true },
                enabled = enabled
            ) {
                Text(stringResource(R.string.solar_scan_choose_flat))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.solar_scan_flat_none)) },
                    onClick = {
                        expanded = false
                        viewModel.updateReconstruction {
                            it.copy(flat = it.flat.copy(physicalSourcePath = null))
                        }
                    }
                )
                state.files.forEach { info ->
                    DropdownMenuItem(
                        text = { Text(info.name) },
                        onClick = {
                            expanded = false
                            viewModel.updateReconstruction {
                                it.copy(
                                    flat = it.flat.copy(
                                        synthetic = false,
                                        physicalSourcePath = info.file.absolutePath
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

// Reference wavelengths in Å, as listed in MJSol'Ex wavelength calibration.
private val solarWavelengthPresets = listOf(
    "Hα" to 6562.81,
    "Ca II K" to 3933.66,
    "Ca II H" to 3968.47,
    "Hβ" to 4861.34,
    "He I D3" to 5875.62
)

@Composable
private fun SolarWavelengthSelector(wavelength: Double, enabled: Boolean, onWavelengthChange: (Double) -> Unit) {
    val preset = solarWavelengthPresets.find { it.second == wavelength }
    var editingCustom by remember { mutableStateOf(false) }
    val custom = editingCustom || (wavelength > 0.0 && preset == null)
    var expanded by remember { mutableStateOf(false) }
    val selection = when {
        custom -> stringResource(R.string.solar_wavelength_custom)
        preset != null -> stringResource(R.string.solar_wavelength_preset, preset.first, preset.second)
        else -> stringResource(R.string.solar_wavelength_unknown)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.solar_wavelength_reference), Modifier.weight(1f))
        Box {
            TextButton(enabled = enabled, onClick = { expanded = true }) {
                Text(selection)
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
                solarWavelengthPresets.forEach { (line, value) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.solar_wavelength_preset, line, value)) },
                        onClick = {
                            expanded = false
                            editingCustom = false
                            onWavelengthChange(value)
                        }
                    )
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.solar_wavelength_custom)) }, onClick = {
                    expanded = false
                    editingCustom = true
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.solar_wavelength_unknown)) }, onClick = {
                    expanded = false
                    editingCustom = false
                    onWavelengthChange(0.0)
                })
            }
        }
    }
    if (custom) {
        SolarNumberField(
            stringResource(R.string.solar_reconstruct_wavelength), wavelength, Modifier.fillMaxWidth(), enabled
        ) { value ->
            if (value >= 0.0) onWavelengthChange(value)
        }
    }
    Text(stringResource(R.string.solar_wavelength_hint), style = MaterialTheme.typography.bodySmall)
}

private fun solarProductLabel(product: SolarOutputProduct): Int = when (product) {
    SolarOutputProduct.DISPLAY_PNG -> R.string.solar_scan_display_png
    SolarOutputProduct.LINEAR_PNG -> R.string.solar_scan_linear_png
    SolarOutputProduct.LINEAR_FITS -> R.string.solar_scan_linear_fits
    SolarOutputProduct.ENHANCED_PNG -> R.string.solar_product_enhanced
    SolarOutputProduct.NEGATIVE_PNG -> R.string.solar_product_negative
    SolarOutputProduct.ECLIPSE_PNG -> R.string.solar_product_eclipse
    SolarOutputProduct.HYDROGEN_PNG -> R.string.solar_product_hydrogen
    SolarOutputProduct.CALCIUM_PNG -> R.string.solar_product_calcium
    SolarOutputProduct.HELIUM_PNG -> R.string.solar_product_helium
    SolarOutputProduct.DOPPLER_PNG -> R.string.solar_product_doppler
    SolarOutputProduct.HYDROGEN_CLAHE_PNG -> R.string.solar_product_hydrogen_clahe
    SolarOutputProduct.CALCIUM_CLAHE_PNG -> R.string.solar_product_calcium_clahe
    SolarOutputProduct.HELIUM_CLAHE_PNG -> R.string.solar_product_helium_clahe
    SolarOutputProduct.SAMPLED_FITS -> R.string.solar_product_sampled_fits
}

private fun solarToneLabel(tone: SolarDisplayTone): Int = when (tone) {
    SolarDisplayTone.STANDARD -> R.string.solar_tone_standard
    SolarDisplayTone.DARKER -> R.string.solar_tone_darker
    SolarDisplayTone.BRIGHTER -> R.string.solar_tone_brighter
}

@Composable
private fun SolarNumberField(
    label: String,
    value: Double,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChange: (Double) -> Unit
) {
    var text by rememberSaveable(label) { mutableStateOf(formatNumber(value)) }
    LaunchedEffect(value) {
        val parsed = text.toDoubleOrNull()
        if (parsed == null || kotlin.math.abs(parsed - value) > 1e-9) text = formatNumber(value)
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(onValueChange)
        },
        singleLine = true,
        enabled = enabled,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

private fun formatNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString()
    else "%.4f".format(value).trimEnd('0').trimEnd('.')

internal fun formatInstant(value: String): String = runCatching {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(value))
}.getOrDefault(value)
