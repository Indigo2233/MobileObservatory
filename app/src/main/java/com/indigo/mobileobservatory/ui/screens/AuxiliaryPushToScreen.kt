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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.*
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.pointing.*
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlinx.coroutines.*
import java.time.Instant

/** Snapshot push-to: USB delivery brackets and continuous optical motion, never an unfixed IMU. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuxiliaryPushToScreen(viewModel: CameraViewModel, target: SkyDirection?, targetName: String,
    onBack: () -> Unit, onCalibration: () -> Unit,
    opticsConfiguration: PointingOpticsConfiguration? = null,
    sourceOptions: @Composable () -> Unit = {}, onTargetChanged: ((CatalogObject) -> Unit)? = null,
    onCheckStar: ((CatalogObject) -> Unit)? = null, returnTargetName: String? = null, solarBody: PushSolarBody? = null) {
    require(target == null || target.epoch == SkyEpoch.J2000)
    fun goalAt(at: Instant, observer: ObserverSite) = solarBody?.position(at, observer) ?: requireNotNull(target).let {
        EquatorialCoordinates(it.raDeg, it.decDeg)
    }
    val ephemerisMargin = if (solarBody != null) PushSolarBody.MARGIN_DEG else 0.0
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = viewModel.pointingRepository
    val relationships by repository.relationships.collectAsStateWithPageLifecycle()
    val connection by viewModel.guideConnectionState.collectAsStateWithPageLifecycle()
    val guiding by viewModel.guideRunning.collectAsStateWithPageLifecycle()
    val guideCalibration by viewModel.guideCalibrating.collectAsStateWithPageLifecycle()
    val guideStarting by viewModel.guideAutoStarting.collectAsStateWithPageLifecycle()
    val exposing by viewModel.guideExposing.collectAsStateWithPageLifecycle()
    val auxiliaryBusy by viewModel.auxiliaryCaptureBusy.collectAsStateWithPageLifecycle()
    val guideInUse = guiding || guideCalibration || guideStarting
    val referenceReady by viewModel.guideReferenceReady.collectAsStateWithPageLifecycle()
    val settingBusy by viewModel.guideGainWriteInProgress.collectAsStateWithPageLifecycle()
    val exposureUs by viewModel.guideExposureUs.collectAsStateWithPageLifecycle()
    val motion by viewModel.auxiliaryOpticalMotion.collectAsStateWithPageLifecycle()
    val displayPrefs = rememberGuideDisplayPreferences()
    var chartExpanded by rememberSaveable { mutableStateOf(false) }
    val primary = remember { OpticalIdentity("telescope", "axis", "primary") }
    val verification = remember { PushToVerificationSession(VerificationPolicy(maxClockUncertaintyMs = 15_000.0)) }
    var verificationState by remember { mutableStateOf(verification.state) }
    val savedSite = rememberSavedObserverSite()
    var site by remember { mutableStateOf(savedSite?.site) }
    var siteFailure by remember { mutableStateOf<String?>(null) }
    var showSite by rememberSaveable { mutableStateOf(false) }
    var trackingSky by rememberSaveable { mutableStateOf(false) }
    var options by rememberSaveable { mutableStateOf(false) }
    var chooseTarget by rememberSaveable { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var solving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var snapshot by remember { mutableStateOf<AuxiliaryStableReference?>(null) }
    var snapshotEpoch by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempts by remember { mutableStateOf(0) }
    var failedField by remember { mutableStateOf<OpticalFrameStability?>(null) }
    var nowElapsed by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var nowUtc by remember { mutableStateOf(System.currentTimeMillis()) }
    val cameraId = viewModel.auxiliaryReferenceCameraId()
    val relation = relationships.filter { it.valid && it.source.deviceId == cameraId &&
        it.source.opticalPathId == "secondary" && it.target == primary }.maxByOrNull { it.version }
    val calibrationKey = relation?.let { "${it.id}:${it.version}:${it.source}:${it.sourceParity}:${it.sourceIntrinsicsFingerprint}" }.orEmpty()
    val endpoint = if (opticsConfiguration?.primary?.mode == FovInstrumentMode.EYEPIECE)
        PointingOpticsEndpoint.EYEPIECE else PointingOpticsEndpoint.SENSOR
    val configuredField = opticsConfiguration?.verificationField(PointingOpticsSelection(OpticsTrainId.PRIMARY, endpoint))
    val signature = "$target|$solarBody|$targetName|$cameraId|$trackingSky|$configuredField"
    var showMissed by rememberSaveable(signature, calibrationKey) { mutableStateOf(false) }
    var recoveryAtEntry by remember(signature, calibrationKey, site) { mutableStateOf(EyepieceFixState.FIRST) }
    var lastRecoveryFixMs by remember(signature, calibrationKey, site) { mutableStateOf<Long?>(null) }
    var editEyepiece by rememberSaveable { mutableStateOf(false) }
    val visibility = rememberPushCaptureVisibility {
        job?.cancel()
        armed = false
        snapshotEpoch = null
        snapshot = null
        lastRecoveryFixMs = null
        recoveryAtEntry = EyepieceFixState.FIRST
        failedField = null
        verification.retry(SystemClock.elapsedRealtime())
        verificationState = verification.state
        viewModel.setAuxiliaryMotionMonitoring(false)
    }
    val foreground = visibility.visible
    fun capturePanelOpen() = showMissed || editEyepiece || options || chooseTarget || showSite
    LaunchedEffect(capturePanelOpen()) {
        if (capturePanelOpen() && solving) {
            verification.abandonCapture(SystemClock.elapsedRealtime())
            verificationState = verification.state
            job?.cancel()
        }
    }

    LaunchedEffect(foreground, savedSite?.site) {
        if (!foreground) return@LaunchedEffect
        site = savedSite?.site
        siteFailure = null
        if (savedSite?.origin != "manual" && PhoneSiteProvider.hasPermission(context)) {
            try { site = PhoneSiteProvider.currentSite(context) }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { siteFailure = failure.message }
        }
    }
    fun cancelCapture() {
        job?.cancel()
        armed = false
        verification.abandonCapture(SystemClock.elapsedRealtime())
        verification.requestReference()
        verificationState = verification.state
    }
    fun back() {
        if (showSite) showSite = false else if (showMissed) showMissed = false else if (chooseTarget) chooseTarget = false
        else if (options) options = false else if (chartExpanded) chartExpanded = false else { cancelCapture(); onBack() }
    }
    BackHandler(enabled = foreground, onBack = ::back)
    DisposableEffect(Unit) { onDispose { job?.cancel(); viewModel.setAuxiliaryMotionMonitoring(false) } }
    val canMonitor = foreground && !capturePanelOpen() && !guideInUse && (exposing || solving) && (!auxiliaryBusy || solving) &&
        !settingBusy && referenceReady && relation != null
    LaunchedEffect(site, cameraId, trackingSky, canMonitor, visibility.generation, target) {
        job?.cancel(); snapshotEpoch = null; verification.requestReference()
        val observer = site
        viewModel.setAuxiliaryMotionMonitoring(canMonitor && observer != null && target != null, observer, trackingSky)
        if (!canMonitor) armed = false
    }
    LaunchedEffect(signature, calibrationKey) {
        job?.cancel(); verification.setTask(signature, calibrationKey); snapshotEpoch = null; attempts = 0; failedField = null
        verificationState = verification.state
    }

    fun fieldFor(estimate: PointingEstimate, observer: ObserverSite): VerificationField {
        val field = configuredField ?: return VerificationField()
        if (field.circleDiameterDeg != null) return field
        val pa = estimate.imageUpPositionAngleDeg
            ?: return VerificationField(circleDiameterDeg = minOf(requireNotNull(field.widthDeg), requireNotNull(field.heightDeg)))
        val pose = SkyPose.fromSolution(estimate.direction, pa)
        val upDirection = (pose.forward + pose.up * .001).unit().direction()
        val instant = Instant.ofEpochMilli(estimate.absoluteUtcMs)
        val center = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(estimate.direction.raDeg,
            estimate.direction.decDeg), instant, observer, null)
        val up = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(upDirection.raDeg, upDirection.decDeg), instant, observer, null)
        val offset = PushToGuidance.fieldOffsets(center.altitudeDeg, center.azimuthDeg, up.altitudeDeg, up.azimuthDeg)
            ?: return VerificationField()
        return field.copy(altitudeUpRollDeg = Math.toDegrees(kotlin.math.atan2(offset.first, offset.second)))
    }

    fun capture(manual: Boolean) {
        val observer = site ?: return
        if (target == null) return
        if (capturePanelOpen() || !visibility.visible) return
        if (solving || guideInUse || auxiliaryBusy || settingBusy || !referenceReady || !exposing) return
        val current = viewModel.tickAuxiliaryMotion(SystemClock.elapsedRealtime())
        verification.observeMotion(current.epoch, current.phase, SystemClock.elapsedRealtime())
        if (manual) { attempts = 0; failedField = null; verification.retry(SystemClock.elapsedRealtime()); armed = true }
        val ticket = verification.beginCapture(SystemClock.elapsedRealtime(), allowMovingDebug = manual) ?: return
        if (failedField == null) failedField = current.stableFrame
        attempts++; solving = true; error = null
        val expectedCalibration = calibrationKey
        job = scope.launch {
            try {
                val result = viewModel.captureAuxiliaryStableReference(observer, trackingSky)
                coroutineContext.ensureActive()
                if (!visibility.visible || capturePanelOpen()) return@launch
                snapshot = result
                val observation = result.observation
                val currentMotion = viewModel.tickAuxiliaryMotion(SystemClock.elapsedRealtime())
                snapshotEpoch = currentMotion.epoch.takeIf { currentMotion.reliable && currentMotion.phase == MotionPhase.STILL &&
                    result.stability.motionUpperBoundDeg <= .02 }
                verification.observeMotion(currentMotion.epoch, currentMotion.phase, SystemClock.elapsedRealtime())
                val currentRelation = repository.relationshipFor(observation, primary)
                val estimate = currentRelation?.estimate(observation, primary)
                if (estimate == null || currentRelation != relation || expectedCalibration != calibrationKey) {
                    verification.fail(ticket, SystemClock.elapsedRealtime(), "calibration_changed")
                    error = context.getString(R.string.wfa_push_calibrate); armed = false
                } else {
                    val instant = Instant.ofEpochMilli(observation.stamp.utcMidpointMs)
                    val axis = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(estimate.direction.raDeg,
                        estimate.direction.decDeg), instant, observer, null)
                    val goal = CoordinateTransform.j2000ToTopocentric(goalAt(instant, observer), instant, observer, null)
                    val timingError = observation.stamp.clockUncertaintyMs * .0042 / 1000
                    val proof = OpticalVerificationEvidence(observation.stamp.elapsedMidpointMs,
                        observation.stamp.elapsedMidpointMs - observation.stamp.clockUncertaintyMs,
                        observation.stamp.elapsedMidpointMs + observation.stamp.clockUncertaintyMs,
                        axis.altitudeDeg, axis.azimuthDeg, goal.altitudeDeg, goal.azimuthDeg,
                        estimate.uncertaintyDeg + result.stability.motionUpperBoundDeg + timingError + ephemerisMargin,
                        expectedCalibration, true, true, result.stability.motionUpperBoundDeg,
                        observation.stamp.clockUncertaintyMs.toDouble(), currentRelation.valid)
                    if (verification.complete(ticket, proof, fieldFor(estimate, observer), SystemClock.elapsedRealtime())) {
                        lastRecoveryFixMs = proof.earliestObservedElapsedMs
                        snapshotEpoch = currentMotion.epoch; attempts = 0; failedField = null; repository.publish(observation, primary)
                    } else error = context.getString(R.string.wfa_push_fresh_required)
                }
            } catch (timeout: TimeoutCancellationException) {
                verification.fail(ticket, SystemClock.elapsedRealtime(), "capture_timeout")
                error = viewModel.auxiliaryCalibrationFailure(timeout)
            } catch (cancel: CancellationException) {
                verification.fail(ticket, SystemClock.elapsedRealtime(), "capture_cancelled"); throw cancel
            } catch (t: Throwable) {
                verification.fail(ticket, SystemClock.elapsedRealtime(), "solve_failed")
                error = viewModel.auxiliaryCalibrationFailure(t)
            } finally { solving = false; verificationState = verification.tick(SystemClock.elapsedRealtime()) }
        }
    }
    val latestCapture by rememberUpdatedState<(Boolean) -> Unit>(::capture)
    LaunchedEffect(foreground, visibility.generation, signature, calibrationKey) {
        if (!foreground) return@LaunchedEffect
        while (isActive) {
            nowElapsed = SystemClock.elapsedRealtime(); nowUtc = System.currentTimeMillis()
            val value = viewModel.tickAuxiliaryMotion(nowElapsed)
            verification.observeMotion(value.epoch, value.phase, nowElapsed)
            if (armed && !solving && attempts > 0 && value.phase == MotionPhase.STILL && value.reliable) {
                val sample = value.stableFrame
                val baseline = failedField
                if (baseline != null && value.changedFieldSince(baseline, trackingSky)) {
                    attempts = 0
                    failedField = null
                    verification.retry(nowElapsed)
                } else if (sample != null && baseline?.captureGeneration != sample.captureGeneration) {
                    // A fresh SDK stream cannot be compared with the exhausted stream.
                    // Keep its first settled frame as the baseline for subsequent pushes.
                    failedField = sample
                }
            }
            verificationState = verification.tick(nowElapsed)
            if (target != null && armed && !solving && attempts < 5 && relation != null && configuredField != null &&
                value.reliable && value.phase == MotionPhase.STILL && verificationState.needsReference &&
                verificationState.phase != VerificationPhase.RETRY_LIMIT) latestCapture(false)
            delay(200)
        }
    }

    val sourceObservation = snapshot?.observation
    val estimate = sourceObservation?.let { repository.relationshipFor(it, primary)?.estimate(it, primary) }
    val fresh = canMonitor && sourceObservation != null && snapshotEpoch == motion.epoch && motion.reliable && motion.phase == MotionPhase.STILL &&
        nowElapsed - (sourceObservation.stamp.elapsedMidpointMs - sourceObservation.stamp.clockUncertaintyMs) in 0..10_000
    val axisDirection = estimate?.direction
    val instant = if (trackingSky) Instant.ofEpochMilli(nowUtc) else Instant.ofEpochMilli(sourceObservation?.stamp?.utcMidpointMs ?: nowUtc)
    val horizontal = axisDirection?.let { p -> site?.let { CoordinateTransform.j2000ToTopocentric(
        EquatorialCoordinates(p.raDeg, p.decDeg), instant, it, null) } }
    val targetHorizontal = remember(target, solarBody, site, nowUtc / 1000) {
        if (target == null) null else site?.let { observer ->
            val at = Instant.ofEpochMilli(nowUtc)
            CoordinateTransform.j2000ToTopocentric(goalAt(at, observer), at, observer, null)
        }
    }
    val visibleProof = verificationState.isVerified && fresh && estimate != null && relation != null &&
        horizontal != null && targetHorizontal != null && site?.let { observer -> fieldFor(estimate, observer).contains(
            horizontal.altitudeDeg, horizontal.azimuthDeg, targetHorizontal.altitudeDeg, targetHorizontal.azimuthDeg,
            estimate.uncertaintyDeg + ephemerisMargin + requireNotNull(snapshot).stability.motionUpperBoundDeg +
                (nowElapsed - requireNotNull(sourceObservation).stamp.elapsedMidpointMs + sourceObservation.stamp.clockUncertaintyMs) * .0042 / 1000,
            alreadyVerified = true) } == true
    val fieldDeg = configuredField?.circleDiameterDeg ?: configuredField?.let { minOf(it.widthDeg ?: 1.0, it.heightDeg ?: 1.0) } ?: 1.0
    val guidance = if (horizontal != null && targetHorizontal != null) PushToGuidance.compute(horizontal.altitudeDeg,
        horizontal.azimuthDeg, targetHorizontal.altitudeDeg, targetHorizontal.azimuthDeg,
        fieldDeg) else null
    val textColor = MaterialTheme.colorScheme.onBackground
    val eyeReply = key(signature, calibrationKey, motion.epoch) {
        val id = sourceObservation?.id?.takeIf { snapshotEpoch == motion.epoch && motion.reliable && motion.phase == MotionPhase.STILL }
        rememberEyepieceReply(id, fresh, visibleProof)
    }
    val canSample = target != null && connection is ConnectionState.Connected && site != null && referenceReady && exposing &&
        !solving && !settingBusy && !guideInUse && !auxiliaryBusy && exposureUs in 500_000f..5_000_000f
    val stateColor = if (visibleProof) pushVerifiedText else textColor
    val stateText = when {
        guideInUse -> R.string.sse_source_guiding
        solving -> R.string.wf_push_verifying
        auxiliaryBusy -> R.string.sse_source_busy
        connection is ConnectionState.Connected && !exposing -> R.string.wfa_resume_auxiliary
        attempts >= 5 || verificationState.phase == VerificationPhase.RETRY_LIMIT -> R.string.wf_push_retry_limit
        relation == null -> R.string.wfa_push_calibrate
        target == null -> R.string.push_to_pick_target
        configuredField == null -> R.string.wf_push_field_unknown
        visibleProof -> R.string.wf_push_verified
        motion.phase == MotionPhase.MOVING -> R.string.wfa_push_moving
        fresh -> R.string.wf_push_estimated
        else -> R.string.wfa_push_fresh_required
    }
    IrisPageHelp {
        buildString {
            append("SSE auxiliary camera")
            if (targetName.isNotBlank()) append("; target=").append(targetName.singleLineTarget())
            append("; ").append(when {
                showSite -> "observer site"
                showMissed -> "eyepiece recovery"
                editEyepiece -> "eyepiece setup"
                chooseTarget -> "choose target"
                options -> "push settings"
                connection !is ConnectionState.Connected -> "guide camera disconnected"
                else -> context.getString(stateText)
            })
            if (!capturePanelOpen()) {
                append("; sampleEnabled=").append(canSample)
                if (site == null) append("; site unset")
                if (settingBusy) append("; camera settings pending")
                if (exposureUs !in 500_000f..5_000_000f) append("; required exposure 0.5–5 s")
                if (verificationState.rejectionReason.isNotBlank()) append("; reason=").append(verificationState.rejectionReason)
            }
        }
    }
    if (showSite) ObserverSiteDialog(site) { showSite = false }
    fun openRecovery() {
        recoveryAtEntry = eyepieceFixState(lastRecoveryFixMs, nowElapsed, fresh, visibleProof)
        showMissed = true
    }
    if (showMissed) {
        // Sampling pauses in this panel. Describe the last reading, and expire it on the usual clock.
        val recoveryState = eyepieceFixState(lastRecoveryFixMs, nowElapsed,
            recoveryAtEntry == EyepieceFixState.GUIDING, recoveryAtEntry == EyepieceFixState.AT_EYEPIECE)
        EyepieceRecoveryPanel(targetName, site, recoveryState, canSample,
            onMeasure = { showMissed = false; capture(true) },
            onChangeField = if (endpoint == PointingOpticsEndpoint.EYEPIECE && opticsConfiguration != null)
                ({ showMissed = false; cancelCapture(); editEyepiece = true }) else null,
            onRealign = { showMissed = false; cancelCapture(); onCalibration() },
            onCheckStar = onCheckStar?.let { check -> { star -> showMissed = false; cancelCapture(); check(star) } },
            onClose = { showMissed = false },
            guidePosition = target?.let { EquatorialCoordinates(it.raDeg, it.decDeg) }, solarBody = solarBody)
        return
    }
    if (editEyepiece && opticsConfiguration != null) PointingOpticsConfigurationSheet(
        opticsConfiguration.primaryGeometry, opticsConfiguration.secondaryGeometry,
        onOpticalPathInvalidated = { train, reason -> repository.invalidateOpticalPath(train.prefValue(), reason.name) },
        onDismiss = { editEyepiece = false }, initialTrain = OpticsTrainId.PRIMARY,
        terminal = PointingOpticsEndpoint.EYEPIECE, restrictToTrain = true,
        onConfirmed = { editEyepiece = false })
    if (chooseTarget && onTargetChanged != null) {
        PushToTargetPicker(onDismiss = { chooseTarget = false }) { chosen ->
            chooseTarget = false
            onTargetChanged(chosen)
        }
        return
    }
    val display = guidance?.takeIf { fresh }?.let {
        if (visibleProof) it.copy(proximity = GuidanceProximity.ON_TARGET)
        else if (it.proximity == GuidanceProximity.ON_TARGET) it.copy(proximity = GuidanceProximity.NEAR) else it
    }
    GuideHaptics(displayPrefs.haptics && foreground && !capturePanelOpen(), display?.proximity)
    val liveChart: @Composable (Modifier, Boolean) -> Unit = { bounds, expanded ->
        val observer = site
        if (observer != null && targetHorizontal != null) {
            val at = Instant.ofEpochMilli(nowUtc)
            if (horizontal != null && display != null) LivePushChart(horizontal, targetHorizontal, observer, at,
                fieldDeg, display, visibleProof, displayPrefs.axes, configuredField?.circleDiameterDeg != null, bounds,
                onExpand = if (expanded) null else ({ chartExpanded = true }))
            else PushToNightChart(targetHorizontal.altitudeDeg, targetHorizontal.azimuthDeg, targetHorizontal.altitudeDeg,
                targetHorizontal.azimuthDeg, observer, at, bounds, showAxis = false, axes = displayPrefs.axes)
        }
    }
    val sampleActions: @Composable () -> Unit = {
        if (relation == null) OutlinedButton(onClick = { cancelCapture(); onCalibration() }) { Text(stringResource(R.string.wfa_title)) }
        if (site == null) {
            siteFailure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(onClick = { showSite = true }) { Text(stringResource(R.string.wf_observer_site)) }
        }
        if (solving) TextButton(onClick = ::cancelCapture) { Text(stringResource(R.string.wfp_cancel)) }
        else Button(onClick = { capture(true) }, enabled = canSample) {
            Text(stringResource(R.string.wfa_push_sample))
        }
        if (eyeReply && endpoint == PointingOpticsEndpoint.EYEPIECE && !solving)
            TextButton(onClick = ::openRecovery) { Text(stringResource(R.string.sse_missed)) }
    }
    PushToTaskScaffold(title = targetName.ifBlank { stringResource(R.string.sse_find_with_scope) },
        onBack = ::back, onChooseTarget = if (returnTargetName != null) ({ cancelCapture(); onBack() }) else onTargetChanged?.let { { cancelCapture(); chooseTarget = true } },
        onSettings = { options = !options },
        changeTargetLabel = if (returnTargetName != null) R.string.sse_recovery_original
            else if (target == null) R.string.push_to_pick_target else R.string.push_to_change_target) { padding ->
        if (chartExpanded && !options && targetHorizontal != null) {
            ExpandedPushGuide(Modifier.padding(padding).fillMaxSize(), chart = { bounds -> liveChart(bounds, true) }) {
                Text(stringResource(stateText), color = stateColor)
                sampleActions()
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        } else Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (options) {
                sourceOptions()
                if (target != null && endpoint == PointingOpticsEndpoint.EYEPIECE && relation != null) {
                    TextButton(onClick = { options = false; openRecovery() }) { Text(stringResource(R.string.sse_missed)) }
                }
                TextButton(onClick = { showSite = true }) { Text(stringResource(R.string.wf_observer_site)) }
                GuideDisplayOptions(displayPrefs)
                Text(stringResource(R.string.wfa_exposure), color = textColor)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(.5f, 1f, 2f).forEach { seconds -> FilterChip(
                        kotlin.math.abs(exposureUs / 1_000_000f - seconds) < .01f,
                        { cancelCapture(); viewModel.setGuideExposure(seconds * 1_000_000f, onlyIfIdle = true) },
                        enabled = !solving && !guideInUse && !settingBusy && !auxiliaryBusy,
                        label = { Text("${seconds}s") }) }
                }
                Row { Checkbox(trackingSky, { cancelCapture(); trackingSky = it }); Text(stringResource(R.string.wfp_tracking), color = textColor) }
                Text(stringResource(R.string.wfa_push_policy), color = textColor, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.wfa_push_source), color = textColor)
                Text(stringResource(stateText), color = stateColor, style = MaterialTheme.typography.titleMedium)
                if (fresh && display != null) {
                    liveChart(Modifier.fillMaxWidth().height(240.dp), false)
                    Text(stringResource(R.string.wfa_push_primary_axis), color = textColor)
                }
                sampleActions()
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
