package com.indigo.mobileobservatory.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.findActivityOrNull
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PhoneCameraCapability
import com.indigo.mobileobservatory.camera.PhoneLensRole
import com.indigo.mobileobservatory.camera.PhoneManualExposure
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.pointing.Direction3
import com.indigo.mobileobservatory.pointing.GuidanceProximity
import com.indigo.mobileobservatory.pointing.MotionPhase
import com.indigo.mobileobservatory.pointing.PhoneCaptureAttempt
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.pointing.PhoneSkyAttitudeSource
import com.indigo.mobileobservatory.pointing.PhoneSkySolveStage
import com.indigo.mobileobservatory.pointing.PhoneSolveCaptureLadder
import com.indigo.mobileobservatory.pointing.PushToAutoSolve
import com.indigo.mobileobservatory.pointing.PushToGuidance
import com.indigo.mobileobservatory.pointing.QuickPushAlignment
import com.indigo.mobileobservatory.pointing.QuickPushAlignmentStore
import com.indigo.mobileobservatory.pointing.SkyDirection
import com.indigo.mobileobservatory.pointing.SkyAttitudeFix
import com.indigo.mobileobservatory.pointing.StarExtractionResult
import com.indigo.mobileobservatory.pointing.WideFieldSolveResult
import com.indigo.mobileobservatory.pointing.PointingRepository
import com.indigo.mobileobservatory.pointing.PointingEstimate
import com.indigo.mobileobservatory.pointing.OpticalIdentity
import com.indigo.mobileobservatory.pointing.ImageParity
import com.indigo.mobileobservatory.pointing.hasCurrentPhoneImageAxes
import com.indigo.mobileobservatory.pointing.canCheckRemount
import com.indigo.mobileobservatory.pointing.remountKey
import com.indigo.mobileobservatory.pointing.remountForSelectedLens
import com.indigo.mobileobservatory.pointing.PushToVerificationSession
import com.indigo.mobileobservatory.pointing.PushToVerificationState
import com.indigo.mobileobservatory.pointing.VerificationPhase
import com.indigo.mobileobservatory.pointing.VerificationField
import com.indigo.mobileobservatory.pointing.OpticalVerificationEvidence
import com.indigo.mobileobservatory.pointing.VerificationTicket
import com.indigo.mobileobservatory.pointing.SkyPose
import com.indigo.mobileobservatory.pointing.SkyVector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.time.Instant


private enum class PushCameraAction { TEST_SKY, DIAGNOSTIC, ALIGN, RESTORE_ACCESS }

// Leave a margin for refraction near the geometric horizon.
internal fun pushTargetBelowHorizon(altitudeDeg: Double?) = altitudeDeg != null && altitudeDeg < -1.0

@Composable
internal fun PushToNightBrightness(window: Window?, active: Boolean) {
    // MainActivity owns KEEP_SCREEN_ON. Daylight alignment uses the user's normal brightness.
    if (active && window != null) DisposableEffect(window) {
        val previous = window.attributes.screenBrightness
        val dim = if (previous < 0f) 0.16f else minOf(previous, 0.16f)
        if (previous != dim) window.attributes = window.attributes.apply { screenBrightness = dim }
        onDispose {
            if (previous != dim && window.attributes.screenBrightness == dim) {
                window.attributes = window.attributes.apply { screenBrightness = previous }
            }
        }
    }
}

@Composable
internal fun PushToTrialActions(hasPhoto: Boolean, attempted: Boolean, solving: Boolean,
                               onAlign: () -> Unit, onTest: () -> Unit, blankSky: Boolean = false) {
    val alignFirst = hasPhoto && (!blankSky || solving)
    val alignLabel = stringResource(if (blankSky && !solving) R.string.sse_daylight_align else R.string.sse_align)
    val testLabel = stringResource(if (attempted) R.string.sse_test_again else R.string.sse_test_sky)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Button(onClick = if (alignFirst) onAlign else onTest, enabled = alignFirst || !solving,
            modifier = Modifier.fillMaxWidth().testTag(if (alignFirst) "sse-align" else "sse-test-sky")) {
            Text(if (alignFirst) alignLabel else testLabel)
        }
        if (!solving) {
            TextButton(onClick = if (alignFirst) onTest else onAlign,
                modifier = Modifier.testTag(if (alignFirst) "sse-test-sky" else "sse-align")) {
                Text(if (alignFirst) testLabel else alignLabel)
            }
        }
    }
}

internal data class QuickAxisReading(
    val direction: SkyDirection,
    val observedUtc: Instant,
    val observedElapsedMs: Long,
    val motionEpoch: Long,
    val taskSignature: String,
    val guideRay: com.indigo.mobileobservatory.pointing.QuickGuideRay? = null
) {
    fun freshAt(elapsedMs: Long) = elapsedMs - observedElapsedMs in 0L until QuickPushAlignment.MAX_AGE_MS
    fun matches(task: String, epoch: Long) = task == taskSignature && epoch == motionEpoch
}

