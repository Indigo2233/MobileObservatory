package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.MountMotionType
import com.indigo.mobileobservatory.mount.MountSlewRate
import com.indigo.mobileobservatory.mount.MountTrackingRate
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
import com.indigo.mobileobservatory.ui.components.LivePreview
import com.indigo.mobileobservatory.ui.components.CaptureMountPad
import com.indigo.mobileobservatory.util.ImageUtils
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class SolarTab {
    HARDWARE,
    RECONSTRUCT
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
    val tab = when {
        state.hardwareActive || state.manualTrialPreparing -> SolarTab.HARDWARE
        selectedTab != null -> selectedTab
        state.selectedFile != null -> SolarTab.RECONSTRUCT
        else -> SolarTab.HARDWARE
    }
    DisposableEffect(viewModel) { onDispose { viewModel.cancelHardware() } }
    val foreground = rememberPageForeground()
    BackHandler(enabled = foreground && state.manualTrialPreparing, onBack = viewModel::leaveManualTrialPreparation)
    val hostBack = if (state.manualTrialPreparing) viewModel::leaveManualTrialPreparation else onBack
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
                Tab(
                    selected = tab == SolarTab.HARDWARE,
                    onClick = { onTabSelected(SolarTab.HARDWARE) },
                    text = { Text(stringResource(R.string.solar_hardware_tab)) }
                )
                Tab(
                    selected = tab == SolarTab.RECONSTRUCT,
                    enabled = !state.hardwareActive && !state.manualTrialPreparing,
                    onClick = { onTabSelected(SolarTab.RECONSTRUCT) },
                    text = { Text(stringResource(R.string.solar_scan_reconstruct)) }
                )
            }
            if (state.busy) {
                LinearProgressIndicator(
                    progress = state.progress.coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            when (tab) {
                SolarTab.HARDWARE -> HardwareScanTab(state, viewModel, camera, onOpenResult) { file ->
                    viewModel.selectSource(file)
                    onTabSelected(SolarTab.RECONSTRUCT)
                }
                SolarTab.RECONSTRUCT -> ReconstructionTab(
                    state,
                    viewModel,
                    onOpenResult,
                    busySource
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HardwareScanTab(
    state: SolarScanUiState,
    viewModel: SolarScanViewModel,
    camera: CameraViewModel,
    onOpenResult: (File) -> Unit,
    onReconstruct: (File) -> Unit
) {
    val preview by camera.previewBitmap.collectAsStateWithLifecycle()
    val roi by camera.roi.collectAsStateWithLifecycle()
    val rate by camera.mountSlewRate.collectAsStateWithLifecycle()
    val motion by camera.mountMotionState.collectAsStateWithLifecycle()
    val mountBusy by camera.mountBusy.collectAsStateWithLifecycle()
    val trackingRate by camera.mountTrackingRate.collectAsStateWithLifecycle()
    val cameraConnection by camera.connectionState.collectAsStateWithLifecycle()
    val mountConnection by camera.mountConnectionState.collectAsStateWithLifecycle()
    val mountCapabilities by camera.mountPointingCapabilities.collectAsStateWithLifecycle()
    val mountRevision by camera.mountModelRevision.collectAsStateWithLifecycle()
    val paused by camera.previewPaused.collectAsStateWithLifecycle()
    val recording by camera.isRecording.collectAsStateWithLifecycle()
    val finalizing by camera.recordingFinalizing.collectAsStateWithLifecycle()
    val trials by viewModel.trials.collectAsStateWithLifecycle()
    var timedExpanded by rememberSaveable { mutableStateOf(false) }
    val mountAvailable = mountConnection is MountConnectionState.Connected && mountCapabilities.manualMove && camera.canSolarSweep
    val solarTracking = trackingRate == MountTrackingRate.SOLAR
    val cameraBlocker = when {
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
        mountBusy || motion.isActive -> R.string.mount_busy
        else -> null
    }
    val canSetRate = mountAvailable && !state.busy && !mountBusy && !motion.isActive
    val mountSetup: @Composable () -> Unit = {
        SolarTrialMountSetup(mountAvailable, trackingRate, canSetRate, rate,
            onSolarTracking = { camera.setMountTrackingRate(MountTrackingRate.SOLAR) },
            onRateChange = camera::setMountSlewRate)
    }
    val positionMount: @Composable (Boolean, Boolean) -> Unit = { manual, raOnly ->
        if (mountSetupBlocker == null) key(mountRevision.connection) {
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
                onRateChange = null, raOnly = raOnly)
            if (state.manualTrialRecording && !padEnabled) Text(stringResource(if (motion.isStopping)
                R.string.solar_scan_phase_stopping else R.string.mount_busy), style = MaterialTheme.typography.bodySmall)
        }
    }
    val manualControlsVisible = state.manualTrialPreparing || state.manualTrialRecording
    val manualRecordBlocker = manualBlocker ?: when {
        motion.isStopping -> R.string.solar_scan_phase_stopping
        mountBusy || motion.isActive -> R.string.solar_trial_wait_for_stop
        else -> null
    }
    val failed = state.phase == SolarScanPhase.FAILED && !state.hardwareActive
    val paired = trials.size == 2 && trials[0].motion.pairsWith(trials[1].motion)
    var countText by rememberSaveable { mutableStateOf("2") }
    val count = countText.toIntOrNull()?.takeIf { it in SOLAR_REPEAT_SWEEP_COUNTS }
    val canRepeat = timedBlocker == null && paired && count != null && state.reconstructionSettings.hasRequiredDispersion
    var confirm by rememberSaveable { mutableStateOf(false) }
    val setupScroll = rememberScrollState()
    val activeScroll = rememberScrollState()
    val inTrial = state.hardwareActive || state.manualTrialPreparing
    LaunchedEffect(inTrial) {
        if (!inTrial) activeScroll.scrollTo(0)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(if (inTrial) activeScroll else setupScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (state.hardwareActive && !state.manualTrialRecording) {
            TaskStatusCard(state, hardware = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::cancel) { Text(stringResource(R.string.solar_scan_stop)) }
                if (state.trialMoving) {
                    Button(onClick = viewModel::finishTrial) { Text(stringResource(R.string.solar_hardware_finish)) }
                }
            }
        }
        if (manualControlsVisible) {
            SolarManualTrialControls(
                recording = state.manualTrialRecording,
                canUseArrows = mountSetupBlocker == null,
                startBlocker = manualRecordBlocker,
                onStart = { viewModel.startManualTrialRecording(camera) },
                onFinish = viewModel::finishManualTrial
            ) { raOnly ->
                positionMount(true, raOnly)
                if (mountSetupBlocker != null && mountAvailable) {
                    Text(stringResource(mountSetupBlocker), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (preview != null) {
            LivePreview(
                bitmap = preview,
                proposedRoi = roi,
                sourceRoi = roi,
                modifier = Modifier.fillMaxWidth().height(190.dp),
                preferFullWidth = true
            )
        }
        if (state.manualTrialPreparing) {
            mountSetup()
        } else {
            if (!failed) state.message?.let { Text(it) }
            if (!state.manualTrialRecording) SolarSlitControls(state.slitMode, state.slitHistory, state.busy, state.hardwareActive,
                state.slitTracking, viewModel::setSlitMode)
            if (!state.hardwareActive) {
                Text(stringResource(R.string.solar_hardware_instructions), style = MaterialTheme.typography.bodySmall)
                SolarTrialActions(
                    manualBlocker = manualBlocker, timedBlocker = timedBlocker, failure = state.message.takeIf { failed },
                    timedExpanded = timedExpanded, onToggleTimed = { timedExpanded = !timedExpanded },
                    onTrial = { viewModel.startTrial(camera, it) }, onPrepareManual = viewModel::prepareManualTrial,
                    timedSetup = {
                        mountSetup()
                        if (!state.busy) positionMount(false, false)
                    }
                )
                state.lastManualTrialFile?.let { file ->
                    TextButton(onClick = { onReconstruct(file) }, enabled = !state.busy) {
                        Text(stringResource(R.string.solar_trial_reconstruct_recording))
                    }
                }
                if (timedExpanded) {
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
                    if (!paired) Text(stringResource(R.string.solar_hardware_pair_required))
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
                    Button(onClick = { confirm = true }, enabled = canRepeat) {
                        Text(stringResource(R.string.solar_hardware_auto))
                    }
                }
                RecentRuns(state.runs, onOpenResult)
            }
        }
    }
    if (confirm && count != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.solar_hardware_auto)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.solar_hardware_confirm, count))
                    if (state.slitMode == SolarSlitMode.AUTO) Text(stringResource(R.string.solar_slit_auto_hint))
                }
            },
            confirmButton = {
                TextButton(enabled = canRepeat, onClick = {
                    confirm = false
                    viewModel.startReciprocating(camera, count)
                }) { Text(stringResource(R.string.solar_hardware_start)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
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
    Text(stringResource(instruction), style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    movement(recording)
    if (recording) {
        Button(onClick = onFinish) { Text(stringResource(R.string.solar_trial_finish_recording)) }
    } else {
        Button(enabled = startBlocker == null, onClick = onStart) {
            Text(stringResource(R.string.solar_trial_record_ser))
        }
        if (startBlocker != null) Text(stringResource(startBlocker), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
    }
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
                    stringResource(
                        when (state.phase) {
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
                    ),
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
private fun RecentRuns(runs: List<SolarScanTaskRecord>, onOpenResult: (File) -> Unit) {
    Text(stringResource(R.string.solar_scan_recent_runs), style = MaterialTheme.typography.titleMedium)
    if (runs.isEmpty()) {
        Text(stringResource(R.string.solar_scan_no_runs), color = MaterialTheme.colorScheme.outline)
        return
    }
    runs.groupBy { it.batchId ?: it.id }.values.take(8).forEach { group ->
        val run = group.first()
        if (run.batchId != null) {
            RecentHardwareBatch(group, onOpenResult)
            return@forEach
        }
        Card {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(run.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(
                            R.string.solar_scan_run_summary,
                            run.legs.size,
                            run.legs.sumOf { it.recordingFrames }
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        formatInstant(run.completedAtUtc ?: run.createdAtUtc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    run.legs.mapNotNull { it.coverage }.firstOrNull()?.let { coverage ->
                        Text(
                            stringResource(
                                R.string.solar_scan_coverage_report,
                                coverage.startBlankArcsec,
                                coverage.endBlankArcsec,
                                coverage.stableCoverageFraction * 100.0
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (coverage.accelerationOverlapsDisk || coverage.decelerationOverlapsDisk) {
                            Text(
                                stringResource(R.string.solar_scan_coverage_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    run.warnings.forEach { warning ->
                        Text(
                            warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            run.legs.forEach { leg -> SolarResultProducts(leg, onOpenResult) }
        }
    }
}

@Composable
private fun SolarResultProducts(leg: SolarScanLegRecord, onOpenResult: (File) -> Unit) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentHardwareBatch(group: List<SolarScanTaskRecord>, onOpenResult: (File) -> Unit) {
    val latest = group.first()
    var showResults by rememberSaveable(latest.batchId) { mutableStateOf(false) }
    Card {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.solar_hardware_auto), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.solar_scan_run_summary, group.size,
                        group.sumOf { run -> run.legs.sumOf { it.recordingFrames } }),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(formatInstant(latest.completedAtUtc ?: latest.createdAtUtc),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            TextButton(onClick = { showResults = true }) {
                Text(stringResource(R.string.solar_scan_open_result))
            }
        }
    }
    if (showResults) {
        AlertDialog(
            onDismissRequest = { showResults = false },
            title = { Text(stringResource(R.string.solar_hardware_auto)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(group.sortedBy { it.legs.firstOrNull()?.number }, key = { it.id }) { run ->
                        Column {
                            Text(run.title, style = MaterialTheme.typography.titleSmall)
                            run.legs.forEach { leg ->
                                SolarSlitRunMode(leg.slitTracking, leg.slitReports.lastOrNull()?.status)
                                SolarSlitDiagnostics(leg.slitReports)
                                SolarResultProducts(leg) { file ->
                                    showResults = false
                                    onOpenResult(file)
                                }
                            }
                            run.warnings.forEach { warning ->
                                Text(
                                    warning,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showResults = false }) { Text(stringResource(R.string.close)) }
            }
        )
    }
}

@Composable
private fun ReconstructionTab(
    state: SolarScanUiState,
    viewModel: SolarScanViewModel,
    onOpenResult: (File) -> Unit,
    busySource: File?
) {
    val availableFiles = state.files.filterNot {
        it.file.absoluteFile == busySource?.absoluteFile
    }
    val selectedBusy = isSolarSourceBusy(state.selectedFile, busySource)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.solar_scan_source), style = MaterialTheme.typography.titleMedium)
                if (availableFiles.isEmpty()) {
                    Text(stringResource(R.string.solar_scan_no_sources))
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 210.dp)) {
                        items(availableFiles, key = { it.file.absolutePath }) { info ->
                            val selected = state.selectedFile?.absoluteFile == info.file.absoluteFile
                            Surface(
                                tonalElevation = if (selected) 4.dp else 0.dp,
                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().clickable(enabled = !state.busy) {
                                    viewModel.selectSource(info.file)
                                },
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(info.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${info.format} · ${ImageUtils.formatFileSize(info.size)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (state.preview != null) Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.solar_reconstruct_spectrum), style = MaterialTheme.typography.titleMedium)
                SpectrumPreview(state, enabled = !state.busy && !selectedBusy, onSelect = viewModel::analyzeSelected)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.solar_reconstruct_pick_line),
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !state.busy && !selectedBusy, onClick = { viewModel.analyzeSelected() }) {
                        Text(stringResource(R.string.solar_reconstruct_reset_line))
                    }
                }
                SolarNumberField(stringResource(R.string.solar_scan_offset),
                    state.reconstructionSettings.lineShiftPixels, Modifier.fillMaxWidth(), !state.busy) { value ->
                    viewModel.updateReconstruction { it.copy(lineShiftPixels = value) }
                }
            }
        }
        if (selectedBusy) {
            Text(
                stringResource(R.string.solar_scan_source_busy),
                color = MaterialTheme.colorScheme.error
            )
        }
        state.analysis?.let { analysis ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(stringResource(R.string.solar_scan_analysis), style = MaterialTheme.typography.titleMedium)
                    Text("${stringResource(R.string.solar_scan_confidence)}: ${"%.1f".format(analysis.confidence * 100)}%")
                    Text("${stringResource(R.string.solar_scan_line_depth)}: ${"%.1f".format(analysis.lineDepth * 100)}%")
                    Text("${stringResource(R.string.solar_scan_valid_columns)}: ${analysis.validColumns}")
                }
            }
        }
        ReconstructionSettingsCard(state, viewModel)
        state.message?.let { message ->
            Surface(
                color = if (state.phase == SolarScanPhase.FAILED ||
                    state.phase == SolarScanPhase.CANCELLED
                ) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(message, Modifier.fillMaxWidth().padding(12.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = viewModel::reconstructSelected,
                enabled = !state.busy && state.selectedFile != null && state.preview != null && !selectedBusy &&
                    state.reconstructionSettings.hasRequiredDispersion
            ) {
                Icon(Icons.Default.Image, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.solar_scan_reconstruct_action))
            }
            if (state.busy) {
                TextButton(onClick = viewModel::cancel) {
                    Icon(Icons.Default.Stop, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.solar_scan_stop))
                }
            }
        }
        Text(
            stringResource(R.string.solar_scan_manual_keeps_source),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
        state.lastReconstruction?.let { result ->
            Card {
                result.legs.forEach { leg -> SolarResultProducts(leg, onOpenResult) }
                result.warnings.forEach { warning ->
                    Text(warning, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun SpectrumPreview(state: SolarScanUiState, enabled: Boolean, onSelect: (SolarLineSeed) -> Unit) {
    val bitmap = state.preview ?: return
    val sourceHeight = state.sourceHeight.takeIf { it > 0 } ?: bitmap.height
    val sourceWidth = state.sourceWidth.takeIf { it > 0 } ?: bitmap.width
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height((maxWidth * (bitmap.height.toFloat() / bitmap.width)).coerceIn(88.dp, 220.dp))
                .clipToBounds()
                .background(Color.Black)
                .pointerInput(enabled, sourceWidth, sourceHeight, onSelect) {
                    if (enabled) detectTapGestures { position ->
                        val x = (position.x * sourceWidth / size.width).toInt().coerceIn(0, sourceWidth - 1)
                        val y = (position.y * sourceHeight / size.height).toInt().coerceIn(0, sourceHeight - 1)
                        onSelect(SolarLineSeed(x, y))
                    }
                }
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.solar_scan_source),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds
            )
            val primary = MaterialTheme.colorScheme.primary
            val secondary = MaterialTheme.colorScheme.tertiary
            state.analysis?.let { analysis ->
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                    val width = size.width
                    val height = size.height
                    fun tracePath(offset: Double): Path = Path().apply {
                        for (x in 0 until analysis.trace.width) {
                            val px = (x + 0.5f) / sourceWidth * width
                            val py = ((analysis.trace.rowAt(x) + offset + 0.5) / sourceHeight * height).toFloat()
                            if (x == 0) moveTo(px, py) else lineTo(px, py)
                        }
                    }
                    drawPath(tracePath(0.0), primary, style = Stroke(width = 2.5f))
                    val offset = state.reconstructionSettings.lineShiftPixels
                    if (offset != 0.0) drawPath(tracePath(offset), secondary, style = Stroke(width = 2.5f))
                }
            }
        }
    }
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
            SolarOutputProduct.entries.chunked(2).forEach { row ->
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
            if (!advanced) return@Column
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

private fun formatInstant(value: String): String = runCatching {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(value))
}.getOrDefault(value)
