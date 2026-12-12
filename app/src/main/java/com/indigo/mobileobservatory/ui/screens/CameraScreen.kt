package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.indigo.mobileobservatory.camera.AutoExposureMode
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.camera.DeviceEntry
import com.indigo.mobileobservatory.camera.FrameProcessor
import com.indigo.mobileobservatory.camera.FocusTarget
import com.indigo.mobileobservatory.camera.GainCapability
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.ui.components.*
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.mount.MountMotionState
import com.indigo.mobileobservatory.mount.MountMotionType
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequencePhase
import com.indigo.mobileobservatory.util.FileLogger
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CaptureWorkspaceScreen(
    viewModel: CameraViewModel,
    portrait: Boolean,
    onPlateSolve: () -> Unit,
    onFindWithScope: () -> Unit,
    onTargets: () -> Unit,
    onSequence: () -> Unit,
    onSolarScan: () -> Unit,
    onSolarReconstruction: () -> Unit,
    onCurrentFrameSolve: (File) -> Unit
) {
    val connectionState by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val simulated = connectionState is ConnectionState.Connected && viewModel.cameraManager.activeCamera is com.indigo.mobileobservatory.camera.SimulatedCamera
    var portraitDetails by rememberSaveable { mutableStateOf(false) }
    var controlSection by rememberSaveable { mutableStateOf(ControlPanelSection.CAPTURE) }
    var manualRoi by rememberSaveable { mutableStateOf(false) }
    val exposureMin by viewModel.exposureUiMinUs.collectAsStateWithPageLifecycle()
    val exposureMax by viewModel.exposureUiMaxUs.collectAsStateWithPageLifecycle()

    val exposureUs by viewModel.exposureUs.collectAsStateWithPageLifecycle()
    val gain by viewModel.gain.collectAsStateWithPageLifecycle()
    val gainCapability by viewModel.gainCapability.collectAsStateWithPageLifecycle()
    val gainWriteInProgress by viewModel.gainWriteInProgress.collectAsStateWithPageLifecycle()
    val usbBandwidth by viewModel.usbBandwidth.collectAsStateWithPageLifecycle()
    val usbBandwidthRange by viewModel.usbBandwidthRange.collectAsStateWithPageLifecycle()
    val pixelFormat by viewModel.pixelFormat.collectAsStateWithPageLifecycle()
    val interpretedFrameFormat by viewModel.liveStackPixelFormat.collectAsStateWithPageLifecycle()
    val supportedPixelFormats by viewModel.supportedPixelFormats.collectAsStateWithPageLifecycle()
    val supportsHostRoi by viewModel.supportsHostRoi.collectAsStateWithPageLifecycle()
    val roi by viewModel.roi.collectAsStateWithPageLifecycle()
    val roiApplying by viewModel.roiApplying.collectAsStateWithPageLifecycle()
    val roiSyncRevision by viewModel.roiSyncRevision.collectAsStateWithPageLifecycle()
    val binning by viewModel.binning.collectAsStateWithPageLifecycle()
    val binningUsesHardware by viewModel.binningUsesHardware.collectAsStateWithPageLifecycle()
    val binningUsesSdk by viewModel.binningUsesSdk.collectAsStateWithPageLifecycle()
    val binningUsesSoftware by viewModel.binningUsesSoftware.collectAsStateWithPageLifecycle()
    val imagingWidth by viewModel.imagingWidth.collectAsStateWithPageLifecycle()
    val imagingHeight by viewModel.imagingHeight.collectAsStateWithPageLifecycle()
    val autoStretch by viewModel.autoStretch.collectAsStateWithPageLifecycle()
    val flipH by viewModel.flipH.collectAsStateWithPageLifecycle()
    val flipV by viewModel.flipV.collectAsStateWithPageLifecycle()
    val rotation by viewModel.rotation.collectAsStateWithPageLifecycle()
    val longExposureEnabled by viewModel.longExposureEnabled.collectAsStateWithPageLifecycle()
    val longExposureProgress by viewModel.longExposureProgress.collectAsStateWithPageLifecycle()
    val exposureCountdown by viewModel.exposureCountdown.collectAsStateWithPageLifecycle()
    val exposureProgressFraction by viewModel.exposureProgressFraction.collectAsStateWithPageLifecycle()
    val autoExposureMode by viewModel.autoExposureMode.collectAsStateWithPageLifecycle()
    val awbMode by viewModel.awbMode.collectAsStateWithPageLifecycle()
    val fps by viewModel.fps.collectAsStateWithPageLifecycle()
    val histogram by viewModel.histogram.collectAsStateWithPageLifecycle()
    val isRecording by viewModel.isRecording.collectAsStateWithPageLifecycle()
    var planetDialog by rememberSaveable { mutableStateOf(false) }
    val captureForeground = rememberPageForeground()
    val hostActivity = LocalContext.current as? android.app.Activity
    DisposableEffect(captureForeground, viewModel) {
        onDispose {
            if (captureForeground) {
                viewModel.planetTracking.leaveCapture()
                if (hostActivity?.isChangingConfigurations != true) viewModel.closeFocusAssist()
            }
        }
    }
    val recordingFrameCount by viewModel.recordingFrameCount.collectAsStateWithPageLifecycle()
    val recordingDurationMs by viewModel.recordingDurationMs.collectAsStateWithPageLifecycle()
    val recordingBytes by viewModel.recordingBytes.collectAsStateWithPageLifecycle()
    val captureSelection by viewModel.captureSelection.collectAsStateWithPageLifecycle()
    val captureFormat by viewModel.captureFormat.collectAsStateWithPageLifecycle()
    val recordFormat by viewModel.recordFormat.collectAsStateWithPageLifecycle()
    val recordLimit by viewModel.recordLimit.collectAsStateWithPageLifecycle()
    val liveStackState by viewModel.stacking.live.state.collectAsStateWithPageLifecycle()
    val previewPaused by viewModel.previewPaused.collectAsStateWithPageLifecycle()
    val captureNotice by viewModel.captureNotice.collectAsStateWithPageLifecycle()
    val recordingFinalizing by viewModel.recordingFinalizing.collectAsStateWithPageLifecycle()
    val sequencePhase = if (SequenceFeature.ENABLED) viewModel.sequenceRuntime.state.collectAsStateWithPageLifecycle().value.phase else null
    val selectionEditable = viewModel.canEditCaptureSelection(isRecording || recordingFinalizing, liveStackState.phase,
        sequencePhase == SequencePhase.Running || sequencePhase == SequencePhase.Paused)
    val focusAssistEnabled by viewModel.focusAssistEnabled.collectAsStateWithPageLifecycle()
    val lp750Enabled by viewModel.lp750PreviewEnabled.collectAsStateWithPageLifecycle()
    val cameraCfa by viewModel.cameraCfa.collectAsStateWithPageLifecycle()
    val showCameraCfa by viewModel.showCameraCfaDialog.collectAsStateWithPageLifecycle()
    val cameraCfaApplying by viewModel.cameraCfaApplying.collectAsStateWithPageLifecycle()
    val cfaLiveState by viewModel.stacking.live.state.collectAsStateWithPageLifecycle()
    val cfaCalibrationState by viewModel.stacking.calibration.state.collectAsStateWithPageLifecycle()
    val cfaCalibrationMessage = stringResource(R.string.camera_cfa_busy_calibration)

    val mountConnectionState by viewModel.mountConnectionState.collectAsStateWithPageLifecycle()
    val mountCoordinates by viewModel.mountCoordinates.collectAsStateWithPageLifecycle()
    val mountHost by viewModel.mountHost.collectAsStateWithPageLifecycle()
    val mountPort by viewModel.mountPort.collectAsStateWithPageLifecycle()
    val mountTransport by viewModel.mountTransport.collectAsStateWithPageLifecycle()
    val mountUsbDevices by viewModel.mountUsbDevices.collectAsStateWithPageLifecycle()
    val mountUsbDeviceId by viewModel.mountUsbDeviceId.collectAsStateWithPageLifecycle()
    val mountBaudRate by viewModel.mountBaudRate.collectAsStateWithPageLifecycle()
    val mountBusy by viewModel.mountBusy.collectAsStateWithPageLifecycle()
    val mountMotionState by viewModel.mountMotionState.collectAsStateWithPageLifecycle()
    val mountMoveStatus by viewModel.mountMoveStatus.collectAsStateWithPageLifecycle()
    val mountSlewRate by viewModel.mountSlewRate.collectAsStateWithPageLifecycle()
    val mountTrackingEnabled by viewModel.mountTrackingEnabled.collectAsStateWithPageLifecycle()
    val mountCapabilities by viewModel.mountPointingCapabilities.collectAsStateWithPageLifecycle()
    val mountRevision by viewModel.mountModelRevision.collectAsStateWithPageLifecycle()
    val mountConnected = mountConnectionState is MountConnectionState.Connected
    var showMountPad by rememberSaveable(mountRevision.connection) { mutableStateOf(true) }
    val mountPadVisible = mountConnected && showMountPad
    val virtualSession by viewModel.virtualObservation.collectAsStateWithPageLifecycle()
    val virtualInMenu = virtualSession != null && focusAssistEnabled && mountPadVisible && connectionState is ConnectionState.Connected
    val virtualExpansion = remember(virtualSession, virtualInMenu, LocalObservatoryPageVisible.current,
        connectionState is ConnectionState.Connected) { mutableStateOf(false) }
    val mountPadWidth = if (LocalDensity.current.fontScale >= 1.5f) 168.dp else 144.dp
    val manualMoveEnabled = mountCapabilities.manualMove && !mountBusy &&
        !mountMotionState.isStopping &&
        (mountMotionState.type == MountMotionType.IDLE || mountMotionState.type == MountMotionType.MANUAL)
    val detectedBitDepth by viewModel.detectedBitDepth.collectAsStateWithPageLifecycle()
    val readoutMode by viewModel.readoutMode.collectAsStateWithPageLifecycle()
    val supportedReadoutModes by viewModel.supportedReadoutModes.collectAsStateWithPageLifecycle()

    // Cooling
    val coolingInfo by viewModel.coolingInfo.collectAsStateWithPageLifecycle()
    val coolerOn by viewModel.coolerOn.collectAsStateWithPageLifecycle()
    val sensorTempTenths by viewModel.sensorTempTenths.collectAsStateWithPageLifecycle()
    val targetTempTenths by viewModel.targetTempTenths.collectAsStateWithPageLifecycle()
    val coolingPowerPct by viewModel.coolingPowerPct.collectAsStateWithPageLifecycle()
    val tempHistory by viewModel.tempHistory.collectAsStateWithPageLifecycle()
    val rampStatus by viewModel.rampStatus.collectAsStateWithPageLifecycle()

    val showDevicePicker by viewModel.showDevicePicker.collectAsStateWithPageLifecycle()
    val allDevices by viewModel.cameraManager.devices.collectAsStateWithPageLifecycle()

    var showPanel by rememberSaveable { mutableStateOf(true) }
    var showOverlayPanel by rememberSaveable { mutableStateOf(true) }
    var showFocusHistogram by rememberSaveable(focusAssistEnabled) { mutableStateOf(false) }
    val overlayVisible = if (focusAssistEnabled) showFocusHistogram else showOverlayPanel
    com.indigo.mobileobservatory.ui.components.ReportObservatoryImmersion(!showPanel)
    androidx.activity.compose.BackHandler(enabled = !showPanel) { showPanel = true }
    var showCenterMarker by rememberSaveable { mutableStateOf(false) }
    var viewResetTrigger by rememberSaveable { mutableIntStateOf(0) }
    var nativePreviewTrigger by rememberSaveable { mutableIntStateOf(0) }
    var showFocalLengthDialog by rememberSaveable { mutableStateOf(false) }
    var focalLengthText by rememberSaveable { mutableStateOf("") }
    var currentFrameSolveBusy by remember { mutableStateOf(false) }
    var currentFrameSolveError by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val platePrefs = remember(context) {
        context.applicationContext.getSharedPreferences("mobile_observatory", android.content.Context.MODE_PRIVATE)
    }

    fun captureCurrentFrameForSolve() {
        if (currentFrameSolveBusy) return
        currentFrameSolveBusy = true
        scope.launch {
            val file = runCatching { viewModel.captureTempFitsForPlateSolve() }.getOrNull()
            currentFrameSolveBusy = false
            if (file != null) onCurrentFrameSolve(file) else currentFrameSolveError = true
        }
    }

    fun requestCurrentFrameSolve() {
        val savedFocal = platePrefs.getFloat("plate_focal_length_mm", 0f)
        if (savedFocal > 0f) captureCurrentFrameForSolve() else {
            focalLengthText = ""
            showFocalLengthDialog = true
        }
    }

    if (showDevicePicker && rememberPageForeground()) {
        val connectable = viewModel.camerasAvailableToMain(allDevices)
        DevicePickerDialog(
            devices = connectable,
            emptyMessage = if (allDevices.isNotEmpty() && connectable.isEmpty()) {
                stringResource(R.string.camera_in_use_as_guide)
            } else {
                stringResource(R.string.no_camera_found)
            },
            onSelect = { entry ->
                viewModel.hideDevicePicker()
                if (connectionState is ConnectionState.Connected) {
                    viewModel.disconnectCamera()
                }
                viewModel.connectCameraBySn(entry.serialNumber)
            },
            onDismiss = { viewModel.hideDevicePicker() }
        )
    }


    val sensorWidth = imagingWidth
    if (showCameraCfa && rememberPageForeground()) CameraCfaDialog(selection = cameraCfa, rawAvailable = !pixelFormat.isRgb,
        requiresStackReset = cfaLiveState.phase !in setOf(com.indigo.mobileobservatory.stacking.LiveStackPhase.EMPTY,
            com.indigo.mobileobservatory.stacking.LiveStackPhase.CLOSED), applying = cameraCfaApplying,
        issue = { value -> if (cfaCalibrationState.busy) cfaCalibrationMessage
            else viewModel.cameraCfaChangeMessage(value) },
        onApply = { value, reset, gpu -> if (viewModel.applyCameraCfa(value, reset)) viewModel.setVulkanPreview(gpu) },
        onDismiss = viewModel::dismissCameraCfaSettings, supportsVulkan = viewModel.supportsVulkanPreview,
        vulkanEnabled = viewModel.vulkanPreviewEnabled.collectAsStateWithPageLifecycle().value,
        vulkanStatus = viewModel.vulkanPreviewStatus.collectAsStateWithPageLifecycle().value)
    val sensorHeight = imagingHeight
    val activeCamera = viewModel.cameraManager.activeCamera
    val roiMinW = activeCamera?.roiMinWidth ?: 8
    val roiMinH = activeCamera?.roiMinHeight ?: 8
    val roiWidthStep = activeCamera?.roiWidthStep ?: 8
    val roiHeightStep = activeCamera?.roiHeightStep ?: 8
    val roiOffsetXStep = activeCamera?.roiOffsetXStep ?: 1
    val roiOffsetYStep = activeCamera?.roiOffsetYStep ?: 1
    val roiLimits = RoiEditingLimits(
        sensorWidth = sensorWidth,
        sensorHeight = sensorHeight,
        minWidth = roiMinW,
        minHeight = roiMinH,
        widthStep = roiWidthStep,
        heightStep = roiHeightStep,
        offsetXStep = roiOffsetXStep,
        offsetYStep = roiOffsetYStep
    )
    val roiSaver = remember {
        Saver<Roi, List<Int>>(
            save = { listOf(it.x, it.y, it.width, it.height) },
            restore = { Roi(it[0], it[1], it[2], it[3]) }
        )
    }
    var draftRoi by rememberSaveable(stateSaver = roiSaver) {
        mutableStateOf(RoiEditing.clamp(roi, roiLimits))
    }
    val connectedCameraIdentity = (connectionState as? ConnectionState.Connected)
        ?.info?.let { "${it.name}|${it.serialNumber}" }.orEmpty()
    var draftRevision by remember { mutableIntStateOf(0) }
    var findingSolarRoi by remember { mutableStateOf(false) }
    var solarRoiFeedback by remember { mutableStateOf<Int?>(null) }
    var hasSolarDraft by remember { mutableStateOf(false) }
    LaunchedEffect(roi, roiLimits, connectedCameraIdentity, roiSyncRevision) {
        draftRoi = RoiEditing.clamp(roi, roiLimits)
        draftRevision++
        hasSolarDraft = false
        solarRoiFeedback = null
    }
    fun updateDraftRoi(next: Roi) {
        draftRoi = RoiEditing.clamp(next, roiLimits)
        draftRevision++
    }
    fun applyDraftRoi() {
        viewModel.setRoi(draftRoi)
    }
    val hasSpectralRoi = connectionState is ConnectionState.Connected && supportsHostRoi &&
        activeCamera?.recordsLiveViewAsScience == true && !simulated &&
        activeCamera !is com.indigo.mobileobservatory.simulation.VirtualCamera
    val roiBusy = isRecording || recordingFinalizing || roiApplying
    if (planetDialog && captureForeground && connectionState is ConnectionState.Connected) {
        val tracking by viewModel.planetTracking.ui.collectAsStateWithPageLifecycle()
        PlanetTrackingDialog(
            ui = tracking,
            recording = isRecording,
            settingsLocked = isRecording || recordingFinalizing,
            mountAvailable = viewModel.planetTracking.mountAvailable,
            select = viewModel::configurePlanetTracking,
            arm = viewModel::armPlanetTracking,
            editReadout = if (supportsHostRoi && !roiApplying) ({
                planetDialog = false
                controlSection = ControlPanelSection.ROI
                manualRoi = true
                showPanel = true
                portraitDetails = portrait
            }) else null,
            motionStopButton = {
                if (mountMotionState.showsGlobalStop) MountStopButton(mountMotionState, viewModel::stopMountMotion)
            },
            close = { planetDialog = false }
        )
    }
    fun findSolarRoi() {
        if (!hasSpectralRoi || findingSolarRoi) return
        portraitDetails = false
        solarRoiFeedback = when {
            roiBusy -> R.string.solar_capture_roi_busy
            previewPaused -> R.string.capture_snapshot_paused
            !(interpretedFrameFormat ?: pixelFormat).isMono -> R.string.solar_capture_use_mono
            autoExposureMode != AutoExposureMode.OFF -> R.string.solar_capture_fix_exposure
            else -> null
        }
        if (solarRoiFeedback != null) return
        val previousRevision = draftRevision
        findingSolarRoi = true
        scope.launch {
            try {
                val strip = viewModel.recommendSolarRoi()
                if (draftRevision != previousRevision) return@launch
                val proposed = RoiEditing.fitSpectralStrip(strip, roi, roiLimits)
                updateDraftRoi(proposed)
                hasSolarDraft = proposed != roi
                if (!hasSolarDraft) solarRoiFeedback = R.string.solar_capture_roi_no_change
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                FileLogger.e("SolarRoi", "Spectral ROI recommendation failed", failure)
                if (draftRevision == previousRevision) solarRoiFeedback = R.string.solar_capture_line_missing
            } finally {
                findingSolarRoi = false
            }
        }
    }

    val recordControls: @Composable () -> Unit = {
        RecordBar(
            isRecording = isRecording,
            frameCount = recordingFrameCount,
            durationMs = recordingDurationMs,
            bytesWritten = recordingBytes,
            selection = captureSelection,
            captureFormatLabel = captureFormat.name,
            recordFormatLabel = recordFormat.name,
            recordLimit = recordLimit,
            selectionEditable = selectionEditable,
            onFrameType = viewModel::setCaptureFrameType,
            onChooseTarget = onTargets,
            onStartRecord = { viewModel.startRecording() },
            onStopRecord = { viewModel.stopRecording() },
            onCapture = { viewModel.capture() },
            onSelectCaptureFormat = { viewModel.setCaptureFormat(it) },
            onSelectRecordFormat = { viewModel.setRecordFormat(it) },
            onSelectRecordLimit = { viewModel.setRecordLimit(it) },
            portrait = portrait,
            panelExpanded = showPanel,
            onOpenLibrary = { viewModel.openPlayer() },
            isFinalizing = recordingFinalizing,
            liveFrameCount = liveStackState.accepted.toInt(),
            liveExposureSeconds = liveStackState.exposureSeconds,
            limitPaused =
                liveStackState.phase == com.indigo.mobileobservatory.stacking.LiveStackPhase.PAUSED &&
                liveStackState.reason == com.indigo.mobileobservatory.stacking.LiveStackSession.CAPTURE_LIMIT_REASON,
            onContinueWithoutLimit = viewModel::continueLiveStackAfterCaptureLimit
        )
    }
    Column(Modifier.fillMaxSize()) {
        if (simulated && portrait) Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.sim_camera_badge), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = viewModel::stopSimulatedCamera) { Text(stringResource(R.string.sim_camera_stop)) }
            }
        }
        // Main content area
        CapturePreviewLayout(portrait = portrait, showControls = showPanel && connectionState is ConnectionState.Connected,
            previewAspectRatio = if (connectionState is ConnectionState.Connected && roi.width > 0 && roi.height > 0)
                if (rotation == 90 || rotation == 270) roi.height.toFloat() / roi.width else roi.width.toFloat() / roi.height else null,
            modifier = Modifier.weight(1f), preview = {
            // Preview area
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                val previewWidth = maxWidth
                val previewHeight = maxHeight
                val shortMountPreview = mountPadVisible && previewHeight < 208.dp
                when (connectionState) {
                    is ConnectionState.Connected -> {
                        MainPreviewImage(
                            viewModel = viewModel,
                            flipH = flipH,
                            flipV = flipV,
                            rotation = rotation,
                            resetTrigger = viewResetTrigger,
                            nativeTrigger = nativePreviewTrigger,
                            focusAssistEnabled = focusAssistEnabled,
                            autoExposure = autoExposureMode != AutoExposureMode.OFF,
                            showCenterMarker = showCenterMarker,
                            preferFullWidth = portrait,
                            proposedRoi = if (supportsHostRoi) draftRoi else null,
                            sourceRoi = roi,
                            focusPanelModifier = Modifier.align(Alignment.BottomEnd)
                                .then(if (mountPadVisible) Modifier.widthIn(
                                    max = (previewWidth - mountPadWidth - 24.dp).coerceAtLeast(80.dp)
                                ) else Modifier)
                                .padding(8.dp)
                                .testTag("capture-focus-assist")
                        )

                        if (overlayVisible) {
                            OverlayPanel(
                                histogram = histogram,
                                compact = previewHeight < 260.dp || (previewHeight < 340.dp && LocalDensity.current.fontScale >= 1.3f),
                                roi = draftRoi,
                                sensorWidth = sensorWidth,
                                sensorHeight = sensorHeight,
                                modifier = Modifier
                                    .align(if (shortMountPreview && !focusAssistEnabled) Alignment.BottomEnd else Alignment.BottomStart)
                                    .padding(8.dp)
                            )
                        }

                        Column(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .zIndex(if (virtualExpansion.value) 1f else 0f)
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SmallFloatingActionButton(
                                onClick = { viewModel.togglePreviewPause() },
                                containerColor = if (previewPaused) MaterialTheme.colorScheme.errorContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Icon(
                                    if (previewPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (previewPaused) stringResource(R.string.resume) else stringResource(R.string.pause),
                                    tint = if (previewPaused) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onSurface
                                )
                            }

                            if (simulated && !portrait) {
                                val exit = stringResource(R.string.sim_camera_stop)
                                Surface(
                                    modifier = Modifier.testTag("landscape-simulation-badge")
                                        .clickable(onClickLabel = exit, role = androidx.compose.ui.semantics.Role.Button,
                                            onClick = viewModel::stopSimulatedCamera),
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.tertiaryContainer
                                ) {
                                    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.sim_camera_compact_badge),
                                            style = MaterialTheme.typography.labelSmall)
                                        Icon(Icons.Default.Close, exit, Modifier.size(14.dp))
                                    }
                                }
                            }
                            if (LocalObservatoryPageVisible.current && !virtualInMenu) {
                                VirtualObservationBar(viewModel, captureOverlay = true, expansion = virtualExpansion)
                            }
                            val tracking by viewModel.planetTracking.ui.collectAsStateWithPageLifecycle()
                            PlanetTrackingBadge(tracking, isRecording) { planetDialog = true }
                            if (isRecording) {
                                if (mountPadVisible && ((focusAssistEnabled && previewHeight < 320.dp) || shortMountPreview)) {
                                    Spacer(Modifier.height(48.dp))
                                }
                                Surface(
                                    color = Color(0xAAFF0000),
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Text(
                                        " ${stringResource(R.string.rec)} ",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        // Only the save notice appears over the picture. It removes
                        // itself after three seconds.
                        if (captureNotice.isNotEmpty()) {
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(12.dp)
                                    .widthIn(max = 440.dp),
                                color = ObservatoryTheme.colors.scrim,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    captureNotice,
                                    color = ObservatoryTheme.colors.onImage,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    maxLines = 3
                                )
                            }
                        }

                        if (!simulated && exposureCountdown > 0.5f) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(80.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    progress = exposureProgressFraction,
                                    modifier = Modifier.size(72.dp),
                                    strokeWidth = 4.dp,
                                    color = Color(0xBBFFFFFF)
                                )
                                Text(
                                    stringResource(R.string.countdown_format).format(exposureCountdown),
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    is ConnectionState.Disconnected -> {
                        DisconnectedOverlay(
                            onConnect = { viewModel.requestConnect() },
                            onPlateSolve = onPlateSolve,
                            onFindWithScope = onFindWithScope,
                            onSimulate = viewModel::startSimulatedCamera,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    is ConnectionState.Error -> {
                        val err = (connectionState as ConnectionState.Error).message
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.ErrorOutline, stringResource(R.string.error), tint = Color(0xFFFF6666))
                            Text(err, color = Color(0xFFFF6666), fontSize = 13.sp)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { viewModel.requestConnect() }) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                    }

                    is ConnectionState.Enumerating -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 3.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                stringResource(R.string.searching_cameras),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                        }
                    }

                    is ConnectionState.Connecting -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 3.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                stringResource(R.string.connecting),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                if (connectionState !is ConnectionState.Connected && LocalObservatoryPageVisible.current) {
                    Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                        VirtualObservationBar(viewModel, captureOverlay = true)
                    }
                }
                if (mountPadVisible) {
                    key(mountRevision.connection) {
                        CaptureMountPad(
                            rate = mountSlewRate,
                            enabled = manualMoveEnabled,
                            onMoveStart = viewModel::startMountManualMove,
                            onMoveStop = viewModel::stopMountManualMove,
                            onRateChange = viewModel::setMountSlewRate,
                            modifier = Modifier
                                .align(when {
                                    focusAssistEnabled -> Alignment.TopStart
                                    shortMountPreview -> Alignment.BottomStart
                                    else -> Alignment.BottomEnd
                                })
                                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp,
                                    top = if (focusAssistEnabled && previewHeight >= 320.dp) 60.dp else 8.dp)
                        )
                    }
                }

                val hasPreview by viewModel.canInspectPreviewPixels.collectAsStateWithPageLifecycle()
                CameraPreviewTools(
                    connected = connectionState is ConnectionState.Connected,
                    showPanel = showPanel,
                    showOverlayPanel = overlayVisible,
                    focusAssistEnabled = focusAssistEnabled,
                    showCenterMarker = showCenterMarker,
                    lp750Enabled = lp750Enabled,
                    lp750Available = (interpretedFrameFormat ?: pixelFormat).isBayer,
                    selectedTarget = captureSelection.targetName?.let { captureTargetDisplayName(it) },
                    chooseTargetEnabled = selectionEditable,
                    currentFrameSolveBusy = currentFrameSolveBusy,
                    onFitToView = { viewResetTrigger++ },
                    onActualPixels = { nativePreviewTrigger++ },
                    actualPixelsAvailable = hasPreview && !previewPaused && !focusAssistEnabled,
                    onTogglePanel = { showPanel = !showPanel },
                    onToggleOverlay = {
                        if (focusAssistEnabled) showFocusHistogram = !showFocusHistogram
                        else showOverlayPanel = !showOverlayPanel
                    },
                    onToggleFocusAssist = { viewModel.toggleFocusAssist() },
                    onToggleCenterMarker = { showCenterMarker = !showCenterMarker },
                    onToggleLp750 = viewModel::setLp750PreviewEnabled,
                    onSolveCurrentFrame = ::requestCurrentFrameSolve,
                    onChooseTarget = onTargets,
                    onCfaSettings = viewModel::showCameraCfaSettings,
                    onPlanetTracking = { planetDialog = true },
                    portrait = portrait,
                    showSequence = SequenceFeature.ENABLED,
                    onOpenSequence = onSequence,
                    onOpenSolarScan = onSolarScan,
                    onOpenSolarReconstruction = onSolarReconstruction,
                    onFindSolarRoi = if (hasSpectralRoi) ::findSolarRoi else null,
                    findingSolarRoi = findingSolarRoi,
                    mountConnected = mountConnected,
                    showMountPad = showMountPad,
                    onToggleMountPad = { showMountPad = !showMountPad },
                    virtualControls = if (virtualInMenu) ({ VirtualObservationMenu(viewModel) }) else null,
                    modifier = Modifier.align(Alignment.TopEnd)
                )

            }

        }, quickControls = {
            PortraitCaptureControls(exposureUs, exposureMin, exposureMax, gain, gainCapability, gainWriteInProgress,
                autoExposureMode == com.indigo.mobileobservatory.camera.AutoExposureMode.OFF, autoStretch, portraitDetails,
                viewModel::setExposure, viewModel::setGain, viewModel::setAutoStretch, { portraitDetails = true },
                isRecording, viewModel::stopRecording,
                longExposureEnabled = longExposureEnabled, onToggleLongExposure = viewModel::toggleLongExposure,
                safetyControls = { MountMotionStopBanner(mountMotionState, viewModel::stopMountMotion) })
        }, fullControls = {
            if (connectionState is ConnectionState.Connected) {
                CaptureControlPanelHost(portrait, portraitDetails, isRecording, viewModel::stopRecording, { portraitDetails = false },
                    safetyControls = { MountMotionStopBanner(mountMotionState, viewModel::stopMountMotion) }) {
                    val camInfo = when (val cs = connectionState) {
                        is ConnectionState.Connected -> cs.info
                        else -> null
                    }
                    val camName = camInfo?.name ?: "—"
                    ControlPanel(
                        fillWidth = true,
                        captureSettingsOnly = portrait,
                        activeSection = controlSection,
                        onSectionChange = { controlSection = it },
                        manualRoi = manualRoi,
                        onToggleManualRoi = { manualRoi = !manualRoi },
                        roiBudgetControls = { StackRoiControls(viewModel) },
                        exposureUs = exposureUs,
                        gain = gain,
                        gainWriteInProgress = gainWriteInProgress,
                        usbBandwidth = usbBandwidth,
                        usbBandwidthRange = usbBandwidthRange,
                        pixelFormat = pixelFormat,
                        supportedPixelFormats = supportedPixelFormats,
                        roi = draftRoi,
                        appliedRoi = roi,
                        autoStretch = autoStretch,
                        autoExposureMode = autoExposureMode,
                        fps = fps,
                        histogram = histogram,
                        sensorWidth = sensorWidth,
                        sensorHeight = sensorHeight,
                        flipH = flipH,
                        flipV = flipV,
                        rotation = rotation,
                        longExposureEnabled = longExposureEnabled,
                        exposureMinFlow = viewModel.exposureUiMinUs,
                        exposureMaxFlow = viewModel.exposureUiMaxUs,
                        gainCapability = gainCapability ?: GainCapability(
                            min = 0f,
                            max = 0f,
                            defaultValue = 0f
                        ),
                        longExposureProgress = longExposureProgress,
                        cameraInfo = camInfo,
                        cameraName = camName,
                        showMountControls = true,
                        mountConnectionState = mountConnectionState,
                        mountCoordinates = mountCoordinates,
                        mountHost = mountHost,
                        mountPort = mountPort,
                        mountTransport = mountTransport,
                        mountUsbDevices = mountUsbDevices,
                        mountUsbDeviceId = mountUsbDeviceId,
                        mountBaudRate = mountBaudRate,
                        mountBusy = mountBusy,
                        mountMoveStatus = mountMoveStatus,
                        mountSlewRate = mountSlewRate,
                        mountTrackingEnabled = mountTrackingEnabled,
                        detectedBitDepth = detectedBitDepth,
                        onExposureChange = { viewModel.setExposure(it) },
                        onGainChange = { viewModel.setGain(it) },
                        onUsbBandwidthChange = { viewModel.setUsbBandwidth(it) },
                        onPixelFormatChange = { viewModel.setPixelFormat(it) },
                        readoutMode = readoutMode,
                        supportedReadoutModes = supportedReadoutModes,
                        onReadoutModeChange = { viewModel.setReadoutMode(it) },
                        onRoiChange = ::updateDraftRoi,
                        onResetRoi = { updateDraftRoi(RoiEditing.fullFrame(roiLimits)) },
                        onApplyRoi = ::applyDraftRoi,
                        roiApplying = roiApplying || (roiBusy && (hasSolarDraft || viewModel.planetTracking.enabled)),
                        onAutoStretchToggle = { viewModel.setAutoStretch(it) },
                        onAutoExposureModeChange = { viewModel.setAutoExposureMode(it) },
                        awbMode = awbMode.ordinal,
                        isBayerCamera = (interpretedFrameFormat ?: pixelFormat).isBayer,
                        onAwbModeChange = { viewModel.setAwbMode(FrameProcessor.AwbMode.entries[it]) },
                        onFlipH = { viewModel.toggleFlipH() },
                        onFlipV = { viewModel.toggleFlipV() },
                        onRotation = { viewModel.setRotation(it) },
                        onToggleLongExposure = { viewModel.toggleLongExposure() },
                        roiMinWidth = roiMinW,
                        roiMinHeight = roiMinH,
                        roiWidthStep = roiWidthStep,
                        roiHeightStep = roiHeightStep,
                        roiOffsetXStep = roiOffsetXStep,
                        roiOffsetYStep = roiOffsetYStep,
                        showHostRoi = supportsHostRoi,
                        binning = binning,
                        binningUsesHardware = binningUsesHardware,
                        binningUsesSdk = binningUsesSdk,
                        binningUsesSoftware = binningUsesSoftware,
                        onBinningChange = { viewModel.setBinning(it) },
                        coolingInfo = coolingInfo,
                        coolerOn = coolerOn,
                        sensorTempTenths = sensorTempTenths,
                        targetTempTenths = targetTempTenths,
                        coolingPowerPct = coolingPowerPct,
                        tempHistory = tempHistory,
                        rampStatus = rampStatus,
                        onCoolerToggle = { viewModel.setCoolerOn(it) },
                        onTargetTempChange = { viewModel.setTargetTemperature(it) },
                        onStartCoolDown = { target, dur -> viewModel.startCoolDown(target, dur) },
                        onStartWarmUp = { dur -> viewModel.startWarmUp(dur) },
                        onStopRamp = { viewModel.stopRamp() },
                        onSwitchCamera = { viewModel.requestConnect() },
                        onScanDevices = { viewModel.requestConnect() },
                        onMountHostChange = { viewModel.setMountHost(it) },
                        onMountPortChange = { viewModel.setMountPort(it) },
                        onMountTransportChange = { viewModel.setMountTransport(it) },
                        onMountUsbDeviceChange = { viewModel.setMountUsbDevice(it) },
                        onMountBaudRateChange = { viewModel.setMountBaudRate(it) },
                        onMountScanUsb = { viewModel.scanMountUsbDevices() },
                        onMountConnect = { viewModel.connectMount() },
                        onMountDisconnect = { viewModel.disconnectMount() },
                        onMountReadCoordinates = { viewModel.readMountCoordinates() },
                        onMountManualMoveStart = { viewModel.startMountManualMove(it) },
                        onMountManualMoveStop = { viewModel.stopMountManualMove(it) },
                        onMountStopAll = { viewModel.stopMountMotion() },
                        onMountSlewRateChange = { viewModel.setMountSlewRate(it) },
                        onMountTracking = { viewModel.setMountTracking(it) },
                        onMountHome = { viewModel.goMountHome() },
                        onMountSetHome = { viewModel.setMountHomeHere() }
                    )
                }
            }
        }, landscapeCapture = if (!portrait && connectionState is ConnectionState.Connected) recordControls else null)

        if (hasSpectralRoi && (findingSolarRoi || solarRoiFeedback != null || hasSolarDraft)) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val feedback = solarRoiFeedback
                        Text(
                            text = when {
                                findingSolarRoi -> stringResource(R.string.solar_scan_phase_analyzing)
                                feedback != null -> stringResource(feedback)
                                else -> stringResource(R.string.solar_capture_roi_ready, draftRoi.width, draftRoi.height)
                            },
                            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (!findingSolarRoi) {
                            IconButton(onClick = {
                                if (hasSolarDraft) updateDraftRoi(roi)
                                hasSolarDraft = false
                                solarRoiFeedback = null
                            }) {
                                Icon(Icons.Default.Close, stringResource(R.string.close))
                            }
                        }
                    }
                    if (hasSolarDraft && !findingSolarRoi) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !roiApplying, onClick = {
                                controlSection = ControlPanelSection.ROI
                                manualRoi = true
                                showPanel = true
                                portraitDetails = portrait
                            }) {
                                Text(stringResource(R.string.solar_capture_adjust_roi))
                            }
                            Button(
                                enabled = !roiBusy && draftRoi != roi,
                                onClick = ::applyDraftRoi
                            ) {
                                Text(stringResource(R.string.solar_capture_apply_roi))
                            }
                        }
                    }
                }
            }
        }

        if (portrait && connectionState is ConnectionState.Connected) recordControls()
    }

    if (showFocalLengthDialog) AlertDialog(
        onDismissRequest = { showFocalLengthDialog = false },
        title = { Text(stringResource(R.string.plate_solve_current_frame)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.plate_solve_current_frame_focal_prompt))
                OutlinedTextField(
                    value = focalLengthText,
                    onValueChange = { focalLengthText = it.filter { char -> char.isDigit() || char == '.' } },
                    label = { Text(stringResource(R.string.focal_length_mm)) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val focal = focalLengthText.toFloatOrNull()?.takeIf { it > 0f } ?: return@TextButton
                    platePrefs.edit().putFloat("plate_focal_length_mm", focal).apply()
                    showFocalLengthDialog = false
                    captureCurrentFrameForSolve()
                },
                enabled = focalLengthText.toFloatOrNull()?.let { it > 0f } == true
            ) { Text(stringResource(R.string.solve)) }
        },
        dismissButton = {
            TextButton(onClick = { showFocalLengthDialog = false }) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )

    if (currentFrameSolveError) AlertDialog(
        onDismissRequest = { currentFrameSolveError = false },
        title = { Text(stringResource(R.string.plate_solve_current_frame)) },
        text = { Text(stringResource(R.string.plate_solve_current_frame_capture_failed)) },
        confirmButton = {
            TextButton(onClick = { currentFrameSolveError = false }) {
                Text(stringResource(android.R.string.ok))
            }
        }
    )

}

