package com.indigo.mobileobservatory.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.*
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.pointing.*
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.text.DateFormat
import java.util.Date

/** Share the expensive index check across the active task. Never poll directory contents at
 * preview frequency. Device changes also wake this while the observer is in the source picker. */
@Composable
internal fun rememberMainPushBlocker(viewModel: CameraViewModel): String? {
    val foreground = rememberPageForeground()
    val checking = stringResource(R.string.sse_main_checking)
    val captureBusy = stringResource(R.string.wfp_reference_busy)
    val settingsBusy = stringResource(R.string.wfp_reference_settings)
    val cameraBusy = stringResource(R.string.sse_main_camera_busy)
    val signals = remember(viewModel) {
        with(viewModel) {
            val inputs = mutableListOf<Flow<Any?>>(connectionState, pointingOpticsRevision, roiSyncRevision, binning,
                pixelFormat, previewPaused, exposureUs, autoExposureMode, isRecording, recordingFinalizing,
                gainWriteInProgress, roiApplying, filterWheelMoving, rotatorMoving, focusAssistEnabled,
                guideConnectionState, guideRunning, guideCalibrating, guideAutoStarting,
                guideExposureRequested, guideGainWriteInProgress, auxiliaryCaptureBusy,
                mountMotionState.map { it.isActive }.distinctUntilChanged(),
                stacking.live.state.map { it.phase }.distinctUntilChanged(),
                stacking.calibration.state.map { it.busy }.distinctUntilChanged(),
                planetTracking.ui.map { it.mode }.distinctUntilChanged())
            if (SequenceFeature.ENABLED) inputs.add(sequenceRuntime.state.map { it.phase }.distinctUntilChanged())
            combine(inputs) { Unit }.conflate()
        }
    }
    return produceState<String?>(checking, signals, foreground) {
        if (!foreground) return@produceState
        val installed = withContext(Dispatchers.IO) { viewModel.hasMainPushIndex() }
        signals.collectLatest {
            do {
                value = withContext(Dispatchers.IO) { viewModel.mainPushReferenceBlocker(installed) }
                // Snapshot acquisition and pending setting writes have no public StateFlow.
                // Recheck transient blocks but avoid polling steady equipment configuration.
                if (value != captureBusy && value != settingsBusy && value != cameraBusy) break
                delay(2_000)
            } while (isActive)
        }
    }.value
}

