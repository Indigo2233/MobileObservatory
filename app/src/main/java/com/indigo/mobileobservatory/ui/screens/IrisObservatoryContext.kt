package com.indigo.mobileobservatory.ui.screens

import com.indigo.mobileobservatory.assistant.IrisStateScope
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequenceRunState
import com.indigo.mobileobservatory.sequence.catalog.SequenceCatalog
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel

/** Only called on request. Read the same state as the controls, without opening devices or observing frames. */
internal fun irisObservatoryContext(
    navigation: ObservatoryNavigation, viewModel: CameraViewModel, solarScanViewModel: SolarScanViewModel,
    scope: IrisStateScope? = null
): String = buildString {
    val isPage = scope == null || scope == IrisStateScope.PAGE
    if (isPage) append("workspace=${navigation.workspace.name} page=${navigation.current?.name ?: "root"}")
    if (viewModel.virtualObservation.value != null) append(" simulation=true")
    val domain = if (!isPage) scope else when (navigation.current) {
        ObservatoryDestination.GUIDE -> IrisStateScope.GUIDING
        ObservatoryDestination.SEQUENCE -> IrisStateScope.SEQUENCE
        ObservatoryDestination.STACK -> IrisStateScope.STACKING
        ObservatoryDestination.SOLAR_SCAN -> IrisStateScope.SOLAR_SCAN
        ObservatoryDestination.PLATE_SOLVE -> IrisStateScope.PLATE_SOLVE
        null -> when (navigation.workspace) {
            ObservatoryWorkspace.CAPTURE -> IrisStateScope.CAPTURE
            ObservatoryWorkspace.EQUIPMENT -> IrisStateScope.EQUIPMENT
            else -> null
        }
        else -> null
    }
    when (domain) {
        null, IrisStateScope.PAGE -> Unit
        IrisStateScope.EQUIPMENT -> {
            append(" camera=${viewModel.connectionState.value.irisStatus()} guideCamera=${viewModel.guideConnectionState.value.irisStatus()}")
            append(" mount=${viewModel.mountConnectionState.value.irisStatus()}")
            append(" filterWheelConnected=${viewModel.filterWheelConnected.value} focuserConnected=${viewModel.eafConnected.value}")
        }
        IrisStateScope.CAPTURE -> {
            val camera = viewModel.connectionState.value
            append(" camera=${camera.irisStatus()} recording=${viewModel.isRecording.value}")
            if (viewModel.recordingFinalizing.value) append(" finalizingRecording=true")
            if (viewModel.isRecording.value) append(" recordedFrames=${viewModel.recordingFrameCount.value}")
            if (camera is ConnectionState.Connected) {
                val roi = viewModel.roi.value
                append(" previewPaused=${viewModel.previewPaused.value} exposureUs=${viewModel.exposureUs.value.toLong()}")
                append(" gain=${viewModel.gain.value} bin=${viewModel.binning.value} roi=${roi.width}x${roi.height}")
                append(" photo=${viewModel.captureFormat.value.name} video=${viewModel.recordFormat.value.name}")
                if (viewModel.roiApplying.value) append(" applyingRoi=true")
                if (viewModel.focusAssistEnabled.value) append(" focusAssist=true")
                val planet = viewModel.planetTracking.ui.value
                append(" planetTracking=${planet.mode.name}")
                if (planet.mode != com.indigo.mobileobservatory.planet.PlanetTrackingMode.OFF) append("/${planet.phase.name}")
            }
        }
        IrisStateScope.MOUNT -> {
            val connection = viewModel.mountConnectionState.value
            append(" mount=${connection.irisStatus()}")
            if (connection == MountConnectionState.Connected) {
                val motion = viewModel.mountMotionState.value
                val cap = viewModel.mountPointingCapabilities.value
                append(" access=${viewModel.mountAccessMode.value.name} supportsGoto=${cap.goto} supportsSync=${cap.sync}")
                viewModel.mountTrackingEnabled.value?.let { append(" tracking=$it") }
                viewModel.mountTrackingRate.value?.let { append(" rate=${it.name}") }
                append(" motion=${motion.type.name} stopping=${motion.isStopping}")
                append(" precisionGoto=${viewModel.precisionGotoProgress.value.phase.name}")
            }
        }
        IrisStateScope.GUIDING -> {
            append(" guideCamera=${viewModel.guideConnectionState.value.irisStatus()} mainCamera=${viewModel.connectionState.value.irisStatus()}")
            append(" running=${viewModel.guideRunning.value} starting=${viewModel.guideAutoStarting.value}")
            append(" calibration=${viewModel.guideCalibrationState.value.name} calibrationAvailable=${viewModel.guideCalibration.value != null}")
            append(" guideStarSelected=${viewModel.guideStar.value != null} auxiliaryCaptureBusy=${viewModel.auxiliaryCaptureBusy.value}")
        }
        IrisStateScope.SEQUENCE -> {
            if (SequenceFeature.ENABLED) append(" ${irisSequenceStatus(viewModel.sequenceRuntime.state.value)}")
            else append(" sequenceEditor=unavailable_in_this_build")
        }
        IrisStateScope.STACKING -> {
            val stacking = viewModel.stacking
            val live = stacking.live.state.value
            val offline = stacking.task.value
            append(" live=${live.phase.name} liveTarget=${stacking.liveTarget.value.name}")
            append(" accepted=${live.accepted} rejected=${live.rejected} queueDropped=${live.dropped}")
            append(" offline=${offline.phase.name} offlineTarget=${stacking.offlineTarget.value.name}")
            append(" sourceLoaded=${offline.source != null}")
            if (offline.total > 0) append(" progress=${offline.completed}/${offline.total}")
        }
        IrisStateScope.SOLAR_SCAN -> {
            val solar = solarScanViewModel.state.value
            append(" solarScan=${solar.phase.name} busy=${solar.busy} completedLegs=${solar.completedLegs}/${solar.totalLegs}")
            append(" manualTrialRecording=${solar.manualTrialRecording} trialMoving=${solar.trialMoving}")
            append(" sourceSelected=${solar.selectedFile != null} analysisAvailable=${solar.analysis != null}")
            append(" slitModeRequested=${solar.slitMode.name}")
        }
        IrisStateScope.PLATE_SOLVE -> {
            append(" cachedSolveRotationAvailable=${viewModel.lastPlateSolvePositionAngleDeg.value != null}")
            if (navigation.current != ObservatoryDestination.PLATE_SOLVE) append(" ASTAP_page_details=unavailable_off_page")
        }
    }
}.trim()

private fun ConnectionState.irisStatus(): String = when (this) {
    ConnectionState.Disconnected -> "disconnected"
    ConnectionState.Enumerating -> "enumerating"
    ConnectionState.Connecting -> "connecting"
    is ConnectionState.Connected -> "connected"
    is ConnectionState.Error -> "error"
}

private fun MountConnectionState.irisStatus(): String = when (this) {
    MountConnectionState.Disconnected -> "disconnected"
    MountConnectionState.Connecting -> "connecting"
    MountConnectionState.Connected -> "connected"
    is MountConnectionState.Error -> "error"
}

/** Sequence imports can supply arbitrary node names and dialog text; expose only local catalog IDs. */
internal fun irisSequenceStatus(state: SequenceRunState): String = buildString {
    append("sequence=${state.phase.name} framesDone=${state.framesDone}")
    state.currentClassName?.let { append(" instruction=${SequenceCatalog.specByClass(it)?.id ?: "unlisted"}") }
}