@Composable
internal fun MountMotionStopPopup(
    state: MountMotionState,
    onStop: () -> Unit
) {
    if (!state.showsGlobalStop) return
    val followingPlanet = state.type == MountMotionType.PLANET_TRACKING
    Popup(
        alignment = if (followingPlanet) Alignment.CenterStart else Alignment.BottomStart,
        properties = PopupProperties(focusable = false)
    ) {
        if (followingPlanet) Box(Modifier.padding(6.dp).testTag("planet-global-stop")) {
            MountStopButton(state, onStop)
        } else MountMotionStopBanner(
            state = state,
            onStop = onStop,
            modifier = Modifier.padding(12.dp)
        )
    }
}
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DisconnectedOverlay(
    onConnect: () -> Unit,
    onPlateSolve: () -> Unit,
    onFindWithScope: () -> Unit,
    onSimulate: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            Icons.Default.CameraAlt,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp)
        )
        Text(
            stringResource(R.string.no_camera_connected),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            stringResource(R.string.connect_camera_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
        Button(
            onClick = onConnect,
            modifier = Modifier.height(48.dp)
        ) {
            Icon(Icons.Default.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.scan_devices))
        }
        OutlinedButton(
            onClick = onPlateSolve,
            modifier = Modifier.height(48.dp)
        ) {
            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.plate_solve_image))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            TextButton(onClick = onFindWithScope, modifier = Modifier.testTag("capture-open-sky-guide")) {
                Text(stringResource(R.string.capture_open_sky_guide))
            }
            TextButton(onClick = onSimulate) { Text(stringResource(R.string.sim_camera_start)) }
        }
    }
}