/** Keep the observer's pending answer separate from the short-lived direction arrow. */
@Composable
internal fun <T> rememberEyepieceReply(reading: T?, fresh: Boolean, near: Boolean): Boolean {
    var offered by remember(reading) { mutableStateOf(false) }
    if (fresh) SideEffect { offered = near }
    return reading != null && (if (fresh) near else offered)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PushToScreen(
    onBack: () -> Unit,
    initialTargetName: String? = null,
    targetRaHours: Double = 5.588,
    targetDecDeg: Double = -5.391,
    onTargetChanged: (CatalogObject) -> Unit = {},
    pointingRepository: PointingRepository? = null,
    onCalibration: () -> Unit = {},
    verificationField: VerificationField? = null,
    opticsConfiguration: com.indigo.mobileobservatory.astro.PointingOpticsConfiguration? = null,
    sourceOptions: @Composable () -> Unit = {},
    onCheckStar: ((CatalogObject) -> Unit)? = null,
    returnTargetName: String? = null,
    initialSolarBody: PushSolarBody? = null,
    onRemountCheck: ((relationshipId: String, cameraId: String) -> Unit)? = null,
    calibrationPageOpen: Boolean = false
) {
    val context = LocalContext.current
    val displayPrefs = rememberGuideDisplayPreferences()
    var chartExpanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val source = remember { PhoneSkyAttitudeSource(context) }
    val uiUpdateGate = remember(source) { PushToUiUpdateGate() }
    val repository = remember(pointingRepository, context) { pointingRepository ?: PointingRepository(context.applicationContext) }
    val relationships by repository.relationships.collectAsStateWithPageLifecycle()
    val handEyes by repository.handEyes.collectAsStateWithPageLifecycle()
    val opticalAxis = remember { OpticalIdentity("telescope", "axis", "primary") }
    val verification = remember { PushToVerificationSession() }
    var verificationState by remember { mutableStateOf(PushToVerificationState()) }
    var axisEstimate by remember { mutableStateOf<PointingEstimate?>(null) }
    var calibrationMismatch by remember { mutableStateOf(false) }
    var solveJob by remember { mutableStateOf<Job?>(null) }
    var clockUtcMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var clockElapsedMs by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    val capturePrefs = remember { PushToCapturePrefs(context) }
    val quickStore = remember(context) { QuickPushAlignmentStore(context.applicationContext) }
    val opticsPrefs = remember { context.getSharedPreferences("mobile_observatory", android.content.Context.MODE_PRIVATE) }
    var calibratedCameraId by remember { mutableStateOf(opticsPrefs.getString("pointing_camera_lens_id", null)) }
    DisposableEffect(opticsPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "pointing_camera_lens_id") calibratedCameraId = prefs.getString(key, null)
        }
        opticsPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { opticsPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var currentFix by remember { mutableStateOf<SkyAttitudeFix?>(null) }
    var site by remember { mutableStateOf<ObserverSite?>(null) }
    var siteFailure by remember { mutableStateOf<String?>(null) }
    val sharedSite = rememberSavedObserverSite()
    LaunchedEffect(sharedSite?.site) { sharedSite?.site?.let { site = it } }
    var cameras by remember { mutableStateOf<List<PhoneCameraCapability>>(emptyList()) }
    var selectedCameraId by rememberSaveable {
        mutableStateOf(calibratedCameraId ?: capturePrefs.load()?.cameraId?.takeIf { quickStore.load(it) != null })
    }
    var appliedCameraId by remember { mutableStateOf<String?>(null) }
    var exposureSeconds by rememberSaveable { mutableFloatStateOf(1f) }
    var iso by rememberSaveable { mutableFloatStateOf(1600f) }
    var autoIso by rememberSaveable { mutableStateOf(true) }
    var preferRaw by rememberSaveable { mutableStateOf(true) }
    var burstFrameCount by rememberSaveable { mutableFloatStateOf(1f) }
    var cameraMenuOpen by remember { mutableStateOf(false) }
    var solving by remember { mutableStateOf(false) }
    var sessionArmed by remember { mutableStateOf(false) }
    var motionPhase by remember { mutableStateOf(MotionPhase.STILL) }
    var captureDue by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }
    var diagnosticStatus by remember { mutableStateOf("") }
    var showDiagnostic by remember { mutableStateOf(false) }
    var singleTrial by remember { mutableStateOf(false) }
    var showDiagnosticDetails by remember { mutableStateOf(false) }
    var diagnosticSolution by remember { mutableStateOf<WideFieldSolveResult?>(null) }
    val lastSolveForIris = if (LocalIrisPageContext.current != null) remember { mutableStateOf<String?>(null) } else null
    var verificationFailure by remember { mutableStateOf("") }
    var capturedFrame by remember { mutableStateOf<FrameData?>(null) }
    var extraction by remember { mutableStateOf<StarExtractionResult?>(null) }
    var captureOrientation by remember { mutableStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showSiteDialog by rememberSaveable { mutableStateOf(false) }
    var showQuickAlignment by rememberSaveable { mutableStateOf(false) }
    var pendingCameraAction by rememberSaveable { mutableStateOf<PushCameraAction?>(null) }
    val quickFlow = remember(selectedCameraId) { selectedCameraId?.let(quickStore::observe) ?: kotlinx.coroutines.flow.flowOf(null) }
    val storedQuick = remember(selectedCameraId) { selectedCameraId?.let(quickStore::load) }
    val quickAlignment by quickFlow.collectAsState(initial = storedQuick)
    var alignmentRevision by rememberSaveable { mutableStateOf(0L) }
    var quickReading by remember { mutableStateOf<QuickAxisReading?>(null) }
    val sessionMetrics = remember { com.indigo.mobileobservatory.pointing.PhonePushSessionMetrics() }
    fun batteryPercent() = (context.getSystemService(android.content.Context.BATTERY_SERVICE) as? android.os.BatteryManager)
        ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    var hasSingleSkyFix by remember { mutableStateOf(false) }
    var testMirrored by rememberSaveable(selectedCameraId) { mutableStateOf(false) }
    var cameraListReady by remember { mutableStateOf(false) }
    var hasRearCamera by remember { mutableStateOf(false) }
    var needsSingleFrameVerification by remember { mutableStateOf(false) }
    var previousProximity by remember { mutableStateOf<GuidanceProximity?>(null) }
    var showTargetSheet by remember { mutableStateOf(false) }
    var targetName by rememberSaveable { mutableStateOf(initialTargetName.orEmpty()) }
    var selectedRaHours by rememberSaveable { mutableDoubleStateOf(targetRaHours) }
    var selectedDecDeg by rememberSaveable { mutableDoubleStateOf(targetDecDeg) }
    var solarBody by rememberSaveable { mutableStateOf(initialSolarBody) }
    fun targetAt(at: Instant, observer: ObserverSite?) = solarBody?.position(at, observer)
        ?: EquatorialCoordinates(selectedRaHours * 15.0, selectedDecDeg)
    var fieldConfirmed by rememberSaveable { mutableStateOf(false) }
    var fieldShape by rememberSaveable { mutableStateOf("circle") }
    var fieldWidth by rememberSaveable { mutableStateOf("1.0") }
    var fieldHeight by rememberSaveable { mutableStateOf("1.0") }
    var fieldDialog by remember { mutableStateOf(false) }
    var opticsDialog by rememberSaveable { mutableStateOf(false) }
    var localOptics by remember { mutableStateOf(com.indigo.mobileobservatory.astro.PointingOpticsConfiguration.load(
        com.indigo.mobileobservatory.astro.AndroidOpticsPrefs(opticsPrefs))) }
    val workingOptics = opticsConfiguration ?: localOptics

    val configuredCamera = cameras.firstOrNull { it.cameraId == selectedCameraId }
    val selectedLensKey = configuredCamera?.let {
        "${it.logicalParentId ?: it.cameraId}/${it.cameraId}"
    }
    fun lensMatchesSelection(key: String): Boolean = if (configuredCamera?.isPhysicalSubCamera == true)
        key == selectedLensKey else configuredCamera?.let { key.startsWith("${it.openableCameraId}/") } == true
    val actualLensKey = source.latestObservation?.identity?.physicalLensId?.takeIf(::lensMatchesSelection)
    val lensRelationships = relationships.filter { it.valid && it.source.deviceId == "phone" &&
        lensMatchesSelection(it.source.physicalLensId) && (actualLensKey == null || it.source.physicalLensId == actualLensKey) &&
        it.target == opticalAxis }
    val matchingCalibration = lensRelationships.filter { it.sourceIntrinsicsFingerprint.hasCurrentPhoneImageAxes() }.maxByOrNull { it.version }
    val remountChoices = relationships.filter { it.canCheckRemount() && it.target == opticalAxis &&
        lensMatchesSelection(it.source.physicalLensId) && (actualLensKey == null || it.source.physicalLensId == actualLensKey) }
    val remountCandidate = remountChoices.remountForSelectedLens()
    fun calibrationIdentity(value: com.indigo.mobileobservatory.pointing.OpticalCalibration) =
        "${value.id}:${value.version}:${value.source}:${value.sourceParity}:${value.sourceIntrinsicsFingerprint}"
    val calibrationKey = matchingCalibration?.let(::calibrationIdentity).orEmpty()
    val modeKey = "push_quick_for_precision/$selectedCameraId"
    var preferQuick by remember(modeKey, calibrationKey) {
        mutableStateOf(calibrationKey.isNotEmpty() && opticsPrefs.getString(modeKey, null) == calibrationKey)
    }
    val quick = quickAlignment?.takeIf { it.cameraId == selectedCameraId && (matchingCalibration == null || preferQuick) }
    var lastGoodSingle by remember(selectedCameraId, exposureSeconds, iso, autoIso, preferRaw) {
        mutableStateOf<PhoneCaptureAttempt?>(null)
    }
    fun chooseQuick(use: Boolean) {
        preferQuick = use
        opticsPrefs.edit().putString(modeKey, calibrationKey.takeIf { use }).apply()
    }
    val selectedTerminal = when (matchingCalibration?.model) {
        com.indigo.mobileobservatory.pointing.RelationshipModel.FULL_POSE -> com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.SENSOR
        com.indigo.mobileobservatory.pointing.RelationshipModel.AXIS_ONLY -> com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.EYEPIECE
        else -> if (workingOptics.primary.mode == com.indigo.mobileobservatory.astro.FovInstrumentMode.SENSOR)
            com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.SENSOR else com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.EYEPIECE
    }
    val sharedField = workingOptics.verificationField(com.indigo.mobileobservatory.astro.PointingOpticsSelection(
        com.indigo.mobileobservatory.astro.OpticsTrainId.PRIMARY, if (quick != null)
            com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.EYEPIECE else selectedTerminal))
    val configuredField = verificationField ?: if (fieldConfirmed) runCatching {
        if (fieldShape == "circle") VerificationField(circleDiameterDeg = fieldWidth.toDouble())
        else VerificationField(widthDeg = fieldWidth.toDouble(), heightDeg = fieldHeight.toDouble())
    }.getOrNull() else sharedField
    val eyepieceFov = configuredField?.let { it.circleDiameterDeg ?: minOf(it.widthDeg!!, it.heightDeg!!) } ?: 1.0
    fun taskSignature() = "$targetName|$solarBody|$selectedRaHours|$selectedDecDeg|$selectedCameraId|$preferRaw|$configuredField|" +
        "$fieldConfirmed/$fieldShape/$fieldWidth/$fieldHeight|${quick?.recordedUtcMs}|$site"
    var showMissed by rememberSaveable(taskSignature(), calibrationKey) { mutableStateOf(false) }
    var lastRecoveryFixMs by remember(taskSignature(), calibrationKey) { mutableStateOf<Long?>(null) }
    var acceptedAbsoluteEpoch by remember { mutableStateOf<Long?>(null) }
    fun refreshAxisEstimate() {
        if (quick != null) { axisEstimate = null; return }
        val observation = source.latestObservation
        val pose = source.currentPose
        axisEstimate = if (observation != null && lensMatchesSelection(observation.identity.physicalLensId)) {
            if (pose != null) repository.publishPropagated(observation, pose, opticalAxis,
                System.currentTimeMillis(), SystemClock.elapsedRealtime())
            else if (acceptedAbsoluteEpoch == source.motionGate.motionEpoch &&
                SystemClock.elapsedRealtime() - observation.stamp.elapsedMidpointMs in 0..10_000)
                repository.publish(observation, opticalAxis)
            else null
        } else null
    }
    fun fieldForEstimate(estimate: PointingEstimate?, observer: ObserverSite, instant: Instant): VerificationField {
        val field = configuredField ?: return VerificationField()
        if (field.circleDiameterDeg != null) return field
        val imageUp = estimate?.imageUpPositionAngleDeg
        if (estimate == null || imageUp == null) {
            // Every rectangle contains this circle, regardless of unknown image roll.
            return VerificationField(circleDiameterDeg = minOf(field.widthDeg!!, field.heightDeg!!))
        }
        val pose = SkyPose.fromSolution(estimate.direction, imageUp)
        val upDirection = (pose.forward * kotlin.math.cos(Math.toRadians(.01)) + pose.up * kotlin.math.sin(Math.toRadians(.01))).direction()
        val center = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(estimate.direction.raDeg, estimate.direction.decDeg), instant, observer, null)
        val up = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(upDirection.raDeg, upDirection.decDeg), instant, observer, null)
        val offsets = PushToGuidance.fieldOffsets(center.altitudeDeg, center.azimuthDeg, up.altitudeDeg, up.azimuthDeg)
            ?: return VerificationField()
        return field.copy(altitudeUpRollDeg = Math.toDegrees(kotlin.math.atan2(offsets.first, offsets.second)))
    }
    LaunchedEffect(targetName, solarBody, selectedRaHours, selectedDecDeg, selectedCameraId, preferRaw, calibrationKey, configuredField, quick) {
        solveJob?.cancel()
        quickReading = null
        hasSingleSkyFix = false
        verificationFailure = ""
        showDiagnostic = false
        diagnosticSolution = null
        lastSolveForIris?.value = null
        capturedFrame = null
        extraction = null
        calibrationMismatch = false
        verification.setTask(taskSignature(), calibrationKey)
        verificationState = verification.tick(SystemClock.elapsedRealtime())
        source.requestVerification()
        captureDue = true
    }
    LaunchedEffect(site) {
        if (!showDiagnostic) {
            solveJob?.cancel()
            hasSingleSkyFix = false
            quickReading = null
            verification.setTask(taskSignature(), calibrationKey)
            verificationState = verification.state
        }
    }

    fun persistCaptureSettings(cameraId: String?) {
        val id = cameraId ?: return
        capturePrefs.save(
            PushToCaptureSettings(
                cameraId = id,
                exposureSeconds = exposureSeconds.toDouble(),
                iso = iso.toInt(),
                preferRaw = preferRaw,
                autoIso = autoIso,
                burstFrameCount = burstFrameCount.toInt()
            )
        )
    }

    fun applyCameraDefaults(camera: PhoneCameraCapability) {
        source.prepareLens(camera.cameraId, camera.sensorOrientation)
        axisEstimate = null
        acceptedAbsoluteEpoch = null
        verification.requestReference()
        verificationState = verification.state
        val saved = capturePrefs.forLens(camera)
        selectedCameraId = camera.cameraId
        appliedCameraId = camera.cameraId
        if (status == context.getString(R.string.wf_push_camera_unavailable) ||
            status == context.getString(R.string.phone_camera_lens_none)) status = ""
        val range = camera.captureExposureRange()
        exposureSeconds = saved.exposureSeconds.toFloat().coerceIn(range.start, range.endInclusive)
        iso = saved.iso.toFloat().coerceIn(
            (camera.isoRange?.lower ?: 100).toFloat(),
            (camera.isoRange?.upper ?: saved.iso).toFloat()
        )
        autoIso = saved.autoIso
        preferRaw = saved.preferRaw
        burstFrameCount = saved.burstFrameCount.toFloat().coerceIn(1f, 16f)
    }

    fun loadCameras() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        scope.launch {
            val backCameras = withContext(Dispatchers.Default) { PhoneCameraCapability.enumerateBackCameras(context) }
            hasRearCamera = backCameras.isNotEmpty()
            val found = backCameras.filter { it.yuvOutputSizes.isNotEmpty() ||
                (it.supportsManualSensor && it.supportsRaw && it.rawOutputSizes.isNotEmpty()) }
            cameras = found
            cameraListReady = true
            val cameraId = selectPushToCameraId(found.map { it.cameraId }, selectedCameraId, calibratedCameraId,
                capturePrefs.load()?.cameraId, (found.firstOrNull { it.lensRole == PhoneLensRole.MAIN && it.supportsManualSensor }
                    ?: found.firstOrNull { it.lensRole == PhoneLensRole.MAIN })?.cameraId)
            val selected = found.firstOrNull { it.cameraId == cameraId }
            if (selected != null && selected.cameraId != appliedCameraId) applyCameraDefaults(selected)
            if (selected == null) {
                selectedCameraId = null
                appliedCameraId = null
                axisEstimate = null
                status = context.getString(if (found.isEmpty()) R.string.phone_camera_lens_none else R.string.wf_push_camera_unavailable)
            }
        }
    }

    // A newly saved alignment selects its own lens, including when this task was retained.
    LaunchedEffect(calibrationKey) {
        // A new fit on the same lens can have a different actual Camera2 pixel format.
        if (matchingCalibration != null && quick == null && configuredCamera != null &&
            calibratedCameraId == configuredCamera.cameraId) {
            preferRaw = capturePrefs.forLens(configuredCamera).preferRaw
        }
    }
    LaunchedEffect(calibratedCameraId) {
        calibratedCameraId?.let { selectedCameraId = it }
        loadCameras()
    }

    fun loadSite() {
        if (!PhoneSiteProvider.canResolveSite(context)) return
        siteFailure = null
        scope.launch {
            try {
                site = PhoneSiteProvider.currentSite(context)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Exception) {
                siteFailure = t.message ?: context.getString(R.string.phone_location_failed)
            }
        }
    }

    var cameraGranted by remember { mutableStateOf(androidx.core.content.ContextCompat.checkSelfPermission(
        context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var cameraPermissionDenied by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        cameraPermissionDenied = !granted
        if (granted) loadCameras() else pendingCameraAction = null
    }

    val visibility = rememberPushCaptureVisibility {
        sessionMetrics.foreground(false, SystemClock.elapsedRealtime(), batteryPercent())
        solveJob?.cancel()
        source.stop()
        currentFix = null
        axisEstimate = null
        acceptedAbsoluteEpoch = null
        quickReading = null
        hasSingleSkyFix = false
        verification.retry(SystemClock.elapsedRealtime())
        verificationState = verification.state
    }
    val pageVisible = visibility.visible
    fun capturePanelOpen() = showSettings || showTargetSheet || showMissed || showSiteDialog || opticsDialog || fieldDialog
    val panelOpen = capturePanelOpen()
    DisposableEffect(panelOpen) {
        if (panelOpen && solving) {
            verification.abandonCapture(SystemClock.elapsedRealtime())
            verificationState = verification.state
            solveJob?.cancel()
        }
        onDispose {}
    }
    val pointingVisible = pageVisible && !showQuickAlignment
    val latestRefreshAxis by androidx.compose.runtime.rememberUpdatedState { refreshAxisEstimate() }
    DisposableEffect(pointingVisible, visibility.generation) {
        if (pointingVisible) sessionMetrics.foreground(true, SystemClock.elapsedRealtime(), batteryPercent())
        onDispose {
            if (pointingVisible) {
                val now = SystemClock.elapsedRealtime()
                sessionMetrics.foreground(false, now, batteryPercent())
                val summary = sessionMetrics.reading(now)
                if (summary.attempts > 0) com.indigo.mobileobservatory.util.FileLogger.i("PushToSession", summary.toString())
            }
        }
    }
    val quickMotion = quick != null
    val mirroredRetryField by androidx.compose.runtime.rememberUpdatedState(
        quick?.mirrored ?: (matchingCalibration?.sourceParity == ImageParity.MIRRORED))
    var sensorRestart by remember { mutableIntStateOf(0) }
    DisposableEffect(source, pointingVisible, quickMotion, visibility.generation, sensorRestart) {
        source.onFix = { next ->
            if (uiUpdateGate.shouldPublish(SystemClock.elapsedRealtime())) {
                currentFix = next
                latestRefreshAxis()
            }
        }
        source.onMotion = { phase ->
            if (phase != motionPhase) motionPhase = phase
            val due = source.motionGate.autoCaptureDue
            if (due != captureDue) captureDue = due
            val now = SystemClock.elapsedRealtime()
            verification.observeMotion(source.motionGate.motionEpoch, phase, now)
            if (phase != MotionPhase.STILL && verification.state.consecutiveFailures > 0) {
                source.observeRetryField(verification, now, mirroredRetryField)
            }
            verificationState = verification.state
        }
        if (pointingVisible) uiUpdateGate.reset()
        if (pointingVisible && !source.start(quickAlignment = quickMotion)) status = context.getString(R.string.push_to_sensor_unavailable)
        onDispose {
            source.onFix = null
            source.onMotion = null
            source.stop()
            solveJob?.cancel()
            solving = false
            acceptedAbsoluteEpoch = null
            axisEstimate = null
            quickReading = null
            hasSingleSkyFix = false
            verification.retry(SystemClock.elapsedRealtime())
            verificationState = verification.state
        }
    }

    LaunchedEffect(pointingVisible, visibility.generation) {
        if (!pointingVisible) return@LaunchedEffect
        cameraGranted = androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (cameraGranted) loadCameras()
        while (true) {
            clockElapsedMs = SystemClock.elapsedRealtime()
            clockUtcMs = System.currentTimeMillis()
            source.refreshCurrentPose(clockUtcMs)
            if (uiUpdateGate.shouldPublish(clockElapsedMs)) {
                source.latestFix()?.let { currentFix = it }
                latestRefreshAxis()
            }
            motionPhase = source.motionGate.tick(clockElapsedMs)
            verification.observeMotion(source.motionGate.motionEpoch, motionPhase, clockElapsedMs)
            source.observeRetryField(verification, clockElapsedMs, mirroredRetryField)
            verificationState = verification.tick(clockElapsedMs)
            captureDue = source.motionGate.autoCaptureDue
            val wake = listOfNotNull(source.motionGate.nextWakeAtMs, verification.nextWakeAtMs).filter { it > clockElapsedMs }.minOrNull()
            delay(if (wake != null) (wake - clockElapsedMs).coerceIn(50L, 1_000L) else 1_000L)
        }
    }

    PushToNightBrightness(context.findActivityOrNull()?.window, pageVisible && ObservatoryTheme.redNight)

    LaunchedEffect(initialTargetName, initialSolarBody, targetRaHours, targetDecDeg) {
        if (initialTargetName != null) {
            targetName = initialTargetName
            solarBody = initialSolarBody
            selectedRaHours = targetRaHours
            selectedDecDeg = targetDecDeg
        }
    }

    LaunchedEffect(Unit) {
        loadSite()
        delay(1_000)
        sessionArmed = true
    }

    val fix = currentFix ?: SkyAttitudeFix(
        altDeg = 0.0,
        azDeg = 0.0,
        timestampMs = System.currentTimeMillis(),
        sourceId = source.id
    )
    val now = Instant.ofEpochMilli(clockUtcMs)
    val currentGoal = remember(solarBody, selectedRaHours, selectedDecDeg, site, if (solarBody != null) now.epochSecond else 0L) {
        targetAt(now, site)
    }
    val ephemerisMargin = if (solarBody != null) PushSolarBody.MARGIN_DEG else 0.0
    val targetHorizontal = site?.takeIf { targetName.isNotBlank() }?.let { observer ->
        CoordinateTransform.j2000ToTopocentric(
            currentGoal,
            now,
            observer,
            refraction = null
        )
    }
    val targetAlt = targetHorizontal?.altitudeDeg ?: 0.0
    val targetAz = targetHorizontal?.azimuthDeg ?: 0.0
    val belowHorizon = pushTargetBelowHorizon(targetHorizontal?.altitudeDeg)
    val hasMotionSample = source.hasRecentMotionSample(SystemClock.elapsedRealtime())
    val lastQuick = quickReading?.takeIf { quick != null && it.matches(taskSignature(), source.motionGate.motionEpoch) &&
        (motionPhase == MotionPhase.STILL || !hasMotionSample) }
    val freshQuick = lastQuick?.takeIf { it.freshAt(clockElapsedMs) }
    val movingQuick = if (quick != null && motionPhase == MotionPhase.MOVING && freshQuick == null && pageVisible)
        quickReading?.takeIf { it.taskSignature == taskSignature() && it.freshAt(clockElapsedMs) }?.guideRay?.project(
            source.latestObservation, source.currentPose, SystemClock.elapsedRealtime(), hasMotionSample, handEyes)
        else null
    val axisHorizontal = if (quick != null) {
        val direction = freshQuick?.direction ?: movingQuick
        val observer = site
        if (direction != null && observer != null) CoordinateTransform.j2000ToTopocentric(
            EquatorialCoordinates(direction.raDeg, direction.decDeg), freshQuick?.observedUtc ?: now, observer, null)
        else null
    } else axisEstimate?.let { estimate -> site?.let { observer ->
        CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(estimate.direction.raDeg, estimate.direction.decDeg),
            if (estimate.propagated) now else Instant.ofEpochMilli(estimate.absoluteUtcMs), observer, null)
    } }
    val hasAxisEstimate = !belowHorizon && targetHorizontal != null && axisHorizontal != null &&
        (quick != null || matchingCalibration != null && !calibrationMismatch)
    val activeField = site?.let { fieldForEstimate(axisEstimate, it, now) } ?: VerificationField()
    val onTarget = quick == null && verificationState.isVerified && hasAxisEstimate && configuredField != null &&
        activeField.contains(axisHorizontal!!.altitudeDeg, axisHorizontal.azimuthDeg, targetAlt, targetAz,
            axisEstimate!!.uncertaintyDeg + ephemerisMargin, alreadyVerified = true)
    val geometricGuidance = PushToGuidance.compute(
        currentAltDeg = axisHorizontal?.altitudeDeg ?: fix.altDeg,
        currentAzDeg = axisHorizontal?.azimuthDeg ?: fix.azDeg,
        targetAltDeg = targetAlt,
        targetAzDeg = targetAz,
        eyepieceFovDeg = eyepieceFov,
        previousProximity = previousProximity
    )
    val guidance = when {
        onTarget -> geometricGuidance.copy(proximity = GuidanceProximity.ON_TARGET)
        geometricGuidance.proximity == GuidanceProximity.ON_TARGET -> geometricGuidance.copy(proximity = GuidanceProximity.NEAR)
        else -> geometricGuidance
    }
    SideEffect { previousProximity = geometricGuidance.proximity }
    val selectedCamera = cameras.firstOrNull { it.cameraId == selectedCameraId }
    val readyToCapture = cameraGranted && site != null && selectedCamera != null && !solving && !belowHorizon


    fun startSolve(auto: Boolean, forceSingleFrame: Boolean = auto, diagnostic: Boolean = false) {
        val observer = site
        val camera = selectedCamera ?: return
        if (!diagnostic && (observer == null || targetName.isBlank() || belowHorizon)) return
        if (solving || solveJob?.isCompleted == false || showQuickAlignment || !visibility.visible ||
            capturePanelOpen() || (auto && showDiagnostic)) return
        val quickCapture = quick.takeUnless { diagnostic }
        val elapsed = SystemClock.elapsedRealtime()
        if (!diagnostic && quickCapture == null && !source.hasRecentMotionSample(elapsed)) return
        verification.setTask(taskSignature(), calibrationKey)
        verification.observeMotion(source.motionGate.motionEpoch, source.motionGate.phase, elapsed)
        if (!auto && !diagnostic) { verification.retry(elapsed); source.requestVerification() }
        source.observeRetryField(verification, elapsed, quick?.mirrored ?: (matchingCalibration?.sourceParity == ImageParity.MIRRORED))
        val ticket = if (diagnostic) {
            null
        } else {
            verification.beginCapture(elapsed, allowMovingDebug = !auto && quickCapture != null) ?: return
        }
        val captureEpoch = source.motionGate.motionEpoch
        val requestedSignature = taskSignature()
        val captureCalibration = matchingCalibration.takeIf { quick == null }
        val mirrored = quick?.mirrored ?: captureCalibration?.let { it.sourceParity == ImageParity.MIRRORED } ?: testMirrored
        val captureHandEye = if (quickCapture?.mirrored == true)
            handEyes.filter(quickCapture::matchesHandEye).maxByOrNull { it.version }
        else handEyes.filter { captureCalibration != null && it.valid && it.source == captureCalibration.source &&
            it.geometry.parity == captureCalibration.sourceParity &&
            it.geometry.intrinsicsFingerprint == captureCalibration.sourceIntrinsicsFingerprint }.maxByOrNull { it.version }
        if (ticket != null) source.motionGate.consumeAutoCapture()
        if (quickCapture != null) quickReading = null
        captureDue = source.motionGate.autoCaptureDue
        solving = true
        capturedFrame = null
        extraction = null
        diagnosticStatus = ""
        diagnosticSolution = null
        lastSolveForIris?.value = null
        showDiagnosticDetails = false
        showDiagnostic = diagnostic
        singleTrial = diagnostic && forceSingleFrame
        val initialAcquisition = !diagnostic && !hasSingleSkyFix && !needsSingleFrameVerification
        needsSingleFrameVerification = false
        solveJob = scope.launch {
            try {
            val configured = PhoneCaptureAttempt(
                exposureSeconds = exposureSeconds.toDouble(),
                iso = if (autoIso) PhoneManualExposure.ISO_AUTO else iso.toInt(),
                burstFrameCount = if (camera.supportsManualSensor && !forceSingleFrame) burstFrameCount.toInt() else 1
            )
            var attempt = if (diagnostic) configured else PhoneSolveCaptureLadder.firstGuidedAttempt(configured, lastGoodSingle)
            var attemptIndex = 0
            val firstUseTrial = diagnostic && forceSingleFrame
            // Only a geometrically registered burst can help initial acquisition. Each published
            // direction still comes from one fresh exposure. A guided burst never moves the scope.
            val allowAcquisitionBurst = initialAcquisition && source.hasRecentMotionSample(elapsed) &&
                (!mirrored || captureHandEye != null)
            suspend fun expose(settings: PhoneCaptureAttempt, acquisitionBurst: Boolean = false): com.indigo.mobileobservatory.pointing.PhoneSkySolveResult {
                val attemptId = sessionMetrics.begin(SystemClock.elapsedRealtime())
                val shot = source.captureAndSolve(
                    site = observer,
                    exposureSeconds = settings.exposureSeconds, iso = settings.iso, cameraId = camera.cameraId,
                    mirrored = mirrored, handEyeCalibration = captureHandEye,
                    installationRevision = (captureCalibration?.source ?: captureHandEye?.source)?.installationRevision ?: 0,
                    opticsRevision = (captureCalibration?.source ?: captureHandEye?.source)?.opticsRevision ?: 0,
                    preferRaw = preferRaw, burstFrameCount = settings.burstFrameCount,
                    allowAutoExposure = diagnostic || quickCapture != null,
                    updateLivePointing = !diagnostic && quickCapture == null && !acquisitionBurst,
                    quickPointing = quickCapture != null,
                    requireAlignedBurst = acquisitionBurst,
                    discoverTrialParity = firstUseTrial && quickAlignment == null && matchingCalibration == null,
                    onCameraFrame = if (firstUseTrial) { frame, orientation ->
                        capturedFrame = frame
                        captureOrientation = orientation
                    } else null,
                    onCameraBusy = { busy -> sessionMetrics.camera(attemptId, busy, SystemClock.elapsedRealtime()) },
                    onProgress = { stage ->
                        status = context.getString(when (stage) {
                            PhoneSkySolveStage.CAPTURING -> if (acquisitionBurst) R.string.sse_acquiring_burst else R.string.push_to_stage_capturing
                            PhoneSkySolveStage.EXTRACTING_STARS -> R.string.push_to_stage_extracting
                            PhoneSkySolveStage.SOLVING -> R.string.push_to_stage_solving
                            PhoneSkySolveStage.COMPLETE -> R.string.push_to_stage_complete
                        })
                    },
                    onCapture = { frame, stars, orientation ->
                        capturedFrame = frame
                        extraction = stars
                        captureOrientation = orientation
                    },
                    onBurstProgress = { completed, total ->
                        if (total > 1) status = context.getString(R.string.push_to_stage_burst_capturing, completed, total)
                    }
                )
                sessionMetrics.finish(attemptId, shot.success, SystemClock.elapsedRealtime())
                return shot
            }
            fun stillOwnsView() = visibility.visible && !capturePanelOpen() &&
                captureEpoch == source.motionGate.motionEpoch && requestedSignature == taskSignature() &&
                (ticket == null || ticket.taskGeneration == verification.state.taskGeneration)
            var result = expose(attempt)
            while (!result.success && camera.supportsManualSensor && !firstUseTrial && stillOwnsView()) {
                val starCount = result.extraction?.stars?.size ?: 0
                // A blank image may be obstructed. Try one brighter single, without stacking a blank view.
                if (!diagnostic && starCount == 0 && attemptIndex > 0) break
                val guidedBurst = allowAcquisitionBurst && starCount in 1..9 && attemptIndex == 1 &&
                    attempt.exposureSeconds <= 2 && source.hasRecentMotionSample(SystemClock.elapsedRealtime())
                val next = PhoneSolveCaptureLadder.next(
                    current = attempt, failure = result.skySolution?.failure, starCount = starCount,
                    attemptIndex = attemptIndex, maxExposureSeconds = camera.captureExposureRange().endInclusive.toDouble(),
                    minIso = camera.isoRange?.lower ?: 100, maxIso = camera.isoRange?.upper ?: 3200,
                    allowBurst = (diagnostic && (!mirrored || captureHandEye != null) &&
                        source.hasRecentMotionSample(SystemClock.elapsedRealtime())) || guidedBurst
                ) ?: break
                val acquisitionBurst = !diagnostic && next.burstFrameCount > 1
                if (!diagnostic && (!PhoneSolveCaptureLadder.fitsAcquisitionBudget(elapsed, SystemClock.elapsedRealtime(), next) ||
                        (acquisitionBurst && !guidedBurst))) break
                attempt = next
                attemptIndex++
                result = expose(attempt, acquisitionBurst)
                if (acquisitionBurst) {
                    // Do not pass a preview to the evidence path, even if all but one frame were rejected.
                    result = result.copy(previewBurst = true, observation = null, quickFrame = null, handEyeSample = null)
                    if (!result.success || !stillOwnsView()) break
                    val single = next.copy(burstFrameCount = 1)
                    if (!PhoneSolveCaptureLadder.fitsAcquisitionBudget(elapsed, SystemClock.elapsedRealtime(), single)) break
                    attempt = single
                    result = expose(single)
                    break
                }
            }
            coroutineContext.ensureActive()
            if (!visibility.visible || capturePanelOpen()) return@launch
            capturedFrame = result.frame ?: capturedFrame
            extraction = result.extraction ?: extraction
            needsSingleFrameVerification = !diagnostic && result.requiresSingleFrameVerification
            val observation = result.observation
            val relation = observation?.let { repository.relationshipFor(it, opticalAxis) }
            val absolute = if (observation != null && relation != null) relation.estimate(observation, opticalAxis) else null
            val sameTask = requestedSignature == taskSignature() &&
                (ticket == null || ticket.taskGeneration == verification.state.taskGeneration)
            val captureMoved = captureEpoch != source.motionGate.motionEpoch
            val currentTask = sameTask && !captureMoved
            if (diagnostic || sameTask) lastSolveForIris?.value = result.skySolution?.let {
                it.failure?.name ?: if (it.success) "solved" else "failed"
            }
            var accepted = false
            if (quickCapture != null && ticket != null && currentTask && quickCapture == quickAlignment) {
                val time = SystemClock.elapsedRealtime()
                val direction = quickCapture.project(result, time)
                val midpoint = result.quickObservedElapsedMs
                if (direction != null && midpoint != null && verification.acceptQuickReading(ticket, time)) {
                    quickReading = QuickAxisReading(direction, Instant.ofEpochMilli(System.currentTimeMillis() - (time - midpoint)),
                        midpoint, captureEpoch, requestedSignature,
                        observer?.let { source.anchorQuickGuide(result, direction, it, captureHandEye) })
                    clockElapsedMs = time
                    lastRecoveryFixMs = midpoint
                    accepted = true
                } else verification.fail(ticket, time, result.skySolution?.failure?.name ?: "quick_frame_rejected")
            } else if (quickCapture == null && ticket != null && observer != null && observation != null && relation != null && absolute != null &&
                currentTask) {
                val instant = Instant.ofEpochMilli(observation.stamp.utcMidpointMs)
                val measuredAxis = CoordinateTransform.j2000ToTopocentric(
                    EquatorialCoordinates(absolute.direction.raDeg, absolute.direction.decDeg), instant, observer, null)
                val measuredTarget = CoordinateTransform.j2000ToTopocentric(
                    targetAt(instant, observer), instant, observer, null)
                val halfExposure = observation.stamp.exposureDurationMs / 2
                val evidence = OpticalVerificationEvidence(observation.stamp.elapsedMidpointMs,
                    observation.stamp.elapsedMidpointMs - halfExposure,
                    observation.stamp.elapsedMidpointMs + (observation.stamp.exposureDurationMs - halfExposure),
                    measuredAxis.altitudeDeg, measuredAxis.azimuthDeg, measuredTarget.altitudeDeg, measuredTarget.azimuthDeg,
                    absolute.uncertaintyDeg + ephemerisMargin, calibrationIdentity(relation),
                    relation.isIndependentReading(observation),
                    result.success, result.exposureMotionDeg, observation.stamp.clockUncertaintyMs.toDouble(), relation.valid)
                accepted = verification.complete(ticket, evidence, fieldForEstimate(absolute, observer, instant), SystemClock.elapsedRealtime())
                if (accepted) {
                    lastRecoveryFixMs = observation.stamp.elapsedMidpointMs - observation.stamp.clockUncertaintyMs
                    acceptedAbsoluteEpoch = ticket.motionEpoch
                    axisEstimate = repository.publish(observation, opticalAxis)
                    calibrationMismatch = false
                }
            } else if (ticket != null) {
                if (currentTask && observation != null && relation == null) { calibrationMismatch = true; axisEstimate = null }
                verification.fail(ticket, SystemClock.elapsedRealtime(), if (result.success) "observation_not_usable" else "solve_failed")
            }
            verificationState = verification.tick(SystemClock.elapsedRealtime())
            status = when {
                accepted -> ""
                diagnostic && result.success -> context.getString(if (result.trialMirrored == true)
                    R.string.sse_test_mirror_success else R.string.sse_test_success)
                diagnostic && result.frame == null && capturedFrame == null &&
                    result.skySolution?.failure != com.indigo.mobileobservatory.pointing.WideFieldSolveFailure.RESOURCE_LIMIT ->
                    context.getString(R.string.sse_capture_failed)
                result.requiresSingleFrameVerification -> context.getString(R.string.wfp_burst_image_only)
                quickCapture != null && result.quickLensUnidentified -> context.getString(R.string.sse_quick_choose_physical)
                quickCapture != null && result.success -> context.getString(R.string.sse_quick_frame_mismatch)
                result.success && captureCalibration == null -> context.getString(R.string.push_to_preview_solved)
                result.success -> context.getString(R.string.wf_push_verification_rejected)
                result.skySolution?.failure == com.indigo.mobileobservatory.pointing.WideFieldSolveFailure.RESOURCE_LIMIT ->
                    result.message
                else -> {
                    val message = PushToSolveCopy.messageRes(result.skySolution?.failure, result.extraction?.stars?.size ?: 0)
                    context.getString(when {
                        message == R.string.push_to_fail_few_stars && result.extraction?.stars?.isEmpty() == true -> R.string.sse_blank_field
                        message == R.string.push_to_fail_few_stars -> R.string.sse_sparse_field
                        message == R.string.push_to_fail_motion && diagnostic && forceSingleFrame ->
                            R.string.push_to_fail_generic
                        else -> message
                    })
                }
            }
            if (diagnostic) {
                if (sameTask) result.trialMirrored?.let { testMirrored = it }
                val frames = when {
                    singleTrial || capturedFrame == null -> null
                    result.mirrorBurstFallback -> context.getString(R.string.push_to_mirror_burst_fallback)
                    result.inputFrameCount > 0 && result.inputFrameCount < attempt.burstFrameCount ->
                        context.getString(R.string.push_to_partial_burst, result.inputFrameCount, attempt.burstFrameCount)
                    result.inputFrameCount > 0 -> context.getString(R.string.push_to_diagnostic_frames, result.inputFrameCount)
                    else -> null
                }
                diagnosticStatus = listOfNotNull(status.takeIf { it.isNotBlank() }, frames).joinToString("\n")
                diagnosticSolution = result.skySolution?.takeIf { it.success }
            } else if (sameTask) {
                verificationFailure = if (captureMoved) context.getString(R.string.push_to_fail_motion) else status
            }
            if (accepted) {
                hasSingleSkyFix = true
                lastGoodSingle = attempt.copy(burstFrameCount = 1)
            }
            if (ticket != null) source.motionGate.notifyCaptureFinished(ticket.motionEpoch, success = accepted)
            captureDue = source.motionGate.autoCaptureDue
            solving = false
            } catch (cancel: CancellationException) {
                if (ticket != null) verification.fail(ticket, SystemClock.elapsedRealtime(), "capture_cancelled")
                throw cancel
            } catch (failure: Exception) {
                if (ticket != null) verification.fail(ticket, SystemClock.elapsedRealtime(), "capture_failed")
                val message = failure.message ?: context.getString(R.string.sse_capture_failed)
                if (diagnostic) diagnosticStatus = message else verificationFailure = message
            } finally {
                if (solveJob === coroutineContext[Job]) {
                    solving = false
                    verificationState = verification.tick(SystemClock.elapsedRealtime())
                    captureDue = source.motionGate.autoCaptureDue
                }
            }
        }
    }

    val guideInForeground = pointingVisible && !showDiagnostic && !panelOpen
    LaunchedEffect(
        sessionArmed,
        guideInForeground,
        readyToCapture,
        motionPhase,
        captureDue,
        showQuickAlignment,
        targetName,
        quick,
        solving,
        verificationState,
        clockElapsedMs,
        calibrationKey,
        configuredField
    ) {
        if (!guideInForeground || !sessionArmed || !readyToCapture ||
            targetName.isBlank() || !source.hasRecentMotionSample(SystemClock.elapsedRealtime()) || motionPhase != MotionPhase.STILL) {
            return@LaunchedEffect
        }
        if (quick != null) {
            if (verificationState.phase == VerificationPhase.NEEDS_REFERENCE) startSolve(auto = true)
            return@LaunchedEffect
        }
        if (matchingCalibration == null || calibrationMismatch || configuredField == null || !verificationState.needsReference ||
            verificationState.phase == VerificationPhase.RETRY_LIMIT) {
            return@LaunchedEffect
        }
        startSolve(auto = true)
    }

    val calibrationNeeded = quick == null && (matchingCalibration == null || calibrationMismatch)
    val offerOtherTarget = belowHorizon && !calibrationNeeded && !showDiagnostic
    // A one-shot quick fix may always be requested after the observer lets go. A noisy
    // attitude sensor may postpone automatic capture; the exposure and publication checks
    // still reject a moved or expired measurement. Precision verification keeps its gate.
    val canCaptureNow = readyToCapture && (quick != null || (hasMotionSample && motionPhase == MotionPhase.STILL))
    var missingSensor by remember(pointingVisible, hasMotionSample, sensorRestart) { mutableStateOf(false) }
    LaunchedEffect(pointingVisible, hasMotionSample, sensorRestart) {
        if (pointingVisible && !hasMotionSample) {
            delay(1_500)
            missingSensor = !source.hasRecentMotionSample(SystemClock.elapsedRealtime())
        }
    }
    val precisionNeedsMotion = missingSensor && quick == null && !calibrationNeeded && configuredField != null
    val cameraMissing = cameraGranted && cameraListReady && selectedCamera == null
    val chooseSource = cameraMissing && cameras.isNotEmpty()
    val nearQuick = freshQuick != null && hasAxisEstimate && guidance.separationDeg + ephemerisMargin <= eyepieceFov * 0.5
    val quickReply = rememberEyepieceReply(lastQuick, freshQuick != null, nearQuick)
    val preciseReply = key(taskSignature(), calibrationKey, source.motionGate.motionEpoch) {
        val observation = source.latestObservation?.takeIf { quick == null && motionPhase == MotionPhase.STILL }
        val fresh = observation != null && clockElapsedMs - observation.stamp.elapsedMidpointMs in 0L until 10_000L
        rememberEyepieceReply(observation?.id, fresh, onTarget)
    }
    val awaitingEyepieceReply = quickReply || preciseReply
    val restoreCamera = !cameraGranted && (!calibrationNeeded || cameraPermissionDenied)
    val openPermissionSettings = !cameraGranted && cameraPermissionDenied &&
        context.findActivityOrNull()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    val usagePrompt = when {
        solving -> status.ifBlank { stringResource(R.string.wf_push_verifying) }
        !cameraListReady && cameraGranted && pendingCameraAction != null -> stringResource(R.string.sse_opening)
        chooseSource -> stringResource(R.string.wf_push_camera_unavailable)
        cameraMissing -> stringResource(if (hasRearCamera) R.string.sse_unsupported_rear else R.string.sse_no_rear)
        restoreCamera -> stringResource(if (calibrationNeeded) R.string.sse_camera_permission else R.string.sse_restore_camera)
        calibrationNeeded -> stringResource(R.string.sse_intro)
        targetName.isBlank() -> stringResource(R.string.sse_choose_after_alignment)
        site == null -> stringResource(R.string.sse_site_hint)
        offerOtherTarget -> stringResource(R.string.sse_target_below_horizon, targetAlt)
        precisionNeedsMotion -> stringResource(R.string.sse_precision_motion_missing)
        quick != null && !hasMotionSample && verificationState.consecutiveFailures > 0 -> stringResource(R.string.sse_retry_without_motion)
        verificationState.phase == VerificationPhase.RETRY_LIMIT -> stringResource(R.string.sse_stopped_retrying)
        verificationState.phase == VerificationPhase.BACKOFF -> stringResource(R.string.wf_push_retry_wait)
        movingQuick != null -> stringResource(R.string.sse_guide_stop_to_check)
        quick != null && hasMotionSample && motionPhase != MotionPhase.STILL -> stringResource(R.string.sse_release_scope)
        nearQuick -> stringResource(R.string.sse_try_eyepiece)
        awaitingEyepieceReply && !onTarget -> stringResource(R.string.sse_eyepiece_reply)
        quick != null && hasAxisEstimate -> stringResource(if (hasMotionSample) R.string.sse_quick_direction else R.string.sse_manual_direction)
        quick != null -> stringResource(R.string.sse_update_hint)
        configuredField == null -> stringResource(R.string.wf_push_field_unknown)
        onTarget -> stringResource(R.string.wf_push_verified)
        needsSingleFrameVerification && status.isNotBlank() -> status
        motionPhase == MotionPhase.MOVING && hasAxisEstimate -> stringResource(R.string.push_to_keep_pushing)
        motionPhase == MotionPhase.MOVING -> stringResource(R.string.push_to_waiting_still)
        hasAxisEstimate -> stringResource(R.string.wf_push_estimated)
        else -> stringResource(R.string.push_to_waiting_still)
    }

    val captureSettings: @Composable () -> Unit = {
        CaptureSettingsCard(
            cameras = cameras,
            selectedCamera = selectedCamera,
            cameraMenuOpen = cameraMenuOpen,
            onCameraMenuChange = { cameraMenuOpen = it },
            onCameraSelected = {
                applyCameraDefaults(it)
                persistCaptureSettings(it.cameraId)
                cameraMenuOpen = false
            },
            exposureSeconds = exposureSeconds,
            onExposureChanged = { exposureSeconds = it },
            onContinuousChangeFinished = { persistCaptureSettings(selectedCameraId) },
            iso = iso,
            onIsoChanged = { iso = it },
            autoIso = autoIso,
            onAutoIsoChanged = {
                autoIso = it
                persistCaptureSettings(selectedCameraId)
            },
            preferRaw = preferRaw,
            onPreferRawChanged = {
                preferRaw = it
                persistCaptureSettings(selectedCameraId)
            },
            burstFrameCount = burstFrameCount,
            onBurstFrameCountChanged = {
                burstFrameCount = it
                persistCaptureSettings(selectedCameraId)
            },
            expanded = true,
            collapsible = false,
            onExpandedChanged = {}
        )
    }
    GuideHaptics(displayPrefs.haptics && guideInForeground && movingQuick == null, guidance.proximity.takeIf { hasAxisEstimate })
    val liveChart: @Composable (Modifier, Boolean) -> Unit = { bounds, expanded ->
        val observer = site
        val measured = axisHorizontal
        if (observer != null && measured != null && targetHorizontal != null && hasAxisEstimate) {
            LivePushChart(measured, targetHorizontal, observer, now, eyepieceFov, guidance, nearQuick,
                displayPrefs.axes, configuredField?.circleDiameterDeg != null, bounds, onExpand = if (expanded) null else ({ chartExpanded = true }))
        } else if (observer != null && targetHorizontal != null) {
            PushToNightChart(targetAlt, targetAz, targetAlt, targetAz, observer, now, bounds,
                showAxis = false, axes = displayPrefs.axes)
        }
    }
    val redNight = ObservatoryTheme.redNight
    val mainContent: @Composable (Modifier) -> Unit = { modifier ->
        BoxWithConstraints(modifier) {
            val reticleHeight = (maxHeight * 0.55f).coerceIn(130.dp, 245.dp)
            val photoHeight = if (showDiagnostic) (maxHeight - 80.dp).coerceAtLeast(96.dp) else reticleHeight
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasAxisEstimate && !showDiagnostic) {
                    liveChart(Modifier.fillMaxWidth().height(reticleHeight), false)
                } else {
                    val observer = site
                    if (capturedFrame == null && !showDiagnostic && observer != null && targetHorizontal != null) {
                        PushToNightChart(targetAlt, targetAz, targetAlt, targetAz, observer, now,
                            Modifier.fillMaxWidth().height(reticleHeight), showAxis = false, axes = displayPrefs.axes)
                    }
                    capturedFrame?.let { frame ->
                        PhoneSkyPreview(frame, extraction, captureOrientation, Modifier.height(photoHeight).pushNightTint(redNight))
                        extraction?.let { stars ->
                            Text(stringResource(R.string.push_to_preview_candidates, stars.stars.size),
                                color = pushSecondaryText, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (showDiagnostic && !solving) {
                        if (diagnosticStatus.isNotBlank()) {
                            Text(diagnosticStatus, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
                        }
                        diagnosticSolution?.let { solution ->
                            TextButton(onClick = { showDiagnosticDetails = !showDiagnosticDetails }) {
                                Text(stringResource(if (showDiagnosticDetails) R.string.push_to_hide_solve_details
                                    else R.string.push_to_solve_details))
                            }
                            if (showDiagnosticDetails) {
                                val ra = solution.raDeg
                                val dec = solution.decDeg
                                val angle = solution.rotationDeg
                                val width = solution.fovWidthDeg
                                val height = solution.fovHeightDeg
                                if (ra != null && dec != null && angle != null && width != null && height != null) {
                                    Text(stringResource(R.string.push_to_solution_summary, ra, dec, angle, width, height),
                                        color = pushSecondaryText, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    fun closeDiagnostic() {
        solveJob?.cancel()
        solveJob = null
        solving = false
        showDiagnostic = false
        capturedFrame = null
        extraction = null
    }
    fun requestCamera(action: PushCameraAction) {
        pendingCameraAction = action
        if (!cameraGranted) {
            if (openPermissionSettings) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            } else {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }
    // A first-use still has left Camera2 before it reaches the view. Its optional plate solve can
    // be cancelled immediately to start alignment; no other capture opens alongside the camera.
    val trialPhotoReady = showDiagnostic && singleTrial && capturedFrame != null
    val blankSky = showDiagnostic && capturedFrame != null && !solving && extraction?.stars?.isEmpty() == true
    IrisPageHelp {
        val panel = when {
            showMissed -> "eyepiece recovery"
            showTargetSheet -> "choose target"
            showSettings -> "push settings"
            showSiteDialog -> "observer site"
            fieldDialog || opticsDialog -> "optics"
            showDiagnostic -> "test sky"
            else -> "guide"
        }
        buildString {
            append("SSE phone / ").append(panel)
            if (targetName.isNotBlank()) append("; target=").append(targetName.singleLineTarget())
            append("; alignment=").append(if (calibrationNeeded) "needed" else if (quick != null) "single point" else "precision")
            if (!cameraGranted) append("; camera permission missing")
            if (site == null) append("; site unset")
            if (!capturePanelOpen()) {
                if (solving) append("; acquiring")
                if (!showDiagnostic) append("; verification=").append(verificationState.phase.name)
                if (showDiagnostic && !solving) append("; trialPhoto=").append(capturedFrame != null)
                extraction?.let { append("; stars=").append(it.stars.size) }
                lastSolveForIris?.value?.let { append("; lastSolve=").append(it) }
                if (!showDiagnostic && verificationState.consecutiveFailures > 0) {
                    append("; retriesFailed=").append(verificationState.consecutiveFailures)
                    append("; reason=").append(verificationState.rejectionReason)
                }
                append("; ").append(when {
                    blankSky -> context.getString(R.string.sse_test_again)
                    precisionNeedsMotion && !showDiagnostic -> context.getString(R.string.sse_restart_sensor)
                    showDiagnostic && capturedFrame != null && calibrationNeeded && (!solving || trialPhotoReady) -> context.getString(R.string.sse_align)
                    showDiagnostic && !solving && capturedFrame == null -> context.getString(R.string.sse_test_again)
                    showDiagnostic && !solving -> context.getString(R.string.sse_test_telescope)
                    solving -> context.getString(R.string.wf_push_verifying)
                    needsSingleFrameVerification && usagePrompt == status -> "single-frame verification needed"
                    else -> usagePrompt
                })
            }
        }
    }
    val pendingCanRun = !panelOpen && (!solving || (pendingCameraAction == PushCameraAction.ALIGN && trialPhotoReady))
    LaunchedEffect(pendingCameraAction, cameraGranted, cameraListReady, selectedCamera, pageVisible, pendingCanRun) {
        val action = pendingCameraAction ?: return@LaunchedEffect
        if (!pageVisible || !cameraGranted || !cameraListReady || !pendingCanRun) return@LaunchedEffect
        if (selectedCamera == null) { pendingCameraAction = null; return@LaunchedEffect }
        pendingCameraAction = null
        when (action) {
            PushCameraAction.RESTORE_ACCESS -> Unit
            PushCameraAction.TEST_SKY -> startSolve(auto = false, forceSingleFrame = true, diagnostic = true)
            PushCameraAction.DIAGNOSTIC -> startSolve(auto = false, diagnostic = true)
            PushCameraAction.ALIGN -> {
                closeDiagnostic()
                alignmentRevision = quickStore.revision
                showQuickAlignment = true
            }
        }
    }
    BackHandler(enabled = showDiagnostic && !showQuickAlignment && !showTargetSheet && !showSettings) { closeDiagnostic() }
    BackHandler(enabled = pageVisible && returnTargetName != null && !showMissed && !showDiagnostic && !showQuickAlignment &&
        !showSettings && !showTargetSheet && !fieldDialog && !opticsDialog && !showSiteDialog, onBack = onBack)
    BackHandler(enabled = showSettings && !cameraMenuOpen) { showSettings = false }
    val preparing = capturedFrame == null && !hasAxisEstimate && !solving && !showDiagnostic
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (preparing) 16.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (preparing) 8.dp else 4.dp)) {
            if (!calibrationNeeded && !showDiagnostic) Text(
                stringResource(when { movingQuick != null -> R.string.sse_guide_relative; quick == null -> R.string.sse_mode_precise; else -> R.string.sse_mode_quick }),
                style = MaterialTheme.typography.labelSmall, color = pushSecondaryText)
            if (preparing && !cameraMissing && !cameraPermissionDenied) {
                val heading = when {
                    calibrationNeeded -> R.string.sse_before_alignment
                    targetName.isNotBlank() && site == null -> R.string.sse_where_observing
                    else -> null
                }
                if (heading != null) Text(stringResource(heading), style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            Text(when {
                showDiagnostic && !solving && capturedFrame == null && diagnosticStatus.isNotBlank() -> diagnosticStatus
                blankSky -> stringResource(R.string.sse_blank_field)
                showDiagnostic && !solving && diagnosticSolution?.success != true && extraction?.stars?.isNotEmpty() == true ->
                    stringResource(R.string.sse_stars_unsolved)
                showDiagnostic && !solving -> stringResource(R.string.sse_test_sky)
                else -> usagePrompt
            },
                color = if (onTarget && !showDiagnostic) pushVerifiedText else MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("push-task-status"))
            if (!solving && !showDiagnostic && !onTarget && !offerOtherTarget && verificationFailure.isNotBlank() && verificationFailure != usagePrompt) {
                Text(verificationFailure, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (!showMissed && (!solving || (trialPhotoReady && calibrationNeeded))) {
                when {
                    restoreCamera -> {
                        Button(onClick = { requestCamera(PushCameraAction.RESTORE_ACCESS) },
                            modifier = Modifier.fillMaxWidth().testTag("push-restore-camera")) {
                            Text(stringResource(if (openPermissionSettings) R.string.open_app_settings else R.string.phone_camera_grant_permission))
                        }
                    }
                    offerOtherTarget && !cameraMissing -> {
                        Button(onClick = { if (returnTargetName == null) showTargetSheet = true else onBack() },
                            modifier = Modifier.fillMaxWidth().testTag("push-above-horizon-target")) {
                            Text(if (returnTargetName == null) stringResource(R.string.push_to_change_target)
                                else stringResource(R.string.sse_recovery_return, returnTargetName))
                        }
                    }
                    cameraMissing -> {
                        FilledTonalButton(onClick = if (chooseSource) ({ showSettings = true }) else onCalibration) {
                            Text(stringResource(if (chooseSource) R.string.sse_choose_camera else R.string.sse_other_source))
                        }
                    }
                    showDiagnostic && !calibrationNeeded -> {
                        if (capturedFrame == null || blankSky) Button(onClick = {
                            requestCamera(if (singleTrial) PushCameraAction.TEST_SKY else PushCameraAction.DIAGNOSTIC)
                        }) { Text(stringResource(R.string.sse_test_again)) }
                        TextButton(onClick = { closeDiagnostic() }) { Text(stringResource(R.string.sse_test_telescope)) }
                    }
                    showDiagnostic || calibrationNeeded -> {
                        PushToTrialActions(hasPhoto = showDiagnostic && capturedFrame != null, attempted = showDiagnostic,
                            solving = solving, blankSky = blankSky, onAlign = { requestCamera(PushCameraAction.ALIGN) },
                            onTest = { requestCamera(if (showDiagnostic && !singleTrial) PushCameraAction.DIAGNOSTIC else PushCameraAction.TEST_SKY) })
                    }
                    targetName.isBlank() -> FilledTonalButton(onClick = { showTargetSheet = true }) {
                        Text(stringResource(R.string.push_to_pick_target))
                    }
                    site == null -> Button(onClick = { showSiteDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.wf_observer_site))
                    }
                    precisionNeedsMotion -> {
                        Button(onClick = { sensorRestart++ }, modifier = Modifier.testTag("push-restart-motion")) {
                            Text(stringResource(R.string.sse_restart_sensor))
                        }
                        TextButton(onClick = {
                            if (quickAlignment != null) chooseQuick(true) else requestCamera(PushCameraAction.ALIGN)
                        }) { Text(stringResource(if (quickAlignment != null) R.string.sse_use_quick else R.string.sse_align)) }
                    }
                    onTarget || awaitingEyepieceReply -> {
                        FilledTonalButton(onClick = { if (returnTargetName == null) showTargetSheet = true else onBack() }) {
                            Text(if (returnTargetName == null) stringResource(R.string.sse_found_next)
                                else stringResource(R.string.sse_recovery_return, returnTargetName))
                        }
                        TextButton(onClick = { showMissed = true }) { Text(stringResource(R.string.sse_missed)) }
                    }
                    quick == null && configuredField == null -> FilledTonalButton(onClick = { opticsDialog = true }) {
                        Text(stringResource(R.string.wf_optics_title))
                    }
                    else -> FilledTonalButton(onClick = { startSolve(auto = false, forceSingleFrame = true) },
                        enabled = canCaptureNow, modifier = Modifier.testTag("push-primary-action")) {
                        Text(stringResource(when {
                            needsSingleFrameVerification -> R.string.wfp_verify_single_frame
                            verificationState.consecutiveFailures > 0 -> R.string.sse_retry_now
                            else -> R.string.sse_refresh_fix
                        }))
                    }
                }
            }
        }
    }

    if (showMissed) {
        val guiding = freshQuick != null || movingQuick != null ||
            (quick == null && hasAxisEstimate && !verificationState.needsReference)
        val lens = cameras.firstOrNull { it.isPhysicalSubCamera &&
            "${it.openableCameraId}/${it.cameraId}" == remountCandidate?.source?.physicalLensId }?.cameraId ?: selectedCameraId
        val chooseRemountLens = remountChoices.isNotEmpty() && remountCandidate == null
        EyepieceRecoveryPanel(targetName, site,
            fixState = eyepieceFixState(lastRecoveryFixMs, clockElapsedMs, guiding, nearQuick || onTarget),
            canMeasure = canCaptureNow,
            onMeasure = { showMissed = false; startSolve(auto = false, forceSingleFrame = true) },
            onChangeField = if (verificationField == null) ({
                showMissed = false
                if (sharedField?.circleDiameterDeg != null) opticsDialog = true else fieldDialog = true
            }) else null,
            onRealign = {
                showMissed = false
                if (calibrationPageOpen || chooseRemountLens) onCalibration() else {
                    repository.beginPhoneRemount()
                    requestCamera(PushCameraAction.ALIGN)
                }
            },
            realignLabel = when {
                calibrationPageOpen -> R.string.sse_recovery_resume_calibration
                chooseRemountLens -> R.string.sse_recovery_select_lens
                else -> R.string.sse_recovery_align
            },
            onCheckRemount = if (!calibrationPageOpen && remountCandidate != null && lens != null && onRemountCheck != null) ({
                showMissed = false
                onRemountCheck(remountCandidate.remountKey, lens)
            }) else null,
            onCheckStar = onCheckStar?.let { check -> { obj -> showMissed = false; check(obj) } },
            onClose = { showMissed = false }, guidePosition = currentGoal, solarBody = solarBody)
        return
    }
    if (showQuickAlignment && selectedCamera != null) {
        QuickAlignmentScreen(selectedCamera, preferRaw, quickAlignment?.mirrored
            ?: matchingCalibration?.let { it.sourceParity == ImageParity.MIRRORED } ?: testMirrored,
            alternatives = cameras.filter { it.cameraId != selectedCamera.cameraId },
            onChooseLens = { next ->
                applyCameraDefaults(next)
                persistCaptureSettings(next.cameraId)
                alignmentRevision = quickStore.revision
            },
            onCancel = { showQuickAlignment = false },
            onAdvanced = { showQuickAlignment = false; onCalibration() },
            onAligned = { alignment ->
                if (quickStore.save(alignment, alignmentRevision)) {
                    persistCaptureSettings(alignment.cameraId)
                    chooseQuick(true)
                    if (returnTargetName != null) onBack()
                }
                else verificationFailure = context.getString(R.string.sse_quick_frame_mismatch)
                showQuickAlignment = false
                hasSingleSkyFix = false
            })
        return
    }
    if (showTargetSheet) {
        PushToTargetPicker(onDismiss = { showTargetSheet = false }, onSelected = { obj ->
            onTargetChanged(obj)
            targetName = obj.pointingTitle
            solarBody = obj.solarBody
            selectedRaHours = obj.raHours; selectedDecDeg = obj.decDeg
            showTargetSheet = false
        })
        return
    }
    val expanded = chartExpanded && !showDiagnostic && !offerOtherTarget && targetHorizontal != null && !calibrationNeeded
    BackHandler(enabled = guideInForeground && expanded) { chartExpanded = false }
    if (!showSettings) PushToTaskScaffold(targetName.ifBlank { stringResource(R.string.sse_instrument_title) },
        onBack = { if (showMissed) showMissed = false else if (showDiagnostic) closeDiagnostic() else if (expanded) chartExpanded = false else onBack() },
        onChooseTarget = when {
            returnTargetName != null -> if (onTarget || awaitingEyepieceReply || offerOtherTarget) null else onBack
            (targetName.isBlank() && !calibrationNeeded) || (offerOtherTarget && !cameraMissing && !restoreCamera) -> null
            else -> ({ showTargetSheet = true })
        },
        changeTargetLabel = if (returnTargetName != null) R.string.sse_recovery_original
            else if (targetName.isBlank()) R.string.push_to_pick_target else R.string.push_to_change_target,
        onSettings = { showSettings = true }) { padding ->
        val content = Modifier.fillMaxSize().padding(padding)
        if (expanded) {
            ExpandedPushGuide(content, chart = { bounds -> liveChart(bounds, true) }, actions = actions)
        } else if (!offerOtherTarget && (capturedFrame != null || hasAxisEstimate || solving)) {
            PushToAdaptiveLayout(modifier = content, main = mainContent, actions = actions)
        } else {
            val target = if (targetName.isNotBlank() && !showDiagnostic) SkyDirection(currentGoal.raDeg, currentGoal.decDeg) else null
            PushToPreparation(content, target, actions)
        }
    }

    if (showSiteDialog) ObserverSiteDialog(site) { showSiteDialog = false; loadSite() }

    if (showSettings) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            TopAppBar(title = { Text(stringResource(R.string.settings)) }, navigationIcon = {
                IconButton(onClick = { showSettings = false }) { Icon(Icons.Default.ArrowBack, stringResource(R.string.back)) }
            })
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                sourceOptions()
                if (targetName.isNotBlank() && (quick != null || remountChoices.isNotEmpty())) TextButton(onClick = {
                    showSettings = false; showMissed = true
                }) { Text(stringResource(R.string.sse_missed)) }
                if (source.available) {
                    // Refresh the settings readout on the existing UI tick. Freshness is checked
                    // at read time since a sensor event can arrive after that tick.
                    val magnetic = remember(source, clockElapsedMs, hasMotionSample) {
                        source.recentMagneticDirection()
                    }
                    PhoneCompassReadout(magnetic)
                }
                TextButton(onClick = { showSettings = false; onCalibration() }) {
                    Text(stringResource(R.string.wf_push_calibrate))
                }
                TextButton(
                    onClick = { showSettings = false; requestCamera(PushCameraAction.DIAGNOSTIC) },
                    enabled = !solving
                ) {
                    Text(stringResource(R.string.wf_push_phone_debug))
                }
                if (selectedCamera != null) TextButton(onClick = {
                    showSettings = false; requestCamera(PushCameraAction.ALIGN)
                }, enabled = !solving) { Text(stringResource(R.string.sse_align)) }
                if (quickAlignment != null && matchingCalibration != null) TextButton(onClick = {
                    chooseQuick(quick == null); showSettings = false
                }) { Text(stringResource(if (quick == null) R.string.sse_use_quick else R.string.sse_use_precise)) }
                TextButton(onClick = { showSettings = false; showSiteDialog = true }) {
                    Text(stringResource(R.string.wf_observer_site))
                }
                if (onTarget) TextButton(
                    onClick = { showSettings = false; startSolve(auto = false, forceSingleFrame = true) },
                    enabled = canCaptureNow
                ) {
                    Text(stringResource(R.string.push_to_resolve))
                }
                if (verificationField == null) {
                    TextButton(onClick = { showSettings = false; opticsDialog = true }) {
                        Text(stringResource(R.string.wf_optics_title))
                    }
                    TextButton(onClick = { showSettings = false; fieldDialog = true }) {
                        Text(stringResource(R.string.wf_optics_advanced_field))
                    }
                    if (fieldConfirmed) TextButton(onClick = { fieldConfirmed = false }) {
                        Text(stringResource(R.string.wf_optics_use_shared))
                    }
                }
                GuideDisplayOptions(displayPrefs)
                captureSettings()
                val stats = sessionMetrics.reading(SystemClock.elapsedRealtime())
                if (stats.attempts > 0 || source.available) {
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(stringResource(if (expanded) R.string.sse_session_less else R.string.sse_session_more))
                    }
                    if (expanded) {
                        PushMotionTraceAction(source, eyepieceFov)
                        val seconds = stringResource(R.string.sse_seconds_format)
                        fun duration(ms: Long?) = ms?.let { seconds.format(it / 1000.0) } ?: "—"
                        val duty = if (stats.foregroundMs > 0) 100.0 * stats.cameraMs / stats.foregroundMs else 0.0
                        val battery = remember(expanded) { batteryPercent() }
                        Text(stringResource(R.string.sse_session_reading, stats.successes, stats.attempts,
                            duration(stats.firstFixMs), duration(stats.lastRefixMs), duty,
                            stats.batteryStartPercent?.toString() ?: "—", battery?.toString() ?: "—"),
                            modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (quick == null && matchingCalibration == null) {
                    FilterChip(selected = testMirrored, onClick = { testMirrored = !testMirrored },
                        label = { Text(stringResource(R.string.sse_test_mirror)) })
                }
                if (selectedCamera == null && cameraGranted) {
                    TextButton(onClick = { loadCameras() }) {
                        Text(stringResource(R.string.push_to_refresh_lenses))
                    }
                }
            }
        }
    }
    if (opticsDialog) PointingOpticsConfigurationSheet(workingOptics.primaryGeometry, workingOptics.secondaryGeometry,
        onOpticalPathInvalidated = { train, reason -> repository.invalidateOpticalPath(train.prefValue(), reason.name) },
        onDismiss = { opticsDialog = false }, initialTrain = com.indigo.mobileobservatory.astro.OpticsTrainId.PRIMARY,
        terminal = if (quick != null) com.indigo.mobileobservatory.astro.PointingOpticsEndpoint.EYEPIECE else selectedTerminal,
        restrictToTrain = true,
        onConfirmed = { localOptics = it; fieldConfirmed = false; opticsDialog = false })
    if (fieldDialog) PushToFieldDialog(
        if (!fieldConfirmed && sharedField != null) (if (sharedField.circleDiameterDeg != null) "circle" else "camera") else fieldShape,
        if (!fieldConfirmed && sharedField != null) (sharedField.circleDiameterDeg ?: sharedField.widthDeg).toString() else fieldWidth,
        if (!fieldConfirmed && sharedField?.heightDeg != null) sharedField.heightDeg.toString() else fieldHeight,
        onDismiss = { fieldDialog = false }, onConfirm = { shape, width, height ->
            fieldShape = shape; fieldWidth = width; fieldHeight = height; fieldConfirmed = true
            fieldDialog = false
        })
}


@Composable
internal fun PhoneCompassReadout(direction: Direction3?) {
    val angles = direction?.toAltAz()
    val missing = stringResource(R.string.sse_source_compass_no_reading)
    val text = if (angles == null) {
        missing
    } else {
        val (altitude, azimuth) = angles
        stringResource(R.string.sse_source_compass, azimuth, altitude)
    }
    val style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    val widestReading = stringResource(R.string.sse_source_compass, 359.0, -90.0)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        // Font fallback can give Chinese text and degree signs different heights even at the
        // same line count. Reserve the measured pixel height at this width and font scale.
        val bounds = Constraints(maxWidth = constraints.maxWidth)
        val heightPx = remember(widestReading, missing, style, measurer, bounds) {
            maxOf(measurer.measure(widestReading, style, constraints = bounds).size.height,
                measurer.measure(missing, style, constraints = bounds).size.height)
        }
        Text(text, Modifier.height(with(LocalDensity.current) { heightPx.toDp() }), style = style,
            overflow = TextOverflow.Visible, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PushToAdaptiveLayout(
    modifier: Modifier = Modifier,
    main: @Composable (Modifier) -> Unit,
    actions: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 520.dp && maxWidth > maxHeight
        val actionsMaxHeight = maxHeight * 0.55f
        if (wide) {
            Row(Modifier.fillMaxSize().testTag("push-layout-wide")) {
                main(Modifier.weight(0.62f).fillMaxHeight())
                Column(Modifier.weight(0.38f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    actions()
                }
            }
        } else {
            Column(Modifier.fillMaxSize().testTag("push-layout-standard")) {
                main(Modifier.weight(1f))
                Column(Modifier.heightIn(max = actionsMaxHeight).verticalScroll(rememberScrollState())) { actions() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CaptureSettingsCard(
    cameras: List<PhoneCameraCapability>,
    selectedCamera: PhoneCameraCapability?,
    cameraMenuOpen: Boolean,
    onCameraMenuChange: (Boolean) -> Unit,
    onCameraSelected: (PhoneCameraCapability) -> Unit,
    exposureSeconds: Float,
    onExposureChanged: (Float) -> Unit,
    onContinuousChangeFinished: () -> Unit = {},
    iso: Float,
    onIsoChanged: (Float) -> Unit,
    autoIso: Boolean,
    onAutoIsoChanged: (Boolean) -> Unit,
    preferRaw: Boolean,
    onPreferRawChanged: (Boolean) -> Unit,
    burstFrameCount: Float,
    onBurstFrameCountChanged: (Float) -> Unit,
    expanded: Boolean,
    collapsible: Boolean,
    onExpandedChanged: (Boolean) -> Unit
) {
    BackHandler(enabled = cameraMenuOpen) { onCameraMenuChange(false) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = pushSecondaryText),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.push_to_advanced_settings),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (collapsible) {
                IconButton(onClick = { onExpandedChanged(!expanded) }) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn()) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val baseLabels = cameras.associateWith { localizedCameraLabel(it) }
                fun labelFor(camera: PhoneCameraCapability): String {
                    val base = baseLabels.getValue(camera)
                    return if (baseLabels.values.count { it == base } > 1) "$base · #${camera.cameraId}" else base
                }
                val lensLabel = stringResource(R.string.phone_camera_lens)
                val selectedLabel = selectedCamera?.let(::labelFor)
                    ?: stringResource(R.string.phone_camera_lens_none)
                Box(Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = selectedLabel,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(lensLabel) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(cameraMenuOpen) }
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .testTag("push-camera-menu-anchor")
                            .semantics { contentDescription = "$lensLabel: $selectedLabel" }
                            .clickable(role = Role.Button) { onCameraMenuChange(!cameraMenuOpen) }
                    )
                    DropdownMenu(
                        expanded = cameraMenuOpen,
                        onDismissRequest = { onCameraMenuChange(false) },
                        properties = PopupProperties(
                            focusable = true,
                            dismissOnBackPress = true,
                            dismissOnClickOutside = true
                        )
                    ) {
                        cameras.forEach { camera ->
                            DropdownMenuItem(
                                text = { Text(labelFor(camera)) },
                                onClick = { onCameraSelected(camera) }
                            )
                        }
                    }
                }
                if (selectedCamera != null && !selectedCamera.supportsManualSensor) {
                    Text(stringResource(R.string.sse_auto_camera), style = MaterialTheme.typography.bodySmall)
                } else {
                    val exposureRange = selectedCamera?.captureExposureRange() ?: 0.1f..2f
                    val exposureMin = exposureRange.start
                    val exposureMax = exposureRange.endInclusive
                    val exposureLabel = PhoneManualExposure.formatSeconds(exposureSeconds.coerceIn(exposureMin, exposureMax))
                    Text(
                        stringResource(R.string.push_to_exposure_value, exposureLabel),
                        color = pushSecondaryText,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Slider(
                        value = PhoneManualExposure.toSlider(
                            exposureSeconds.coerceIn(exposureMin, exposureMax),
                            exposureMin,
                            exposureMax
                        ),
                        onValueChange = {
                            onExposureChanged(PhoneManualExposure.fromSlider(it, exposureMin, exposureMax))
                        },
                        onValueChangeFinished = onContinuousChangeFinished,
                        valueRange = 0f..1f,
                        modifier = Modifier.height(32.dp).testTag("push-exposure-slider")
                    )
                    if (exposureMax <= 0.6f) {
                        Text(
                            stringResource(R.string.push_to_exposure_hal_max, PhoneManualExposure.formatSeconds(exposureMax)),
                            color = pushSecondaryText,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Text(
                        stringResource(R.string.push_to_burst_label),
                        color = pushSecondaryText,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        stringResource(
                            R.string.push_to_burst_hint,
                            PhoneManualExposure.formatSeconds(exposureMax),
                            burstFrameCount.toInt(),
                            PhoneManualExposure.formatSeconds(exposureSeconds * burstFrameCount)
                        ),
                        color = pushSecondaryText,
                        style = MaterialTheme.typography.labelSmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PhoneManualExposure.BURST_PRESETS.forEach { count ->
                            FilterChip(
                                selected = burstFrameCount.toInt() == count,
                                onClick = { onBurstFrameCountChanged(count.toFloat()) },
                                label = { Text(stringResource(R.string.push_to_burst_frames_chip, count)) }
                            )
                        }
                    }
                    val isoMin = selectedCamera?.isoRange?.lower?.toFloat() ?: 100f
                    val isoMax = maxOf(
                        isoMin + 1f,
                        selectedCamera?.isoRange?.upper?.toFloat() ?: 3200f
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (autoIso) {
                                stringResource(R.string.phone_camera_iso) + ": " +
                                    stringResource(R.string.push_to_iso_auto_on)
                            } else {
                                stringResource(R.string.phone_camera_iso) + ": ${iso.toInt()}"
                            },
                            color = pushSecondaryText,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            stringResource(R.string.push_to_iso_auto),
                            color = pushSecondaryText,
                            style = MaterialTheme.typography.labelSmall
                        )
                        Switch(checked = autoIso, onCheckedChange = onAutoIsoChanged)
                    }
                    if (!autoIso) {
                        Slider(
                            value = iso.coerceIn(isoMin, isoMax),
                            onValueChange = onIsoChanged,
                            onValueChangeFinished = onContinuousChangeFinished,
                            valueRange = isoMin..isoMax,
                            modifier = Modifier.height(32.dp).testTag("push-iso-slider")
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.phone_camera_prefer_raw),
                            color = pushSecondaryText,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = preferRaw,
                            onCheckedChange = onPreferRawChanged,
                            enabled = selectedCamera?.supportsRaw == true
                        )
                    }
                }
            }
        }
    }
}


@Composable
internal fun localizedCameraLabel(camera: PhoneCameraCapability): String {
    val role = stringResource(
        when (camera.lensRole) {
            PhoneLensRole.ULTRA_WIDE -> R.string.push_to_lens_ultra_wide
            PhoneLensRole.MAIN -> R.string.push_to_lens_main
            PhoneLensRole.TELEPHOTO -> R.string.push_to_lens_telephoto
            PhoneLensRole.UNKNOWN -> R.string.push_to_lens_other
        }
    )
    val focal = camera.equivalentFocalLengthMm?.let { value ->
        val formatted = if (value % 1f == 0f) value.toInt().toString()
            else String.format(java.util.Locale.getDefault(), "%.1f", value)
        " · $formatted mm"
    }.orEmpty()
    val raw = if (camera.supportsRaw) " · RAW" else ""
    return role + focal + raw
}