@Composable
internal fun MainCameraPushToScreen(viewModel: CameraViewModel, target: SkyDirection?, targetName: String,
    onBack: () -> Unit, onTargetChanged: (CatalogObject) -> Unit, solarBody: PushSolarBody? = null,
    settingsContent: @Composable () -> Unit = {}, mountControls: @Composable (OpticalObservation?) -> Unit = {},
    blocker: String? = rememberMainPushBlocker(viewModel), onPlateSolve: (() -> Unit)? = null, returnTargetName: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connection by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val cameraId = if (connection is ConnectionState.Connected) viewModel.primaryReferenceCameraId() else null
    val opticsRevision by viewModel.pointingOpticsRevision.collectAsStateWithPageLifecycle()
    val roi by viewModel.roi.collectAsStateWithPageLifecycle()
    val bin by viewModel.binning.collectAsStateWithPageLifecycle()
    val repository = viewModel.pointingRepository
    val observations by repository.directObservations.collectAsStateWithPageLifecycle()
    var measured by remember(target, solarBody, cameraId, opticsRevision, roi, bin) { mutableStateOf<MainPushSnapshot?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var failureDetail by remember { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var siteDialog by rememberSaveable { mutableStateOf(false) }
    var opticsDialog by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val site = rememberSavedObserverSite()?.site
    val prefs = rememberGuideDisplayPreferences()
    val snapshot = measured
    val visibility = rememberPushCaptureVisibility { job?.cancel(); measured = null }
    val covered = settings || picking || siteDialog || opticsDialog
    val blocked = blocker != null
    LaunchedEffect(target, solarBody, cameraId, opticsRevision, roi, bin, blocked, covered) {
        job?.cancel()
        if (blocked || covered) measured = null
        error = null
    }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    fun back() {
        when {
            picking -> picking = false
            settings -> settings = false
            expanded -> expanded = false
            else -> { job?.cancel(); onBack() }
        }
    }
    BackHandler(enabled = visibility.visible, onBack = ::back)
    if (picking) {
        IrisPageHelp { "SSE main camera / choose target" }
        PushToTargetPicker({ picking = false }) { choice -> picking = false; onTargetChanged(choice) }
        return
    }
    if (siteDialog) ObserverSiteDialog(site) { siteDialog = false }
    if (opticsDialog) {
        val config = viewModel.pointingOpticsConfiguration()
        PointingOpticsConfigurationSheet(config.primaryGeometry, config.secondaryGeometry,
            onOpticalPathInvalidated = { train, change -> repository.invalidateOpticalPath(train.prefValue(), change.name) },
            onDismiss = { opticsDialog = false }, initialTrain = OpticsTrainId.PRIMARY,
            terminal = PointingOpticsEndpoint.SENSOR, restrictToTrain = true, onConfirmed = { opticsDialog = false })
    }

    val result = remember(snapshot, target, solarBody, site) { snapshot?.comparison(target, solarBody, site) }
    val fresh by produceState(false, snapshot, cameraId, blocked, covered, visibility.visible, observations) {
        value = false
        if (snapshot == null || blocked || covered || !visibility.visible ||
            observations.none { it.id == snapshot.observation.id && it.acquisitionDeviceId == cameraId }) return@produceState
        val stamp = snapshot.observation.stamp
        if (snapshot.freshFor(cameraId, SystemClock.elapsedRealtime(), System.currentTimeMillis())) {
            value = true
            delay((stamp.elapsedMidpointMs - stamp.clockUncertaintyMs + VerificationPolicy().maxAbsoluteAgeMs -
                SystemClock.elapsedRealtime() + 1L).coerceAtLeast(1L))
            value = false
        }
    }
    val directions = remember(snapshot, site, result) {
        if (snapshot == null || result == null || site == null) null else {
            val axis = snapshot.observation.direction
            val from = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(axis.raDeg, axis.decDeg), snapshot.at, site, null)
            val to = CoordinateTransform.j2000ToTopocentric(result.goal, snapshot.at, site, null)
            from to to
        }
    }
    IrisPageHelp {
        buildString {
            append("SSE main camera")
            if (targetName.isNotBlank()) append("; target=").append(targetName.singleLineTarget())
            append("; ").append(when {
                opticsDialog -> "optical train setup"
                siteDialog -> "observer site"
                settings -> "push settings"
                job != null -> context.getString(R.string.sse_main_solving)
                blocker != null -> blocker
                error != null -> context.getString(R.string.sse_main_failed)
                snapshot == null -> context.getString(R.string.sse_main_first)
                else -> context.getString(R.string.sse_main_retake)
            })
            if (snapshot != null) {
                append("; measurementFresh=").append(fresh)
                result?.let { append("; targetInLastExposure=").append(it.inExposure) }
            }
            if (site == null) append("; site unset")
        }
    }
    fun measure() {
        val id = cameraId ?: return
        if (job != null || blocked || covered || !visibility.visible) return
        val generation = visibility.generation
        measured = null
        error = null
        failureDetail = null
        job = scope.launch {
            try {
                val next = withContext(Dispatchers.IO) { viewModel.captureMainPushReference(id) }
                ensureActive()
                if (visibility.visible && generation == visibility.generation) measured = next
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                error = context.getString(R.string.sse_main_failed)
                failureDetail = failure.message
            } finally { job = null }
        }
    }
    val chart: @Composable (Modifier) -> Unit = { bounds ->
        if (directions != null && snapshot != null && site != null) {
            val (from, to) = directions
            val command = PushToGuidance.compute(from.altitudeDeg, from.azimuthDeg, to.altitudeDeg, to.azimuthDeg, snapshot.fieldDeg)
            LivePushChart(from, to, site, snapshot.at, snapshot.fieldDeg, command, false, prefs.axes, false, bounds,
                onExpand = if (expanded) null else ({ expanded = true }))
        }
    }
    val actions: @Composable () -> Unit = {
        if (snapshot != null) {
            val time = DateFormat.getTimeInstance().format(Date.from(snapshot.at))
            Text(stringResource(R.string.sse_main_last, time), style = MaterialTheme.typography.labelMedium, color = pushSecondaryText)
            if (result != null) {
                Text(stringResource(R.string.sse_main_separation, PushToGuidance.formatDegrees(result.separationDeg)))
                if (result.inExposure) Text(stringResource(R.string.sse_main_field_hit), color = pushVerifiedText)
            } else Text(stringResource(R.string.sse_main_position, snapshot.observation.direction.raDeg / 15, snapshot.observation.direction.decDeg))
        }
        if (site == null && target != null && snapshot != null) {
            Text(stringResource(R.string.sse_main_site_needed), color = pushSecondaryText)
            TextButton(onClick = { siteDialog = true }) { Text(stringResource(R.string.wf_observer_site)) }
        }
        if (job != null) {
            Text(stringResource(R.string.sse_main_solving))
            TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.wfp_cancel)) }
        } else {
            if (blocker != null) Text(blocker, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (snapshot == null && error == null) Text(stringResource(R.string.sse_main_first))
            if (blocker == stringResource(R.string.sse_main_optics_needed)) {
                OutlinedButton(onClick = { opticsDialog = true }) { Text(stringResource(R.string.wfc_main_optics)) }
            } else if (blocker == stringResource(R.string.precision_goto_need_d50) && onPlateSolve != null) {
                OutlinedButton(onClick = onPlateSolve) { Text(stringResource(R.string.plate_solve)) }
            } else Button(enabled = !blocked && cameraId != null && visibility.visible, onClick = ::measure,
                modifier = Modifier.testTag("main-push-measure")) {
                Text(stringResource(if (snapshot == null) R.string.sse_main_capture else R.string.sse_main_retake))
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        mountControls(snapshot?.observation?.takeIf { fresh && !blocked && !covered && visibility.visible })
    }
    PushToTaskScaffold(targetName.ifBlank { stringResource(R.string.sse_find_with_scope) }, ::back,
        onChooseTarget = if (returnTargetName != null) onBack else ({ picking = true }), onSettings = { settings = !settings },
        changeTargetLabel = if (returnTargetName != null) R.string.sse_recovery_original
            else if (target == null) R.string.push_to_pick_target else R.string.push_to_change_target) { padding ->
        if (expanded && !settings && directions != null) {
            ExpandedPushGuide(Modifier.padding(padding).fillMaxSize(), chart, actions)
        } else Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (settings) {
                settingsContent()
                GuideDisplayOptions(prefs)
                TextButton(onClick = { opticsDialog = true }) { Text(stringResource(R.string.wfc_main_optics)) }
                TextButton(onClick = { siteDialog = true }) { Text(stringResource(R.string.wf_observer_site)) }
                failureDetail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            } else {
                if (directions != null) {
                    Text(stringResource(R.string.sse_main_chart_label), style = MaterialTheme.typography.labelLarge)
                    chart(Modifier.fillMaxWidth().height(220.dp))
                }
                actions()
            }
        }
    }
}