@Composable
private fun DevicePickerDialog(
    devices: List<DeviceEntry>,
    onSelect: (DeviceEntry) -> Unit,
    onDismiss: () -> Unit,
    emptyMessage: String
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.select_camera)) },
        text = {
            if (devices.isEmpty()) {
                Text(
                    emptyMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(devices) { entry ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(entry) },
                            shape = MaterialTheme.shapes.medium,
                            tonalElevation = 2.dp
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    stringResource(R.string.sn_label, entry.serialNumber),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
fun FilterWheelEditDialog(
    slotNames: List<String>,
    currentSlotCount: Int,
    onSave: (List<String>, Int) -> Unit,
    onDismiss: () -> Unit
) {
    var editedSlotCount by remember { mutableIntStateOf(currentSlotCount) }
    var editedNames by remember { mutableStateOf(slotNames.toMutableList()) }

    LaunchedEffect(editedSlotCount) {
        if (editedSlotCount != editedNames.size) {
            editedNames = List(editedSlotCount) { i ->
                editedNames.getOrElse(i) {
                    listOf("L", "R", "G", "B", "R+", "UV", "CH4", "R+610").getOrElse(i) { "${i + 1}" }
                }
            }.toMutableList()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_filter_wheel)) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.slot_count), style = MaterialTheme.typography.bodyMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { if (editedSlotCount > 1) editedSlotCount-- },
                                enabled = editedSlotCount > 1
                            ) {
                                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.decrease))
                            }
                            Text("$editedSlotCount", style = MaterialTheme.typography.bodyLarge)
                            IconButton(
                                onClick = { if (editedSlotCount < 16) editedSlotCount++ },
                                enabled = editedSlotCount < 16
                            ) {
                                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.increase))
                            }
                        }
                    }
                    Divider(modifier = Modifier.padding(vertical = 8.dp))
                }
                items(editedNames.size) { index ->
                    OutlinedTextField(
                        value = editedNames[index],
                        onValueChange = { newName ->
                            editedNames = editedNames.toMutableList().also {
                                it[index] = newName
                            }
                        },
                        label = { Text(stringResource(R.string.slot_n, index + 1)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(editedNames, editedSlotCount) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}


@Composable
private fun MainPreviewImage(
    viewModel: CameraViewModel,
    flipH: Boolean,
    flipV: Boolean,
    rotation: Int,
    resetTrigger: Int,
    nativeTrigger: Int,
    focusAssistEnabled: Boolean,
    autoExposure: Boolean,
    showCenterMarker: Boolean,
    preferFullWidth: Boolean,
    proposedRoi: Roi?,
    sourceRoi: Roi,
    focusPanelModifier: Modifier
) {
    val frame by viewModel.capturePreviewFrame.collectAsStateWithPageLifecycle()
    val tracking by viewModel.planetTracking.ui.collectAsStateWithPageLifecycle()
    val geometryMatches = frame?.sourceWidth == tracking.width && frame?.sourceHeight == tracking.height
    val width = frame?.sourceWidth ?: 0
    val height = frame?.sourceHeight ?: 0
    val trace by viewModel.focusTrace.collectAsStateWithPageLifecycle()
    val selected = trace.selection?.takeIf { it.sourceWidth == width && it.sourceHeight == height }
    var centerX by rememberSaveable(focusAssistEnabled, width, height) { mutableFloatStateOf(.5f) }
    var centerY by rememberSaveable(focusAssistEnabled, width, height) { mutableFloatStateOf(.5f) }
    var boxSize by rememberSaveable(focusAssistEnabled, width, height) { mutableIntStateOf(1) }
    var target by rememberSaveable(focusAssistEnabled) { mutableStateOf(FocusTarget.STAR) }
    var focusPanelSize by remember { mutableStateOf(IntSize.Zero) }
    val focusBox = if (focusAssistEnabled) selected?.region ?: focusSelectionBox(width, height, centerX, centerY, boxSize)
        else null
    LivePreview(
        bitmap = frame?.bitmap,
        flipH = flipH,
        flipV = flipV,
        rotationDeg = rotation,
        resetTrigger = resetTrigger,
        nativeTrigger = nativeTrigger,
        nativeSourceSize = frame?.let { IntSize(it.sourceWidth, it.sourceHeight) },
        nativeTile = frame?.nativeTile,
        onNativeRegionChanged = viewModel::setNativePreviewRegion,
        showCenterMarker = showCenterMarker,
        trackingWindow = tracking.crop.takeIf { geometryMatches && !focusAssistEnabled },
        trackingCenter = tracking.target?.takeIf { geometryMatches }?.let {
            androidx.compose.ui.geometry.Offset(it.x.toFloat(), it.y.toFloat())
        },
        proposedRoi = proposedRoi.takeUnless { focusAssistEnabled },
        sourceRoi = sourceRoi,
        preferFullWidth = preferFullWidth && !focusAssistEnabled,
        focusWindow = focusBox,
        focusPanelSize = focusPanelSize,
        onFocusPosition = if (focusAssistEnabled && selected == null) { x, y -> centerX = x; centerY = y } else null,
        modifier = Modifier.fillMaxSize()
    )
    if (focusAssistEnabled) {
        androidx.activity.compose.BackHandler(enabled = rememberPageForeground()) {
            if (selected == null) viewModel.closeFocusAssist() else viewModel.reselectFocusTarget()
        }
        FocusAssistOverlay(bitmap = frame?.bitmap, sourceWidth = width, sourceHeight = height,
            region = focusBox, target = selected?.target ?: target, measuring = selected != null,
            samples = trace.samples, onTargetChange = { target = it },
            onApply = { if (focusBox != null) viewModel.applyFocusTarget(width, height, focusBox, target) },
            onReselect = viewModel::reselectFocusTarget, onResetScale = viewModel::resetFocusScale,
            onChangeSize = { boxSize = (boxSize + 1) % 3 },
            autoExposure = autoExposure,
            onDismiss = viewModel::closeFocusAssist, modifier = focusPanelModifier.onSizeChanged {
                focusPanelSize = it
            })
    }
}
