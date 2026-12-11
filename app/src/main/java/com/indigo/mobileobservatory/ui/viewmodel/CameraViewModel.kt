package com.indigo.mobileobservatory.ui.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.pointing.PointingReferenceCameraState
import com.indigo.mobileobservatory.pointing.PointingReferenceIssue
import com.indigo.mobileobservatory.pointing.PointingReferencePreflight
import com.indigo.mobileobservatory.pointing.PointingReferenceState
import com.indigo.mobileobservatory.pointing.MainPushSnapshot
import com.indigo.mobileobservatory.astrometry.SolvedImageWcs
import com.indigo.mobileobservatory.pointing.OpticalObservation
import com.indigo.mobileobservatory.accessories.AccessoryDeviceManager
import com.indigo.mobileobservatory.accessories.power.DewHeaterMode
import com.indigo.mobileobservatory.accessories.power.PowerInterfaceNames
import com.indigo.mobileobservatory.camera.*
import com.indigo.mobileobservatory.camera.playerone.PlayerOneCamera
import com.indigo.mobileobservatory.camera.qhyccd.QhyCamera
import com.indigo.mobileobservatory.camera.zwo.ZwoAsiCamera
import com.indigo.mobileobservatory.camera.toupcam.EAFInfo
import com.indigo.mobileobservatory.camera.toupcam.FilterWheelInfo
import com.indigo.mobileobservatory.camera.toupcam.ToupcamCamera
import com.indigo.mobileobservatory.license.License
import com.indigo.mobileobservatory.astrometry.AstapRunner
import com.indigo.mobileobservatory.astrometry.D50Manager
import com.indigo.mobileobservatory.astrometry.FitsSolveHintReader
import com.indigo.mobileobservatory.astrometry.PlateSolveResult
import com.indigo.mobileobservatory.astrometry.SolveCaptureSettings
import com.indigo.mobileobservatory.astrometry.retrySolveCapture
import com.indigo.mobileobservatory.astrometry.solveWithFallback
import com.indigo.mobileobservatory.mount.MountModule
import com.indigo.mobileobservatory.mount.MountAccessMode
import com.indigo.mobileobservatory.mount.MountCoordinates
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.MountMotionType
import com.indigo.mobileobservatory.mount.MountMotionState
import com.indigo.mobileobservatory.mount.MountSlewRate
import com.indigo.mobileobservatory.mount.SolarSweepRate
import com.indigo.mobileobservatory.solar.SolarFrameCadence
import com.indigo.mobileobservatory.mount.MountTrackingRate
import com.indigo.mobileobservatory.mount.MountProtocolType
import com.indigo.mobileobservatory.mount.MountTransportType
import com.indigo.mobileobservatory.mount.SkyWatcherMountMode
import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.EquatorialEpoch
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.mount.SkyWatcherEquatorialMath
import com.indigo.mobileobservatory.sequence.AutofocusRun
import com.indigo.mobileobservatory.sequence.DeviceUnavailable
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequenceEditorMode
import com.indigo.mobileobservatory.sequence.SequenceMosaicPlan
import com.indigo.mobileobservatory.sequence.SequenceEphemeris
import com.indigo.mobileobservatory.sequence.SequenceCaptureService
import com.indigo.mobileobservatory.sequence.SequenceRuntime
import com.indigo.mobileobservatory.sequence.SequenceSettings
import com.indigo.mobileobservatory.sequence.SequenceSkyTarget
import com.indigo.mobileobservatory.sequence.SequenceWorld
import com.indigo.mobileobservatory.sequence.SessionFrame
import com.indigo.mobileobservatory.sequence.VirtualSequenceHardware
import com.indigo.mobileobservatory.sequence.VirtualSequenceStatus
import com.indigo.mobileobservatory.sequence.countStars
import com.indigo.mobileobservatory.sequence.medianHalfLightRadius
import com.indigo.mobileobservatory.sequence.monoLuma
import com.indigo.mobileobservatory.sequence.catalog.SequenceHardwareSnapshot
import com.indigo.mobileobservatory.mount.PrecisionGotoMath
import com.indigo.mobileobservatory.mount.FieldMountRequest
import com.indigo.mobileobservatory.pointing.OpticalObservationKind
import com.indigo.mobileobservatory.mount.PrecisionGotoProgress
import com.indigo.mobileobservatory.ui.components.RecordLimit
import com.indigo.mobileobservatory.ui.components.RecordLimitType
import com.indigo.mobileobservatory.util.DeterministicResourceCleaner
import com.indigo.mobileobservatory.util.FileLogger
import com.indigo.mobileobservatory.util.ImageUtils
import com.indigo.mobileobservatory.recording.FITSWriter
import com.indigo.mobileobservatory.recording.FitsSequenceWriter
import com.indigo.mobileobservatory.recording.PlanetRecordingWindow
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import com.indigo.mobileobservatory.recording.Mp4Writer
import com.indigo.mobileobservatory.recording.PSERWriter
import com.indigo.mobileobservatory.recording.SERWriter
import com.indigo.mobileobservatory.recording.RawRecordingNormalizer
import com.indigo.mobileobservatory.recording.RecordingWriteOutcome
import com.indigo.mobileobservatory.recording.RecordingWriteSession
import com.indigo.mobileobservatory.stacking.LiveStackPhase
import com.indigo.mobileobservatory.stacking.LiveCaptureLimit
import com.indigo.mobileobservatory.stacking.LiveStackSession
import com.indigo.mobileobservatory.stacking.LiveStackAdmission
import com.indigo.mobileobservatory.stacking.StackRoiAspect
import com.indigo.mobileobservatory.stacking.StackRoiPlanner
import com.indigo.mobileobservatory.stacking.StackRoiContext
import com.indigo.mobileobservatory.stacking.StackRoiApplyPhase
import com.indigo.mobileobservatory.stacking.StackRoiApplyState
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.stacking.StackSessionKey
import com.indigo.mobileobservatory.stacking.StackMode
import com.indigo.mobileobservatory.stacking.StackingCoordinator
import com.indigo.mobileobservatory.stacking.StackTarget
import com.indigo.mobileobservatory.stacking.ScienceFrameProvenance
import com.indigo.mobileobservatory.stacking.SerCfaInterpretation
import com.indigo.mobileobservatory.stacking.CalibrationRecordingContext
import com.indigo.mobileobservatory.stacking.CalibrationType
import com.indigo.mobileobservatory.settings.CameraDefaults
import com.indigo.mobileobservatory.settings.CoverDefaults
import com.indigo.mobileobservatory.settings.DeviceSettingsRepository
import com.indigo.mobileobservatory.settings.FocuserDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.indigo.mobileobservatory.accessories.focuser.AutofocusFailure
import com.indigo.mobileobservatory.accessories.focuser.AutofocusMeter
import com.indigo.mobileobservatory.accessories.focuser.AutofocusPhase
import com.indigo.mobileobservatory.accessories.focuser.AutofocusProgress
import com.indigo.mobileobservatory.accessories.focuser.AutofocusSettings
import com.indigo.mobileobservatory.accessories.focuser.runAutofocusSweep
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class CaptureFormat { FITS, JPG }
enum class RecordFormat { SER, PSER, MP4, FITS }

typealias GuideStar = com.indigo.mobileobservatory.guide.GuideStar
typealias GuideCorrection = com.indigo.mobileobservatory.guide.GuideCorrection
typealias GuideHistoryPoint = com.indigo.mobileobservatory.guide.GuideHistoryPoint
typealias GuideAlgorithm = com.indigo.mobileobservatory.guide.GuideAlgorithm
typealias GuideCalibrationState = com.indigo.mobileobservatory.guide.GuideCalibrationState
typealias GuideCalibration = com.indigo.mobileobservatory.guide.GuideCalibration
private typealias GuideVector = com.indigo.mobileobservatory.guide.GuideVector
class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application

    companion object {
        private const val TAG = "CameraVM"
        private const val GOTO_TOLERANCE_DEG = 0.05
        private const val GOTO_STABLE_SAMPLES = 2
        private const val MOTION_STABLE_TOLERANCE_DEG = 0.01
        private const val MOTION_STABLE_SAMPLES = 3
        private const val RECORD_QUEUE_CAPACITY = 8
        /** A save notice stays visible for three seconds, then disappears. */
        private const val CAPTURE_NOTICE_MS = 3_000L
        /** One retained preview frame; a 26 MP RGB48 frame stays below this bound. */
        private const val MAX_DISPLAYED_FRAME_BYTES = 160L * 1024 * 1024
        /** Copy bandwidth for the retained frame; keeps the preview's cost unchanged. */
        private const val DISPLAYED_FRAME_COPY_BYTES_PER_SECOND = 256L * 1024 * 1024
        /** The shortest gap between two retained copies. */
        private const val MIN_DISPLAYED_FRAME_COPY_INTERVAL_MS = 50L
    }

    val cameraManager = DahengCameraManager(application)
    val guideCameraManager = DahengCameraManager(
        context = application,
        sessionName = "guide",
        enableAccessories = false
    )
    val accessoryManager = AccessoryDeviceManager(application)
    private val frameProcessor = FrameProcessor()
    private val guideFrameProcessor = FrameProcessor().apply { rawMonochrome = true }
    private val captureFrameProcessor = FrameProcessor(bitmapBufferCount = 1, downsample = false)
    private val softwareBinning = SoftwareBinning()
    val stacking = StackingCoordinator(application, viewModelScope,
        captureTemperature = { calibrationTemperature() },
        isSourceBusy = { file ->
        currentRecordingFile?.let { active ->
            runCatching { file.canonicalFile == active.canonicalFile }.getOrDefault(file.absoluteFile == active.absoluteFile)
        } == true
    })
    @Volatile private var stackFrameGeometry: Triple<Int, Int, PixelFormat>? = null
    private val scienceProvenance = ScienceFrameProvenance()
    private val previewEpoch = CameraPreviewEpoch()
    @Volatile private var activePreviewTraits: PixelTraits? = null
    @Volatile private var recordingDisplayTraits: PixelTraits? = null
    private val _cameraCfa = MutableStateFlow(SerCfaInterpretation.AUTO)
    val cameraCfa = _cameraCfa.asStateFlow()
    private val _showCameraCfaDialog = MutableStateFlow(false)
    val showCameraCfaDialog = _showCameraCfaDialog.asStateFlow()
    private val _cameraCfaApplying = MutableStateFlow(false)
    val cameraCfaApplying = _cameraCfaApplying.asStateFlow()
    private var cameraCfaDialogIdentity: String? = null
    private var cameraCfaDialogLayout: String? = null
    private var requestedPreviewColorIdentity: String? = null
    private val previewColorReset = PreviewColorReset()
    private val cameraCfaChoices = java.util.concurrent.ConcurrentHashMap<String, Pair<SerCfaInterpretation, String>>()
    private val captureSettingsMutex = Mutex()
    private val primaryCaptureOwner = AtomicReference<Camera?>(null)
    private val mainPushSampling = AtomicBoolean(false)
    private val pendingCaptureChanges = java.util.concurrent.atomic.AtomicInteger()
    private val _scienceCaptureReady = MutableStateFlow(false)
    val scienceCaptureReady = _scienceCaptureReady.asStateFlow()
    private val _liveStackPixelFormat = MutableStateFlow<PixelFormat?>(null)
    val liveStackPixelFormat: StateFlow<PixelFormat?> = _liveStackPixelFormat.asStateFlow()
    private val guideModule = com.indigo.mobileobservatory.guide.GuideModule()
    private val previewPipeline = PreviewPipeline(viewModelScope, frameProcessor, targetFps = 30, nativePixels = true)
    private val guidePreviewPipeline = PreviewPipeline(viewModelScope, guideFrameProcessor, targetFps = 12)
    private val autoExposureController = AutoExposureController()
    private val fitsWriter = FITSWriter()
    private val mountModule = MountModule(application, viewModelScope)
    internal val planetTracking = PlanetCaptureCoordinator(viewModelScope, mountModule, ::canMoveForPlanet)
    private val planetFrameLock = Any()
    val mountMotionState: StateFlow<MountMotionState> = mountModule.motionState
    val precisionGotoProgress: StateFlow<PrecisionGotoProgress> = mountModule.precisionGotoProgress
    private val astapRunner = AstapRunner(application)
    private val _virtualObservation = MutableStateFlow<com.indigo.mobileobservatory.simulation.VirtualObservatorySession?>(null)
    val virtualObservation = _virtualObservation.asStateFlow()
    private val _virtualObservationMessage = MutableStateFlow("")
    val virtualObservationMessage = _virtualObservationMessage.asStateFlow()
    private val _virtualObservationBusy = MutableStateFlow(false)
    val virtualObservationBusy = _virtualObservationBusy.asStateFlow()

    fun startVirtualObservation() {
        if (_virtualObservationBusy.value || _virtualObservation.value != null) return
        _virtualObservationBusy.value = true
        viewModelScope.launch {
            var session: com.indigo.mobileobservatory.simulation.VirtualObservatorySession? = null
            try {
                check(cameraManager.activeCamera == null && guideCameraManager.activeCamera == null &&
                    !mountModule.isConnected && !mountBusy.value) { app.getString(R.string.virtual_disconnect_first) }
                session = withContext(Dispatchers.IO) { com.indigo.mobileobservatory.simulation.VirtualObservatorySession(app) }
                check(cameraManager.openVirtualCamera(session.primary)) { app.getString(R.string.virtual_disconnect_first) }
                check(guideCameraManager.openVirtualCamera(session.guide)) { app.getString(R.string.virtual_disconnect_first) }
                mountModule.connectVirtual(session.mount)
                _virtualObservation.value = session
                _virtualObservationMessage.value = ""
            } catch (failure: Exception) {
                session?.let {
                    if (cameraManager.activeCamera === it.primary) disconnectCamera()
                    if (guideCameraManager.activeCamera === it.guide) disconnectGuideCamera()
                    it.close()
                }
                FileLogger.e("VirtualObservation", "Failed to connect virtual devices", failure)
                _virtualObservationMessage.value = if (failure.message == app.getString(R.string.virtual_disconnect_first))
                    app.getString(R.string.virtual_disconnect_first) else app.getString(R.string.virtual_start_failed)
                if (failure is CancellationException) throw failure
            } finally { _virtualObservationBusy.value = false }
        }
    }

    fun stopVirtualObservation() {
        val session = _virtualObservation.value ?: return
        stopMountMotion()
        _virtualObservation.value = null
        if (cameraManager.activeCamera === session.primary) disconnectCamera()
        if (guideCameraManager.activeCamera === session.guide) disconnectGuideCamera()
        mountModule.disconnectMount()
        session.close()
    }
    private val virtualSequenceHardware = if (BuildConfig.EMULATOR_TEST) {
        VirtualSequenceHardware()
    } else {
        null
    }
    private val noVirtualSequenceStatus = MutableStateFlow<VirtualSequenceStatus?>(null)
    val virtualSequenceStatus: StateFlow<VirtualSequenceStatus?> =
        virtualSequenceHardware?.status ?: noVirtualSequenceStatus.asStateFlow()
    val virtualSequenceHardwareSnapshot: SequenceHardwareSnapshot? =
        if (BuildConfig.EMULATOR_TEST) VirtualSequenceHardware.SNAPSHOT else null
    private val d50Manager = D50Manager(application)

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()
    internal val capturePreviewFrame: StateFlow<PreviewFrame?> = previewPipeline.frame
    internal val canInspectPreviewPixels = capturePreviewFrame.map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)

    internal fun setNativePreviewRegion(width: Int, height: Int, region: Roi?, sampleStep: Int) {
        previewPipeline.nativeRequest = region?.let { NativePreviewRequest(width, height, it, sampleStep) }
    }
    val previewPerformance: StateFlow<PreviewPerformanceStats> = previewPipeline.performance

    val histogram: StateFlow<HistogramData?> = frameProcessor.histogram
    internal val focusTrace get() = previewPipeline.focusAssist.state

    private val _focusAssistEnabled = MutableStateFlow(false)
    val focusAssistEnabled: StateFlow<Boolean> = _focusAssistEnabled.asStateFlow()

    private val _lp750PreviewEnabled = MutableStateFlow(false)
    val lp750PreviewEnabled: StateFlow<Boolean> = _lp750PreviewEnabled.asStateFlow()

    // Filter wheel state (delegates to FilterWheelController)
    private val fwController get() = accessoryManager.filterWheelController
    val filterWheelConnected: StateFlow<Boolean> = accessoryManager.filterWheelController.isConnected
    val filterWheelInfo: StateFlow<FilterWheelInfo?> = accessoryManager.filterWheelController.wheelInfo
    val filterWheelPosition: StateFlow<Int> = accessoryManager.filterWheelController.currentPosition
    val filterWheelSlotNames: StateFlow<List<String>> = accessoryManager.filterWheelController.slotNames
    val filterWheelMoving: StateFlow<Boolean> = accessoryManager.filterWheelController.isMoving
    val filterWheelBidirectional: StateFlow<Boolean> = accessoryManager.filterWheelController.bidirectional
    val accessoryDevices: StateFlow<List<AccessoryDeviceEntry>> = accessoryManager.devices
    val accessoryScanError: StateFlow<String?> = accessoryManager.scanError
    val activeFilterWheelDeviceId: StateFlow<Int?> = accessoryManager.activeFilterWheelDeviceId
    val activeFocuserDeviceId: StateFlow<Int?> = accessoryManager.activeFocuserDeviceId
    val activeCoverDeviceId: StateFlow<Int?> = accessoryManager.activeCoverDeviceId
    val activeRotatorDeviceId: StateFlow<Int?> = accessoryManager.activeRotatorDeviceId
    val activePowerBoxDeviceId: StateFlow<Int?> = accessoryManager.activePowerBoxDeviceId
    val powerBoxConnected = accessoryManager.powerBoxController.isConnected
    val powerBoxCapabilities = accessoryManager.powerBoxController.capabilities
    val powerBoxTelemetry = accessoryManager.powerBoxController.telemetry
    private val _powerBoxInterfaceNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val powerBoxInterfaceNames: StateFlow<Map<String, String>> =
        _powerBoxInterfaceNames.asStateFlow()

    // EAF (Electric Auto Focuser) state
    private val eafCtrl get() = accessoryManager.focuserController
    val eafConnected: StateFlow<Boolean> = accessoryManager.focuserController.isConnected
    val eafInfo: StateFlow<EAFInfo?> = accessoryManager.focuserController.eafInfo
    val eafPosition: StateFlow<Int> = accessoryManager.focuserController.currentPosition
    val eafMoving: StateFlow<Boolean> = accessoryManager.focuserController.isMoving
    val eafTemperature: StateFlow<Float?> = accessoryManager.focuserController.temperature
    val eafCommandFailed: StateFlow<Boolean> = accessoryManager.focuserController.commandFailed

    val coverConnected = accessoryManager.coverController.isConnected
    val coverState = accessoryManager.coverController.coverState
    val calibratorState = accessoryManager.coverController.calibratorState
    val calibratorBrightness = accessoryManager.coverController.brightness
    val calibratorMaxBrightness = accessoryManager.coverController.maxBrightness
    val coverDeviceInfo = accessoryManager.coverController.deviceInfo

    val rotatorConnected = accessoryManager.rotatorController.isConnected
    val rotatorAngle = accessoryManager.rotatorController.angle
    val rotatorPositionSteps = accessoryManager.rotatorController.positionSteps
    val rotatorMoving = accessoryManager.rotatorController.isMoving
    val rotatorStepsPerDegree = accessoryManager.rotatorController.stepsPerDegree
    val rotatorStepsPerDegreeFromBoard =
        accessoryManager.rotatorController.stepsPerDegreeFromBoard
    val rotatorSupportsStepConfiguration =
        accessoryManager.rotatorController.supportsStepConfiguration
    val rotatorReversed = accessoryManager.rotatorController.reversed
    val rotatorHold = accessoryManager.rotatorController.hold
    val rotatorSupportsHold = accessoryManager.rotatorController.supportsHold
    val rotatorDeviceInfo = accessoryManager.rotatorController.deviceInfo

    // Cooling / TEC state (active for any CoolingCapable camera)
    private val _coolingInfo = MutableStateFlow<CoolingInfo?>(null)
    val coolingInfo: StateFlow<CoolingInfo?> = _coolingInfo.asStateFlow()
    private val _coolerOn = MutableStateFlow(false)
    val coolerOn: StateFlow<Boolean> = _coolerOn.asStateFlow()
    private val _targetTempTenths = MutableStateFlow(0)
    val targetTempTenths: StateFlow<Int> = _targetTempTenths.asStateFlow()
    private val _sensorTempTenths = MutableStateFlow(0)
    val sensorTempTenths: StateFlow<Int> = _sensorTempTenths.asStateFlow()
    private val _tecVoltageTenths = MutableStateFlow(0)
    val tecVoltageTenths: StateFlow<Int> = _tecVoltageTenths.asStateFlow()
    private val _coolingPowerPct = MutableStateFlow(0f)
    val coolingPowerPct: StateFlow<Float> = _coolingPowerPct.asStateFlow()
    private val _tempHistory = MutableStateFlow<List<TempHistoryPoint>>(emptyList())
    val tempHistory: StateFlow<List<TempHistoryPoint>> = _tempHistory.asStateFlow()
    private val _rampStatus = MutableStateFlow("")
    val rampStatus: StateFlow<String> = _rampStatus.asStateFlow()

    private val _heaterSupported = MutableStateFlow(false)
    val heaterSupported: StateFlow<Boolean> = _heaterSupported.asStateFlow()
    private val _heaterLevel = MutableStateFlow(0)
    val heaterLevel: StateFlow<Int> = _heaterLevel.asStateFlow()
    private val _heaterMaxLevel = MutableStateFlow(0)
    val heaterMaxLevel: StateFlow<Int> = _heaterMaxLevel.asStateFlow()
    private val _fanSupported = MutableStateFlow(false)
    val fanSupported: StateFlow<Boolean> = _fanSupported.asStateFlow()
    private val _fanLevel = MutableStateFlow(0)
    val fanLevel: StateFlow<Int> = _fanLevel.asStateFlow()
    private val _fanMaxLevel = MutableStateFlow(0)
    val fanMaxLevel: StateFlow<Int> = _fanMaxLevel.asStateFlow()

    val connectionState: StateFlow<ConnectionState> = cameraManager.connectionState
    val devices: StateFlow<List<DeviceEntry>> = cameraManager.devices

    private val _exposureUs = MutableStateFlow(10_000f)
    val exposureUs: StateFlow<Float> = _exposureUs.asStateFlow()

    private val _gain = MutableStateFlow(0f)
    val gain: StateFlow<Float> = _gain.asStateFlow()
    private val _gainCapability = MutableStateFlow<GainCapability?>(null)
    val gainCapability: StateFlow<GainCapability?> = _gainCapability.asStateFlow()
    private val _gainWriteInProgress = MutableStateFlow(false)
    val gainWriteInProgress: StateFlow<Boolean> = _gainWriteInProgress.asStateFlow()

    private val _usbBandwidth = MutableStateFlow<Int?>(null)
    val usbBandwidth: StateFlow<Int?> = _usbBandwidth.asStateFlow()
    private val _usbBandwidthRange = MutableStateFlow<IntRange?>(null)
    val usbBandwidthRange: StateFlow<IntRange?> = _usbBandwidthRange.asStateFlow()

    private val _offset = MutableStateFlow<Float?>(null)
    val offset: StateFlow<Float?> = _offset.asStateFlow()
    private val _offsetRange = MutableStateFlow<FloatRange?>(null)
    val offsetRange: StateFlow<FloatRange?> = _offsetRange.asStateFlow()
    private val _offsetLabel = MutableStateFlow("Offset")
    val offsetLabel: StateFlow<String> = _offsetLabel.asStateFlow()
    private val _offsetStep = MutableStateFlow(1f)
    val offsetStep: StateFlow<Float> = _offsetStep.asStateFlow()

    private val _pixelFormat = MutableStateFlow(PixelFormat.MONO8)
    val pixelFormat: StateFlow<PixelFormat> = _pixelFormat.asStateFlow()

    private val _supportedPixelFormats = MutableStateFlow<List<PixelFormat>>(listOf(PixelFormat.MONO8))
    val supportedPixelFormats: StateFlow<List<PixelFormat>> = _supportedPixelFormats.asStateFlow()

    private val _supportsHostRoi = MutableStateFlow(true)
    val supportsHostRoi: StateFlow<Boolean> = _supportsHostRoi.asStateFlow()
    private val _supportsCameraOverscan = MutableStateFlow(false)
    val supportsCameraOverscan: StateFlow<Boolean> = _supportsCameraOverscan.asStateFlow()
    private val _recordsLiveViewAsScience = MutableStateFlow(true)
    val recordsLiveViewAsScience: StateFlow<Boolean> = _recordsLiveViewAsScience.asStateFlow()

    private val _readoutMode = MutableStateFlow(ReadoutMode.NORMAL)
    val readoutMode: StateFlow<ReadoutMode> = _readoutMode.asStateFlow()

    private val _supportedReadoutModes = MutableStateFlow<List<ReadoutMode>>(listOf(ReadoutMode.NORMAL))
    val supportedReadoutModes: StateFlow<List<ReadoutMode>> = _supportedReadoutModes.asStateFlow()

    private val _nativeReadoutModes = MutableStateFlow<List<CameraNativeReadoutMode>>(emptyList())
    val nativeReadoutModes: StateFlow<List<CameraNativeReadoutMode>> = _nativeReadoutModes.asStateFlow()
    private val _nativeReadoutModeId = MutableStateFlow<String?>(null)
    val nativeReadoutModeId: StateFlow<String?> = _nativeReadoutModeId.asStateFlow()

    private val _detectedBitDepth = MutableStateFlow(8)
    val detectedBitDepth: StateFlow<Int> = _detectedBitDepth.asStateFlow()

    private val _roi = MutableStateFlow(Roi(0, 0, 1920, 1200))
    val roi: StateFlow<Roi> = _roi.asStateFlow()
    private val _roiApplying = MutableStateFlow(false)
    val roiApplying: StateFlow<Boolean> = _roiApplying.asStateFlow()
    private val _roiSyncRevision = MutableStateFlow(0)
    val roiSyncRevision: StateFlow<Int> = _roiSyncRevision.asStateFlow()
    private val roiApplyInFlight = AtomicBoolean(false)

    private val _binning = MutableStateFlow(1)
    val binning: StateFlow<Int> = _binning.asStateFlow()
    private val _binningUsesHardware = MutableStateFlow(false)
    val binningUsesHardware: StateFlow<Boolean> = _binningUsesHardware.asStateFlow()
    private val _binningUsesSdk = MutableStateFlow(false)
    val binningUsesSdk: StateFlow<Boolean> = _binningUsesSdk.asStateFlow()
    private val _binningUsesSoftware = MutableStateFlow(false)
    val binningUsesSoftware: StateFlow<Boolean> = _binningUsesSoftware.asStateFlow()
    private val _imagingWidth = MutableStateFlow(1920)
    val imagingWidth: StateFlow<Int> = _imagingWidth.asStateFlow()
    private val _imagingHeight = MutableStateFlow(1200)
    val imagingHeight: StateFlow<Int> = _imagingHeight.asStateFlow()

    private val _autoStretch = MutableStateFlow(true)
    val autoStretch: StateFlow<Boolean> = _autoStretch.asStateFlow()

    private val _flipH = MutableStateFlow(false)
    val flipH: StateFlow<Boolean> = _flipH.asStateFlow()

    private val _flipV = MutableStateFlow(false)
    val flipV: StateFlow<Boolean> = _flipV.asStateFlow()

    private val _rotation = MutableStateFlow(0)
    val rotation: StateFlow<Int> = _rotation.asStateFlow()

    private val _longExposureEnabled = MutableStateFlow(false)
    val longExposureEnabled: StateFlow<Boolean> = _longExposureEnabled.asStateFlow()

    private val _longExposureProgress = MutableStateFlow("")
    val longExposureProgress: StateFlow<String> = _longExposureProgress.asStateFlow()

    private val _exposureUiMinUs = MutableStateFlow(1f)
    val exposureUiMinUs: StateFlow<Float> = _exposureUiMinUs.asStateFlow()

    private val _exposureUiMaxUs = MutableStateFlow(ExposureLimits.SHORT_MAX_US)
    val exposureUiMaxUs: StateFlow<Float> = _exposureUiMaxUs.asStateFlow()

    private val _exposureCountdown = MutableStateFlow(0f)
    val exposureCountdown: StateFlow<Float> = _exposureCountdown.asStateFlow()

    private val _exposureProgressFraction = MutableStateFlow(0f)
    val exposureProgressFraction: StateFlow<Float> = _exposureProgressFraction.asStateFlow()

    @Volatile private var lastFrameArrivalMs = 0L
    private var exposureTimerJob: kotlinx.coroutines.Job? = null

    private val _autoExposureMode = MutableStateFlow(AutoExposureMode.OFF)
    val autoExposureMode: StateFlow<AutoExposureMode> = _autoExposureMode.asStateFlow()

    private val _fps = MutableStateFlow(0f)
    val fps: StateFlow<Float> = _fps.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordingFrameCount = MutableStateFlow(0)
    val recordingFrameCount: StateFlow<Int> = _recordingFrameCount.asStateFlow()

    private val _recordingDurationMs = MutableStateFlow(0L)
    val recordingDurationMs: StateFlow<Long> = _recordingDurationMs.asStateFlow()

    private val _recordingBytes = MutableStateFlow(0L)
    val recordingBytes: StateFlow<Long> = _recordingBytes.asStateFlow()

    private val _previewPaused = MutableStateFlow(false)
    val previewPaused: StateFlow<Boolean> = _previewPaused.asStateFlow()

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    /** Clears only the message that was presented, so an identical later event can show again. */
    internal fun consumeStatusMessage(shown: String) {
        if (_statusMessage.value == shown) _statusMessage.value = ""
    }

    /**
     * A short-lived notice shown once in the preview, e.g. the name of a saved
     * file. It is cleared on its own so the preview never keeps a stale caption.
     */
    private val _captureNotice = MutableStateFlow("")
    val captureNotice: StateFlow<String> = _captureNotice.asStateFlow()
    private var captureNoticeJob: Job? = null

    /**
     * The science frame behind the picture currently on screen. A still is written
     * from this frame, so a long exposure saves the exposure the user was looking
     * at instead of a later, unrelated frame. Large single exposures use a private
     * file so they do not consume another full-frame heap allocation during capture.
     * [displayedFrameLock] keeps source bytes and metadata consistent.
     */
    private val displayedFrameLock = Any()
    private var displayedFrameBuffer: ByteArray? = null
    private var displayedFrameFile: RandomAccessFile? = null
    private var displayedFrameWidth = 0
    private var displayedFrameHeight = 0
    private var displayedFrameFormat: PixelFormat? = null
    private var displayedFrameId = 0L
    private var displayedFrameTimestamp = 0L
    private var displayedFrameTraits: PixelTraits? = null
    private var displayedFrameExposureUs = 0f
    private var displayedFrameGain = 0f
    private var displayedFrameArrivalMs = 0L
    private var displayedFrameSoftwareBin = 1
    private var displayedFrameValid = false
    @Volatile private var displayedFrameCopyAtMs = 0L

    /** One frame with the exposure and gain that produced it. */
    private data class DisplayedScienceFrame(
        val frame: FrameData,
        val traits: PixelTraits?,
        val exposureUs: Float,
        val gain: Float,
        /** Wall-clock arrival, used to date the exposure in the FITS header. */
        val arrivalMs: Long
    )

    val guideConnectionState: StateFlow<ConnectionState> = guideCameraManager.connectionState
    val guideDevices: StateFlow<List<DeviceEntry>> = guideCameraManager.devices

    private val _guidePreviewBitmap = MutableStateFlow<Bitmap?>(null)
    val guidePreviewBitmap: StateFlow<Bitmap?> = _guidePreviewBitmap.asStateFlow()
    private val _guideExposing = MutableStateFlow(false)
    val guideExposing = _guideExposing.asStateFlow()
    private var guideAutoStartJob: Job? = null
    private val _guideAutoStarting = MutableStateFlow(false)
    val guideAutoStarting = _guideAutoStarting.asStateFlow()
    private val _guideProfile = MutableStateFlow<com.indigo.mobileobservatory.guide.GuideStarProfile?>(null)
    val guideProfile = _guideProfile.asStateFlow()
    private val _guideDisplayFrame = MutableStateFlow<com.indigo.mobileobservatory.guide.GuideDisplayFrame?>(null)
    val guideDisplayFrame = _guideDisplayFrame.asStateFlow()
    private val _guideCalibrationSteps = MutableStateFlow(12)
    val guideCalibrationSteps = _guideCalibrationSteps.asStateFlow()
    private val _guideCalibrationDistance = MutableStateFlow(25f)
    val guideCalibrationDistance = _guideCalibrationDistance.asStateFlow()
    private val _guideFocalLength = MutableStateFlow(0f)
    val guideFocalLength = _guideFocalLength.asStateFlow()
    private val _guideBacklashEnabled = MutableStateFlow(true)
    val guideBacklashEnabled = _guideBacklashEnabled.asStateFlow()
    private val guideDecBacklash = com.indigo.mobileobservatory.guide.GuideBacklashCompensation()
    private val _guideReadoutMode = MutableStateFlow(com.indigo.mobileobservatory.camera.ReadoutMode.NORMAL)
    val guideReadoutMode = _guideReadoutMode.asStateFlow()
    private val _guideReadoutModes = MutableStateFlow<List<com.indigo.mobileobservatory.camera.ReadoutMode>>(emptyList())
    val guideReadoutModes = _guideReadoutModes.asStateFlow()
    private val _guideNativeReadoutModes = MutableStateFlow<List<com.indigo.mobileobservatory.camera.CameraNativeReadoutMode>>(emptyList())
    val guideNativeReadoutModes = _guideNativeReadoutModes.asStateFlow()
    private val _guideNativeReadoutId = MutableStateFlow("")
    val guideNativeReadoutId = _guideNativeReadoutId.asStateFlow()

    private val _guideExposureUs = MutableStateFlow(1_000_000f)
    val guideExposureUs: StateFlow<Float> = _guideExposureUs.asStateFlow()

    private val _guideGain = MutableStateFlow(0f)
    val guideGain: StateFlow<Float> = _guideGain.asStateFlow()
    private val _guideGainCapability = MutableStateFlow<GainCapability?>(null)
    val guideGainCapability: StateFlow<GainCapability?> = _guideGainCapability.asStateFlow()
    private val _guideGainWriteInProgress = MutableStateFlow(false)
    val guideGainWriteInProgress: StateFlow<Boolean> = _guideGainWriteInProgress.asStateFlow()

    private val _guideFrameSize = MutableStateFlow(0 to 0)
    val guideFrameSize: StateFlow<Pair<Int, Int>> = _guideFrameSize.asStateFlow()
    private val _guideStar = MutableStateFlow<GuideStar?>(null)
    val guideStar: StateFlow<GuideStar?> = _guideStar.asStateFlow()

    private val _guideStars = MutableStateFlow<List<GuideStar>>(emptyList())
    val guideStars: StateFlow<List<GuideStar>> = _guideStars.asStateFlow()

    private val _guideReferenceStar = MutableStateFlow<GuideStar?>(null)
    val guideReferenceStar: StateFlow<GuideStar?> = _guideReferenceStar.asStateFlow()

    private val _guideReferenceStars = MutableStateFlow<List<GuideStar>>(emptyList())
    val guideReferenceStars: StateFlow<List<GuideStar>> = _guideReferenceStars.asStateFlow()

    private val _guideCorrection = MutableStateFlow<GuideCorrection?>(null)
    val guideCorrection: StateFlow<GuideCorrection?> = _guideCorrection.asStateFlow()

    private val _guideRunning = MutableStateFlow(false)
    val guideRunning: StateFlow<Boolean> = _guideRunning.asStateFlow()
    @Volatile private var guideStarLost = false
    private var guideDitherOffset = 0f to 0f // Guarded by guideOperationLock, in guide-camera pixels.
    private var pendingDitherSince: Long? = null // Guarded by guideOperationLock.

    private val _guideCalibrating = MutableStateFlow(false)
    val guideCalibrating: StateFlow<Boolean> = _guideCalibrating.asStateFlow()

    private val _guideCalibrationState = MutableStateFlow(GuideCalibrationState.IDLE)
    val guideCalibrationState: StateFlow<GuideCalibrationState> = _guideCalibrationState.asStateFlow()

    private val _guideCalibration = MutableStateFlow<GuideCalibration?>(null)
    val guideCalibration: StateFlow<GuideCalibration?> = _guideCalibration.asStateFlow()

    private val _guideStatus = MutableStateFlow(app.getString(R.string.guide_camera_disconnected))
    val guideStatus: StateFlow<String> = _guideStatus.asStateFlow()

    private val _showGuideDevicePicker = MutableStateFlow(false)
    val showGuideDevicePicker: StateFlow<Boolean> = _showGuideDevicePicker.asStateFlow()

    private val _guideRaAggressiveness = MutableStateFlow(0.7f)
    val guideRaAggressiveness: StateFlow<Float> = _guideRaAggressiveness.asStateFlow()

    private val _guideDecAggressiveness = MutableStateFlow(1.0f)
    val guideDecAggressiveness: StateFlow<Float> = _guideDecAggressiveness.asStateFlow()

    private val _guideHistory = MutableStateFlow<List<GuideHistoryPoint>>(emptyList())
    val guideHistory: StateFlow<List<GuideHistoryPoint>> = _guideHistory.asStateFlow()

    private val _guideRaRmsPx = MutableStateFlow(0f)
    val guideRaRmsPx: StateFlow<Float> = _guideRaRmsPx.asStateFlow()

    private val _guideDecRmsPx = MutableStateFlow(0f)
    val guideDecRmsPx: StateFlow<Float> = _guideDecRmsPx.asStateFlow()

    private val _guideTotalRmsPx = MutableStateFlow(0f)
    val guideTotalRmsPx: StateFlow<Float> = _guideTotalRmsPx.asStateFlow()

    private val _guidePulseMsPerPx = MutableStateFlow(120f)
    val guidePulseMsPerPx: StateFlow<Float> = _guidePulseMsPerPx.asStateFlow()

    private val _guideMinMovePx = MutableStateFlow(0.2f)
    val guideMinMovePx: StateFlow<Float> = _guideMinMovePx.asStateFlow()
    private val _guideDecMinMovePx = MutableStateFlow(0.2f)
    val guideDecMinMovePx = _guideDecMinMovePx.asStateFlow()

    private val _guideAlgorithm = MutableStateFlow(GuideAlgorithm.HYSTERESIS)
    val guideAlgorithm: StateFlow<GuideAlgorithm> = _guideAlgorithm.asStateFlow()
    private val _guideDecAlgorithm = MutableStateFlow(GuideAlgorithm.RESIST_SWITCH)
    val guideDecAlgorithm = _guideDecAlgorithm.asStateFlow()
    private val _guideFilterParameters = MutableStateFlow(com.indigo.mobileobservatory.guide.GuideFilterParameters())
    val guideFilterParameters = _guideFilterParameters.asStateFlow()
    private val _guideDecFilterParameters = MutableStateFlow(com.indigo.mobileobservatory.guide.GuideFilterParameters())
    val guideDecFilterParameters = _guideDecFilterParameters.asStateFlow()

    private val _guideMultiStarEnabled = MutableStateFlow(true)
    val guideMultiStarEnabled: StateFlow<Boolean> = _guideMultiStarEnabled.asStateFlow()

    private val _guideCalibrationPulseMs = MutableStateFlow(1200)
    val guideCalibrationPulseMs: StateFlow<Int> = _guideCalibrationPulseMs.asStateFlow()

    private val _guideRateSidereal = MutableStateFlow(.5f)
    val guideRateSidereal = _guideRateSidereal.asStateFlow()

    private val _guideReverseRa = MutableStateFlow(false)
    val guideReverseRa: StateFlow<Boolean> = _guideReverseRa.asStateFlow()

    private val _guideReverseDec = MutableStateFlow(false)
    val guideReverseDec: StateFlow<Boolean> = _guideReverseDec.asStateFlow()

    private val frameSnapshots = FrameSnapshotRequests<CameraCfaLayout.Snapshot>()
    private val cameraDefaultsMutex = Mutex()
    private val gainWriteMutex = Mutex()
    private val exposureWriteMutex = Mutex()
    private val guideGainWriteMutex = Mutex()
    private val guideOperationLock = Any()
    private val auxiliaryCaptureOwned = java.util.concurrent.atomic.AtomicBoolean(false)
    private var auxiliaryOrSolarCamera: Camera? = null // Protected by guideOperationLock.
    private val auxiliaryCollector = AtomicReference<com.indigo.mobileobservatory.pointing.AuxiliaryFrameCollector?>(null)
    @Volatile private var auxiliaryCaptureJob: Job? = null
    private val guideAcquisition by lazy {
        com.indigo.mobileobservatory.guide.GuideAcquisition(guideGainWriteMutex,
            current = { guideCameraManager.activeCamera },
            start = { startGuidePreview() },
            retireFrames = { guidePreviewPipeline.stop(clearFrame = false); guideMeasurements.clear() },
            publish = { _guideExposing.value = it })
    }
    val guideExposureRequested get() = guideAcquisition.requestedState
    private val pendingGuideWrites = mutableListOf<Camera>()
    private val pendingPrimaryWrites = mutableListOf<Camera>() // Under guideOperationLock; one entry per queued write.
    private val pendingGuideSettings get() = pendingGuideWrites.size // Under guideOperationLock.
    private var lastGuideQualityLogMs = 0L
    private val _auxiliaryCaptureBusy = MutableStateFlow(false)
    val auxiliaryCaptureBusy = _auxiliaryCaptureBusy.asStateFlow()
    private val _guideCameraGeometry = MutableStateFlow<com.indigo.mobileobservatory.astro.ConnectedOpticsGeometry?>(null)
    val guideCameraGeometry = _guideCameraGeometry.asStateFlow()
    private val _guidePixelFormat = MutableStateFlow(PixelFormat.MONO8)
    val guidePixelFormat = _guidePixelFormat.asStateFlow()
    private val _guideSupportedPixelFormats = MutableStateFlow<List<PixelFormat>>(emptyList())
    val guideSupportedPixelFormats = _guideSupportedPixelFormats.asStateFlow()
    private val _guideReferenceReady = MutableStateFlow(false)
    val guideReferenceReady = _guideReferenceReady.asStateFlow()
    private val auxiliaryMotionMonitor = AtomicReference<com.indigo.mobileobservatory.pointing.AuxiliaryOpticalMotion?>(null)
    private val _auxiliaryOpticalMotion = MutableStateFlow(com.indigo.mobileobservatory.pointing.AuxiliaryOpticalMotionState())
    val auxiliaryOpticalMotion = _auxiliaryOpticalMotion.asStateFlow()
    private val guideDeliveryLock = Any()
    private val guideDeliveryTimes = LinkedHashMap<Pair<Long?, Long>, Pair<Long, Long>>()
    private var guideDeliveryElapsedMs = 0L
    private var guideDeliveryGeneration: Long? = null
    private val guideMeasurements = com.indigo.mobileobservatory.guide.GuideMeasurements()
    private val guideTasks by lazy { com.indigo.mobileobservatory.guide.GuideTaskRunner(viewModelScope,
        { direction, durationMs ->
            val virtual = guideCameraManager.activeCamera as? com.indigo.mobileobservatory.simulation.VirtualCamera
            check((virtual == null && mountModule.virtualObservatory == null) ||
                virtual != null && virtual.observatory === mountModule.virtualObservatory) { "Guide camera and mount simulation sessions do not match" }
            // The pulse estimator divides the requested travel by the configured sidereal
            // multiplier. The mount must turn at that same multiplier, or every step
            // travels a scaled distance and the calibration overshoots its target.
            mountModule.setGuideRate(com.indigo.mobileobservatory.mount.MountSlewRate
                .forGuideRateSidereal(_guideRateSidereal.value))
            mountModule.startGuidePulse(direction, durationMs)
        },
        { direction ->
            try { mountModule.stopGuidePulse(direction) }
            catch (failure: Exception) { runCatching { mountModule.stopAllMotion() }; throw failure }
        }) }
    @Volatile private var pendingGuideConnect = false
    private var lastRaGuideOutputPx = 0f
    private var lastDecGuideOutputPx = 0f
    private var lastRaGuideErrorPx = 0f
    private var lastDecGuideErrorPx = 0f
    @Volatile private var serWriter: SERWriter? = null
    @Volatile private var pserWriter: PSERWriter? = null
    @Volatile private var mp4Writer: Mp4Writer? = null
    @Volatile private var fitsSequenceWriter: FitsSequenceWriter? = null
    @Volatile private var currentRecordingFile: File? = null
    @Volatile private var recordingCaptureKey: StackSessionKey? = null
    @Volatile private var recordingCaptureChanged = false
    @Volatile private var recordingCaptureTemperature: Double? = null
    private data class RawRecordingLayout(val width: Int, val height: Int, val format: PixelFormat, val traits: PixelTraits)
    @Volatile private var rawRecordingLayout: RawRecordingLayout? = null
    private val recordingEnqueueLock = Any()
    internal data class QueuedSample(val frame: FrameData, val readoutUtc: Instant?, val elapsedMs: Long)
    private class RecordingAdmission(val window: PlanetRecordingWindow?, val startedMs: Long) {
        // An incompatible frame ends this writer once. Set under recordingEnqueueLock.
        @Volatile var layoutChanged = false
    }
    @Volatile private var recordingAdmission: RecordingAdmission? = null
    private val recordWriteQueue = LinkedBlockingQueue<QueuedSample>(RECORD_QUEUE_CAPACITY)
    private val recordBufferPool = ReusableByteArrayPool(RECORD_QUEUE_CAPACITY)
    private val recordDroppedFrames = AtomicLong(0)
    private val recordingLifecycleLock = Any()
    private var solarCaptureOwned = false // Protected by recordingLifecycleLock.
    @Volatile private var recordingWriteSession: RecordingWriteSession<QueuedSample>? = null
    @Volatile private var solarRecordingCadence: SolarFrameCadence? = null
    @Volatile private var recordingSaveToGallery = false
    private val _recordingFinalizing = MutableStateFlow(false)
    val recordingFinalizing = _recordingFinalizing.asStateFlow()
    private val _stackRoiApplyState = MutableStateFlow(StackRoiApplyState())
    val stackRoiApplyState = _stackRoiApplyState.asStateFlow()

    private val _captureFormat = MutableStateFlow(CaptureFormat.JPG)
    val captureFormat: StateFlow<CaptureFormat> = _captureFormat.asStateFlow()

    private val _recordFormat = MutableStateFlow(RecordFormat.MP4)
    val recordFormat: StateFlow<RecordFormat> = _recordFormat.asStateFlow()

    private val _recordLimit = MutableStateFlow(RecordLimit(RecordLimitType.NONE, 0))
    val recordLimit: StateFlow<RecordLimit> = _recordLimit.asStateFlow()

    private val _captureSelection = MutableStateFlow(CaptureSelection())
    val captureSelection = _captureSelection.asStateFlow()

    private val _showDevicePicker = MutableStateFlow(false)
    val showDevicePicker: StateFlow<Boolean> = _showDevicePicker.asStateFlow()

    private val prefs = application.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
    val supportsVulkanPreview = application.packageManager.hasSystemFeature(
        android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x00400000)
    private val _vulkanPreviewEnabled = MutableStateFlow(supportsVulkanPreview && prefs.getBoolean("vulkan_bayer_preview", false))
    val vulkanPreviewEnabled = _vulkanPreviewEnabled.asStateFlow()
    val vulkanPreviewStatus = frameProcessor.vulkanBayerStatus

    init { frameProcessor.vulkanBayerPreview = _vulkanPreviewEnabled.value }

    fun setVulkanPreview(enabled: Boolean) {
        val useGpu = enabled && supportsVulkanPreview
        if (useGpu == _vulkanPreviewEnabled.value) return
        frameProcessor.vulkanBayerPreview = useGpu
        _vulkanPreviewEnabled.value = useGpu
        prefs.edit().putBoolean("vulkan_bayer_preview", useGpu).apply()
    }

    // PHD2 toggles the star view between raw pixels and an interpolated display
    // (src/star_profile.cpp, ProfileWindow::OnLClick). The choice is a display
    // preference, so it survives restarts.
    private val _guideStarRawView = MutableStateFlow(prefs.getBoolean("guide_star_raw_view", false))
    val guideStarRawView: StateFlow<Boolean> = _guideStarRawView.asStateFlow()

    fun setGuideStarRawView(raw: Boolean) {
        _guideStarRawView.value = raw
        prefs.edit().putBoolean("guide_star_raw_view", raw).apply()
    }

    private val deviceSettings = DeviceSettingsRepository(application)
    private val _sequenceSettings = MutableStateFlow(deviceSettings.sequenceSettings())
    val sequenceSettings: StateFlow<SequenceSettings> = _sequenceSettings.asStateFlow()

    fun updateSequenceSettings(settings: SequenceSettings) {
        _sequenceSettings.value = settings
        deviceSettings.saveSequenceSettings(settings)
    }

    val mountConnectionState = mountModule.mountConnectionState
    val mountHost = mountModule.mountHost
    val mountPort = mountModule.mountPort
    val synScanHost = mountModule.synScanHost
    val synScanPort = mountModule.synScanPort
    val skyWatcherMountMode = mountModule.skyWatcherMountMode
    val mountTransport = mountModule.mountTransport
    val mountUsbDevices = mountModule.mountUsbDevices
    val mountUsbDeviceId = mountModule.mountUsbDeviceId
    val mountBaudRate = mountModule.mountBaudRate
    val mountBluetoothDevices = mountModule.mountBluetoothDevices
    val mountBluetoothAddress = mountModule.mountBluetoothAddress
    val mountProtocol = mountModule.mountProtocol
    val mountDetectedInfo = mountModule.mountDetectedInfo
    val mountCoordinates = mountModule.mountCoordinates
    val mountAccessMode = mountModule.mountAccessMode
    private val _mountStopSignal = MutableStateFlow(0L)
    val mountStopSignal = _mountStopSignal.asStateFlow()
    val mountPointingCapabilities = mountModule.pointingCapabilities
    val mountModelRevision = mountModule.modelRevision
    val fieldMountSyncFields = mountModule.fieldSyncFields
    val mountAxisObservation = mountModule.axisObservation
    val mountSite = mountModule.mountSite
    val mountTime = mountModule.mountTime
    val sequenceRuntime: SequenceRuntime by lazy {
        val files = getApplication<Application>()
        SequenceRuntime(
            templatesDir = com.indigo.mobileobservatory.sequence.SavedSequences.directory(files.filesDir),
            sessionsDir = File(files.getExternalFilesDir("captures"), "Sequences"),
            scope = viewModelScope,
            hardware = virtualSequenceHardware ?: CameraSequenceHardware(this),
            runLifetime = { work ->
                if (SequenceFeature.ENABLED && virtualSequenceHardware == null && sequenceRuntime.runRequiresEquipment()) {
                    SequenceCaptureService.protect(files, sequenceRuntime.state, sequenceRuntime::stop, work)
                } else work()
            },
            world = virtualSequenceHardware ?: object : SequenceWorld {
                override fun altitudeDeg(target: Pair<Double, Double>?): Double? = sequenceTargetAltitude(target)
                override fun altitudeRising(target: Pair<Double, Double>?): Boolean? {
                    val now = Instant.now()
                    val altitude = sequenceTargetAltitude(target, now) ?: return null
                    return (sequenceTargetAltitude(target, now.plusSeconds(60)) ?: return null) > altitude
                }
                override fun minutesToMeridian(target: Pair<Double, Double>?): Double? = sequenceMinutesToMeridian(target)
                override fun temperatureC(): Double? = connectedCameraTemperatureC()
                override fun lastHfr(): Double? = sequenceRuntime.frames.value.lastOrNull()?.hfr
                override fun filterName(): String? = currentFilterName()
                override fun observerLatitudeDeg(): Double? = mountSite.value?.latitudeDeg
                override fun observerLongitudeDeg(): Double? = mountSite.value?.longitudeDeg
                override fun sunAltitudeDeg(): Double? {
                    val site = mountSite.value ?: return null
                    return SequenceEphemeris.sunAltitudeDeg(
                        Instant.now(),
                        ObserverSite(site.latitudeDeg, site.longitudeDeg)
                    )
                }
                override fun moonAltitudeDeg(): Double? {
                    val site = mountSite.value ?: return null
                    return SequenceEphemeris.moonAltitudeDeg(
                        Instant.now(),
                        ObserverSite(site.latitudeDeg, site.longitudeDeg)
                    )
                }
                override fun moonIlluminationPct(): Double = SequenceEphemeris.moonIlluminationPct(Instant.now())
            }
        )
    }
    private val _sequenceSkyPick = MutableStateFlow<SequenceSkyTarget?>(null)
    val sequenceSkyPick: StateFlow<SequenceSkyTarget?> = _sequenceSkyPick.asStateFlow()
    private val _sequenceMosaicPlan = MutableStateFlow<SequenceMosaicPlan?>(null)
    val sequenceMosaicPlan: StateFlow<SequenceMosaicPlan?> = _sequenceMosaicPlan.asStateFlow()
    private val _lastPlateSolvePositionAngleDeg = MutableStateFlow(
        prefs.getFloat("last_plate_solve_position_angle_deg", Float.NaN)
            .takeIf { it.isFinite() }
            ?.toDouble()
    )
    val lastPlateSolvePositionAngleDeg: StateFlow<Double?> =
        _lastPlateSolvePositionAngleDeg.asStateFlow()

    val pointingRepository = com.indigo.mobileobservatory.pointing.PointingRepository(app)
    private val rotatorPointingGuard = com.indigo.mobileobservatory.pointing.RotatorPointingGuard {
        // The primary camera's eccentricity is not measured; do not assume rotation preserves
        // either its optical axis or roll. Other optical paths and their hand-eye fits remain valid.
        val hadPrimaryCalibration = pointingRepository.relationships.value.any {
            it.valid && (it.source.opticalPathId == "primary" || it.target.opticalPathId == "primary")
        }
        pointingRepository.invalidateOpticalPath("primary", "rotator_changed")
        _lastPlateSolvePositionAngleDeg.value = null
        prefs.edit().remove("last_plate_solve_position_angle_deg").apply()
        if (hadPrimaryCalibration) _statusMessage.value = app.getString(R.string.wfp_rotator_changed)
    }
    private val _pointingOpticsRevision = MutableStateFlow(0L)
    val pointingOpticsRevision = _pointingOpticsRevision.asStateFlow()
    private val pointingOpticsPreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && (key.startsWith("star_map_") || key == "plate_focal_length_mm" || key in setOf(
                com.indigo.mobileobservatory.astro.UserOpticsCatalog.TELESCOPES_KEY,
                com.indigo.mobileobservatory.astro.UserOpticsCatalog.EYEPIECES_KEY,
                com.indigo.mobileobservatory.astro.UserOpticsCatalog.CAMERAS_KEY))) {
            _pointingOpticsRevision.value = _pointingOpticsRevision.value + 1
        }
    }

    fun pointingOpticsConfiguration(): com.indigo.mobileobservatory.astro.PointingOpticsConfiguration {
        val camera = cameraManager.activeCamera
        val info = camera?.cameraInfo
        val primary = if (camera != null && info?.pixelSizeUm != null) com.indigo.mobileobservatory.astro.ConnectedOpticsGeometry.fromSensorRoi(
            info.pixelSizeUm, info.sensorWidth, info.sensorHeight, camera.currentRoi, camera.roiSensorScale,
            CameraReferenceIdentity.of(camera), info.opticalCenterX, info.opticalCenterY) else null
        return com.indigo.mobileobservatory.astro.PointingOpticsConfiguration.load(
            com.indigo.mobileobservatory.astro.AndroidOpticsPrefs(prefs), primary, guideCameraGeometry.value,
            app.getString(R.string.connected_camera_sensor))
    }

    fun primaryReferenceCameraId(): String? = cameraManager.activeCamera?.let(com.indigo.mobileobservatory.camera.CameraReferenceIdentity::of)

    internal fun requireMainPushAvailable(expectedId: String?, allowOwnedMountMotion: Boolean = false) {
        check(expectedId != null && primaryReferenceCameraId() == expectedId) { app.getString(R.string.sse_main_camera_needed) }
        check((allowOwnedMountMotion || !mountMotionState.value.isActive) && !_recordingFinalizing.value && !_isRecording.value &&
            (stacking.live.state.value.phase == LiveStackPhase.EMPTY || stacking.live.state.value.phase == LiveStackPhase.CLOSED) &&
            !stacking.calibration.state.value.busy && !planetTracking.enabled && !_focusAssistEnabled.value &&
            solarRecordingCadence == null && !(SequenceFeature.ENABLED && sequenceRuntime.running()) &&
            !synchronized(guideOperationLock) { guideUsesPhysicalCamera(cameraManager.activeCamera) ||
                isGuideCamera(cameraManager.activeCamera, auxiliaryOrSolarCamera) }) {
            app.getString(R.string.sse_main_camera_busy)
        }
        val optics = pointingOpticsConfiguration()
        check(optics.primary.mode == com.indigo.mobileobservatory.astro.FovInstrumentMode.SENSOR &&
            optics.primaryReferenceFocalLengthMm() != null) { app.getString(R.string.sse_main_optics_needed) }
    }

    internal fun hasMainPushIndex() = d50Manager.status().installed

    /** UI may cache the index check for its foreground lifetime. Acquisition always rechecks. */
    internal fun mainPushReferenceBlocker(databaseInstalled: Boolean? = null): String? = try {
        synchronized(recordingLifecycleLock) {
            requireMainPushAvailable(primaryReferenceCameraId())
            if (!mainPushSampling.get()) requirePointingReferenceReady(databaseInstalled = databaseInstalled)
        }
        null
    } catch (failure: IllegalStateException) {
        failure.message ?: app.getString(R.string.sse_main_camera_busy)
    }
    fun auxiliaryReferenceCameraId(): String? = guideCameraManager.activeCamera?.let(com.indigo.mobileobservatory.camera.CameraReferenceIdentity::of)

    fun rememberSequenceSkyTarget(
        name: String,
        raHours: Double,
        decDeg: Double,
        positionAngleDeg: Double = 0.0
    ) {
        _sequenceSkyPick.value = SequenceSkyTarget(name, raHours, decDeg, positionAngleDeg)
    }

    fun addSequenceSkyTarget(
        name: String,
        raHours: Double,
        decDeg: Double,
        positionAngleDeg: Double = 0.0,
        destination: SequenceEditorMode = sequenceRuntime.mode.value
    ) {
        rememberSequenceSkyTarget(name, raHours, decDeg, positionAngleDeg)
        sequenceRuntime.addTarget(name, raHours, decDeg, positionAngleDeg, destination)
    }

    fun addSequenceMosaic(
        plan: SequenceMosaicPlan,
        destination: SequenceEditorMode
    ) {
        _sequenceMosaicPlan.value = plan
        rememberSequenceSkyTarget(
            plan.name,
            plan.centerRaHours,
            plan.centerDecDeg,
            plan.positionAngleDeg
        )
        sequenceRuntime.addMosaic(plan, destination)
    }

    fun recordPlateSolveResult(result: PlateSolveResult) {
        val angle = result.rotationDeg?.takeIf { result.success && it.isFinite() } ?: return
        val normalized = ((angle % 360.0) + 360.0) % 360.0
        _lastPlateSolvePositionAngleDeg.value = normalized
        prefs.edit().putFloat("last_plate_solve_position_angle_deg", normalized.toFloat()).apply()
    }

    val mountBusy = mountModule.mountBusy
    val mountSupportsSync: Boolean
        get() = mountModule.supportsSync
    val mountSupportsTimeSync: Boolean
        get() = mountModule.supportsTimeSync
    val mountConnectionMessage = mountModule.mountConnectionMessage
    val mountMoveStatus = mountModule.mountMoveStatus
    val mountSlewRate = mountModule.mountSlewRate
    val mountTrackingEnabled = mountModule.mountTrackingEnabled
    val mountTrackingRate = mountModule.mountTrackingRate
    private var frameCount = 0L
    private var fpsTimestamp = System.nanoTime()
    private var autoExpFrameSkip = 0
    fun canEditCaptureSelection(
        recording: Boolean = isRecording.value || recordingFinalizing.value,
        live: LiveStackPhase = stacking.live.state.value.phase,
        sequencing: Boolean = SequenceFeature.ENABLED && sequenceRuntime.running()
    ) = !recording && (live == LiveStackPhase.EMPTY || live == LiveStackPhase.CLOSED) && !sequencing

    fun setTargetName(name: String) {
        if (canEditCaptureSelection()) _captureSelection.update { it.withTarget(name) }
    }

    fun setCaptureFrameType(calibration: CalibrationType?) {
        if (canEditCaptureSelection()) _captureSelection.update { it.copy(calibration = calibration) }
    }

    fun toggleCaptureFormat() {
        _captureFormat.value = when (_captureFormat.value) {
            CaptureFormat.FITS -> CaptureFormat.JPG
            CaptureFormat.JPG -> CaptureFormat.FITS
        }
    }

    fun setCaptureFormat(label: String) {
        _captureFormat.value = when (label) {
            "FITS" -> CaptureFormat.FITS
            else -> CaptureFormat.JPG
        }
    }

    fun setRecordFormat(label: String) {
        selectRecordFormat(when (label) {
            "PSER" -> RecordFormat.PSER
            "MP4" -> RecordFormat.MP4
            "FITS" -> RecordFormat.FITS
            else -> RecordFormat.SER
        })
    }

    fun toggleRecordFormat() {
        selectRecordFormat(when (_recordFormat.value) {
            RecordFormat.SER -> RecordFormat.PSER
            RecordFormat.PSER -> RecordFormat.MP4
            RecordFormat.MP4 -> RecordFormat.FITS
            RecordFormat.FITS -> RecordFormat.SER
        })
    }

    private fun selectRecordFormat(format: RecordFormat): Unit = synchronized(recordingLifecycleLock) {
        val previous = _recordFormat.value
        if (format == previous || _isRecording.value || recordingWriteSession != null ||
            primaryCaptureOwner.get() != null || frameSnapshots.currentState != null) return@synchronized
        val cam = cameraManager.activeCamera
        if (cam is QhyCamera && cam.supportsSingleExposure &&
            (previous == RecordFormat.FITS) != (format == RecordFormat.FITS) &&
            stacking.live.state.value.phase != LiveStackPhase.RUNNING) {
            changeCaptureSettings(cam) { _recordFormat.value = format }
        } else _recordFormat.value = format
    }

    fun setRecordLimit(limit: RecordLimit) {
        _recordLimit.value = limit
        updateLiveStackCaptureLimit(limit)
    }

    fun setLiveStackTarget(target: StackTarget, resetConfirmed: Boolean = false): Boolean {
        val changed = stacking.setTarget(StackMode.LIVE, target, resetConfirmed)
        if (changed) updateLiveStackCaptureLimit(_recordLimit.value)
        return changed
    }

    private val _showPlayer = MutableStateFlow(false)
    val showPlayer: StateFlow<Boolean> = _showPlayer.asStateFlow()

    fun openPlayer() {
        _showPlayer.value = true
    }

    fun closePlayer() {
        _showPlayer.value = false
    }

    /** A file remains unavailable until the recording queue and writer have closed. */
    fun getActiveRecordingFile(): File? = currentRecordingFile

    fun openPlanetaryStack(file: File) {
        if (file.absoluteFile == currentRecordingFile?.absoluteFile) {
            stacking.open(StackMode.PLANETARY)
            stacking.report("recording_active")
            return
        }
        closePlayer()
        stacking.open(StackMode.PLANETARY, file)
    }

    fun getRecordingsDir(): File? {
        return getApplication<Application>().getExternalFilesDir("recordings")
    }
    
    fun getCapturesDir(): File? {
        return getApplication<Application>().getExternalFilesDir("captures")
    }

    fun showDevicePicker() { _showDevicePicker.value = true }
    fun hideDevicePicker() { _showDevicePicker.value = false }

    private var coolingJobs = mutableListOf<kotlinx.coroutines.Job>()
    private var environmentJobs = mutableListOf<kotlinx.coroutines.Job>()

    init {
        prefs.registerOnSharedPreferenceChangeListener(pointingOpticsPreferenceListener)
        _guideExposureUs.value = prefs.getFloat("guide_exposure_us", 1_000_000f)
            .coerceIn(50_000f, 5_000_000f)
        _guideCalibrationSteps.value = prefs.getInt("guide_calibration_steps", 12).coerceIn(5, 20)
        _guideCalibrationDistance.value = prefs.getFloat("guide_calibration_distance", 25f).coerceIn(10f, 50f)
        _guideCalibrationPulseMs.value = prefs.getInt("guide_calibration_pulse_ms", 1200).coerceIn(300, 5000)
        _guideRateSidereal.value = prefs.getFloat("guide_rate_sidereal", .5f).takeIf { it.isFinite() }?.coerceIn(.1f, 1f) ?: .5f
        _guideFocalLength.value = prefs.getFloat("guide_focal_length_mm", 0f)
        _guideBacklashEnabled.value = prefs.getBoolean("guide_backlash_enabled", true)
        _guideAlgorithm.value = runCatching { GuideAlgorithm.valueOf(prefs.getString("guide_algorithm", "HYSTERESIS")!!) }.getOrDefault(GuideAlgorithm.HYSTERESIS)
        _guideDecAlgorithm.value = runCatching { GuideAlgorithm.valueOf(prefs.getString("guide_dec_algorithm", "RESIST_SWITCH")!!) }
            .getOrDefault(GuideAlgorithm.RESIST_SWITCH).takeUnless { it == GuideAlgorithm.PREDICTIVE_RA } ?: GuideAlgorithm.RESIST_SWITCH
        _guideFilterParameters.value = com.indigo.mobileobservatory.guide.GuideFilterParameters(
            hysteresis = prefs.getFloat("guide_hysteresis", .1f).toDouble().coerceIn(0.0, .99),
            slopeWeight = prefs.getFloat("guide_slope_weight", 5f).toDouble().coerceIn(0.0, 20.0),
            fastSwitch = prefs.getBoolean("guide_fast_switch", true),
            predictionGain = prefs.getFloat("guide_prediction_gain", .5f).toDouble().coerceIn(0.0, 1.0),
            periodSeconds = prefs.getFloat("guide_period_seconds", 200f).toDouble().coerceIn(10.0, 2000.0),
            estimatePeriod = prefs.getBoolean("guide_estimate_period", true),
            exposureFactor = prefs.getFloat("guide_exposure_factor", 2f).toDouble().coerceIn(1.0, 20.0))
        _guideDecFilterParameters.value = com.indigo.mobileobservatory.guide.GuideFilterParameters(
            hysteresis = prefs.getFloat("guide_dec_hysteresis", .1f).toDouble().coerceIn(0.0, .99),
            slopeWeight = prefs.getFloat("guide_dec_slope_weight", 5f).toDouble().coerceIn(0.0, 20.0),
            fastSwitch = prefs.getBoolean("guide_dec_fast_switch", true),
            exposureFactor = prefs.getFloat("guide_dec_exposure_factor", 2f).toDouble().coerceIn(1.0, 20.0))
        _guideMultiStarEnabled.value = prefs.getBoolean("guide_multi_star", true)
        _guideReverseRa.value = prefs.getBoolean("guide_reverse_ra", false)
        _guideReverseDec.value = prefs.getBoolean("guide_reverse_dec", false)
        _guideRaAggressiveness.value = prefs.getFloat("guide_ra_aggressiveness_${_guideAlgorithm.value.name}",
            prefs.getFloat("guide_ra_aggressiveness", guideDefaultAggression(_guideAlgorithm.value)))
            .coerceIn(0.1f, 1.0f)
        _guideDecAggressiveness.value = prefs.getFloat("guide_dec_aggressiveness_${_guideDecAlgorithm.value.name}",
            prefs.getFloat("guide_dec_aggressiveness", guideDefaultAggression(_guideDecAlgorithm.value)))
            .coerceIn(0.1f, 1.0f)
        _guideMinMovePx.value = prefs.getFloat("guide_ra_min_move_${_guideAlgorithm.value.name}",
            prefs.getFloat("guide_min_move_px", if (_guideAlgorithm.value == GuideAlgorithm.Z_FILTER) .1f else .2f))
            .coerceIn(0.05f, 1.0f)
        _guideDecMinMovePx.value = prefs.getFloat("guide_dec_min_move_${_guideDecAlgorithm.value.name}",
            prefs.getFloat("guide_dec_min_move_px", _guideMinMovePx.value)).coerceIn(.05f, 1f)
        cameraManager.register()
        guideCameraManager.register()
        accessoryManager.register()
        mountModule.register()

        viewModelScope.launch {
            combine(rotatorConnected, rotatorMoving, rotatorAngle, rotatorReversed, rotatorStepsPerDegree) {
                    connected, moving, angle, reversed, steps ->
                com.indigo.mobileobservatory.pointing.RotatorPointingGuard.State(connected, moving, angle, reversed, steps)
            }.distinctUntilChanged().collect(rotatorPointingGuard::observe)
        }

        viewModelScope.launch {
            mountModule.activeUsbMountDeviceId.collect { deviceId ->
                accessoryManager.setExcludedUsbDeviceIds(
                    deviceId?.let { setOf(it) } ?: emptySet()
                )
            }
        }

        viewModelScope.launch {
            mountModule.statusMessage.collect { message ->
                if (message.isNotBlank()) _statusMessage.value = message
            }
        }
        viewModelScope.launch {
            combine(filterWheelMoving, filterWheelPosition, filterWheelConnected) { moving, position, connected ->
                Triple(moving, position, connected)
            }.distinctUntilChanged().drop(1).collect { (moving, _, _) ->
                invalidateStackSettings()
                if (!moving) cameraManager.activeCamera?.let { cam -> changeCaptureSettings(cam) {} }
            }
        }
        viewModelScope.launch {
            powerBoxCapabilities
                .map { it?.identity }
                .distinctUntilChanged()
                .collect { identity ->
                    _powerBoxInterfaceNames.value = if (identity == null) {
                        emptyMap()
                    } else {
                        withContext(Dispatchers.IO) {
                            deviceSettings.powerInterfaceNames(identity)
                        }
                    }
                }
        }
        viewModelScope.launch {
            cameraManager.connectionState.collect { state ->
                when (state) {
                    is ConnectionState.Connected -> {
                        val cam = cameraManager.activeCamera ?: return@collect
                        if (_stackRoiApplyState.value.phase != StackRoiApplyPhase.APPLYING)
                            _stackRoiApplyState.value = StackRoiApplyState()
                        _exposureUs.value = cam.currentExposureUs
                        _gainCapability.value = cam.gainCapability
                        _gain.value = cam.currentGain
                        syncOffsetCapability(cam)
                        _pixelFormat.value = cam.currentPixelFormat
                        _supportedPixelFormats.value = cam.supportedPixelFormats
                        _supportsHostRoi.value = cam.supportsHostRoi
                        _readoutMode.value = cam.currentReadoutMode
                        _supportedReadoutModes.value = cam.supportedReadoutModes
                        (cam as? CameraNativeReadoutModeCapable)?.let { readoutCapable ->
                            _nativeReadoutModes.value = readoutCapable.supportedNativeReadoutModes
                            _nativeReadoutModeId.value = readoutCapable.currentNativeReadoutModeId
                        } ?: run {
                            _nativeReadoutModes.value = emptyList()
                            _nativeReadoutModeId.value = null
                        }
                        withContext(Dispatchers.IO) {
                            applyCameraDefaults(cam)
                            applySavedUsbBandwidth(cam)
                        }
                        _gain.value = cam.currentGain
                        _gainCapability.value = cam.gainCapability
                        _pixelFormat.value = cam.currentPixelFormat
                        _supportedPixelFormats.value = cam.supportedPixelFormats
                        _recordsLiveViewAsScience.value = cam.recordsLiveViewAsScience
                        _readoutMode.value = cam.currentReadoutMode
                        (cam as? CameraNativeReadoutModeCapable)?.let { readoutCapable ->
                            _nativeReadoutModes.value = readoutCapable.supportedNativeReadoutModes
                            _nativeReadoutModeId.value = readoutCapable.currentNativeReadoutModeId
                        }
                        syncOffsetCapability(cam)
                        syncUsbBandwidthCapability(cam)
                        _roi.value = cam.currentRoi
                        try {
                            withContext(Dispatchers.IO) {
                                val connectedBin = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1
                                if (requiresColourBinFallback(cam)) applyBinning(cam, connectedBin)
                                else syncBinningState(cam, appBin = connectedBin)
                            }
                        } catch (failure: CancellationException) { throw failure }
                        catch (failure: Exception) {
                            Log.e(TAG, "Connected camera binning could not be verified", failure)
                            _statusMessage.value = app.getString(R.string.capture_error_detail, failure.message.orEmpty())
                            return@collect
                        }
                        _longExposureEnabled.value = cam.longExposureEnabled
                        refreshExposureUiLimits()
                        _statusMessage.value = ""
                        bindCoolingFlows(cam)
                        bindEnvironmentFlows(cam)
                        _previewPaused.value = false
                        if (cam is QhyCamera) withContext(Dispatchers.IO) {
                            captureSettingsMutex.withLock {
                                if (cameraManager.activeCamera === cam && !_previewPaused.value && !cam.isCapturing.value) startPreview()
                            }
                        } else startPreview()
                    }
                    is ConnectionState.Error -> {
                        _statusMessage.value = state.message
                    }
                    is ConnectionState.Disconnected -> {
                        invalidatePreviewRun()
                        closeFocusAssist()
                        cancelPendingFrameSnapshot("camera_disconnected")
                        clearDisplayedScienceFrame()
                        _showCameraCfaDialog.value = false
                        _cameraCfa.value = SerCfaInterpretation.AUTO
                        stacking.live.invalidate("camera_disconnected")
                        scienceProvenance.clear()
                        _scienceCaptureReady.value = false
                        stackFrameGeometry = null
                        _liveStackPixelFormat.value = null
                        previewPipeline.stop()
                        _previewBitmap.value = null
                        unbindCoolingFlows()
                        unbindEnvironmentFlows()
                        syncOffsetCapability(null)
                        syncUsbBandwidthCapability(null)
                        _nativeReadoutModes.value = emptyList()
                        _nativeReadoutModeId.value = null
                        _gainCapability.value = null
                        _gainWriteInProgress.value = false
                        _supportsHostRoi.value = true
                        _supportsCameraOverscan.value = false
                        _recordsLiveViewAsScience.value = true
                        resetBinningState()
                    }
                    is ConnectionState.Enumerating -> {
                        _statusMessage.value = app.getString(R.string.searching_cameras)
                    }
                    is ConnectionState.Connecting -> {
                        _statusMessage.value = app.getString(R.string.connecting)
                    }
                }
            }
        }

        var appliedFocuserId: String? = null
        viewModelScope.launch {
            eafInfo.collect { info ->
                val deviceId = info?.name ?: return@collect
                if (deviceId != appliedFocuserId) {
                    appliedFocuserId = deviceId
                    if (deviceSettings.hasFocuserDefaults(deviceId)) {
                        applyFocuserDefaults(deviceSettings.focuserDefaults(deviceId))
                    }
                }
            }
        }

        viewModelScope.launch {
            guideCameraManager.connectionState.collect { state ->
                when (state) {
                    is ConnectionState.Connected -> {
                        val cam = guideCameraManager.activeCamera ?: return@collect
                        synchronized(guideOperationLock) {
                            if (guideCaptureBlocked()) {
                                _guideStatus.value = app.getString(R.string.wfa_capture_busy)
                                return@collect
                            }
                            guideAcquisition.requested = true
                        }
                        cam.setExposureTime(_guideExposureUs.value)
                        _guideExposureUs.value = cam.currentExposureUs
                        _guideGainCapability.value = cam.gainCapability
                        _guideGain.value = cam.currentGain
                        stopGuideOperations(invalidateCalibration = true)
                        updateGuideCameraGeometry(cam)
                        _guidePixelFormat.value = cam.currentPixelFormat
                        _guideSupportedPixelFormats.value = cam.supportedPixelFormats.filterNot { it.isRgb }
                        refreshGuideReadout(cam)
                        _guideStatus.value = app.getString(R.string.guide_camera_connected_status, cam.cameraInfo?.name.orEmpty())
                        startGuidePreview()
                    }
                    is ConnectionState.Error -> {
                        guideAcquisition.requested = false; _guideExposing.value = false
                        guidePreviewPipeline.stop(clearFrame = false)
                        stopGuideOperations(invalidateCalibration = true)
                        auxiliaryCaptureJob?.cancel(CancellationException(state.message))
                        auxiliaryCollector.get()?.fail(IllegalStateException(state.message))
                        _guideCameraGeometry.value = null
                        _guideSupportedPixelFormats.value = emptyList()
                        _guideReferenceReady.value = false
                        _guideStatus.value = state.message
                        _guideRunning.value = false
                    }
                    is ConnectionState.Disconnected -> {
                        guideAcquisition.requested = false; _guideExposing.value = false
                        _guideProfile.value = null
                        _guideDisplayFrame.value = null
                        _guideReadoutModes.value = emptyList(); _guideNativeReadoutModes.value = emptyList()
                        stopGuideOperations(invalidateCalibration = true)
                        auxiliaryCaptureJob?.cancel(CancellationException("Auxiliary camera disconnected"))
                        auxiliaryCollector.get()?.fail()
                        _guideCameraGeometry.value = null
                        _guideSupportedPixelFormats.value = emptyList()
                        _guideReferenceReady.value = false
                        guidePreviewPipeline.stop()
                        _guidePreviewBitmap.value = null
                        _guideStar.value = null
                        _guideStars.value = emptyList()
                        _guideReferenceStar.value = null
                        _guideReferenceStars.value = emptyList()
                        _guideGainCapability.value = null
                        _guideGainWriteInProgress.value = false
                        _guideCorrection.value = null
                        _guideRunning.value = false
                        _guideCalibrating.value = false
                        _guideStatus.value = app.getString(R.string.guide_camera_disconnected)
                    }
                    is ConnectionState.Enumerating -> {
                        _guideStatus.value = app.getString(R.string.searching_guide_cameras)
                    }
                    is ConnectionState.Connecting -> {
                        _guideStatus.value = app.getString(R.string.connecting_guide_camera)
                    }
                }
            }
        }

        viewModelScope.launch {
            mountConnectionState.collect { state ->
                if (state !is com.indigo.mobileobservatory.mount.MountConnectionState.Connected &&
                    (_guideRunning.value || _guideCalibrating.value || _guideCalibration.value != null)) {
                    stopGuideOperations(invalidateCalibration = true)
                    _guideStatus.value = app.getString(R.string.connect_mount_before_guiding)
                }
            }
        }

        viewModelScope.launch {
            guideCameraManager.devices.collect { devices ->
                if (pendingGuideConnect && devices.isNotEmpty()) {
                    pendingGuideConnect = false
                    kotlinx.coroutines.delay(300)
                    requestGuideConnect()
                }
            }
        }

    }

    private val resourceCleaner by lazy {
        DeterministicResourceCleaner(
            ::closeMountTransport,
            ::cancelOwnedJobs,
            ::unregisterOwnedReceiver,
            { closeRecordingResources(saveToGallery = false) },
            ::closeOwnedDevices
        )
    }

    private fun cancelOwnedJobs() {
        invalidatePreviewRun()
        cancelPendingFrameSnapshot("workspace_closed")
        clearDisplayedScienceFrame()
        stacking.close()
        viewModelScope.coroutineContext.cancelChildren()
        previewPipeline.close()
        guidePreviewPipeline.close()
        stopExposureTimer()
        coolingJobs.forEach { it.cancel() }
        coolingJobs.clear()
        _guideRunning.value = false
        _guideCalibrating.value = false
        pendingGuideConnect = false
    }

    private fun unregisterOwnedReceiver() {
        prefs.unregisterOnSharedPreferenceChangeListener(pointingOpticsPreferenceListener)
        runCatching {
            mountModule.unregisterReceiver()
        }.onFailure { Log.w(TAG, "Mount USB receiver cleanup failed", it) }
    }

    private fun closeOwnedDevices() {
        runCatching { disconnectGuideCamera() }
            .onFailure { Log.e(TAG, "Guide camera cleanup failed", it) }
        runCatching { cameraManager.unregister() }
            .onFailure { Log.e(TAG, "Camera manager cleanup failed", it) }
        runCatching { guideCameraManager.unregister() }
            .onFailure { Log.e(TAG, "Guide camera manager cleanup failed", it) }
        runCatching { accessoryManager.unregister() }
            .onFailure { Log.e(TAG, "Accessory manager cleanup failed", it) }
    }

    private fun closeMountTransport() {
        // Release the mount USB handle before camera and accessory teardown can take longer.
        runCatching { mountModule.cancelJobs() }
            .onFailure { Log.e(TAG, "Mount job cancellation failed", it) }
        runCatching { mountModule.closeController() }
            .onFailure { Log.e(TAG, "Mount transport cleanup failed", it) }
    }

    override fun onCleared() {
        _virtualObservation.value?.close()
        resourceCleaner.close()
        frameProcessor.vulkanBayerPreview = false
        super.onCleared()
    }

    fun setMountHost(value: String) = mountModule.setMountHost(value)
    fun setMountAccessMode(value: MountAccessMode) = mountModule.setMountAccessMode(value)
    fun setMountLocalSite(latitudeDeg: Double, longitudeDeg: Double) = mountModule.setMountLocalSite(latitudeDeg, longitudeDeg)
    fun setMountPort(value: String) = mountModule.setMountPort(value)
    fun setSynScanHost(value: String) = mountModule.setSynScanHost(value)
    fun setSynScanPort(value: String) = mountModule.setSynScanPort(value)
    fun setSkyWatcherMountMode(value: SkyWatcherMountMode) = mountModule.setSkyWatcherMountMode(value)
    fun setMountTransport(value: MountTransportType) = mountModule.setMountTransport(value)
    fun setMountProtocol(value: MountProtocolType) = mountModule.setMountProtocol(value)
    fun setMountUsbDevice(value: Int) = mountModule.setMountUsbDevice(value)
    fun setMountBaudRate(value: String) = mountModule.setMountBaudRate(value)
    fun setMountBluetoothDevice(value: String) = mountModule.setMountBluetoothDevice(value)
    fun scanMountUsbDevices() = mountModule.scanMountUsbDevices()
    fun scanMountBluetoothDevices() = mountModule.scanMountBluetoothDevices()
    fun connectMount() = mountModule.connectMount()
    fun cancelMountConnection() = mountModule.cancelMountConnection()
    fun disconnectMount() { if (_virtualObservation.value != null) stopVirtualObservation() else mountModule.disconnectMount() }
    fun readMountSite() = mountModule.readMountSite()
    fun syncPhoneSiteToMount(latitudeDeg: Double, longitudeDeg: Double) =
        mountModule.syncPhoneSiteToMount(latitudeDeg, longitudeDeg)
    fun readMountTime() = mountModule.readMountTime()
    fun syncPhoneTimeToMount(epochMillis: Long = System.currentTimeMillis()) =
        mountModule.syncPhoneTimeToMount(epochMillis)
    fun gotoMountTarget(
        name: String,
        raHours: Double,
        decDeg: Double,
        frame: String = "JNOW"
    ) {
        val (jnowRa, jnowDec) = EquatorialEpoch.toJnowHours(raHours, decDeg, frame)
        mountModule.gotoMountTarget(name, jnowRa, jnowDec)
    }

    internal suspend fun slewSequenceMount(raHours: Double, decDeg: Double) {
        val (ra, dec) = EquatorialEpoch.toJnowHours(raHours, decDeg, "J2000")
        mountModule.slewForSequence(MountCoordinates(ra, dec))
    }

    internal suspend fun syncSequenceMount(raHours: Double, decDeg: Double) {
        val (ra, dec) = EquatorialEpoch.toJnowHours(raHours, decDeg, "J2000")
        mountModule.syncForSequence(MountCoordinates(ra, dec))
    }

    internal suspend fun homeSequenceMount() = mountModule.homeForSequence()
    internal suspend fun trackSequenceMount(rate: MountTrackingRate) = mountModule.setSequenceTrackingRate(rate)

    fun syncMountToTarget(
        name: String,
        raHours: Double,
        decDeg: Double,
        frame: String = "JNOW"
    ) {
        val (jnowRa, jnowDec) = EquatorialEpoch.toJnowHours(raHours, decDeg, frame)
        mountModule.syncMountToTarget(name, jnowRa, jnowDec)
    }

    val precisionSamples = com.indigo.mobileobservatory.polar.PolarSampleSession(retainFailure = { index, sample ->
        com.indigo.mobileobservatory.polar.retainSolveFailure(app, "precision_goto", index, sample)
    })
    private val precisionSolveMutex = Mutex()

    private fun precisionSolveSettings() = SolveCaptureSettings(
        exposureUs = prefs.getFloat("precision_exposure_us", if (_virtualObservation.value != null) 500_000f else 5_000_000f),
        searchRadiusDeg = prefs.getFloat("precision_search_radius_deg", 30f).toDouble(),
        blindFallback = prefs.getBoolean("precision_blind_fallback", true),
        gain = if (prefs.contains("precision_gain")) prefs.getFloat("precision_gain", 0f) else cameraManager.activeCamera?.currentGain,
        focalLengthMm = if (_virtualObservation.value != null) com.indigo.mobileobservatory.simulation.VirtualObservatory.FOCAL_MM.toDouble()
            else prefs.getFloat("plate_focal_length_mm", 0f).toDouble().takeIf { it > 0 },
        pixelSizeUm = cameraManager.activeCamera?.cameraInfo?.pixelSizeUm?.toDouble()?.takeIf { it > 0 }
            ?: prefs.getFloat("plate_pixel_size_um", 0f).toDouble().takeIf { it > 0 })

    fun startPrecisionGoto(
        name: String,
        raHours: Double,
        decDeg: Double,
        frame: String = "JNOW",
        toleranceArcmin: Double = PrecisionGotoMath.TOLERANCE_ARCMIN,
        ownerToken: String? = null,
        fieldRequest: FieldMountRequest? = null,
        fieldReference: OpticalObservation? = null
    ): Boolean {
        if (connectionState.value !is ConnectionState.Connected) {
            return mountModule.rejectPrecisionGoto(name, app.getString(R.string.precision_goto_need_camera))
        }
        val preflight = runCatching {
            _virtualObservation.value?.let { check(mountModule.virtualObservatory === it.model) { "Virtual mount is disconnected" } }
            val storedOptions = precisionSolveSettings()
            val options = if (fieldRequest == null) storedOptions else storedOptions.copy(
                focalLengthMm = pointingOpticsConfiguration().primaryReferenceFocalLengthMm()?.toDouble())
            val camera = _virtualObservation.value?.primary ?: synchronized(recordingLifecycleLock) { requirePointingReferenceReady(singleExposure = options) }
            if (fieldRequest != null) {
                check(fieldReference?.kind == OpticalObservationKind.MAIN_PLATE && fieldReference.identity.opticalPathId == "primary" &&
                    fieldReference.acquisitionDeviceId == CameraReferenceIdentity.of(camera) &&
                    fieldReference in pointingRepository.directObservations.value) {
                    app.getString(R.string.field_mount_measure_again)
                }
            }
            check(options.focalLengthMm != null && options.pixelSizeUm != null) { app.getString(R.string.plate_solve_need_optics) }
            options to camera
        }
        val preflightFailure = preflight.exceptionOrNull()
        if (preflightFailure != null) return mountModule.rejectPrecisionGoto(name,
            preflightFailure.message ?: app.getString(R.string.wfp_reference_busy))
        val (options, camera) = preflight.getOrThrow()
        val fieldInstallation = fieldRequest?.let { pointingRepository.captureRevision("primary") }
        var fieldExposureUtcMs: Long? = null
        val (jnowRa, jnowDec) = EquatorialEpoch.toJnowHours(raHours, decDeg, frame)
        if (!precisionGotoProgress.value.isActive) precisionSamples.clear()
        return mountModule.startPrecisionGoto(
            name = name,
            raHours = jnowRa,
            decDeg = jnowDec,
            maxIterations = if (fieldRequest?.action == com.indigo.mobileobservatory.mount.FieldMountAction.CHECK_POINTING) 1
                else PrecisionGotoMath.MAX_ITERATIONS,
            toleranceArcmin = PrecisionGotoMath.clampToleranceArcmin(toleranceArcmin),
            ownerToken = ownerToken,
            fieldRequest = fieldRequest?.let { request ->
                val stamp = requireNotNull(fieldReference).stamp
                request.copy(referenceValidUntilElapsedMs = stamp.elapsedMidpointMs - stamp.clockUncertaintyMs +
                    com.indigo.mobileobservatory.pointing.VerificationPolicy().maxAbsoluteAgeMs)
            },
            checkFieldOptics = {
                if (fieldInstallation != null) {
                    check(cameraManager.activeCamera === camera && pointingRepository.isSameInstallation(fieldInstallation)) {
                        app.getString(R.string.wfp_configuration_changed)
                    }
                    requireMainPushAvailable(CameraReferenceIdentity.of(camera), allowOwnedMountMotion = true)
                    check(!_guideRunning.value && !_guideCalibrating.value && !_guideAutoStarting.value &&
                        !guideTasks.busy && !auxiliaryCaptureOwned.get()) { app.getString(R.string.field_mount_equipment_busy) }
                    synchronized(recordingLifecycleLock) { requirePointingReferenceReady(expectedCamera = camera, singleExposure = options) }
                }
            },
            fieldExposureMidpoint = { fieldExposureUtcMs },
            onFinished = {
                val qhy = camera as? QhyCamera
                if (qhy != null && pausedQhyForCentering.compareAndSet(qhy, null)) resumeQhyAfterCentering(qhy)
            },
            captureAndSolve = { hint ->
                check(cameraManager.activeCamera === camera) { app.getString(R.string.wfp_configuration_changed) }
                fieldExposureUtcMs = null
                captureAndSolveForPrecisionGoto(hint, options) { fieldExposureUtcMs = it }
            }
        )
    }

    internal suspend fun stopSequenceCenter(ownerToken: String) = mountModule.stopOwnedPrecisionGoto(ownerToken)

    private suspend fun captureAndSolveForPrecisionGoto(hint: MountCoordinates?, options: SolveCaptureSettings = precisionSolveSettings(),
        onExposureMidpoint: (Long) -> Unit = {}): MountCoordinates = precisionSolveMutex.withLock {
        _virtualObservation.value?.let { session ->
            val result = retrySolveCapture(maxAttempts = 3) {
                precisionSamples.execute(0, {
                    val start = System.currentTimeMillis()
                    captureTempFitsForPlateSolve(options.exposureUs, options.gain).also {
                        onExposureMidpoint(start + (System.currentTimeMillis() - start) / 2)
                    }
                },
                    { com.indigo.mobileobservatory.simulation.VirtualObservatory.HEIGHT * com.indigo.mobileobservatory.simulation.VirtualObservatory.SCALE_ARCSEC / 3600 },
                    { file, fov -> session.solve(file, fov, hint, options.searchRadiusDeg) })
            }
            check(result.success) { result.message }
            val position = EquatorialEpoch.j2000DegToJnowHours(requireNotNull(result.raDeg), requireNotNull(result.decDeg))
            return@withLock MountCoordinates(position.first, position.second)
        }
        val camera = synchronized(recordingLifecycleLock) { requirePointingReferenceReady(singleExposure = options) }
        val info = requireNotNull(camera.cameraInfo)
        val identity = CameraReferenceIdentity.of(camera)
        pointingRepository.observeConnectedCamera("primary", identity)
        val revision = pointingRepository.captureRevision("primary")
        var captureStamp: com.indigo.mobileobservatory.pointing.ObservationStamp? = null
        var captureFile: File? = null
        var captureRoi = camera.currentRoi
        var captureRoiScale = camera.roiSensorScale
        val solved = retrySolveCapture(maxAttempts = 3) {
            precisionSamples.execute(0,
                capture = {
                    check(cameraManager.activeCamera === camera) { app.getString(R.string.polar_capture_no_camera) }
                    val startedUtc = System.currentTimeMillis()
                    val started = android.os.SystemClock.elapsedRealtime()
                    var capturedExposureUs = camera.currentExposureUs
                    val file = captureTempFitsForPlateSolve(options.exposureUs, options.gain,
                        options.focalLengthMm?.toFloat(), preferFullFrame = true, restoreQhySettings = true) { roi, scale ->
                        captureRoi = roi
                        captureRoiScale = scale
                        capturedExposureUs = camera.currentExposureUs
                    }
                    val ended = android.os.SystemClock.elapsedRealtime()
                    check(kotlin.math.abs((System.currentTimeMillis() - startedUtc) - (ended - started)) <= 250) {
                        "Clock changed during reference capture"
                    }
                    // Includes stop/readout/file-writing time as a conservative timing bound.
                    captureStamp = com.indigo.mobileobservatory.pointing.ObservationStamp(startedUtc + (ended - started) / 2,
                        (started + ended) / 2, (capturedExposureUs / 1000).toLong(), (ended - started + 1) / 2)
                    captureFile = file
                    file
                },
                fieldOfView = { file ->
                    val hints = FitsSolveHintReader.read(requireNotNull(file))
                    com.indigo.mobileobservatory.astrometry.PlateSolveOptics.astapFovDeg(hints,
                        options.focalLengthMm, options.pixelSizeUm)
                },
                solve = { file, fov -> astapRunner.solveWithFallback(file, fov, hint, options.searchRadiusDeg, options.blindFallback) },
                noFrame = app.getString(R.string.precision_goto_no_frame), missingOptics = app.getString(R.string.plate_solve_need_optics))
        }
        check(solved.success) { solved.message }
        val wcs = requireNotNull(solved.imageWcs) { "ASTAP returned no image geometry" }
        val observation = withContext(Dispatchers.IO) {
            recordSolvedReference(requireNotNull(captureFile), requireNotNull(captureStamp), captureRoi, info,
                wcs.width, wcs.height, "primary", captureRoiScale, identity, revision, solved)
        }
        val direction = observation.direction
        onExposureMidpoint(observation.stamp.utcMidpointMs)
        recordPlateSolveResult(solved)
        val (jnowRa, jnowDec) = EquatorialEpoch.j2000DegToJnowHours(direction.raDeg, direction.decDeg)
        MountCoordinates(raHours = jnowRa, decDeg = jnowDec)
    }

    suspend fun runPointingCalibrationMoves(targets: List<com.indigo.mobileobservatory.pointing.PhoneCatalogStar>,
        sample: suspend () -> Unit) = runPointingCalibrationMoves(targets, sample, beforeMove = {})

    suspend fun runPointingCalibrationMoves(targets: List<com.indigo.mobileobservatory.pointing.PhoneCatalogStar>,
        sample: suspend () -> Unit, beforeMove: () -> Unit) {
        require(targets.size in 2..4)
        val camera = synchronized(recordingLifecycleLock) { requirePointingReferenceReady() }
        val acquisitionIdentity = CameraReferenceIdentity.of(camera)
        val site = com.indigo.mobileobservatory.pointing.PhoneSiteProvider.currentSite(app)
        mountModule.verifyCalibrationEnvironment(site)
        val initialModel = mountModule.modelRevision.value
        mountModule.runCalibrationMotion { slew ->
            for (target in targets) {
                check(mountModule.modelRevision.value == initialModel && cameraManager.activeCamera === camera &&
                    CameraReferenceIdentity.of(camera) == acquisitionIdentity) {
                    app.getString(R.string.wfp_configuration_changed)
                }
                val horizontal = com.indigo.mobileobservatory.astro.CoordinateTransform.j2000ToTopocentric(
                    EquatorialCoordinates(target.raDeg, target.decDeg), Instant.now(), site, null)
                check(horizontal.altitudeDeg in 20.0..80.0) { app.getString(R.string.wfp_target_not_visible) }
                val (ra, dec) = EquatorialEpoch.j2000DegToJnowHours(target.raDeg, target.decDeg)
                // A later point can become unavailable after the preceding sample/settings edit.
                // Never begin that move on the assumption that a connected camera can sample.
                synchronized(recordingLifecycleLock) { requirePointingReferenceReady(expectedCamera = camera) }
                beforeMove()
                slew(target.name ?: "HIP ${target.hip}", MountCoordinates(ra, dec))
                sample()
            }
        }
    }

    suspend fun sequencePlateSolve(): Pair<Double, Double> {
        val solved = captureAndSolveForPrecisionGoto(mountCoordinates.value)
        val j2000 = EquatorialEpoch.jnowToJ2000(
            EquatorialCoordinates(solved.raHours * 15.0, solved.decDeg)
        )
        return (j2000.raDeg / 15.0).mod(24.0) to j2000.decDeg
    }
    fun moveMountRaBy(distanceDeg: Double, east: Boolean, rateDegPerSec: Double) {
        stopGuideOperations()
        if (guideTasks.busy) {
            _statusMessage.value = app.getString(R.string.guide_operation_busy)
            return
        }
        mountModule.moveMountRaBy(distanceDeg, east, rateDegPerSec)
    }
    fun stopMountRaMove() = mountModule.stopMountRaMove()
    suspend fun ensureMountTracking() = mountModule.ensureMountTracking()
    fun stopMountMotion() {
        _mountStopSignal.value += 1L
        mountModule.stopMountMotion()
        // The global mount stop disarms corrections; the camera can finish the same clip.
        planetTracking.leaveCapture()
        if (SequenceFeature.ENABLED && sequenceRuntime.running()) sequenceRuntime.pauseForMountStop()
        stopGuideOperations()
        _guideStatus.value = app.getString(R.string.guiding_stopped)
    }
    fun startMountManualMove(direction: MountDirection) = mountModule.startMountManualMove(direction)
    internal fun holdSolarManualMove(direction: MountDirection, ownerToken: String, raOnly: Boolean) {
        val rate = mountModule.mountSlewRate.value
        val tracking = mountModule.mountTrackingRate.value
        if ((raOnly && direction != MountDirection.EAST && direction != MountDirection.WEST) ||
            !mountModule.canSolarSweep || tracking != MountTrackingRate.SOLAR ||
            SolarSweepRate.entries.none { it.mountRate == rate }
        ) {
            FileLogger.w(TAG, "Solar manual hold blocked: direction=$direction tracking=$tracking rate=R${rate.index} mount=${mountModule.canSolarSweep}")
            return
        }
        FileLogger.i(TAG, "Solar manual hold requested: direction=$direction rate=R${rate.index}")
        mountModule.startMountManualMove(direction, ownerToken)
    }
    internal fun releaseSolarManualMove(ownerToken: String) = mountModule.releaseManualHold(ownerToken)
    fun stopMountManualMove(direction: MountDirection? = null) = mountModule.stopMountManualMove(direction)
    fun setMountSlewRate(rate: MountSlewRate) = mountModule.setMountSlewRate(rate)
    fun setMountTracking(enabled: Boolean) = mountModule.setMountTracking(enabled)
    fun setMountTrackingRate(rate: MountTrackingRate) = mountModule.setMountTrackingRate(rate)
    fun goMountHome() = mountModule.goMountHome()
    fun setMountHomeHere() = mountModule.setMountHomeHere()
    fun readMountCoordinates() = mountModule.readMountCoordinates()
    fun connectCamera(index: Int = 0) {
        val entry = cameraManager.devices.value.firstOrNull { it.index == index }
        if (entry != null && (guideCameraManager.holdsUsbDevice(entry.usbDevice) ||
                CameraSessionIsolation.incompatible(entry.brand, activeCameraBrand(guideCameraManager)))) {
            _statusMessage.value = app.getString(R.string.wfa_sdk_single_camera); return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _statusMessage.value = app.getString(R.string.connecting)
                cameraManager.openCamera(index)
            } catch (e: Throwable) {
                Log.e(TAG, "connectCamera failed", e)
                _statusMessage.value = app.getString(R.string.generic_error_detail, e.message.orEmpty())
            }
        }
    }

    fun connectCameraBySn(sn: String) {
        val entry = cameraManager.devices.value.firstOrNull { it.serialNumber == sn }
        if (entry != null && CameraSessionIsolation.incompatible(entry.brand, activeCameraBrand(guideCameraManager))) {
            _statusMessage.value = app.getString(R.string.wfa_sdk_single_camera)
            return
        }
        if (entry != null && guideCameraManager.holdsUsbDevice(entry.usbDevice)) {
            _statusMessage.value = app.getString(R.string.camera_in_use_as_guide)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _statusMessage.value = app.getString(R.string.connecting_serial, sn)
                FileLogger.i(TAG, "connectCameraBySn sn=$sn")
                cameraManager.openCameraBySn(sn)
            } catch (e: Throwable) {
                Log.e(TAG, "connectCameraBySn failed", e)
                _statusMessage.value = app.getString(R.string.generic_error_detail, e.message.orEmpty())
            }
        }
    }

    fun requestConnect() {
        cameraManager.enumerateDevices()
        _showDevicePicker.value = true
    }

    /** Manual, session-only demo; never replaces an active or pending real connection. */
    fun startSimulatedCamera() {
        viewModelScope.launch(Dispatchers.IO) {
            if (!cameraManager.openSimulatedCamera(app.getString(R.string.sim_camera_name))) {
                _statusMessage.value = app.getString(R.string.sim_camera_disconnect_first)
            }
        }
    }

    fun stopSimulatedCamera() {
        if (cameraManager.activeCamera is SimulatedCamera) disconnectCamera()
    }

    fun disconnectCamera() {
        if (_virtualObservation.value != null) { stopVirtualObservation(); return }
        invalidatePreviewRun()
        cancelPendingFrameSnapshot("camera_disconnected")
        clearDisplayedScienceFrame()
        stopRecording()
        stopExposureTimer()
        previewPipeline.stop()
        cameraManager.closeCamera()
        _previewBitmap.value = null
        _statusMessage.value = app.getString(R.string.disconnected)
    }

    fun showGuideDevicePicker() { _showGuideDevicePicker.value = true }
    fun hideGuideDevicePicker() { _showGuideDevicePicker.value = false }

    fun camerasAvailableToMain(devices: List<DeviceEntry>): List<DeviceEntry> =
        devices.filterNot { guideCameraManager.holdsUsbDevice(it.usbDevice) ||
            CameraSessionIsolation.incompatible(it.brand, activeCameraBrand(guideCameraManager)) }

    fun camerasAvailableToGuide(devices: List<DeviceEntry>): List<DeviceEntry> =
        devices.filterNot { cameraManager.holdsUsbDevice(it.usbDevice) ||
            CameraSessionIsolation.incompatible(it.brand, activeCameraBrand(cameraManager)) }

    private fun activeCameraBrand(manager: DahengCameraManager): CameraBrand? = when (manager.activeCamera) {
        is com.indigo.mobileobservatory.camera.toupcam.ToupcamCamera -> CameraBrand.TOUPCAM
        is com.indigo.mobileobservatory.camera.qhyccd.QhyCamera -> CameraBrand.QHY
        is com.indigo.mobileobservatory.camera.zwo.ZwoAsiCamera -> CameraBrand.ZWO
        is PlayerOneCamera -> CameraBrand.PLAYERONE
        else -> null
    }

    private fun updateGuideCameraGeometry(cam: Camera) {
        _guideReferenceReady.value = cam.isOpen.value && cam.sciencePixelTraits != null &&
            !cam.currentPixelFormat.isRgb && !cam.requiresHighBitScienceCapture
        val info = cam.cameraInfo ?: return
        _guideCameraGeometry.value = info.pixelSizeUm?.takeIf { it > 0 && it.isFinite() }?.let {
            com.indigo.mobileobservatory.astro.ConnectedOpticsGeometry.fromSensorRoi(it, info.sensorWidth,
                info.sensorHeight, cam.currentRoi, cam.roiSensorScale, CameraReferenceIdentity.of(cam),
                info.opticalCenterX, info.opticalCenterY)
        }
    }

    fun requestGuideConnect() {
        val listed = guideCameraManager.devices.value
        val devs = camerasAvailableToGuide(listed)
        when {
            listed.isEmpty() -> {
                pendingGuideConnect = true
                guideCameraManager.enumerateDevices()
            }
            devs.isEmpty() -> {
                pendingGuideConnect = false
                _guideStatus.value = app.getString(R.string.select_different_guide_camera)
                _showGuideDevicePicker.value = true
            }
            devs.size == 1 -> {
                connectGuideCameraBySn(devs[0].serialNumber)
            }
            else -> {
                _showGuideDevicePicker.value = true
            }
        }
    }

    fun connectGuideCameraBySn(sn: String) {
        if (synchronized(guideOperationLock) { guideCaptureBlocked() }) {
            _guideStatus.value = app.getString(R.string.wfa_capture_busy); return
        }
        val entry = guideCameraManager.devices.value.firstOrNull { it.serialNumber == sn }
        if (entry != null && CameraSessionIsolation.incompatible(entry.brand, activeCameraBrand(cameraManager))) {
            _guideStatus.value = app.getString(R.string.wfa_sdk_single_camera); return
        }
        if (entry != null && cameraManager.holdsUsbDevice(entry.usbDevice)) {
            _guideStatus.value = app.getString(R.string.select_different_guide_camera)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _guideStatus.value = app.getString(R.string.connecting_guide_serial, sn)
                guideCameraManager.openCameraBySn(sn)
            } catch (e: Throwable) {
                Log.e(TAG, "connectGuideCameraBySn failed", e)
                _guideStatus.value = app.getString(R.string.guide_camera_error_detail, e.message.orEmpty())
            }
        }
    }

    fun disconnectGuideCamera() {
        if (_virtualObservation.value != null) { stopVirtualObservation(); return }
        stopGuideOperations(invalidateCalibration = true)
        auxiliaryCaptureJob?.cancel(CancellationException("Auxiliary camera disconnected"))
        auxiliaryCollector.get()?.fail()
        _guideCameraGeometry.value = null
        _guideReferenceReady.value = false
        _guideRunning.value = false
        guidePreviewPipeline.stop()
        runCatching { guideCameraManager.activeCamera?.stopCapture() }
        guideCameraManager.closeCamera()
        _guidePreviewBitmap.value = null
        _guideStar.value = null
        _guideStars.value = emptyList()
        _guideReferenceStar.value = null
        _guideReferenceStars.value = emptyList()
        _guideCorrection.value = null
        _guideCalibrating.value = false
        _guideStatus.value = app.getString(R.string.guide_camera_disconnected)
    }

    private fun refreshGuideReadout(cam: Camera) {
        _guideReadoutMode.value = cam.currentReadoutMode
        _guideReadoutModes.value = cam.supportedReadoutModes
        val native = cam as? com.indigo.mobileobservatory.camera.CameraNativeReadoutModeCapable
        _guideNativeReadoutModes.value = native?.supportedNativeReadoutModes.orEmpty()
        _guideNativeReadoutId.value = native?.currentNativeReadoutModeId.orEmpty()
        _guidePixelFormat.value = cam.currentPixelFormat
        _guideSupportedPixelFormats.value = cam.supportedPixelFormats.filterNot { it.isRgb }
        _guideGainCapability.value = cam.gainCapability
        _guideGain.value = cam.currentGain
        _guideExposureUs.value = cam.currentExposureUs
    }

    fun setGuideReadoutMode(mode: com.indigo.mobileobservatory.camera.ReadoutMode) = applyGuideSettings(invalidateCalibration = true) { cam ->
        require(cam != null && mode in cam.supportedReadoutModes)
        cam.setReadoutMode(mode)
        check(cam.currentReadoutMode == mode) { "Readout mode read-back failed" }
    }

    fun setGuideNativeReadoutMode(id: String) = applyGuideSettings(invalidateCalibration = true) { cam ->
        val native = cam as? com.indigo.mobileobservatory.camera.CameraNativeReadoutModeCapable ?: error("Readout mode unavailable")
        check(native.setNativeReadoutMode(id) && native.currentNativeReadoutModeId == id) { "Readout mode read-back failed" }
    }

    fun setGuideExposureRunning(enabled: Boolean) {
        val cam = synchronized(guideOperationLock) {
            if (guideCaptureBlocked()) { _guideStatus.value = app.getString(R.string.wfa_capture_busy); return }
            guideAcquisition.requested = enabled
            if (!enabled) stopGuideOperations()
            (guideCameraManager.activeCamera ?: return).also { pendingGuideWrites.add(it) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                guideAcquisition.reconcile(cam)
                if (!guideAcquisition.requested) _guideStatus.value = app.getString(R.string.gw_exposure_stopped)
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                _guideExposing.value = cam.isCapturing.value
                _guideStatus.value = app.getString(R.string.guide_camera_error_detail, failure.message.orEmpty())
            } finally {
                finishGuideWrite(cam)
            }
        }
    }

    fun autoSelectGuideStar() {
        synchronized(guideOperationLock) {
            if (guideCaptureBlocked() || _guideRunning.value || _guideCalibrating.value ||
                _guideAutoStarting.value || pendingGuideSettings > 0 || guideTasks.busy) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            val candidates = _guideStars.value
            val star = guideModule.autoSelectStar(candidates)
            FileLogger.i("GuideSelect", "Auto selected=$star candidates=${candidates.size} " +
                "top=${candidates.take(6)} gain=${_guideGain.value} exposureUs=${_guideExposureUs.value} " +
                "format=${_guidePixelFormat.value} frame=${_guideDisplayFrame.value?.sequence}")
            if (star == null) {
                _guideStatus.value = app.getString(R.string.no_guide_stars_detected); return
            }
            applyGuideStarSelection(star, candidates)
        }
    }

    fun startGuiding() {
        synchronized(guideOperationLock) {
            if (mountMotionState.value.type == MountMotionType.PLANET_TRACKING) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            if (_guideRunning.value || _guideCalibrating.value || _guideAutoStarting.value ||
                guideCaptureBlocked() || pendingGuideSettings > 0 || guideTasks.busy) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            val selected = _guideReferenceStar.value ?: run {
                _guideStatus.value = app.getString(R.string.gw_select_star_first); return
            }
            if (!_guideExposing.value || !guideAcquisition.requested) {
                _guideStatus.value = app.getString(R.string.gw_start_exposure_first); return
            }
            if (guideCameraManager.activeCamera == null) {
                _guideStatus.value = app.getString(R.string.connect_guide_camera_first); return
            }
            if (!mountModule.isConnected) { _guideStatus.value = app.getString(R.string.connect_mount_before_guiding); return }
            if (mountAccessMode.value != com.indigo.mobileobservatory.mount.MountAccessMode.READ_WRITE) {
                _guideStatus.value = app.getString(R.string.guide_mount_read_only); return
            }
            _guideAutoStarting.value = true
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val startupContext = currentCoroutineContext()
                    val stars = awaitGuideStars(afterSequence = guideMeasurements.boundary(), notBeforeMs = android.os.SystemClock.elapsedRealtime())
                    startupContext.ensureActive()
                    val primary = guideModule.matchStar(selected, stars) ?: run {
                        _guideStatus.value = app.getString(R.string.guide_star_lost); return@launch
                    }
                    synchronized(guideOperationLock) {
                        startupContext.ensureActive()
                        applyGuideStarSelection(primary, stars)
                        val calibration = _guideCalibration.value
                        if (_guideCalibrationState.value != GuideCalibrationState.COMPLETE || calibration == null ||
                            guideModule.projectError(calibration, 0f, 0f) == null) startGuideCalibration()
                    }
                    while (_guideCalibrating.value || guideTasks.busy) delay(50)
                    if (_guideCalibrationState.value != GuideCalibrationState.COMPLETE) return@launch
                    synchronized(guideOperationLock) {
                        startupContext.ensureActive()
                        setGuideRunning(true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    _guideStatus.value = app.getString(R.string.gw_start_failed, failure.message.orEmpty())
                } finally {
                    val completedJob = currentCoroutineContext()[Job]
                    synchronized(guideOperationLock) {
                        if (guideAutoStartJob === completedJob) {
                            _guideAutoStarting.value = false
                            guideAutoStartJob = null
                        }
                    }
                }
            }
            guideAutoStartJob = job
            job.start()
        }
    }

    fun selectGuideStar(x: Float, y: Float) {
        synchronized(guideOperationLock) {
            if (_guideRunning.value || _guideCalibrating.value || _guideAutoStarting.value || guideCaptureBlocked() ||
                pendingGuideSettings > 0 || guideTasks.busy) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            val nearest = _guideStars.value.minByOrNull { hypot(it.x - x, it.y - y) }
                ?.takeIf { hypot(it.x - x, it.y - y) <= 30f }
            if (nearest == null) { _guideStatus.value = app.getString(R.string.no_guide_stars_detected); return }
            applyGuideStarSelection(nearest, _guideStars.value)
        }
    }

    private fun applyGuideStarSelection(star: GuideStar, stars: List<GuideStar>) {
        guideModule.resetTrackingQuality()
        _guideStar.value = star
        _guideReferenceStar.value = star
        _guideReferenceStars.value = guideModule.referenceStars(star, stars, _guideMultiStarEnabled.value)
        _guideCorrection.value = null
        resetGuideAlgorithmState()
        _guideDisplayFrame.value?.let { frame ->
            val displayed = guideModule.matchStar(star, frame.stars)
            _guideProfile.value = frame.profiles[displayed]
            _guideDisplayFrame.value = frame.copy(primary = displayed, profile = _guideProfile.value)
        }
        _guideStatus.value = app.getString(R.string.guide_lock_set, _guideReferenceStars.value.size)
    }

    fun setGuideExposure(us: Float) = setGuideExposure(us, onlyIfIdle = false)

    internal fun setGuideExposure(us: Float, onlyIfIdle: Boolean) {
        val requestedUs = us.coerceIn(50_000f, 5_000_000f)
        applyGuideSettings(onlyIfIdle = onlyIfIdle) { cam ->
            cam?.setExposureTime(requestedUs)
            _guideExposureUs.value = cam?.currentExposureUs ?: requestedUs
            prefs.edit().putFloat("guide_exposure_us", _guideExposureUs.value).apply()
        }
    }

    fun setGuideGain(value: Float) {
        applyGuideSettings { cam ->
            cam ?: return@applyGuideSettings
            cam.setGain(value)
            _guideGain.value = cam.currentGain
            _guideGainCapability.value = cam.gainCapability
        }
    }

    fun setGuidePixelFormat(format: PixelFormat) = setGuidePixelFormat(format, onlyIfIdle = false)

    internal fun setGuidePixelFormat(format: PixelFormat, onlyIfIdle: Boolean) {
        applyGuideSettings(invalidateCalibration = true, onlyIfIdle = onlyIfIdle) { cam ->
            require(cam != null && !format.isRgb && format in cam.supportedPixelFormats)
            cam.setPixelFormat(format)
            check(cam.currentPixelFormat == format) { "Pixel format read-back failed" }
            _guidePixelFormat.value = cam.currentPixelFormat
        }
    }

    // Read under guideOperationLock, including pending auto-start and physical pulse cleanup.
    private fun guideOwnsCamera() = _guideRunning.value || _guideCalibrating.value || _guideAutoStarting.value || guideTasks.busy

    private fun isGuideCamera(primary: Camera?, guide: Camera? = guideCameraManager.activeCamera): Boolean {
        if (primary == null || guide == null) return false
        if (guide === primary) return true
        if (primary === cameraManager.activeCamera && guide === guideCameraManager.activeCamera && cameraManager.claimedUsbDevice != null &&
            guideCameraManager.claimedUsbDevice != null) {
            return guideCameraManager.holdsUsbDevice(cameraManager.claimedUsbDevice)
        }
        return CameraReferenceIdentity.of(guide) == CameraReferenceIdentity.of(primary)
    }

    // Both directions of admission share guideOperationLock. Capture holds the actual device
    // until its finally block, even if the active camera in the manager changes meanwhile.
    private fun guideUsesPhysicalCamera(camera: Camera?, includeGuidePreview: Boolean = true) =
        pendingGuideWrites.any { isGuideCamera(camera, it) } ||
            (isGuideCamera(camera) && (guideOwnsCamera() || (includeGuidePreview && guideAcquisition.requested)))

    private fun tryClaimPrimaryCapture(camera: Camera): Boolean = synchronized(guideOperationLock) {
        !guideUsesPhysicalCamera(camera) && !isGuideCamera(camera, auxiliaryOrSolarCamera) &&
            pendingPrimaryWrites.none { isGuideCamera(camera, it) } && primaryCaptureOwner.compareAndSet(null, camera)
    }

    private fun guideCaptureBlocked() = auxiliaryCaptureOwned.get() || isGuideCamera(primaryCaptureOwner.get()) ||
        pendingPrimaryWrites.any { isGuideCamera(it) }

    // Hold the reservation while waiting for the SDK mutex, through the acquisition restart.
    private fun reservePrimaryWrite(cam: Camera): String? = synchronized(guideOperationLock) {
        when {
            guideUsesPhysicalCamera(cam) -> app.getString(R.string.capture_camera_in_use_by_guider)
            isGuideCamera(cam, auxiliaryOrSolarCamera) -> app.getString(R.string.polar_capture_busy)
            else -> {
                pendingPrimaryWrites.add(cam)
                null
            }
        }
    }

    private fun finishPrimaryWrite(cam: Camera) = synchronized(guideOperationLock) { pendingPrimaryWrites.remove(cam) }

    private fun finishGuideWrite(cam: Camera?) = synchronized(guideOperationLock) {
        if (cam != null) pendingGuideWrites.remove(cam)
        _guideGainWriteInProgress.value = pendingGuideSettings > 0
    }

    private fun applyGuideSettings(invalidateCalibration: Boolean = false, onlyIfIdle: Boolean = false, write: (Camera?) -> Unit) {
        val cam = synchronized(guideOperationLock) {
            if (onlyIfIdle && (guideOwnsCamera() || pendingGuideSettings > 0 || guideCaptureBlocked())) return
            if (guideCaptureBlocked()) {
                _guideStatus.value = app.getString(R.string.wfa_capture_busy); return
            }
            stopGuideOperations(invalidateCalibration)
            _guideReferenceStar.value = null
            _guideReferenceStars.value = emptyList()
            guideCameraManager.activeCamera?.also { pendingGuideWrites.add(it) }
        }
        invalidateAuxiliaryMotion()
        viewModelScope.launch(Dispatchers.IO) {
            if (cam != null) _guideGainWriteInProgress.value = true
            try {
                if (guideAcquisition.update(cam, write)) cam?.let {
                    refreshGuideReadout(it)
                    updateGuideCameraGeometry(it)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (t: Throwable) { _guideStatus.value = app.getString(R.string.guide_camera_error_detail, t.message.orEmpty()) }
            finally {
                finishGuideWrite(cam)
            }
        }
    }

    fun lockGuideStar() {
        if (_guideCalibrating.value) return
        if (_guideRunning.value) stopGuideOperations()
        val star = _guideStar.value
        if (star == null) {
            _guideStatus.value = app.getString(R.string.no_star_detected)
            return
        }
        val refs = guideModule.referenceStars(star, _guideStars.value, _guideMultiStarEnabled.value)
        guideModule.resetTrackingQuality()
        _guideReferenceStar.value = star
        _guideReferenceStars.value = refs
        _guideCorrection.value = null
        resetGuideAlgorithmState()
        _guideStatus.value = app.getString(R.string.guide_lock_set, refs.size)
    }

    fun clearGuideLock() {
        stopGuideOperations()
        _guideReferenceStar.value = null
        _guideReferenceStars.value = emptyList()
        _guideCorrection.value = null
        resetGuideAlgorithmState()
        _guideStatus.value = app.getString(R.string.guide_lock_cleared)
    }

    fun guideLocked(): Boolean = _guideRunning.value && !guideStarLost && guideMeasurementIsFresh()

    private fun guideMeasurementIsFresh(): Boolean {
        val measurement = guideMeasurements.latest ?: return false
        return android.os.SystemClock.elapsedRealtime() - measurement.deliveredMs <= (_guideExposureUs.value / 1000).toLong() * 2 + 1500
    }

    private fun stopGuideOperations(invalidateCalibration: Boolean = false) = synchronized(guideOperationLock) {
        guideModule.resetTrackingQuality()
        guideAutoStartJob?.cancel(); guideAutoStartJob = null
        _guideAutoStarting.value = false
        _guideRunning.value = false
        _guideCalibrating.value = false
        guideStarLost = true
        guideTasks.cancel()
        guideDitherOffset = 0f to 0f
        resetGuideAlgorithmState()
        guideDecBacklash.reset()
        if (_guideCalibrationState.value == GuideCalibrationState.RUNNING) {
            _guideCalibration.value = null
            _guideCalibrationState.value = GuideCalibrationState.IDLE
        }
        if (invalidateCalibration) {
            _guideCalibration.value = null
            _guideCalibrationState.value = GuideCalibrationState.IDLE
            _guideReferenceStar.value = null
            _guideReferenceStars.value = emptyList()
            guideMeasurements.forgetSamples()
        }
    }

    internal suspend fun ditherSequenceAndWait(radiusPx: Double) {
        require(radiusPx.isFinite() && radiusPx >= 0)
        if (radiusPx == 0.0) return
        val (previousOffset, started) = synchronized(guideOperationLock) {
            if (!guideLocked()) throw DeviceUnavailable("guide lock")
            val previous = guideDitherOffset
            val angle = Math.random() * 2.0 * Math.PI
            val radius = kotlin.math.sqrt(Math.random()) * radiusPx
            guideDitherOffset = (kotlin.math.cos(angle) * radius).toFloat() to (kotlin.math.sin(angle) * radius).toFloat()
            val now = android.os.SystemClock.elapsedRealtime()
            pendingDitherSince = now
            previous to now
        }
        try {
            awaitPendingDither(requireGuiding = true)
        } catch (cancelled: CancellationException) {
            synchronized(guideOperationLock) {
                if (pendingDitherSince == started && _guideRunning.value) {
                    guideTasks.cancel()
                    guideDitherOffset = previousOffset
                    resetGuideAlgorithmState()
                    pendingDitherSince = android.os.SystemClock.elapsedRealtime()
                }
            }
            throw cancelled
        }
    }

    internal suspend fun awaitPendingDither(requireGuiding: Boolean = false) {
        val deadline = android.os.SystemClock.elapsedRealtime() + maxOf(60_000L, (_guideExposureUs.value / 1000).toLong() * 8)
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val settled = synchronized(guideOperationLock) {
                if (requireGuiding && !_guideRunning.value) throw DeviceUnavailable("guiding stopped")
                val started = pendingDitherSince ?: return
                val stable = !guideTasks.busy && (!_guideRunning.value || guideLocked() &&
                    com.indigo.mobileobservatory.guide.ditherHasSettled(
                        _guideHistory.value, started, _guideMinMovePx.value, _guideDecMinMovePx.value))
                if (stable) pendingDitherSince = null
                stable
            }
            if (settled) return
            delay(200)
        }
        if (requireGuiding && guideLocked()) error("Guide dither did not settle")
        throw DeviceUnavailable("Guide dither did not settle")
    }

    fun setGuideRunning(enabled: Boolean) {
        synchronized(guideOperationLock) {
            if (enabled && mountMotionState.value.type == MountMotionType.PLANET_TRACKING) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            if (enabled && guideCaptureBlocked()) {
                _guideStatus.value = app.getString(R.string.wfa_capture_busy); return
            }
            if (enabled) {
                if (!_guideExposing.value) { _guideStatus.value = app.getString(R.string.gw_start_exposure_first); return }
                if (_guideCalibrating.value || guideTasks.busy || pendingGuideSettings > 0 || _guideGainWriteInProgress.value) {
                    _guideStatus.value = app.getString(R.string.guide_operation_busy); return
                }
                if (guideCameraManager.activeCamera == null) {
                    _guideStatus.value = app.getString(R.string.connect_guide_camera_first)
                    return
                }
                if (_guideReferenceStar.value == null) {
                    lockGuideStar()
                }
                if (_guideReferenceStar.value == null) return
                if (_guideCalibrationState.value != GuideCalibrationState.COMPLETE || _guideCalibration.value == null || guideModule.projectError(_guideCalibration.value!!, 0f, 0f) == null) {
                    _guideStatus.value = app.getString(R.string.calibrate_before_guiding)
                    return
                }
                if (!mountModule.isConnected) {
                    _guideStatus.value = app.getString(R.string.connect_mount_before_guiding)
                    return
                }
                if (mountAccessMode.value != com.indigo.mobileobservatory.mount.MountAccessMode.READ_WRITE) {
                    _guideStatus.value = app.getString(R.string.guide_mount_read_only)
                    return
                }
                if (!_guideRunning.value) {
                    guideModule.resetTrackingQuality()
                    clearGuideHistory()
                }
                _guideStatus.value = app.getString(R.string.guiding)
            } else {
                stopGuideOperations()
                _guideStatus.value = app.getString(R.string.guiding_stopped)
            }
            _guideRunning.value = enabled
        }
    }

    fun setGuideRaAggressiveness(value: Float) {
        _guideRaAggressiveness.value = value.coerceIn(0.1f, 1.0f)
        prefs.edit().putFloat("guide_ra_aggressiveness", _guideRaAggressiveness.value)
            .putFloat("guide_ra_aggressiveness_${_guideAlgorithm.value.name}", _guideRaAggressiveness.value).apply()
    }

    fun setGuideDecAggressiveness(value: Float) {
        _guideDecAggressiveness.value = value.coerceIn(0.1f, 1.0f)
        prefs.edit().putFloat("guide_dec_aggressiveness", _guideDecAggressiveness.value)
            .putFloat("guide_dec_aggressiveness_${_guideDecAlgorithm.value.name}", _guideDecAggressiveness.value).apply()
    }

    fun clearGuideHistory() {
        _guideHistory.value = emptyList()
        _guideRaRmsPx.value = 0f
        _guideDecRmsPx.value = 0f
        _guideTotalRmsPx.value = 0f
    }

    fun setGuidePulseMsPerPx(value: Float) {
        _guidePulseMsPerPx.value = value.coerceIn(20f, 500f)
    }

    fun setGuideMinMovePx(value: Float) {
        // PHD2-style deadband: useful values are almost always under 1 px.
        _guideMinMovePx.value = value.coerceIn(0.05f, 1.0f)
        prefs.edit().putFloat("guide_min_move_px", _guideMinMovePx.value)
            .putFloat("guide_ra_min_move_${_guideAlgorithm.value.name}", _guideMinMovePx.value).apply()
        resetGuideAlgorithmState(true)
    }

    fun setGuideAlgorithm(algorithm: GuideAlgorithm) {
        if (_guideAlgorithm.value == algorithm) return
        prefs.edit().putFloat("guide_ra_aggressiveness_${_guideAlgorithm.value.name}", _guideRaAggressiveness.value).apply()
        prefs.edit().putFloat("guide_ra_min_move_${_guideAlgorithm.value.name}", _guideMinMovePx.value).apply()
        _guideAlgorithm.value = algorithm
        _guideRaAggressiveness.value = prefs.getFloat("guide_ra_aggressiveness_${algorithm.name}", guideDefaultAggression(algorithm))
        _guideMinMovePx.value = prefs.getFloat("guide_ra_min_move_${algorithm.name}", if (algorithm == GuideAlgorithm.Z_FILTER) .1f else .2f)
        prefs.edit().putString("guide_algorithm", algorithm.name)
            .putFloat("guide_ra_aggressiveness_${algorithm.name}", _guideRaAggressiveness.value)
            .putFloat("guide_ra_min_move_${algorithm.name}", _guideMinMovePx.value).apply()
        resetGuideAlgorithmState(true)
    }

    fun setGuideDecAlgorithm(algorithm: GuideAlgorithm) {
        if (algorithm == GuideAlgorithm.PREDICTIVE_RA) return
        if (_guideDecAlgorithm.value == algorithm) return
        prefs.edit().putFloat("guide_dec_aggressiveness_${_guideDecAlgorithm.value.name}", _guideDecAggressiveness.value).apply()
        prefs.edit().putFloat("guide_dec_min_move_${_guideDecAlgorithm.value.name}", _guideDecMinMovePx.value).apply()
        _guideDecAlgorithm.value = algorithm
        _guideDecAggressiveness.value = prefs.getFloat("guide_dec_aggressiveness_${algorithm.name}", guideDefaultAggression(algorithm))
        _guideDecMinMovePx.value = prefs.getFloat("guide_dec_min_move_${algorithm.name}", if (algorithm == GuideAlgorithm.Z_FILTER) .1f else .2f)
        prefs.edit().putString("guide_dec_algorithm", algorithm.name)
            .putFloat("guide_dec_aggressiveness_${algorithm.name}", _guideDecAggressiveness.value)
            .putFloat("guide_dec_min_move_${algorithm.name}", _guideDecMinMovePx.value).apply()
        resetGuideAlgorithmState(false)
    }
    fun setGuideDecMinMove(value: Float) {
        _guideDecMinMovePx.value = value.coerceIn(.05f, 1f)
        prefs.edit().putFloat("guide_dec_min_move_px", _guideDecMinMovePx.value)
            .putFloat("guide_dec_min_move_${_guideDecAlgorithm.value.name}", _guideDecMinMovePx.value).apply()
        resetGuideAlgorithmState(false)
    }
    private fun guideDefaultAggression(algorithm: GuideAlgorithm) = when (algorithm) {
        GuideAlgorithm.IDENTITY, GuideAlgorithm.Z_FILTER -> 1f
        GuideAlgorithm.HYSTERESIS -> .7f
        GuideAlgorithm.LOW_PASS -> 1f
        GuideAlgorithm.LOW_PASS_2 -> .8f
        GuideAlgorithm.RESIST_SWITCH -> 1f
        GuideAlgorithm.PREDICTIVE_RA -> .6f
    }

    fun setGuideFilterParameters(value: com.indigo.mobileobservatory.guide.GuideFilterParameters) = setGuideAxisFilterParameters(value, false)
    fun setGuideDecFilterParameters(value: com.indigo.mobileobservatory.guide.GuideFilterParameters) = setGuideAxisFilterParameters(value, true)
    private fun setGuideAxisFilterParameters(value: com.indigo.mobileobservatory.guide.GuideFilterParameters, dec: Boolean) {
        if (!value.hysteresis.isFinite() || value.hysteresis !in 0.0..0.99 || !value.slopeWeight.isFinite() ||
            value.slopeWeight !in 0.0..20.0 || !value.predictionGain.isFinite() || value.predictionGain !in 0.0..1.0 ||
            !value.periodSeconds.isFinite() || value.periodSeconds !in 10.0..2000.0 ||
            !value.exposureFactor.isFinite() || value.exposureFactor !in 1.0..20.0) return
        if (dec) _guideDecFilterParameters.value = value else _guideFilterParameters.value = value
        val prefix = if (dec) "guide_dec_" else "guide_"
        prefs.edit().putFloat(prefix + "hysteresis", value.hysteresis.toFloat()).putFloat(prefix + "slope_weight", value.slopeWeight.toFloat())
            .putBoolean(prefix + "fast_switch", value.fastSwitch).putFloat(prefix + "prediction_gain", value.predictionGain.toFloat())
            .putFloat(prefix + "period_seconds", value.periodSeconds.toFloat()).putBoolean(prefix + "estimate_period", value.estimatePeriod)
            .putFloat(prefix + "exposure_factor", value.exposureFactor.toFloat()).apply()
        resetGuideAlgorithmState(!dec)
    }

    fun setGuideMultiStarEnabled(enabled: Boolean) {
        _guideMultiStarEnabled.value = enabled
        prefs.edit().putBoolean("guide_multi_star", enabled).apply()
        if (_guideReferenceStar.value != null) {
            lockGuideStar()
        }
    }

    fun setGuideCalibrationPulseMs(value: Int) {
        _guideCalibrationPulseMs.value = value.coerceIn(300, 5000)
        prefs.edit().putInt("guide_calibration_pulse_ms", _guideCalibrationPulseMs.value).apply()
    }

    fun setGuideRateSidereal(value: Float) {
        if (!value.isFinite()) return
        _guideRateSidereal.value = value.coerceIn(.1f, 1f)
        prefs.edit().putFloat("guide_rate_sidereal", _guideRateSidereal.value).apply()
    }

    fun setGuideCalibrationSteps(value: Int) { _guideCalibrationSteps.value = value.coerceIn(5, 20); prefs.edit().putInt("guide_calibration_steps", _guideCalibrationSteps.value).apply() }
    fun setGuideCalibrationDistance(value: Float) { _guideCalibrationDistance.value = value.coerceIn(10f, 50f); prefs.edit().putFloat("guide_calibration_distance", _guideCalibrationDistance.value).apply() }
    fun setGuideFocalLength(value: Float) { if (value.isFinite()) { _guideFocalLength.value = value.coerceIn(0f, 10000f); prefs.edit().putFloat("guide_focal_length_mm", _guideFocalLength.value).apply() } }
    fun setGuideBacklashEnabled(value: Boolean) { _guideBacklashEnabled.value = value; prefs.edit().putBoolean("guide_backlash_enabled", value).apply() }

    fun setGuideReverseRa(enabled: Boolean) {
        _guideReverseRa.value = enabled
        prefs.edit().putBoolean("guide_reverse_ra", enabled).apply()
    }

    fun setGuideReverseDec(enabled: Boolean) {
        _guideReverseDec.value = enabled
        prefs.edit().putBoolean("guide_reverse_dec", enabled).apply()
    }

    fun startGuideCalibration() {
        synchronized(guideOperationLock) {
            if (mountMotionState.value.type == MountMotionType.PLANET_TRACKING) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            if (guideCaptureBlocked()) {
                _guideStatus.value = app.getString(R.string.wfa_capture_busy); return
            }
            if (!_guideExposing.value) { _guideStatus.value = app.getString(R.string.gw_start_exposure_first); return }
            if (guideCameraManager.activeCamera == null) {
                _guideStatus.value = app.getString(R.string.connect_guide_camera_first)
                return
            }
            if (!mountModule.isConnected) {
                _guideStatus.value = app.getString(R.string.connect_mount_before_calibration)
                return
            }
            if (mountAccessMode.value != com.indigo.mobileobservatory.mount.MountAccessMode.READ_WRITE) {
                _guideStatus.value = app.getString(R.string.guide_mount_read_only)
                return
            }
            if (_guideCalibrating.value || _guideRunning.value || guideTasks.busy || pendingGuideSettings > 0 || _guideGainWriteInProgress.value) {
                _guideStatus.value = app.getString(R.string.guide_operation_busy); return
            }
            var primary = _guideReferenceStar.value ?: run {
                _guideStatus.value = app.getString(R.string.gw_select_star_first); return
            }
            val multiStar = _guideMultiStarEnabled.value
            val focalLength = _guideFocalLength.value
            val geometry = _guideCameraGeometry.value
            // The mount ladder is discrete. Estimate the pulse with the multiplier that is
            // actually commanded, so the requested travel and the measured travel agree.
            val guideRate = com.indigo.mobileobservatory.mount.MountSlewRate
                .forGuideRateSidereal(_guideRateSidereal.value).guideRateMultiplier
            val config = try {
                com.indigo.mobileobservatory.guide.GuideCalibrationConfig(_guideCalibrationSteps.value,
                    _guideCalibrationDistance.value, _guideCalibrationPulseMs.value,
                    com.indigo.mobileobservatory.guide.GuideStarAnalysis.arcsecPerPixel(
                        geometry?.let { it.pixelSizeUm * it.binning }, focalLength),
                    guideRate, mountCoordinates.value?.decDeg?.takeIf { it.isFinite() }
                        ?.toFloat()?.coerceIn(-90f, 90f) ?: 0f)
            } catch (failure: IllegalArgumentException) {
                _guideStatus.value = app.getString(R.string.calibration_failed_detail, failure.message.orEmpty())
                return
            }
            _guideCalibrating.value = true
            val started = guideTasks.launch {
                _guideRunning.value = false
                _guideCalibrating.value = true
                _guideCalibrationState.value = GuideCalibrationState.RUNNING
                _guideCalibration.value = null
                resetGuideAlgorithmState()
                try {
                    FileLogger.i("GuideCalibration", "Start focalLengthMm=$focalLength " +
                        "pixelSizeUm=${geometry?.pixelSizeUm} bin=${geometry?.binning} " +
                        "arcsecPerPixel=${config.arcsecPerPixel} guideRateSidereal=${config.guideRateSidereal} " +
                        "declinationDeg=${config.declinationDeg} expectedSteps=${config.steps} " +
                        "distancePx=${config.distancePx} source=${if (config.arcsecPerPixel == null) "fallback" else "optics"} " +
                        "pulseMs=${config.pulseMs(true)}")
                    val result = com.indigo.mobileobservatory.guide.GuideCalibrator(
                        config,
                        pulse = { direction, duration -> pulseMount(direction, duration) },
                        measure = {
                            val stars = awaitGuideStarsAfterMotion(primary)
                            primary = guideModule.matchStar(primary, stars) ?: error(app.getString(R.string.guide_star_lost))
                            guideModule.referenceStars(primary, stars, multiStar)
                        },
                        progress = { value ->
                            val phase = when (value.phase) {
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.WEST -> R.string.gw_calibration_west
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.EAST -> R.string.calibration_ra_return
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.CLEAR_NORTH -> R.string.gw_clear_north
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.NORTH -> R.string.calibration_dec_north
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.SOUTH -> R.string.calibration_dec_return
                                com.indigo.mobileobservatory.guide.GuideCalibrationPhase.NUDGE_SOUTH -> R.string.gw_calibration_nudge
                            }
                            _guideStatus.value = app.getString(R.string.gw_calibration_progress,
                                app.getString(phase), value.step, value.distancePx, value.pulseMs)
                            FileLogger.i("GuideCalibration", "phase=${value.phase} step=${value.step} originDx=${value.xPx} " +
                                "originDy=${value.yPx} distancePx=${value.distancePx} pulseMs=${value.pulseMs} " +
                                "starX=${primary.x} starY=${primary.y} flux=${primary.flux}")
                        }).run()
                    val calibration = result.calibration
                    FileLogger.i("GuideCalibration", "Complete RA return=${calibration.raReturnResidualPx}px " +
                        "DEC return=${calibration.decReturnResidualPx}px advisories=${calibration.advisories}")
                    val calibrationContext = currentCoroutineContext()
                    synchronized(guideOperationLock) {
                        calibrationContext.ensureActive()
                        _guideCalibration.value = calibration
                        _guideCalibrationState.value = GuideCalibrationState.COMPLETE
                        guideDecBacklash.accepted(MountDirection.SOUTH)
                        _guideReferenceStars.value = result.stars
                        _guideReferenceStar.value = result.stars.firstOrNull()
                        _guideStatus.value = app.getString(R.string.calibration_complete_rates, calibration.eastRatePxPerSec, calibration.northRatePxPerSec)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    _guideCalibration.value = null
                    _guideCalibrationState.value = GuideCalibrationState.FAILED
                    _guideStatus.value = app.getString(R.string.calibration_failed_detail, e.message.orEmpty())
                    FileLogger.e("GuideCalibration", "Calibration failed: ${e.message}", e)
                    runCatching { mountModule.stopAllMotion() }
                } finally {
                    _guideCalibrating.value = false
                }
            }
            if (!started) { _guideCalibrating.value = false; _guideStatus.value = app.getString(R.string.guide_operation_busy) }
        }
    }

    fun clearGuideCalibration() {
        stopGuideOperations()
        _guideCalibration.value = null
        _guideCalibrationState.value = GuideCalibrationState.IDLE
        resetGuideAlgorithmState()
        _guideStatus.value = app.getString(R.string.guide_calibration_cleared)
    }

    private fun startGuidePreview() {
        val cam = guideCameraManager.activeCamera ?: return
        FileLogger.i("GuideCapture", "Start camera=${cam.cameraInfo?.name} format=${cam.currentPixelFormat} " +
            "mode=${cam.currentReadoutMode} exposureUs=${cam.currentExposureUs} traits=${cam.sciencePixelTraits}")
        synchronized(guideDeliveryLock) {
            guideDeliveryTimes.clear(); guideDeliveryElapsedMs = android.os.SystemClock.elapsedRealtime()
            guideDeliveryGeneration = null
        }
        auxiliaryMotionMonitor.get()?.let {
            if (auxiliaryCaptureOwned.get()) it.expectAcquisitionRestart() else it.invalidate()
            _auxiliaryOpticalMotion.value = it.state
        }

        val measurementRun = guideMeasurements.startRun()
        var previousMeasurement: com.indigo.mobileobservatory.guide.GuideMeasurement? = null
        var lastTimingLogMs = 0L
        val previewRun = guidePreviewPipeline.start(
            onProcessed = processed@ { frame ->
                val analysisStarted = android.os.SystemClock.elapsedRealtime()
                if (guideCameraManager.activeCamera !== cam) return@processed
                val previousSize = _guideFrameSize.value
                if (previousSize.first > 0 && previousSize != (frame.width to frame.height) &&
                    (_guideRunning.value || _guideCalibrating.value || _guideCalibration.value != null)) stopGuideOperations(invalidateCalibration = true)
                _guideFrameSize.value = frame.width to frame.height
                _guidePreviewBitmap.value = guidePreviewPipeline.frame.value?.bitmap
                val locked = _guideReferenceStar.value
                val trackingAnchor = (if (_guideRunning.value) guideModule.acceptedPrimary else _guideDisplayFrame.value?.primary)
                    ?.takeIf { locked != null } ?: locked
                val analysisFrame = guideAnalysisFrame(frame)
                val saturationLevel = guideSaturationLevel(frame)
                val stars = guideModule.detectStars(analysisFrame, saturationLevel = saturationLevel, preferred = trackingAnchor, includeRejected = true)
                val detectionFinished = android.os.SystemClock.elapsedRealtime()
                val usable = guideModule.usableStars(stars, allowSaturated = locked != null)
                observeAuxiliaryMotionFrame(cam, frame, usable.ifEmpty { stars })
                val measurement = guideMeasurements.processed(frame.captureGeneration, frame.frameId, usable, measurementRun) ?: return@processed
                _guideStars.value = usable
                val searchRadius = if (_guideRunning.value) 15f else 60f
                _guideStar.value = if (trackingAnchor == null) usable.firstOrNull()
                    else guideModule.matchStar(trackingAnchor, usable, searchRadius)
                val displayedPrimary = if (trackingAnchor == null) _guideStar.value
                    else guideModule.matchStar(trackingAnchor, stars, searchRadius)
                if ((_guideCalibrating.value || _guideAutoStarting.value) && locked != null && _guideStar.value == null) {
                    val rejected = stars.filterNot { it in usable }
                    FileLogger.w("GuideTrack", "Selected target not detected: frame=${frame.frameId} format=${frame.pixelFormat} " +
                        "detected=${stars.size} usable=${usable.size} saturated=${rejected.count { it.saturated }} " +
                        "anchor=$trackingAnchor nearest=${stars.minByOrNull { hypot(it.x - locked.x, it.y - locked.y) }}")
                }
                val displayStars = (usable + listOfNotNull(displayedPrimary)).distinct()
                val profiles = displayStars.mapNotNull { star ->
                    com.indigo.mobileobservatory.guide.GuideStarAnalysis.measure(analysisFrame, star, saturationLevel)?.let { star to it }
                }.toMap()
                _guideProfile.value = profiles[displayedPrimary]
                guidePreviewPipeline.frame.value?.bitmap?.let { bitmap ->
                    _guideDisplayFrame.value = com.indigo.mobileobservatory.guide.GuideDisplayFrame(bitmap, frame.width, frame.height,
                        displayStars, displayedPrimary, _guideProfile.value, guidePreviewPipeline.frame.value?.sequence ?: 0, profiles)
                }
                processGuideCorrection(usable, badQuality = stars.isNotEmpty() && usable.isEmpty(), displayedPrimary = displayedPrimary)
                val analysisFinished = android.os.SystemClock.elapsedRealtime()
                if (analysisFinished - lastTimingLogMs >= 10_000) {
                    val preview = guidePreviewPipeline.performance.value
                    FileLogger.i("GuideTiming", "frame=${frame.frameId} size=${frame.width}x${frame.height} " +
                        "exposureMs=${cam.currentExposureUs / 1000} " +
                        "measurementGapMs=${previousMeasurement?.let { measurement.deliveredMs - it.deliveredMs }} " +
                        "deliverySteps=${previousMeasurement?.let { measurement.sequence - it.sequence }} " +
                        "ageBeforeAnalysisMs=${analysisStarted - measurement.deliveredMs} " +
                        "detectMs=${detectionFinished - analysisStarted} analysisMs=${analysisFinished - analysisStarted} " +
                        "renderAverageMs=${preview.averageProcessingMs} dropped=${preview.droppedFrames} " +
                        "pulseBusy=${guideTasks.busy} usableStars=${usable.size}")
                    lastTimingLogMs = analysisFinished
                }
                previousMeasurement = measurement
            },
            recycleBuffer = cam::recycleBuffer
        )

        cam.startCapture(object : FrameCallback {
            override fun onFrame(frame: FrameData) {
                if (frame.previewOnly) { cam.recycleBuffer(frame.data); return }
                guideMeasurements.delivered(frame.captureGeneration, frame.frameId, android.os.SystemClock.elapsedRealtime(), measurementRun)
                if (auxiliaryMotionMonitor.get() != null) synchronized(guideDeliveryLock) {
                    val end = android.os.SystemClock.elapsedRealtime()
                    guideDeliveryTimes[frame.captureGeneration to frame.frameId] = guideDeliveryElapsedMs to end
                    guideDeliveryElapsedMs = end; guideDeliveryGeneration = frame.captureGeneration
                    while (guideDeliveryTimes.size > 8) guideDeliveryTimes.remove(guideDeliveryTimes.keys.first())
                }
                auxiliaryCollector.get()?.accept(frame, cam.sciencePixelTraits,
                    android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis())
                guidePreviewPipeline.submit(frame, cam.sciencePixelTraits, expectedGeneration = previewRun, rejectedRecycler = cam::recycleBuffer)
            }
        })
        _guideExposing.value = cam.isCapturing.value
    }

    fun setAuxiliaryMotionMonitoring(enabled: Boolean, site: ObserverSite? = null, trackingSky: Boolean = false) {
        val previousEpoch = _auxiliaryOpticalMotion.value.epoch
        val monitor = if (enabled) com.indigo.mobileobservatory.pointing.AuxiliaryOpticalMotion(requireNotNull(site), trackingSky) else null
        auxiliaryMotionMonitor.set(monitor)
        synchronized(guideDeliveryLock) { guideDeliveryTimes.clear(); guideDeliveryElapsedMs = android.os.SystemClock.elapsedRealtime() }
        _auxiliaryOpticalMotion.value = monitor?.state ?: com.indigo.mobileobservatory.pointing.AuxiliaryOpticalMotionState(previousEpoch + 1)
    }

    private fun invalidateAuxiliaryMotion() {
        auxiliaryMotionMonitor.get()?.let { it.invalidate(); _auxiliaryOpticalMotion.value = it.state }
    }

    fun tickAuxiliaryMotion(nowElapsedMs: Long): com.indigo.mobileobservatory.pointing.AuxiliaryOpticalMotionState {
        auxiliaryMotionMonitor.get()?.let {
            _auxiliaryOpticalMotion.value = it.tick(nowElapsedMs, (_guideExposureUs.value / 1000).toLong() + 1500)
        }
        return _auxiliaryOpticalMotion.value
    }

    private fun observeAuxiliaryMotionFrame(cam: Camera, frame: FrameData, stars: List<GuideStar>) {
        val monitor = auxiliaryMotionMonitor.get() ?: return
        val time = synchronized(guideDeliveryLock) { guideDeliveryTimes.remove(frame.captureGeneration to frame.frameId) }
        if (time == null || frame.captureGeneration == null || frame.captureGeneration != cam.scienceCaptureGeneration ||
            guideCameraManager.activeCamera !== cam) { monitor.invalidate(); _auxiliaryOpticalMotion.value = monitor.state; return }
        try {
            val psf = com.indigo.mobileobservatory.pointing.OpticalPsfSampler.sample(frame, cam.sciencePixelTraits,
                stars.map { it.x.toDouble() to it.y.toDouble() })
            val evidence = com.indigo.mobileobservatory.pointing.OpticalFrameStability(frame.frameId, time.first, time.second,
                (cam.currentExposureUs / 1000).toLong(), requireNotNull(frame.captureGeneration), frame.width, frame.height, psf)
            val key = "${guideCameraManager.claimedUsbDevice?.deviceName}/${cam.cameraInfo?.serialNumber}/${cam.currentRoi}/${frame.width}x${frame.height}/${frame.pixelFormat}"
            _auxiliaryOpticalMotion.value = monitor.ingest(evidence, key)
        } catch (_: IllegalArgumentException) { monitor.invalidate(); _auxiliaryOpticalMotion.value = monitor.state }
    }

    private fun guideSaturationLevel(frame: FrameData): Int? {
        val traits = guideCameraManager.activeCamera?.sciencePixelTraits
        val bits = traits?.validBits?.coerceIn(8, 16) ?: frame.pixelFormat.nativeBits
        val maximum = when (traits?.alignment) {
            com.indigo.mobileobservatory.stacking.SampleAlignment.LEFT -> ((1 shl bits) - 1) shl (16 - bits)
            com.indigo.mobileobservatory.stacking.SampleAlignment.RIGHT -> (1 shl bits) - 1
            else -> null
        }
        return maximum
    }

    private fun guideAnalysisFrame(frame: FrameData): FrameData {
        val camera = guideCameraManager.activeCamera ?: return frame
        return CameraCfaLayout.displayFrame(frame, cameraCfaTraits(camera, SerCfaInterpretation.AUTO))
    }

    private suspend fun awaitGuideStars(
        timeoutMs: Long = (_guideExposureUs.value / 1000).toLong() * 3 + 4000,
        afterSequence: Long = -1L,
        notBeforeMs: Long = android.os.SystemClock.elapsedRealtime() - (_guideExposureUs.value / 1000).toLong() * 2 - 1000,
        reference: GuideStar? = null
    ): List<GuideStar> {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        var checkedSequence = afterSequence
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val measurement = guideMeasurements.fresh(checkedSequence, notBeforeMs)
            if (measurement != null) {
                checkedSequence = measurement.sequence
                if (measurement.stars.isNotEmpty() && (reference == null || guideModule.matchStar(reference, measurement.stars) != null)) {
                    return measurement.stars
                }
                if (reference != null) FileLogger.w("GuideTrack", "Waiting for selected star after motion: " +
                    "sequence=${measurement.sequence} expectedX=${reference.x} expectedY=${reference.y} " +
                    "expectedFlux=${reference.flux} usable=${measurement.stars.size} " +
                    "nearest=${measurement.stars.minByOrNull { hypot(it.x - reference.x, it.y - reference.y) }}")
            }
            kotlinx.coroutines.delay(100)
        }
        return emptyList()
    }

    private suspend fun awaitGuideStarsAfterMotion(reference: GuideStar? = null): List<GuideStar> = awaitGuideStars(
        afterSequence = guideMeasurements.boundary(),
        notBeforeMs = android.os.SystemClock.elapsedRealtime(),
        reference = reference)

    private fun measureStarShift(referenceStars: List<GuideStar>, currentStars: List<GuideStar>) =
        guideModule.matchShift(referenceStars, currentStars)

    private fun measureGuideError(currentStars: List<GuideStar>, nowMs: Long): GuideVector? {
        val references = if (_guideMultiStarEnabled.value) {
            _guideReferenceStars.value.ifEmpty { _guideReferenceStar.value?.let { listOf(it) } ?: emptyList() }
        } else {
            _guideReferenceStar.value?.let { listOf(it) } ?: emptyList()
        }
        return guideModule.measureTrackedShift(references, currentStars, _guideStar.value,
            (_guideExposureUs.value / 1000f).roundToInt().coerceAtLeast(1), nowMs)
    }

    private fun resetGuideAlgorithmState(raAxis: Boolean? = null) = synchronized(guideOperationLock) { guideModule.resetFilter(raAxis) }

    private fun appendGuideHistory(timestampMs: Long, raErrorPx: Float, decErrorPx: Float) {
        val points = (_guideHistory.value + GuideHistoryPoint(timestampMs, raErrorPx, decErrorPx))
            .takeLast(1000)
        _guideHistory.value = points
        val rms = guideModule.rms(points)
        _guideRaRmsPx.value = rms.raPx
        _guideDecRmsPx.value = rms.decPx
        _guideTotalRmsPx.value = rms.totalPx
    }
    private fun recordGuidePulse(timestamp: Long, ra: Boolean, signedMs: Int, rate: Float) = synchronized(guideOperationLock) {
        _guideHistory.value = _guideHistory.value.map { point ->
            if (point.timestampMs != timestamp) point else if (ra) point.copy(raPulseMs = signedMs, raCorrectionPx = signedMs * rate)
            else point.copy(decPulseMs = signedMs, decCorrectionPx = signedMs * rate)
        }
    }

    private fun processGuideCorrection(stars: List<GuideStar>, badQuality: Boolean = false, displayedPrimary: GuideStar? = null) {
        synchronized(guideOperationLock) {
            if (!_guideRunning.value) return
            val calibration = _guideCalibration.value ?: return
            if (stars.isEmpty()) {
                guideStarLost = true
                _guideStatus.value = app.getString(if (badQuality) R.string.guide_bad_frame else R.string.guide_star_lost)
                guideTasks.cancel()
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastGuideQualityLogMs >= 5000) {
                    lastGuideQualityLogMs = now
                    FileLogger.w("GuideTrack", "Correction held issue=NO_USABLE_STARS badQuality=$badQuality " +
                        "displayed=$displayedPrimary accepted=${guideModule.acceptedPrimary} lock=${_guideReferenceStar.value}")
                }
                return
            }
            if (!mountModule.isConnected || guideTasks.busy || !guideMeasurementIsFresh()) return

            val now = android.os.SystemClock.elapsedRealtime()

            val error = measureGuideError(stars, now) ?: run {
                guideStarLost = true
                guideTasks.cancel()
                val issue = guideModule.lastFrameIssue
                _guideStatus.value = app.getString(when (issue) {
                    com.indigo.mobileobservatory.guide.GuideFrameIssue.MASS_CHANGE -> R.string.guide_mass_changed
                    com.indigo.mobileobservatory.guide.GuideFrameIssue.MATCH_LOST -> R.string.guide_reference_match_lost
                    else -> if (displayedPrimary != null) R.string.guide_primary_quality else R.string.guide_star_lost
                })
                if (now - lastGuideQualityLogMs >= 5000) {
                    lastGuideQualityLogMs = now
                    FileLogger.w("GuideTrack", "Correction held issue=$issue current=${_guideStar.value} " +
                        "displayed=$displayedPrimary accepted=${guideModule.acceptedPrimary} " +
                        "lock=${_guideReferenceStar.value} usable=${stars.size}")
                }
                return
            }
            guideStarLost = false
            val dx = error.x - guideDitherOffset.first
            val dy = error.y - guideDitherOffset.second
            val solution = try { guideModule.solveCorrection(calibration, dx, dy, _guideAlgorithm.value,
                _guideRaAggressiveness.value, _guideDecAggressiveness.value, _guideMinMovePx.value,
                guideDecBacklash, _guideBacklashEnabled.value, _guideReverseRa.value, _guideReverseDec.value,
                decAlgorithm = _guideDecAlgorithm.value, decMinMovePx = _guideDecMinMovePx.value,
                raParameters = _guideFilterParameters.value, decParameters = _guideDecFilterParameters.value,
                snr = _guideStar.value?.snr ?: 5f, exposureSeconds = _guideExposureUs.value / 1_000_000.0,
                timestampSeconds = now / 1000.0)
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                _guideRunning.value = false
                guideTasks.cancel(); resetGuideAlgorithmState()
                _guideStatus.value = app.getString(R.string.guide_pulse_error_detail, failure.message.orEmpty())
                return
            } ?: run {
                _guideStatus.value = app.getString(R.string.guide_calibration_invalid)
                return
            }
            appendGuideHistory(now, solution.raErrorPx, solution.decErrorPx)
            val correction = solution.correction
            _guideCorrection.value = correction
            val raPulse = correction.raPulseMs; val decPulse = correction.decPulseMs
            val raDirection = correction.raDirection; val decDirection = correction.decDirection
            if (raPulse == 0 && decPulse == 0) {
                _guideStatus.value = app.getString(R.string.guiding_status, dx, dy,
                    if (_guideMultiStarEnabled.value) _guideReferenceStars.value.size else 1)
                return
            }
            guideTasks.launch {
                try {
                    if (!_guideRunning.value || !guideMeasurementIsFresh()) return@launch
                    val camera = guideCameraManager.activeCamera ?: return@launch
                    guideAcquisition.withMotion(camera) {
                        if (!_guideRunning.value) return@withMotion
                        if (raDirection != null) guideTasks.pulse(raDirection, raPulse) {
                            recordGuidePulse(now, true, if (raDirection == MountDirection.EAST) raPulse else -raPulse, calibration.eastRatePxPerSec / 1000)
                        }
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (_guideRunning.value && decDirection != null) guideTasks.pulse(decDirection, decPulse) {
                            synchronized(guideOperationLock) {
                                if (_guideRunning.value) guideDecBacklash.accepted(decDirection)
                            }
                            recordGuidePulse(now, false, if (decDirection == MountDirection.NORTH) decPulse else -decPulse, calibration.northRatePxPerSec / 1000)
                        }
                    }
                    if (_guideRunning.value) _guideStatus.value = app.getString(R.string.guide_pulse_status, raPulse, decPulse)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (e: Exception) {
                    _guideRunning.value = false
                    guideStarLost = true
                    _guideStatus.value = app.getString(R.string.guide_pulse_error_detail, e.message.orEmpty())
                    mountModule.reportError(e.message ?: app.getString(R.string.guide_pulse_failed))
                }
            }
        }
    }

    private suspend fun pulseMount(direction: MountDirection, durationMs: Int) {
        val camera = guideCameraManager.activeCamera ?: error(app.getString(R.string.connect_guide_camera_first))
        val virtual = camera as? com.indigo.mobileobservatory.simulation.VirtualCamera
        check((virtual == null && mountModule.virtualObservatory == null) || virtual?.observatory === mountModule.virtualObservatory) {
            "Virtual guide camera requires the matching virtual mount"
        }
        guideAcquisition.withMotion(camera) { guideTasks.pulse(direction, durationMs) }
    }

    private fun invalidatePreviewRun(keepPlanetFraming: Boolean = false) {
        synchronized(planetFrameLock) {
            previewEpoch.invalidate()
            planetTracking.reset(keepSoftwareTracking = keepPlanetFraming)
        }
        stopTrackedRecording()
    }

    private fun stopTrackedRecording() {
        synchronized(recordingLifecycleLock) {
            if (_isRecording.value && recordingAdmission?.window != null) stopRecording()
        }
    }

    internal fun configurePlanetTracking(mode: PlanetTrackingMode, fraction: Double, detectionIntervalMs: Int) =
        synchronized(recordingLifecycleLock) {
            if (!_recordingFinalizing.value) {
                if (!_isRecording.value) planetTracking.configure(mode, fraction, detectionIntervalMs)
                else if (mode == PlanetTrackingMode.OFF && recordingAdmission?.window != null)
                    planetTracking.stopFollowingForRecording()
            }
        }

    internal fun armPlanetTracking() = synchronized(recordingLifecycleLock) {
        if (!_isRecording.value && !_recordingFinalizing.value) planetTracking.arm()
    }

    private fun planetOutputBin(): Int = when (_recordFormat.value) {
        RecordFormat.MP4, RecordFormat.FITS -> softwareBinning.factor
        RecordFormat.SER, RecordFormat.PSER -> 1
    }

    private fun canMoveForPlanet(): Boolean {
        val cam = cameraManager.activeCamera ?: return false
        val virtual = cam as? com.indigo.mobileobservatory.simulation.VirtualCamera
        if (cam is SimulatedCamera || virtual?.observatory !== mountModule.virtualObservatory ||
            (virtual != null && virtual !== _virtualObservation.value?.primary)) return false
        return mountModule.isConnected && cam.isCapturing.value && !_previewPaused.value &&
            mountAccessMode.value == com.indigo.mobileobservatory.mount.MountAccessMode.READ_WRITE &&
            !_guideRunning.value && !_guideCalibrating.value && !_guideAutoStarting.value && !guideTasks.busy &&
            !auxiliaryCaptureOwned.get() && primaryCaptureOwner.get() == null && pendingCaptureChanges.get() == 0 &&
            solarRecordingCadence == null && stacking.live.state.value.phase != LiveStackPhase.RUNNING &&
            !(SequenceFeature.ENABLED && sequenceRuntime.running())
    }

    private fun startPreview(keepPlanetFraming: Boolean = false) {
        val cam = cameraManager.activeCamera ?: return
        _recordsLiveViewAsScience.value = cam.recordsLiveViewAsScience
        stopTrackedRecording()
        val runEpoch = synchronized(planetFrameLock) {
            planetTracking.reset(keepSoftwareTracking = keepPlanetFraming)
            previewEpoch.nextRun()
        }
        clearDisplayedScienceFrame()
        stackFrameGeometry = null
        val selection = loadCameraCfa(cam)
        val colorIdentity = "${CameraReferenceIdentity.of(cam)}|$selection|${cameraCfaLayoutIdentity(cam)}"
        if (colorIdentity != requestedPreviewColorIdentity) { previewPipeline.stop(clearFrame = true); _previewBitmap.value = null }
        requestedPreviewColorIdentity = colorIdentity
        val runTraits = AtomicReference(cameraCfaTraits(cam, selection))
        activePreviewTraits = runTraits.get()
        val runRecycler: (ByteArray) -> Unit = { buf -> if (!softwareBinning.release(buf)) cam.recycleBuffer(buf) }
        scienceProvenance.clear()
        _scienceCaptureReady.value = false

        val previewRun = previewPipeline.start(
            paused = { _previewPaused.value },
            readRetainedRegion = { request, renderer, frameId, timestamp ->
                synchronized(displayedFrameLock) {
                    val buffer = displayedFrameBuffer
                    val format = displayedFrameFormat
                    if (!displayedFrameValid || format == null || !previewEpoch.isCurrent(runEpoch) ||
                        frameId != displayedFrameId || timestamp != displayedFrameTimestamp) {
                        null
                    } else {
                        val raw = FrameData(buffer ?: ByteArray(0), displayedFrameWidth, displayedFrameHeight, format, frameId, timestamp)
                        val traits = displayedFrameTraits
                        renderer.copyRegion(CameraCfaLayout.displayFrame(raw, traits),
                            traits?.copy(bayerPatternAtOutput = true), request, file = displayedFrameFile)
                    }
                }
            },
            onProcessed = {
                if (!previewEpoch.isCurrent(runEpoch)) return@start
                _previewBitmap.value = previewPipeline.frame.value?.bitmap
                val detectedBits = frameProcessor.getDetectedEffectiveBits()
                if (detectedBits != _detectedBitDepth.value) {
                    _detectedBitDepth.value = detectedBits
                }
            },
            recycleBuffer = runRecycler,
            beforeRender = {
                // This runs after the old synchronous renderer has finished, on the same
                // serialized render worker. Old AWB cannot write its gains back after reset.
                previewColorReset.apply(colorIdentity) {
                    frameProcessor.resetWb()
                    frameProcessor.resetBitShiftDetection()
                    _awbMode.value = FrameProcessor.AwbMode.OFF
                }
            }
        )

        fun submitPreview(source: FrameData, processed: FrameData, traits: PixelTraits?) {
            if (!previewEpoch.isCurrent(runEpoch)) {
                if (processed.data !== source.data) cam.recycleBuffer(source.data)
                runRecycler(processed.data)
                return
            }
            val display = CameraCfaLayout.displayFrame(processed, traits)
            val native = if (processed.data !== source.data) {
                if (previewPipeline.needsNativeSource) CameraCfaLayout.displayFrame(source, traits) else {
                    cam.recycleBuffer(source.data)
                    null
                }
            } else null
            previewPipeline.submit(display, traits?.copy(bayerPatternAtOutput = true), previewRun,
                rejectedRecycler = runRecycler, sourceWidth = source.width, sourceHeight = source.height, nativeSource = native)
        }

        startExposureTimer()
        val callback = object : FrameCallback {
            override fun onFrame(frame: FrameData) {
                val admission = recordingAdmission
                val cadence = solarRecordingCadence
                val arrivalMs = if (admission != null) android.os.SystemClock.elapsedRealtime() else 0L
                val trackingEnabled = planetTracking.enabled
                val trackingFrame = trackingEnabled || admission?.window != null
                val arrivalUtcMs = if (trackingFrame) System.currentTimeMillis() else 0L
                // SDKs use different clocks. Player One may queue a completed read before calling onFrame.
                val readoutAgeMs = when {
                    !trackingFrame || frame.timestamp <= 0L -> 0L
                    cam is QhyCamera -> (System.nanoTime() - frame.timestamp).coerceAtLeast(0) / 1_000_000L
                    cam is PlayerOneCamera || cam is ZwoAsiCamera || cam is ToupcamCamera ->
                        (arrivalUtcMs - frame.timestamp).coerceAtLeast(0)
                    else -> 0L
                }
                val readoutUtc = if (admission?.window != null && !isSimulationCamera(cam))
                    Instant.ofEpochMilli(arrivalUtcMs - readoutAgeMs) else null
                val deliveredAtNs = if (cadence != null) android.os.SystemClock.elapsedRealtimeNanos() else 0L
                val input = frame
                if (!previewEpoch.isCurrent(runEpoch) || cameraManager.activeCamera !== cam) { cam.recycleBuffer(input.data); return }
                val verifiedRun = cam.scienceCaptureGeneration
                if (verifiedRun != null && input.captureGeneration != null && input.captureGeneration != verifiedRun) {
                    // A completed old SDK callback may arrive after a fresh session starts.
                    // Drop its owned delivery, without invalidating the newer stack or recording it.
                    cam.recycleBuffer(input.data)
                    return
                }
                val actualSelection = if (input.pixelFormat.isRgb) SerCfaInterpretation.AUTO else selection
                val interpretedFrame = CameraCfaLayout.interpret(input, actualSelection)
                val traits = runTraits.get()
                onFrameArrived()
                updateFps()
                if (input.previewOnly) {
                    val processed = softwareBinning.apply(interpretedFrame, traits)
                    submitPreview(interpretedFrame, processed, traits)
                    return
                }

                if (cam is SimulatedCamera) cam.showTrackingPlanet = trackingFrame
                if (cam is com.indigo.mobileobservatory.simulation.VirtualCamera) cam.showTrackingPlanet = trackingFrame
                val planetFrame = if (!trackingFrame) {
                    if (!previewEpoch.isCurrent(runEpoch)) { cam.recycleBuffer(input.data); return }
                    PlanetCaptureFrame.UNTRACKED
                } else synchronized(planetFrameLock) {
                    if (!previewEpoch.isCurrent(runEpoch)) { cam.recycleBuffer(input.data); return }
                    planetTracking.onFrame(interpretedFrame, traits, admission?.window != null &&
                        admission === recordingAdmission && _isRecording.value, if (trackingEnabled) cam.currentExposureUs.toLong() else 0L,
                        readoutAgeMs, planetOutputBin())
                }

                // Science receives private raw bytes before display/capture binning and before
                // PreviewPipeline takes ownership. Recording keeps its separate bounded copy.
                val geometry = stackFrameGeometry
                if (geometry == null || geometry.first != interpretedFrame.width || geometry.second != interpretedFrame.height ||
                    geometry.third != interpretedFrame.pixelFormat) {
                    stackFrameGeometry = Triple(interpretedFrame.width, interpretedFrame.height, interpretedFrame.pixelFormat)
                }
                if (_liveStackPixelFormat.value != interpretedFrame.pixelFormat) _liveStackPixelFormat.value = interpretedFrame.pixelFormat
                val scienceKey = currentStackKey(interpretedFrame)
                _scienceCaptureReady.value = scienceKey != null
                if (stacking.live.state.value.phase == LiveStackPhase.RUNNING) {
                    if (filterWheelMoving.value) stacking.live.invalidate("filter_moving")
                    else if (scienceKey == null) stacking.live.invalidate("settings_changed")
                    else stacking.acceptFrame(interpretedFrame, scienceKey)
                }

                // SER/PSER retain sensor samples and geometry. Copy before display binning
                // can combine CFA colors or recycle the SDK-owned input buffer.
                if (_isRecording.value && !isSimulationCamera(cam) && rawRecordingLayout != null) {
                    if (scienceKey?.rawCaptureKey() != recordingCaptureKey || scienceKey == null) recordingCaptureChanged = true
                    val initialTemperature = recordingCaptureTemperature
                    val temperature = calibrationTemperature()
                    if (initialTemperature != null && (temperature == null || kotlin.math.abs(temperature - initialTemperature) > 2.0)) recordingCaptureChanged = true
                    enqueueRecordingFrame(interpretedFrame, admission, planetFrame, arrivalMs, readoutUtc, cadence, deliveredAtNs)
                }

                val processed = softwareBinning.apply(interpretedFrame, traits)
                if (!previewEpoch.isCurrent(runEpoch)) {
                    if (processed.data !== interpretedFrame.data) cam.recycleBuffer(interpretedFrame.data)
                    runRecycler(processed.data)
                    return
                }

                val softwareBin = if (processed.data === interpretedFrame.data) 1 else softwareBinning.factor
                if (isSimulationCamera(cam) && admission?.window != null) {
                    val simulatedInput = if (planetOutputBin() == 1) interpretedFrame else processed
                    synchronized(recordingEnqueueLock) {
                        if (admission === recordingAdmission && _isRecording.value &&
                            recordingCrop(admission, planetFrame, simulatedInput) != null) {
                            _recordingDurationMs.value = (arrivalMs - admission.startedMs).coerceAtLeast(0)
                            _recordingFrameCount.value += 1
                        }
                    }
                }
                fulfillFrameSnapshot(interpretedFrame, processed, traits, runEpoch)

                // Retain the science frame behind the picture on screen. A still is
                // written from this frame, so a long exposure saves the exposure the
                // user was looking at instead of a later, unrelated frame.
                retainDisplayedScienceFrame(interpretedFrame, traits,
                    cam.currentExposureUs, cam.currentGain, runEpoch, softwareBin,
                    onDisk = cam.retainLargeExposuresOnDisk && interpretedFrame.data.size > QhyCamera.MAX_RETAINED_FRAME_BYTES,
                    qhy = cam as? QhyCamera)
                if (autoExpFrameSkip++ % 10 == 0) {
                    val aeMax = if (_longExposureEnabled.value) {
                        ExposureLimits.absoluteMaxUs(cam)
                    } else {
                        ExposureLimits.uiMaxUs(cam, false)
                    }
                    autoExposureController.processFrame(processed, cam, exposureMaxUs = aeMax)
                    if (autoExposureController.mode != AutoExposureMode.OFF) {
                        _exposureUs.value = cam.currentExposureUs
                        _gain.value = cam.currentGain
                    }
                }

                updateSoftwareStackingProgress(cam)

                if (_isRecording.value && !isSimulationCamera(cam) && rawRecordingLayout == null) {
                    enqueueRecordingFrame(CameraCfaLayout.displayFrame(processed, traits), admission, planetFrame, arrivalMs, readoutUtc)
                }

                // Ownership transfers to the preview pipeline after all synchronous readers finish.
                submitPreview(interpretedFrame, processed, traits)
            }
        }
        if (cam is QhyCamera) cam.startPreviewCapture(callback, _recordFormat.value == RecordFormat.FITS)
        else cam.startCapture(callback)
        publishBinImplementation(cam)
        runTraits.set(cameraCfaTraits(cam, selection))
        activePreviewTraits = runTraits.get()
        val generation = cam.scienceCaptureGeneration
        val snapshot = captureSettingsSnapshot(cam)
        // A concurrent control write clears the generation before changing any settings.
        if (generation != null && snapshot != null && cameraManager.activeCamera === cam &&
            cam.scienceCaptureGeneration == generation) scienceProvenance.bind(generation, snapshot)
    }

    private fun currentStackKey(frame: FrameData? = null): StackSessionKey? {
        val cam = cameraManager.activeCamera ?: return null
        if (pendingCaptureChanges.get() != 0 || filterWheelMoving.value || autoExposureController.mode != AutoExposureMode.OFF) return null
        val key = if (frame == null) scienceProvenance.latest(cam.scienceCaptureGeneration)
            else scienceProvenance.frame(frame, cam.scienceCaptureGeneration)
        if (key == null || key.filter != scienceFilter()) return null
        val algorithm = stacking.demosaicAlgorithm.value
        val target = stacking.liveTarget.value
        return if (key.demosaicAlgorithm == algorithm && key.target == target) key
        else key.copy(demosaicAlgorithm = algorithm, target = target)
    }

    private fun cameraCfaTraits(cam: Camera, selection: SerCfaInterpretation): PixelTraits? =
        CameraCfaLayout.effectiveTraits(cam.sciencePixelTraits?.let { traits ->
            if (cam is QhyCamera) traits else traits.copy(roiX = cam.currentRoi.x, roiY = cam.currentRoi.y,
                binning = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1)
        }, selection)

    private fun cameraCfaLayoutIdentity(cam: Camera): String =
        "${cam.currentPixelFormat}|${cam.currentRoi}|${cam.cropInfo}|${(cam as? CameraBinningCapable)?.currentHardwareBin ?: 1}|${softwareBinning.factor}|${cam.currentReadoutMode}|${(cam as? CameraNativeReadoutModeCapable)?.currentNativeReadoutModeId}"

    private fun cameraCfaPrefKey(identity: String): String = "camera_cfa_" +
        java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun saveCameraCfa(cam: Camera, selection: SerCfaInterpretation) {
        val identity = CameraReferenceIdentity.of(cam)
        val layout = cameraCfaLayoutIdentity(cam)
        cameraCfaChoices[identity] = selection to layout
        if (!cam.cameraInfo?.serialNumber.isNullOrBlank()) prefs.edit()
            .putString(cameraCfaPrefKey(identity), selection.name).putString("${cameraCfaPrefKey(identity)}_layout", layout).apply()
        _cameraCfa.value = selection
    }

    private fun loadCameraCfa(cam: Camera): SerCfaInterpretation {
        val identity = CameraReferenceIdentity.of(cam)
        val stored = cameraCfaChoices[identity]
        val key = cameraCfaPrefKey(identity)
        val saved = stored?.first ?: runCatching { SerCfaInterpretation.valueOf(prefs.getString(key, "AUTO") ?: "AUTO") }
            .getOrDefault(SerCfaInterpretation.AUTO)
        val layout = cameraCfaLayoutIdentity(cam)
        val selected = if (cam.currentPixelFormat.isRgb) SerCfaInterpretation.AUTO else
            CameraCfaLayout.boundSelection(saved, stored?.second ?: prefs.getString("${key}_layout", null), layout)
        if (selected != saved) {
            saveCameraCfa(cam, SerCfaInterpretation.AUTO)
            _statusMessage.value = app.getString(R.string.camera_cfa_layout_changed)
        } else _cameraCfa.value = selected
        return selected
    }

    fun showCameraCfaSettings() {
        val cam = cameraManager.activeCamera ?: return
        cameraCfaDialogIdentity = CameraReferenceIdentity.of(cam)
        cameraCfaDialogLayout = cameraCfaLayoutIdentity(cam)
        _showCameraCfaDialog.value = true
    }
    fun dismissCameraCfaSettings() { _showCameraCfaDialog.value = false; cameraCfaDialogIdentity = null; cameraCfaDialogLayout = null }

    private fun cameraCfaChangeIssue(selection: SerCfaInterpretation, resetConfirmed: Boolean, includeSettings: Boolean = true): String? {
        val cam = cameraManager.activeCamera
        return CameraCfaChangePolicy.issue(CameraCfaChangeState(connected = cam?.isOpen?.value == true,
            format = cam?.currentPixelFormat ?: PixelFormat.MONO8,
            recording = _isRecording.value || recordingWriteSession != null || currentRecordingFile != null,
            calibration = stacking.calibration.state.value.busy,
            snapshot = primaryCaptureOwner.get() != null || frameSnapshots.currentState != null,
            settings = includeSettings && (_cameraCfaApplying.value || pendingCaptureChanges.get() != 0 || _gainWriteInProgress.value || binningSwitching),
            stackExists = stacking.live.state.value.phase !in setOf(LiveStackPhase.EMPTY, LiveStackPhase.CLOSED)), selection, resetConfirmed)
    }

    fun cameraCfaChangeMessage(selection: SerCfaInterpretation, resetConfirmed: Boolean = true): String? =
        cameraCfaChangeIssue(selection, resetConfirmed)?.let(::cameraCfaIssueMessage)

    private fun cameraCfaIssueMessage(issue: String): String = app.getString(when (issue) {
        "recording" -> R.string.camera_cfa_busy_recording
        "calibration" -> R.string.camera_cfa_busy_calibration
        "snapshot" -> R.string.camera_cfa_busy_snapshot
        "settings" -> R.string.camera_cfa_busy_settings
        "reset_stack" -> R.string.camera_cfa_reset_stack
        "rgb_not_raw" -> R.string.camera_cfa_rgb
        else -> R.string.camera_cfa_device_changed
    })

    /** Apply is explicit and serialized with all acquisition writes. It never calls setPixelFormat. */
    fun applyCameraCfa(selection: SerCfaInterpretation, resetLiveStack: Boolean = false): Boolean = synchronized(recordingLifecycleLock) {
        val cam = cameraManager.activeCamera ?: return@synchronized false
        if (cameraCfaDialogIdentity != null && cameraCfaDialogIdentity != CameraReferenceIdentity.of(cam)) {
            _statusMessage.value = app.getString(R.string.camera_cfa_device_changed); return@synchronized false
        }
        if (cameraCfaDialogLayout != null && cameraCfaDialogLayout != cameraCfaLayoutIdentity(cam)) {
            _statusMessage.value = app.getString(R.string.camera_cfa_layout_changed); dismissCameraCfaSettings(); return@synchronized false
        }
        if (selection == _cameraCfa.value) { dismissCameraCfaSettings(); return@synchronized true }
        cameraCfaChangeIssue(selection, resetLiveStack)?.let {
            _statusMessage.value = cameraCfaIssueMessage(it); return@synchronized false
        }
        _cameraCfaApplying.value = true
        changeCaptureSettings(cam, layoutChanged = true, onFinished = { _cameraCfaApplying.value = false }) {
            cameraCfaChangeIssue(selection, resetConfirmed = true, includeSettings = false)?.let { error(cameraCfaIssueMessage(it)) }
            if (resetLiveStack) stacking.resetLive()
            previewPipeline.stop(clearFrame = true)
            _previewBitmap.value = null
            saveCameraCfa(cam, selection)
            dismissCameraCfaSettings()
        }
    }

    private fun scienceFilter(): String =
        if (filterWheelConnected.value) "${filterWheelPosition.value}:${currentFilterName()}" else "none"

    private fun captureSettingsSnapshot(cam: Camera): StackSessionKey? {
        val traits = cameraCfaTraits(cam, _cameraCfa.value) ?: return null
        return StackSessionKey(
            camera = "${cam.cameraInfo?.name}/${cam.cameraInfo?.serialNumber}",
            width = cam.currentRoi.width, height = cam.currentRoi.height, format = CameraCfaLayout.effectiveFormat(cam.currentPixelFormat, _cameraCfa.value),
            roi = cam.currentRoi,
            hardwareBin = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1,
            softwareBin = softwareBinning.factor,
            exposureUs = cam.currentExposureUs.toDouble(), gain = cam.currentGain,
            filter = scienceFilter(),
            readout = "${cam.currentReadoutMode}/${(cam as? CameraNativeReadoutModeCapable)?.currentNativeReadoutModeId}",
            offset = (cam as? CameraOffsetCapable)?.takeIf { it.offsetSupported }?.currentOffset,
            pixelTraits = traits,
            demosaicAlgorithm = stacking.demosaicAlgorithm.value,
            sensorOriginX = traits.roiX - cam.currentRoi.x,
            sensorOriginY = traits.roiY - cam.currentRoi.y
        )
    }

    private fun connectedCameraTemperatureC(): Double? = (cameraManager.activeCamera as? CoolingCapable)
        ?.takeIf { it.coolingInfo.value != null }?.tempHistory?.value?.lastOrNull()?.sensorTenths?.div(10.0)

    private fun calibrationTemperature(): Double? {
        // Legacy adapters initialise temperature to zero without a validity flag. Treat this
        // ambiguous value as unknown, including an actual 0 °C reading, instead of guessing.
        return (cameraManager.activeCamera as? CoolingCapable)?.sensorTempTenths?.value
            ?.takeIf { it != 0 }?.div(10.0)
    }

    /** Same readiness checks power the inline guide and the actual start action. */
    fun liveStackStartIssue(): String? {
        if (primaryCaptureOwner.get() != null) return "settings_busy"
        val cam = cameraManager.activeCamera ?: return "connect_camera"
        if (!cam.recordsLiveViewAsScience) return "preview_only_camera"
        if (cam.requiresHighBitScienceCapture) return "high_bit_science_required"
        if (cam.sciencePixelTraits == null) return "unknown_science_layout"
        if (filterWheelMoving.value || _gainWriteInProgress.value || binningSwitching || pendingCaptureChanges.get() != 0) {
            return "settings_busy"
        }
        // Industrial overlays may synthesize long exposures. Until an adapter supplies explicit
        // completed-exposure provenance, never count partial averages as independent exposures.
        if (cam.supportsSoftwareStacking && cam.currentExposureUs > cam.hwExposureMaxUs) {
            return "software_exposure_unknown"
        }
        if (autoExposureController.mode != AutoExposureMode.OFF) {
            return "disable_auto_exposure"
        }
        if (_previewPaused.value || !cam.isCapturing.value) return "capture_paused"
        val key = liveStackPlanningKey() ?: return "wait_frame"
        return stacking.liveInputIssue(key)
    }

    fun liveStackDiagnostic(): com.indigo.mobileobservatory.stacking.LiveInputDiagnostic? {
        val key = liveStackPlanningKey() ?: return null
        return stacking.liveInputBudgetSnapshot(key)
    }

    /** Explicit recovery, using actual device bins. Never silently crop or discard calibration. */
    fun recommendedLiveStackBin(): Int? {
        val calibration = stacking.calibration.state.value
        if (_isRecording.value || recordingWriteSession != null || currentRecordingFile != null ||
            !calibration.initialized || calibration.busy || calibration.selectedIds.isNotEmpty() ||
            stacking.live.state.value.phase != LiveStackPhase.EMPTY ||
            liveStackStartIssue() !in setOf("processing_size", "memory_budget")) return null
        val cam = cameraManager.activeCamera as? CameraBinningCapable ?: return null
        val info = cameraManager.activeCamera?.cameraInfo ?: return null
        val key = liveStackPlanningKey() ?: return null
        return LiveStackAdmission.recommendHardwareBin(key, info.sensorWidth, info.sensorHeight,
            cam.supportedHardwareBins, stacking.liveMemoryBudgetBytes, stacking.planningSystemBudget)
    }

    fun recommendedLiveStackRoi(): Roi? {
        val budgetIssue = liveStackStartIssue()
        if (budgetIssue !in setOf("processing_size", "memory_budget", "input_budget", "bayer_hardware_bin")) return null
        val context = buildStackRoiContext() ?: return null
        if (context.blockedReason != null) return null
        val target = stacking.liveMemoryBudgetBytes
        return StackRoiPlanner.maximum(context.copy(budgetBytes = target), StackRoiAspect.SENSOR)
    }

    private fun liveStackPlanningKey(): StackSessionKey? {
        val cam = cameraManager.activeCamera ?: return null
        return currentStackKey() ?: if (cam is QhyCamera && cam.isContinuous16Capture) captureSettingsSnapshot(cam) else null
    }

    fun useRecommendedLiveStackRoi() {
        val context = stackRoiContext() ?: return
        val roi = recommendedLiveStackRoi() ?: return
        applyStackRoi(context, roi)
    }

    fun useRecommendedLiveStackBin() { recommendedLiveStackBin()?.let(::setBinning) }

    fun stackRoiContext(): StackRoiContext? = buildStackRoiContext()

    private fun buildStackRoiContext(ignorePendingCaptureChanges: Boolean = false): StackRoiContext? {
        val cam = cameraManager.activeCamera ?: return null
        if (!cam.recordsLiveViewAsScience || !cam.supportsHostRoi) return null
        val key = captureSettingsSnapshot(cam)?.copy(target = stacking.liveTarget.value,
            demosaicAlgorithm = stacking.demosaicAlgorithm.value) ?: return null
        if (key.width < 1 || key.height < 1 || key.softwareBin < 1) return null
        val calibration = stacking.calibration.state.value
        val blocked = when {
            _isRecording.value || recordingWriteSession != null || currentRecordingFile != null -> "recording_active"
            primaryCaptureOwner.get() != null || frameSnapshots.currentState != null -> "roi_capture_busy"
            (!ignorePendingCaptureChanges && pendingCaptureChanges.get() != 0) || binningSwitching ||
                _cameraCfaApplying.value || _gainWriteInProgress.value -> "settings_busy"
            stacking.live.state.value.phase != LiveStackPhase.EMPTY -> "reset_live_first"
            stacking.hasPlanetaryWork() -> "finish_offline_first"
            !calibration.initialized || calibration.busy -> "calibration_busy"
            calibration.selectedIds.isNotEmpty() -> "roi_calibration_selected"
            else -> null
        }
        return StackRoiContext(key, _imagingWidth.value, _imagingHeight.value, stacking.liveMemoryBudgetBytes,
            stacking.calibration.memoryBytes, calibration.selectedIds.isNotEmpty(), cam.roiMinWidth, cam.roiMinHeight,
            cam.roiWidthStep, cam.roiHeightStep, blocked, stacking.planningSystemBudget)
    }

    /** Returns whether the request was accepted. Final SDK/restart outcome is published to
     * stackRoiApplyState, shared by the capture and stacking planners. */
    fun applyStackRoi(expected: StackRoiContext, roi: Roi): Boolean = synchronized(recordingLifecycleLock) {
        if (_stackRoiApplyState.value.phase == StackRoiApplyPhase.APPLYING) return@synchronized false
        fun rejected(reason: String = "settings_changed"): Boolean {
            _stackRoiApplyState.value = StackRoiApplyState(StackRoiApplyPhase.FAILED, reason)
            return false
        }
        val camera = cameraManager.activeCamera ?: return@synchronized rejected("camera_disconnected")
        val current = stackRoiContext() ?: return@synchronized rejected()
        if (current.layoutIdentity != expected.layoutIdentity) return@synchronized rejected()
        current.blockedReason?.let { return@synchronized rejected(it) }
        if (roi.x < 0 || roi.y < 0 || roi.width < current.minWidth || roi.height < current.minHeight ||
            roi.x.toLong() + roi.width > current.sensorWidth || roi.y.toLong() + roi.height > current.sensorHeight ||
            roi.width % current.widthStep != 0 || roi.height % current.heightStep != 0 || current.issue(roi) != null) {
            return@synchronized rejected()
        }
        if (cameraManager.activeCamera !== camera) return@synchronized rejected("camera_disconnected")
        _stackRoiApplyState.value = StackRoiApplyState(StackRoiApplyPhase.APPLYING)
        var applied = false
        var failureReason = "roi_apply_failed"
        changeCaptureSettings(camera, layoutChanged = true, keepPlanetFraming = false, onFinished = {
            _stackRoiApplyState.value = if (applied && cameraManager.activeCamera === camera)
                StackRoiApplyState(StackRoiApplyPhase.APPLIED)
            else StackRoiApplyState(StackRoiApplyPhase.FAILED, failureReason)
            if (_stackRoiApplyState.value.phase == StackRoiApplyPhase.FAILED)
                _statusMessage.value = app.getString(if (failureReason == "settings_changed")
                    R.string.stack_roi_changed else R.string.stack_roi_failed)
        }, onFailure = { failure ->
            applied = false
            failureReason = when (failure.message) {
                "settings_changed", "recording_active", "calibration_busy", "roi_calibration_selected",
                "roi_capture_busy", "reset_live_first", "finish_offline_first" -> failure.message!!
                else -> "roi_apply_failed"
            }
        }) {
            check(!_isRecording.value && recordingWriteSession == null && currentRecordingFile == null) { "recording_active" }
            val latest = buildStackRoiContext(ignorePendingCaptureChanges = true) ?: error("settings_changed")
            latest.blockedReason?.let { error(it) }
            check(latest.layoutIdentity == expected.layoutIdentity && latest.issue(roi) == null) { "settings_changed" }
            camera.setRoi(roi)
            _roi.value = camera.currentRoi
            check(camera.currentRoi == roi) { "roi_apply_failed" }
            applied = true
        }
    }

    fun setStackPlanningBin(bin: Int) {
        val context = stackRoiContext() ?: return
        if (context.blockedReason == null) setBinning(bin)
    }

    fun startLiveStack() {
        val rawIssue = liveStackStartIssue()
        val diagnostic = liveStackDiagnostic()
        FileLogger.i(TAG, "Live stack requested camera=${cameraManager.activeCamera?.cameraInfo?.name} " +
            "input=$stackFrameGeometry appBin=${_binning.value} target=${stacking.liveTarget.value} " +
            "demosaic=${stacking.demosaicAlgorithm.value} budget=${stacking.liveMemoryBudgetBytes} " +
            "ceiling=${stacking.memoryBudgetBytes} issue=${rawIssue ?: "none"} " +
            "diagnostic=${com.indigo.mobileobservatory.stacking.liveStackDiagnosticText(diagnostic)}")
        rawIssue?.let {
            FileLogger.w(TAG, "Live stack rejected: $it diagnostic=" +
                com.indigo.mobileobservatory.stacking.liveStackDiagnosticText(diagnostic))
            stacking.report(it)
            return
        }
        val key = currentStackKey() ?: run { stacking.report("wait_frame"); return }
        if (stacking.live.state.value.phase == LiveStackPhase.PAUSED) stacking.live.resume(key)
        else if (stacking.live.state.value.phase == LiveStackPhase.EMPTY) {
            updateLiveStackCaptureLimit(_recordLimit.value)
            stacking.startLive(key)
        }
        if (stacking.live.state.value.phase == LiveStackPhase.RUNNING) {
            if (_focusAssistEnabled.value) toggleFocusAssist()
            if (!stacking.showLiveStack.value) stacking.toggleLiveDisplay()
        }
    }

    /** Removes the limit, then resumes the paused live stack without discarding its result. */
    fun continueLiveStackAfterCaptureLimit() {
        val key = currentStackKey() ?: return
        FileLogger.i(TAG, "Continue live stack without capture limit accepted=${stacking.live.state.value.accepted}")
        setRecordLimit(RecordLimit(RecordLimitType.NONE, 0))
        stacking.live.resume(key)
    }

    private fun updateLiveStackCaptureLimit(limit: RecordLimit) {
        stacking.live.updateCaptureLimit(recordingLimitForLiveStack(limit))
        if (limit.type == RecordLimitType.NONE) {
            val session = stacking.live.state.value
            if (session.phase == LiveStackPhase.PAUSED &&
                session.reason == LiveStackSession.CAPTURE_LIMIT_REASON) {
                stacking.live.resume(session.key ?: return)
            }
        }
    }

    private fun recordingLimitForLiveStack(limit: RecordLimit): LiveCaptureLimit? = when (limit.type) {
        RecordLimitType.NONE -> null
        RecordLimitType.FRAMES -> LiveCaptureLimit(frames = limit.value.toLong())
        RecordLimitType.TIME -> LiveCaptureLimit(exposureSeconds = limit.value.toDouble())
    }

    fun resumeCaptureForStacking() {
        val cam = cameraManager.activeCamera ?: return
        if (primaryCaptureOwner.get() != null || pausedQhyForCentering.get() === cam) {
            _statusMessage.value = app.getString(R.string.polar_capture_busy)
            return
        }
        synchronizePreviewCapture(cam, paused = false)
    }

    /** Pause/resume obey the same boundary as settings writes. UI only changes the desired
     * state immediately; a resume must never start a new SDK reader in the middle of a write. */
    private fun synchronizePreviewCapture(cam: Camera, paused: Boolean) {
        reservePrimaryWrite(cam)?.let { _statusMessage.value = it; return }
        _previewPaused.value = paused
        if (paused) {
            cancelPendingFrameSnapshot("preview_paused")
            stacking.live.pause("capture_paused")
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                captureSettingsMutex.withLock {
                    if (cameraManager.activeCamera !== cam) return@withLock
                    if (_previewPaused.value) {
                        invalidatePreviewRun()
                        cam.stopCapture()
                        scienceProvenance.clear()
                        _scienceCaptureReady.value = false
                        stopExposureTimer()
                    } else if (!cam.isCapturing.value) {
                        stacking.live.onCaptureRestarted()
                        startPreview()
                    }
                }
            } catch (failure: CancellationException) { throw failure }
            catch (failure: Throwable) {
                Log.e(TAG, "Preview capture transition failed", failure)
                _statusMessage.value = failure.message.orEmpty()
            }
        }.invokeOnCompletion { finishPrimaryWrite(cam) }
    }

    private fun invalidateStackSettings(layoutChanged: Boolean = false, keepPlanetFraming: Boolean = false) {
        invalidatePreviewRun(keepPlanetFraming)
        reselectFocusTarget()
        stacking.live.invalidate("settings_changed")
        scienceProvenance.clear()
        _scienceCaptureReady.value = false
        if (_isRecording.value && rawRecordingLayout != null) recordingCaptureChanged = true
        if (layoutChanged) {
            // Finish queued bytes using their original CFA/alignment before a camera mode or
            // ROI can change the interpretation of subsequently delivered samples.
            if (_isRecording.value || recordingWriteSession != null || currentRecordingFile != null) stopRecording()
            clearDisplayedScienceFrame()
            stackFrameGeometry = null
            _liveStackPixelFormat.value = null
        }
    }

    /** Serialize stop -> control writes -> fresh SDK acquisition; never relabel buffered frames. */
    private fun changeCaptureSettings(cam: Camera, layoutChanged: Boolean = false, keepPlanetFraming: Boolean = true,
                                      onFinished: () -> Unit = {}, onFailure: (Throwable) -> Unit = {},
                                      action: suspend () -> Unit): Boolean {
        reservePrimaryWrite(cam)?.let { reason ->
            onFinished()
            _statusMessage.value = reason
            return false
        }
        pendingCaptureChanges.incrementAndGet()
        invalidateStackSettings(layoutChanged, keepPlanetFraming)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                applyCaptureSettingsAndRestart(cam, action)
            } catch (failure: CancellationException) { throw failure }
            catch (failure: Throwable) {
                Log.e(TAG, "Camera settings/acquisition restart failed", failure)
                _statusMessage.value = failure.message.orEmpty()
                onFailure(failure)
            } finally { pendingCaptureChanges.decrementAndGet(); onFinished() }
        }.invokeOnCompletion { finishPrimaryWrite(cam) }
        return true
    }

    private suspend fun applyCaptureSettingsAndRestart(cam: Camera, action: suspend () -> Unit) {
        captureSettingsMutex.withLock {
            if (cameraManager.activeCamera !== cam) return@withLock
            // Layout changes request stop synchronously. Finish the old file with its frozen
            // layout before the SDK or per-frame FITS metadata can observe new settings.
            val finishing = synchronized(recordingLifecycleLock) {
                recordingWriteSession?.takeIf { !_isRecording.value }
            }
            finishing?.awaitCompletion()
            if (cameraManager.activeCamera !== cam) return@withLock
            check(synchronized(guideOperationLock) { !guideUsesPhysicalCamera(cam) }) {
                app.getString(R.string.capture_camera_in_use_by_guider)
            }
            val restart = cam.isCapturing.value
            invalidatePreviewRun(keepPlanetFraming = true)
            if (restart) cam.stopCapture()
            try {
                action()
                if (cameraManager.activeCamera === cam && cam is CameraBinningCapable && cam.binningStateVerified) {
                    val selectedBin = _binning.value
                    if (cam.currentHardwareBin.toLong() * softwareBinning.factor != selectedBin.toLong() ||
                        requiresColourBinFallback(cam)) {
                        applyBinning(cam, selectedBin)
                    } else {
                        syncBinningState(cam, selectedBin)
                    }
                }
            } finally {
                if (restart && cameraManager.activeCamera === cam && !_previewPaused.value) startPreview(keepPlanetFraming = true)
            }
        }
    }

    private fun reportRecordingDrop() {
        val dropped = recordDroppedFrames.incrementAndGet()
        if (dropped == 1L || dropped % 100L == 0L) {
            Log.w(TAG, "Recording queue full, dropped=$dropped")
        }
    }

    // Caller holds recordingEnqueueLock. A missed detection supplies the last valid window.
    // A null or incompatible window here means the original writer layout no longer applies.
    private fun recordingCrop(admission: RecordingAdmission, planet: PlanetCaptureFrame, frame: FrameData): Roi? {
        if (admission.layoutChanged) return null
        val window = admission.window ?: return null
        window.position(planet.crop, frame.width, frame.height)?.let { return it }
        admission.layoutChanged = true
        viewModelScope.launch(Dispatchers.Default) {
            synchronized(recordingLifecycleLock) {
                if (admission === recordingAdmission && _isRecording.value) {
                    stopRecording()
                    _statusMessage.value = app.getString(R.string.planet_record_layout_changed)
                }
            }
        }
        return null
    }

    private fun enqueueRecordingFrame(
        frame: FrameData, admission: RecordingAdmission?, planet: PlanetCaptureFrame, arrivalMs: Long,
        readoutUtc: Instant?, cadence: SolarFrameCadence? = null, deliveredAtNs: Long = 0L
    ): Unit = synchronized(recordingEnqueueLock) {
        if (!_isRecording.value || admission == null || admission !== recordingAdmission || cadence !== solarRecordingCadence) return
        val crop = if (admission.window == null) null else recordingCrop(admission, planet, frame) ?: return
        val elapsedMs = (arrivalMs - admission.startedMs).coerceAtLeast(0)
        if (recordWriteQueue.remainingCapacity() == 0) { reportRecordingDrop(); return }
        val width = crop?.width ?: frame.width
        val height = crop?.height ?: frame.height
        val sourcePixels = frame.width.toLong() * frame.height
        if (frame.width <= 0 || frame.height <= 0 || sourcePixels > frame.data.size / frame.bytesPerPixel) {
            reportRecordingDrop()
            return
        }
        val size = width * height * frame.bytesPerPixel
        if (size > QhyCamera.MAX_RETAINED_FRAME_BYTES && cameraManager.activeCamera is QhyCamera && recordWriteQueue.isNotEmpty()) {
            reportRecordingDrop()
            return
        }
        val copy = recordBufferPool.acquire(size)
        if (crop == null) System.arraycopy(frame.data, 0, copy, 0, size)
        else PlanetRecordingWindow.copyRows(frame, crop, copy)
        val sample = QueuedSample(frame.copy(data = copy, width = width, height = height), readoutUtc, elapsedMs)
        if (!recordWriteQueue.offer(sample)) {
            recordBufferPool.release(copy)
            reportRecordingDrop()
        } else cadence?.observe(deliveredAtNs)
    }

    private fun canonicalRecordingFrame(frame: FrameData): FrameData {
        val layout = rawRecordingLayout ?: return frame
        check(frame.width == layout.width && frame.height == layout.height && frame.pixelFormat == layout.format) {
            "Recording pixel layout changed; start a new recording"
        }
        // enqueueRecordingFrame already copied camera bytes into the recording-only pool.
        return RawRecordingNormalizer.normalizeOwnedInPlace(frame, layout.traits)
    }

    private fun startRecordWriteThread(solarCadence: SolarFrameCadence? = null) {
        lateinit var session: RecordingWriteSession<QueuedSample>
        var limitReached = false
        session = RecordingWriteSession(
            queue = recordWriteQueue,
            write = { sample ->
                val frame = sample.frame
                val ser = serWriter
                val pser = pserWriter
                val mp4 = mp4Writer
                val fits = fitsSequenceWriter
                when {
                    ser != null && ser.isOpen -> {
                        val before = ser.currentFrameCount
                        ser.writeFrame(canonicalRecordingFrame(frame), sample.readoutUtc)
                        check(ser.currentFrameCount == before + 1) { "recording_frame_not_written" }
                        _recordingFrameCount.value = ser.currentFrameCount
                        _recordingBytes.value = ser.totalBytesWritten
                    }
                    pser != null && pser.isOpen -> {
                        val before = pser.currentFrameCount
                        pser.writeFrame(canonicalRecordingFrame(frame), sample.readoutUtc)
                        check(pser.currentFrameCount == before + 1) { "recording_frame_not_written" }
                        _recordingFrameCount.value = pser.currentFrameCount
                        _recordingBytes.value = pser.totalBytesWritten
                    }
                    mp4 != null && mp4.isOpen -> {
                        mp4.wbRedGain = frameProcessor.wbRedGain
                        mp4.wbGreenGain = frameProcessor.wbGreenGain
                        mp4.wbBlueGain = frameProcessor.wbBlueGain
                        mp4.writeFrame(frame)
                        _recordingFrameCount.value = mp4.currentFrameCount
                        _recordingBytes.value = mp4.totalBytesWritten
                    }
                    fits != null && fits.isOpen -> {
                        applyFitsRecordingMeta(fits)
                        val canonical = CameraCfaLayout.canonicalOwned(frame, recordingDisplayTraits).frame
                        fits.configuredFormat = canonical.pixelFormat
                        fits.writeFrame(canonical, sample.readoutUtc)
                        _recordingFrameCount.value = fits.currentFrameCount
                        _recordingBytes.value = fits.totalBytesWritten
                    }
                    else -> error("recording_writer_unavailable")
                }
                _recordingDurationMs.value = sample.elapsedMs
                val limit = _recordLimit.value
                val shouldStop = when (limit.type) {
                    RecordLimitType.FRAMES -> _recordingFrameCount.value >= limit.value
                    RecordLimitType.TIME -> _recordingDurationMs.value >= limit.value * 1000L
                    RecordLimitType.NONE -> false
                }
                if (solarCadence == null && shouldStop && !limitReached && !session.hasFailed) {
                    limitReached = true
                    synchronized(recordingEnqueueLock) { _isRecording.value = false }
                    planetTracking.recordingStopped()
                    recordingSaveToGallery = true
                    _recordingFinalizing.value = true
                    session.requestStop()
                    _statusMessage.value = app.getString(R.string.recording_limit_reached)
                }
            },
            release = { recordBufferPool.release(it.frame.data) },
            closeWriter = ::closeRecorders,
            onFailure = { outcome ->
                synchronized(recordingEnqueueLock) { _isRecording.value = false }
                planetTracking.recordingStopped()
                _recordingFinalizing.value = true
                FileLogger.e(TAG, outcome.failure.orEmpty(), outcome.cause)
                _statusMessage.value = app.getString(R.string.recording_error_detail,
                    outcome.cause?.message ?: outcome.failure.orEmpty())
            },
            onFinished = { outcome -> synchronized(recordingLifecycleLock) {
                if (recordingWriteSession === session) {
                    FileLogger.i(TAG, "Recording summary written=${_recordingFrameCount.value} " +
                        "durationMs=${_recordingDurationMs.value} dropped=${recordDroppedFrames.get()} " +
                        "bytes=${_recordingBytes.value} debug=${com.indigo.mobileobservatory.BuildConfig.DEBUG}")
                    val stoppedByUser = recordingSaveToGallery && !limitReached
                    val layoutChanged = recordingAdmission?.layoutChanged == true
                    finishRecordingResources(outcome)
                    recordingWriteSession = null
                    _recordingFinalizing.value = false
                    if (outcome.succeeded && stoppedByUser) _statusMessage.value = app.getString(
                        if (layoutChanged) R.string.planet_record_layout_changed else R.string.recording_stopped)
                }
            } }
        )
        recordingWriteSession = session
        try { session.start() }
        catch (error: Throwable) { recordingWriteSession = null; throw error }
    }

    /** Only the owning session calls this once it has finished every accepted write. */
    private fun closeRecorders() {
        var failure: Throwable? = null
        fun close(action: () -> Unit) {
            try { action() }
            catch (error: Throwable) { if (failure == null) failure = error else failure!!.addSuppressed(error) }
        }
        close { serWriter?.close() }; serWriter = null
        close { pserWriter?.close() }; pserWriter = null
        close { mp4Writer?.close() }; mp4Writer = null
        close { fitsSequenceWriter?.close() }; fitsSequenceWriter = null
        failure?.let { throw it }
    }

    fun setExposure(us: Float) {
        val cam = cameraManager.activeCamera ?: return
        val uiMax = ExposureLimits.uiMaxUs(cam, _longExposureEnabled.value)
        val uiMin = cam.exposureRange.min
        val clamped = us.coerceIn(uiMin, uiMax)
        if (clamped != us) {
            _statusMessage.value = app.getString(
                R.string.exposure_clamped,
                ImageUtils.formatExposure(clamped)
            )
        }
        if (pendingCaptureChanges.get() == 0 && clamped == cam.currentExposureUs) {
            reservePrimaryWrite(cam)?.let { _statusMessage.value = it; return }
            try {
                _exposureUs.value = cam.currentExposureUs
                invalidateStackSettings()
            } finally { finishPrimaryWrite(cam) }
            return
        }
        changeCaptureSettings(cam) {
            exposureWriteMutex.withLock {
                cam.setExposureTime(clamped)
                if (cameraManager.activeCamera === cam) {
                    _exposureUs.value = cam.currentExposureUs
                    updateSoftwareStackingProgress(cam)
                }
            }
        }
    }

    fun toggleLongExposure() {
        val cam = cameraManager.activeCamera ?: return
        changeCaptureSettings(cam) {
            val newState = !_longExposureEnabled.value
            _longExposureEnabled.value = newState
            cam.longExposureEnabled = newState
            refreshExposureUiLimits()
            exposureWriteMutex.withLock {
                if (!newState) {
                    val shortMax = ExposureLimits.uiMaxUs(cam, false)
                    if (cam.currentExposureUs > shortMax) cam.setExposureTime(shortMax)
                    _longExposureProgress.value = ""
                }
                if (cameraManager.activeCamera === cam) _exposureUs.value = cam.currentExposureUs
            }
        }
    }

    fun getExposureMax(): Float = _exposureUiMaxUs.value

    private fun refreshExposureUiLimits() {
        val cam = cameraManager.activeCamera
        if (cam == null) {
            _exposureUiMinUs.value = 1f
            _exposureUiMaxUs.value = ExposureLimits.SHORT_MAX_US
            return
        }
        val long = _longExposureEnabled.value
        _exposureUiMinUs.value = ExposureLimits.uiMinUs(cam, long)
        _exposureUiMaxUs.value = ExposureLimits.uiMaxUs(cam, long)
    }

    private fun updateSoftwareStackingProgress(cam: Camera) {
        if (!cam.supportsSoftwareStacking) {
            if (_longExposureProgress.value.isNotEmpty()) _longExposureProgress.value = ""
            return
        }
        val progress = cam.softwareStackingProgress
        _longExposureProgress.value = if (progress != null && progress.second > 1) {
            "${progress.first}/${progress.second}"
        } else {
            ""
        }
    }

    fun setGain(value: Float) {
        val cam = cameraManager.activeCamera ?: return
        changeCaptureSettings(cam) {
            gainWriteMutex.withLock {
                _gainWriteInProgress.value = true
                try {
                    cam.setGain(value)
                    if (cameraManager.activeCamera === cam) {
                        syncGainState(cam)
                    }
                } finally {
                    _gainWriteInProgress.value = false
                }
            }
        }
    }

    fun setOffset(value: Float) {
        val cam = cameraManager.activeCamera ?: return
        val camera = (cam as? CameraOffsetCapable)
            ?.takeIf { it.offsetSupported } ?: return
        changeCaptureSettings(cam) {
            camera.setOffset(value)
            syncOffsetCapability(cam)
        }
    }

    fun setUsbBandwidth(value: Int) {
        val camera = cameraManager.activeCamera ?: return
        val capable = camera as? CameraUsbBandwidthCapable ?: return
        reservePrimaryWrite(camera)?.let { _statusMessage.value = it; return }
        viewModelScope.launch(Dispatchers.IO) {
            if (cameraManager.activeCamera === camera && capable.setUsbBandwidth(value)) {
                syncUsbBandwidthCapability(camera)
                val info = camera.cameraInfo ?: return@launch
                val applied = capable.currentUsbBandwidth ?: return@launch
                deviceSettings.saveCameraUsbBandwidth(
                    cameraSettingsId(info),
                    camera.currentPixelFormat,
                    applied
                )
            }
        }.invokeOnCompletion { finishPrimaryWrite(camera) }
    }

    @Volatile private var pixelFormatSwitching = false

    /**
     * QHY changes bit depth by re-initialising (and sometimes re-enumerating)
     * the camera, which takes seconds — never run it on the UI thread, and
     * ignore taps while one switch is still in flight.
     */
    fun setPixelFormat(format: PixelFormat): Unit = synchronized(recordingLifecycleLock) {
        if (trackedReadoutLocked()) return
        val cam = cameraManager.activeCamera ?: return
        if (pixelFormatSwitching) return
        pixelFormatSwitching = true
        changeCaptureSettings(cam, layoutChanged = true, onFinished = { pixelFormatSwitching = false }) {
            try {
                frameProcessor.resetBitShiftDetection(
                    forceDeclaredLayout = cam is PlayerOneCamera &&
                        cam.currentReadoutMode == ReadoutMode.HDR
                )
                cam.setPixelFormat(format)
                applySavedUsbBandwidth(cam)
                if (cam.currentPixelFormat != format) {
                    _statusMessage.value =
                        app.getString(R.string.pixel_format_switch_failed, format.displayName)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "setPixelFormat failed", e)
            } finally {
                _pixelFormat.value = cam.currentPixelFormat
                _supportedPixelFormats.value = cam.supportedPixelFormats
                syncGainState(cam)
                syncOffsetCapability(cam)
                syncUsbBandwidthCapability(cam)
            }
        }
    }

    fun setReadoutMode(mode: ReadoutMode): Unit = synchronized(recordingLifecycleLock) {
        if (trackedReadoutLocked()) return
        val cam = cameraManager.activeCamera ?: return
        changeCaptureSettings(cam, layoutChanged = true) {
            cam.setReadoutMode(mode)
            _readoutMode.value = cam.currentReadoutMode
            syncGainState(cam)
            _pixelFormat.value = cam.currentPixelFormat
            _supportedPixelFormats.value = cam.supportedPixelFormats
            syncOffsetCapability(cam)
            frameProcessor.resetBitShiftDetection(
                forceDeclaredLayout = cam is PlayerOneCamera && cam.currentReadoutMode == ReadoutMode.HDR
            )
        }
    }

    fun setNativeReadoutMode(id: String) {
        val cam = cameraManager.activeCamera ?: return
        val camera = cam as? CameraNativeReadoutModeCapable ?: return
        changeCaptureSettings(cam, layoutChanged = true) {
            if (camera.setNativeReadoutMode(id)) {
                _nativeReadoutModes.value = camera.supportedNativeReadoutModes
                _nativeReadoutModeId.value = camera.currentNativeReadoutModeId
                _pixelFormat.value = cameraManager.activeCamera?.currentPixelFormat ?: _pixelFormat.value
                _supportedPixelFormats.value = cameraManager.activeCamera?.supportedPixelFormats ?: _supportedPixelFormats.value
                _roi.value = cameraManager.activeCamera?.currentRoi ?: _roi.value
                cameraManager.activeCamera?.let(::updateImagingSize)
                cameraManager.activeCamera?.let(::syncGainState)
                syncOffsetCapability(cameraManager.activeCamera)
            } else {
                error(app.getString(R.string.native_readout_switch_failed))
            }
        }
    }

    fun cameraDefaults(): CameraDefaults? {
        val info = cameraManager.activeCamera?.cameraInfo ?: return null
        return deviceSettings.cameraDefaults(cameraSettingsId(info))
    }

    fun saveCameraDefaults(settings: CameraDefaults, onSaved: (CameraDefaults) -> Unit = {}) =
        saveCameraDefaults(settings, onSaved, onFailure = {})

    fun saveCameraDefaults(settings: CameraDefaults, onSaved: (CameraDefaults) -> Unit = {},
        onFailure: (Throwable) -> Unit) {
        if (primaryCaptureOwner.get() != null) { onFailure(IllegalStateException("Reference capture in progress")); return }
        val camera = cameraManager.activeCamera
        val info = camera?.cameraInfo
        if (camera == null || info == null) { onFailure(IllegalStateException("device_changed")); return }
        val normalized = settings.gain?.let { GainValueNormalizer.normalize(camera.gainCapability, it) }
        val normalizedSettings = settings.copy(gain = normalized)
        reservePrimaryWrite(camera)?.let { reason ->
            _statusMessage.value = reason
            onFailure(IllegalStateException(reason))
            return
        }
        pendingCaptureChanges.incrementAndGet()
        val layoutChanged = settings.pixelFormat?.let { it != camera.currentPixelFormat } == true ||
            settings.readoutMode?.let { it != camera.currentReadoutMode } == true ||
            settings.nativeReadoutModeId?.let { it != (camera as? CameraNativeReadoutModeCapable)?.currentNativeReadoutModeId } == true ||
            (camera is QhyCamera && settings.includeOverscan != camera.includeOverscan)
        invalidateStackSettings(layoutChanged = layoutChanged)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var applied = false
                applyCaptureSettingsAndRestart(camera) {
                    if (cameraManager.activeCamera !== camera) error("device_changed")
                    applyCameraDefaults(camera, normalizedSettings, requireReadout = true)
                    applied = true
                }
                if (!applied || cameraManager.activeCamera !== camera) error("device_changed")
                val persistedSettings = normalizedSettings.copy(gain = normalized?.let { camera.currentGain },
                    offset = normalizedSettings.offset?.let { (camera as? CameraOffsetCapable)?.currentOffset },
                    pixelFormat = normalizedSettings.pixelFormat?.let { camera.currentPixelFormat },
                    readoutMode = normalizedSettings.readoutMode?.let { camera.currentReadoutMode },
                    nativeReadoutModeId = normalizedSettings.nativeReadoutModeId?.let { (camera as? CameraNativeReadoutModeCapable)?.currentNativeReadoutModeId })
                deviceSettings.saveCameraDefaults(cameraSettingsId(info), persistedSettings)
                withContext(Dispatchers.Main.immediate) {
                    if (cameraManager.activeCamera !== camera) { onFailure(IllegalStateException("device_changed")); return@withContext }
                    _gain.value = camera.currentGain
                    _gainCapability.value = camera.gainCapability
                    _pixelFormat.value = camera.currentPixelFormat
                    _supportedPixelFormats.value = camera.supportedPixelFormats
                    _readoutMode.value = camera.currentReadoutMode
                    val native = camera as? CameraNativeReadoutModeCapable
                    _nativeReadoutModes.value = native?.supportedNativeReadoutModes.orEmpty()
                    _nativeReadoutModeId.value = native?.currentNativeReadoutModeId
                    _roi.value = camera.currentRoi
                    updateImagingSize(camera)
                    syncOffsetCapability(camera)
                    onSaved(persistedSettings)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) {
                Log.e(TAG, "Saving camera defaults failed", failure)
                withContext(Dispatchers.Main.immediate) { onFailure(failure) }
            } finally { pendingCaptureChanges.decrementAndGet() }
        }.invokeOnCompletion { finishPrimaryWrite(camera) }
    }

    fun focuserDefaults(): FocuserDefaults {
        val info = eafInfo.value
        val deviceId = info?.name ?: "focuser"
        if (deviceSettings.hasFocuserDefaults(deviceId)) {
            return deviceSettings.focuserDefaults(deviceId)
        }
        return info?.let {
            FocuserDefaults(
                fineStep = it.fineStep,
                coarseStep = it.coarseStep,
                maxStep = it.maxStep.takeIf { value -> value > 0 },
                direction = it.direction,
                backlashSteps = it.backlashSteps,
                backlashDirection = it.backlashDirection
            )
        } ?: FocuserDefaults()
    }

    fun saveFocuserDefaults(settings: FocuserDefaults) = saveFocuserDefaults(settings, onSaved = {}, onFailure = {})

    fun saveFocuserDefaults(settings: FocuserDefaults, onSaved: () -> Unit = {}, onFailure: (Throwable) -> Unit) {
        if (autofocusProgress.value.running) {
            onFailure(IllegalStateException(app.getString(R.string.autofocus_focuser_busy)))
            return
        }
        val deviceId = eafInfo.value?.name
        if (!eafConnected.value || deviceId == null) { onFailure(IllegalStateException("device_changed")); return }
        try {
            applyFocuserDefaults(settings)
            deviceSettings.saveFocuserDefaults(deviceId, settings)
            onSaved()
        } catch (failure: Throwable) { onFailure(failure) }
    }

    fun coverDefaults(): CoverDefaults =
        deviceSettings.coverDefaults(coverDeviceInfo.value ?: "cover")

    fun saveCoverDefaults(settings: CoverDefaults) = saveCoverDefaults(settings, onSaved = {}, onFailure = {})

    fun saveCoverDefaults(settings: CoverDefaults, onSaved: () -> Unit = {}, onFailure: (Throwable) -> Unit) {
        val deviceId = coverDeviceInfo.value
        if (!coverConnected.value || deviceId == null) { onFailure(IllegalStateException("device_changed")); return }
        try {
            settings.brightness?.let(::setCalibratorBrightness)
            deviceSettings.saveCoverDefaults(deviceId, settings)
            onSaved()
        } catch (failure: Throwable) { onFailure(failure) }
    }

    private suspend fun applyCameraDefaults(camera: Camera, requestedSettings: CameraDefaults? = null,
                                           requireReadout: Boolean = false) {
        cameraDefaultsMutex.withLock {
            val info = camera.cameraInfo ?: return@withLock
            val settings = requestedSettings ?: deviceSettings.cameraDefaults(cameraSettingsId(info))
            settings.readoutMode
                ?.takeIf { it in camera.supportedReadoutModes }
                ?.let(camera::setReadoutMode)
            if (camera is QhyCamera) {
                val mode = settings.nativeReadoutModeId
                    ?.takeIf { requireReadout || camera.supportedNativeReadoutModes.any { mode -> mode.id == it } }
                val format = settings.pixelFormat?.takeIf { requireReadout || it in camera.supportedPixelFormats }
                val changingOverscan = settings.includeOverscan != camera.includeOverscan
                if (mode != null || format != null || changingOverscan) {
                    val applied = camera.setReadoutAndPixelFormat(mode, format, settings.includeOverscan)
                    if (requireReadout) check(applied) {
                        app.getString(if (changingOverscan) R.string.camera_overscan_apply_failed else R.string.native_readout_switch_failed)
                    }
                }
            } else {
                settings.nativeReadoutModeId?.let { id ->
                    (camera as? CameraNativeReadoutModeCapable)?.setNativeReadoutMode(id)
                }
                settings.pixelFormat
                    ?.takeIf { it in camera.supportedPixelFormats }
                    ?.let(camera::setPixelFormat)
            }
            settings.gain?.let { gain ->
                camera.setGain(GainValueNormalizer.normalize(camera.gainCapability, gain))
            }
            settings.offset?.let { offset ->
                (camera as? CameraOffsetCapable)?.takeIf { it.offsetSupported }?.let { offsetCapable ->
                    offsetCapable.setOffset(offset.coerceIn(offsetCapable.offsetRange.min, offsetCapable.offsetRange.max))
                }
            }
        }
    }

    private fun syncGainState(camera: Camera?) {
        if (camera == null) {
            _gainCapability.value = null
            return
        }
        _gain.value = camera.currentGain
        _gainCapability.value = camera.gainCapability
    }

    private fun syncOffsetCapability(camera: Camera?) {
        val offsetCapable = (camera as? CameraOffsetCapable)?.takeIf { it.offsetSupported }
        _offset.value = offsetCapable?.currentOffset
        _offsetRange.value = offsetCapable?.offsetRange
        _offsetLabel.value = offsetCapable?.offsetLabel ?: "Offset"
        _offsetStep.value = offsetCapable?.offsetStep ?: 1f
    }

    private fun syncUsbBandwidthCapability(camera: Camera?) {
        val capable = camera as? CameraUsbBandwidthCapable
        _usbBandwidthRange.value = capable?.usbBandwidthRange
        _usbBandwidth.value = capable?.currentUsbBandwidth
    }

    private fun applySavedUsbBandwidth(camera: Camera) {
        val capable = camera as? CameraUsbBandwidthCapable ?: return
        val range = capable.usbBandwidthRange ?: return
        val info = camera.cameraInfo ?: return
        val saved = deviceSettings.cameraUsbBandwidth(
            cameraSettingsId(info),
            camera.currentPixelFormat
        ) ?: return
        capable.setUsbBandwidth(saved.coerceIn(range.first, range.last))
    }

    private fun applyFocuserDefaults(settings: FocuserDefaults) {
        FileLogger.i("Focuser", "Applying settings model=${eafInfo.value?.name} deviceId=${activeFocuserDeviceId.value} $settings")
        eafSetFineStep(settings.fineStep)
        eafSetCoarseStep(settings.coarseStep)
        settings.maxStep?.let(::eafSetMaxStep)
        eafSetDirection(settings.direction)
        eafSetBacklash(settings.backlashSteps, settings.backlashDirection)
    }

    private fun cameraSettingsId(info: CameraInfo): String =
        listOf(info.name, info.serialNumber.ifBlank { "unknown" }).joinToString("_")

    private fun trackedReadoutLocked(): Boolean {
        if (recordingAdmission?.window == null || !(_isRecording.value || _recordingFinalizing.value)) return false
        _statusMessage.value = app.getString(R.string.planet_record_finish_before_layout)
        return true
    }

    fun setRoi(roi: Roi): Unit = synchronized(recordingLifecycleLock) {
        if (trackedReadoutLocked()) return
        val cam = cameraManager.activeCamera ?: return
        if (roi == cam.currentRoi || !roiApplyInFlight.compareAndSet(false, true)) return
        _roiApplying.value = true
        changeCaptureSettings(cam, layoutChanged = true, onFinished = {
            roiApplyInFlight.set(false)
            _roiApplying.value = false
            if (cameraManager.activeCamera === cam) _roi.value = cam.currentRoi
            _roiSyncRevision.value += 1
        }, onFailure = {
            _statusMessage.value = app.getString(R.string.roi_apply_failed)
        }) {
            cam.setRoi(roi)
        }
    }

    fun resetRoi(): Unit = synchronized(recordingLifecycleLock) {
        if (trackedReadoutLocked()) return
        val cam = cameraManager.activeCamera ?: return
        if (!roiApplyInFlight.compareAndSet(false, true)) return
        _roiApplying.value = true
        changeCaptureSettings(cam, layoutChanged = true, onFinished = {
            roiApplyInFlight.set(false)
            _roiApplying.value = false
            if (cameraManager.activeCamera === cam) _roi.value = cam.currentRoi
            _roiSyncRevision.value += 1
        }) {
            cam.resetRoi()
        }
    }

    @Volatile private var binningSwitching = false

    fun setBinning(bin: Int): Unit = synchronized(recordingLifecycleLock) {
        if (trackedReadoutLocked()) return
        val cam = cameraManager.activeCamera ?: return
        if (binningSwitching) return
        val requested = bin.coerceAtLeast(1)
        if (!binningNeedsApply(cam, requested)) return
        binningSwitching = true
        changeCaptureSettings(cam, layoutChanged = true, onFinished = { binningSwitching = false }) {
            try {
                applyBinning(cam, requested)
            } catch (e: Throwable) {
                Log.e(TAG, "setBinning($requested) failed", e)
            }
        }
    }

    private fun applyBinning(cam: Camera, requested: Int) {
        val preserveColour = cam.currentPixelFormat.isBayer
        val plan = AppBinning.apply(requested, cam as? CameraBinningCapable) { bin ->
            !preserveColour || (cam.currentPixelFormat.isBayer &&
                (bin % 2 == 1 || cam.sciencePixelTraits?.bayerPatternAtOutput == true))
        }
        publishBinPlan(cam, plan)
    }

    private fun requiresColourBinFallback(cam: Camera): Boolean {
        val bin = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1
        return cam.currentPixelFormat.isBayer && bin % 2 == 0 &&
            cam.sciencePixelTraits?.bayerPatternAtOutput != true
    }

    private fun binningNeedsApply(cam: Camera, requested: Int): Boolean =
        requested != _binning.value || (cam as? CameraBinningCapable)?.binningStateVerified == false ||
            requiresColourBinFallback(cam)

    private fun syncBinningState(cam: Camera, appBin: Int) {
        val capable = cam as? CameraBinningCapable
        val hw = capable?.currentHardwareBin ?: 1
        val app = appBin.coerceAtLeast(1)
        val software = if (hw > 0 && app % hw == 0) app / hw else app
        publishBinPlan(cam, AppBinPlan(appBin = app, hardwareBin = hw, softwareBin = software.coerceAtLeast(1)))
    }

    private fun publishBinPlan(cam: Camera, plan: AppBinPlan) {
        FileLogger.i(TAG, "Binning applied app=${plan.appBin} hardware=${plan.hardwareBin} " +
            "software=${plan.softwareBin} output=${cam.currentRoi.width}x${cam.currentRoi.height}")
        softwareBinning.factor = plan.softwareBin
        _binning.value = plan.appBin
        publishBinImplementation(cam)
        _binningUsesSoftware.value = plan.usesSoftware
        _roi.value = cam.currentRoi
        updateImagingSize(cam)
    }

    private fun publishBinImplementation(cam: Camera) {
        val native = cam as? CameraBinningCapable
        val hasNativeBin = (native?.currentHardwareBin ?: 1) > 1
        val sensorHardware = native?.sensorHardwareBinningActive == true
        _binningUsesHardware.value = hasNativeBin && sensorHardware
        _binningUsesSdk.value = hasNativeBin && !sensorHardware
    }

    private fun updateImagingSize(cam: Camera) {
        _supportsCameraOverscan.value = (cam as? QhyCamera)?.supportsOverscan == true
        val info = cam.cameraInfo
        val hw = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1
        val fullW = info?.sensorWidth ?: cam.currentRoi.width
        val fullH = info?.sensorHeight ?: cam.currentRoi.height
        _imagingWidth.value = (fullW / hw).coerceAtLeast(1)
        _imagingHeight.value = (fullH / hw).coerceAtLeast(1)
    }

    private fun resetBinningState() {
        softwareBinning.factor = 1
        _binning.value = 1
        _binningUsesHardware.value = false
        _binningUsesSdk.value = false
        _binningUsesSoftware.value = false
        _imagingWidth.value = 1920
        _imagingHeight.value = 1200
    }

    fun setAutoStretch(enabled: Boolean) {
        frameProcessor.autoStretchEnabled = enabled
        _autoStretch.value = enabled
    }

    fun cameraPreviewSettings(): CameraPreviewSettings = frameProcessor.previewSettings()

    fun setLp750PreviewEnabled(enabled: Boolean) {
        frameProcessor.lp750Enabled = enabled
        _lp750PreviewEnabled.value = enabled
    }

    private val _awbMode = MutableStateFlow(FrameProcessor.AwbMode.OFF)
    val awbMode: StateFlow<FrameProcessor.AwbMode> = _awbMode.asStateFlow()

    fun setAwbMode(mode: FrameProcessor.AwbMode) {
        when (mode) {
            FrameProcessor.AwbMode.OFF -> {
                frameProcessor.resetWb()
                _awbMode.value = FrameProcessor.AwbMode.OFF
            }
            FrameProcessor.AwbMode.ONCE -> {
                frameProcessor.triggerAwbOnce()
                _awbMode.value = FrameProcessor.AwbMode.ONCE
            }
            FrameProcessor.AwbMode.CONTINUOUS -> {
                frameProcessor.setAwbContinuous(true)
                _awbMode.value = FrameProcessor.AwbMode.CONTINUOUS
            }
        }
    }

    fun togglePreviewPause() {
        val cam = cameraManager.activeCamera ?: return
        val newPaused = !_previewPaused.value
        if (autofocusProgress.value.running || pausedQhyForCentering.get() === cam ||
            primaryCaptureOwner.get() != null && (!newPaused || cam is QhyCamera && cam.supportsSingleExposure)) {
            _statusMessage.value = app.getString(R.string.polar_capture_busy)
            return
        }
        synchronizePreviewCapture(cam, newPaused)
    }
    fun toggleFlipH() { _flipH.value = !_flipH.value }
    fun toggleFlipV() { _flipV.value = !_flipV.value }
    fun setRotation(deg: Int) { _rotation.value = deg % 360 }

    fun toggleFocusAssist() {
        if (_focusAssistEnabled.value) closeFocusAssist() else {
            frameProcessor.focusAssistEnabled = true
            _focusAssistEnabled.value = true
        }
    }

    internal fun closeFocusAssist() {
        _focusAssistEnabled.value = false
        frameProcessor.focusAssistEnabled = false
        reselectFocusTarget()
    }

    internal fun applyFocusTarget(width: Int, height: Int, region: Roi, target: FocusTarget) {
        if (!_focusAssistEnabled.value) return
        val frame = capturePreviewFrame.value ?: return
        if (frame.sourceWidth == width && frame.sourceHeight == height)
            previewPipeline.focusAssist.apply(width, height, region, target)
    }

    internal fun reselectFocusTarget() = previewPipeline.focusAssist.clear()
    internal fun resetFocusScale() = previewPipeline.focusAssist.resetHistory()

    fun setFilterWheelPosition(pos: Int) {
        if (!filterWheelMoving.value && pos == filterWheelPosition.value) return
        invalidateStackSettings()
        fwController.setPosition(pos)
    }

    fun resetFilterWheel() {
        invalidateStackSettings()
        fwController.resetWheel()
    }

    fun setFilterWheelSlotName(index: Int, name: String) {
        fwController.setSlotName(index, name)
        // The filter label is part of the immutable capture context, even if the wheel
        // did not physically move. Refresh that context after an active-slot rename.
        if (index == filterWheelPosition.value) cameraManager.activeCamera?.let { changeCaptureSettings(it) {} }
    }

    fun setFilterWheelBidirectional(enabled: Boolean) {
        fwController.setBidirectional(enabled)
    }

    fun setFilterWheelSlotCount(count: Int) {
        fwController.setSlotCount(count)
    }

    fun eafMoveTo(position: Int) { if (!autofocusProgress.value.running) eafCtrl.moveTo(position) }
    fun eafMoveRelative(steps: Int) { if (!autofocusProgress.value.running) eafCtrl.moveRelative(steps) }
    fun eafHalt() {
        if (autofocusProgress.value.running) stopStandaloneAutofocus() else eafCtrl.halt()
    }
    fun eafSetZero() { if (!autofocusProgress.value.running) eafCtrl.setZero() }
    fun eafSetDirection(dir: Int) { eafCtrl.setDirection(dir) }
    fun eafSetFineStep(step: Int) { eafCtrl.setFineStep(step) }
    fun eafSetCoarseStep(step: Int) { eafCtrl.setCoarseStep(step) }
    fun eafSetMaxStep(maxStep: Int) { eafCtrl.setMaxStep(maxStep) }
    fun eafSetBacklash(steps: Int, direction: Int) { eafCtrl.setBacklash(steps, direction) }

    fun scanAccessories() {
        accessoryManager.scan()
    }

    fun connectAccessory(device: AccessoryDeviceEntry) {
        accessoryManager.connect(device)
    }

    fun connectSerialAuto(device: AccessoryDeviceEntry) = accessoryManager.connectSerialAuto(device)
    fun connectEfucoser(device: AccessoryDeviceEntry) = accessoryManager.connectEfucoser(device)
    fun connectCover(device: AccessoryDeviceEntry) = accessoryManager.connectCover(device)
    fun connectRotator(device: AccessoryDeviceEntry) = accessoryManager.connectRotator(device)
    fun connectPowerBox(device: AccessoryDeviceEntry) = accessoryManager.connectPowerBox(device)

    fun disconnectFilterWheel() {
        accessoryManager.disconnectFilterWheel()
    }

    fun disconnectEaf() {
        if (autofocusProgress.value.running) return
        accessoryManager.disconnectFocuser()
    }

    fun disconnectCover() = accessoryManager.disconnectCover()
    fun disconnectRotator() = accessoryManager.disconnectRotator()
    fun disconnectPowerBox() = accessoryManager.disconnectPowerBox()
    fun setPowerBoxDcOutput(index: Int, enabled: Boolean) =
        accessoryManager.powerBoxController.setDcOutput(index, enabled)
    fun setPowerBoxUsbOutput(index: Int, enabled: Boolean) =
        accessoryManager.powerBoxController.setUsbOutput(index, enabled)
    fun setPowerBoxUsbMaster(enabled: Boolean) =
        accessoryManager.powerBoxController.setUsbMasterEnabled(enabled)
    fun setPowerBoxDewEnabled(index: Int, enabled: Boolean) =
        accessoryManager.powerBoxController.setDewEnabled(index, enabled)
    fun setPowerBoxDewMode(index: Int, mode: DewHeaterMode) =
        accessoryManager.powerBoxController.setDewMode(index, mode)
    fun setPowerBoxDewPower(index: Int, value: Int) =
        accessoryManager.powerBoxController.setDewPower(index, value)
    fun setPowerBoxInterfaceNames(names: Map<String, String>) {
        val identity = powerBoxCapabilities.value?.identity ?: return
        val normalized = PowerInterfaceNames.normalize(names)
        _powerBoxInterfaceNames.value = normalized
        viewModelScope.launch(Dispatchers.IO) {
            deviceSettings.savePowerInterfaceNames(identity, normalized)
        }
    }
    fun openCover() = accessoryManager.coverController.openCover()
    fun closeCover() = accessoryManager.coverController.closeCover()
    fun haltCover() = accessoryManager.coverController.halt()
    fun setCalibratorBrightness(value: Int) =
        accessoryManager.coverController.setBrightness(value)
    fun calibratorOff() = accessoryManager.coverController.calibratorOff()
    fun moveRotatorTo(angle: Double) {
        if (!angle.isFinite()) return
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.moveTo(angle)
    }
    fun moveRotatorRelative(delta: Double) {
        if (!delta.isFinite() || delta == 0.0) return
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.moveRelative(delta)
    }
    fun haltRotator() = accessoryManager.rotatorController.halt()
    fun homeRotator() {
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.home()
    }
    fun zeroRotator() {
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.setZero()
    }
    fun setRotatorReversed(reversed: Boolean) {
        if (reversed == rotatorReversed.value) return
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.setReversed(reversed)
    }
    fun setRotatorHold(enabled: Boolean) = accessoryManager.rotatorController.setHold(enabled)
    fun setRotatorStepsPerDegree(value: Int) {
        if (value == rotatorStepsPerDegree.value) return
        rotatorPointingGuard.beforeCommand(rotatorConnected.value)
        accessoryManager.rotatorController.setStepsPerDegree(value)
    }

    private fun currentFilterName(): String? {
        if (!fwController.isConnected.value) return null
        val pos = fwController.currentPosition.value
        if (pos < 0) return null
        return fwController.slotNames.value.getOrNull(pos)
    }

    private fun bindCoolingFlows(cam: Camera) {
        unbindCoolingFlows()
        val cooler = cam as? CoolingCapable ?: run {
            _coolingInfo.value = null
            return
        }
        coolingJobs += viewModelScope.launch { cooler.coolingInfo.collect { _coolingInfo.value = it } }
        coolingJobs += viewModelScope.launch { cooler.coolerOn.collect { _coolerOn.value = it } }
        coolingJobs += viewModelScope.launch { cooler.targetTempTenths.collect { _targetTempTenths.value = it } }
        coolingJobs += viewModelScope.launch { cooler.sensorTempTenths.collect { _sensorTempTenths.value = it } }
        coolingJobs += viewModelScope.launch { cooler.tecVoltageTenths.collect { _tecVoltageTenths.value = it } }
        coolingJobs += viewModelScope.launch { cooler.coolingPowerPct.collect { _coolingPowerPct.value = it } }
        coolingJobs += viewModelScope.launch { cooler.tempHistory.collect { _tempHistory.value = it } }
        coolingJobs += viewModelScope.launch { cooler.rampStatus.collect { _rampStatus.value = it } }
    }

    private fun unbindCoolingFlows() {
        coolingJobs.forEach { it.cancel() }
        coolingJobs.clear()
        _coolingInfo.value = null
        _tempHistory.value = emptyList()
        _rampStatus.value = ""
    }

    private fun bindEnvironmentFlows(cam: Camera) {
        unbindEnvironmentFlows()
        val env = cam as? CameraEnvironmentControlCapable ?: return
        _heaterSupported.value = env.heaterSupported
        _heaterMaxLevel.value = env.heaterMaxLevel
        _fanSupported.value = env.fanSupported
        _fanMaxLevel.value = env.fanMaxLevel
        environmentJobs += viewModelScope.launch { env.heaterLevel.collect { _heaterLevel.value = it } }
        environmentJobs += viewModelScope.launch { env.fanLevel.collect { _fanLevel.value = it } }
    }

    private fun unbindEnvironmentFlows() {
        environmentJobs.forEach { it.cancel() }
        environmentJobs.clear()
        _heaterSupported.value = false
        _heaterMaxLevel.value = 0
        _heaterLevel.value = 0
        _fanSupported.value = false
        _fanMaxLevel.value = 0
        _fanLevel.value = 0
    }

    fun setHeaterLevel(level: Int) {
        (cameraManager.activeCamera as? CameraEnvironmentControlCapable)?.setHeaterLevel(level)
    }

    fun setFanLevel(level: Int) {
        (cameraManager.activeCamera as? CameraEnvironmentControlCapable)?.setFanLevel(level)
    }

    fun setCoolerOn(on: Boolean) = applyCoolingControl { setCoolerOn(on) }

    fun setTargetTemperature(tenthsDegC: Int) = applyCoolingControl { setTargetTemperature(tenthsDegC) }

    fun startCoolDown(targetTenths: Int, durationMinutes: Int) = applyCoolingControl { startCoolDown(targetTenths, durationMinutes) }

    fun startWarmUp(durationMinutes: Int) = applyCoolingControl { startWarmUp(durationMinutes) }

    fun stopRamp() = applyCoolingControl { stopRamp() }

    private fun applyCoolingControl(control: CoolingCapable.() -> Unit) {
        val camera = cameraManager.activeCamera as? CoolingCapable ?: return
        if (camera !is QhyCamera) {
            camera.control()
            return
        }
        // The QHY parameter lock can be held until a single exposure finishes.
        viewModelScope.launch {
            captureSettingsMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (cameraManager.activeCamera === camera) camera.control()
                }
            }
        }
    }

    fun setAutoExposureMode(mode: AutoExposureMode) {
        val previous = autoExposureController.mode
        if (previous != mode) invalidateStackSettings()
        autoExposureController.mode = mode
        if (mode != AutoExposureMode.OFF) autoExposureController.reset()
        _autoExposureMode.value = mode
        if (mode == AutoExposureMode.OFF && previous != mode) {
            cameraManager.activeCamera?.let { cam -> changeCaptureSettings(cam) {} }
        }
    }

    private fun winJuposTimestamp(): String {
        val now = LocalDateTime.now()
        val tenthMinute = now.second / 6
        return now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")) + "_$tenthMinute"
    }

    private var simulatedRecordingJob: Job? = null
    private val simulatedRecordingEpoch = java.util.concurrent.atomic.AtomicLong()

    private fun isSimulationCamera(camera: Camera?): Boolean =
        camera is SimulatedCamera || camera is com.indigo.mobileobservatory.simulation.VirtualCamera

    private fun startSimulatedRecording(camera: Camera, crop: Roi?, framesEmitted: () -> Long) {
        if (!camera.isCapturing.value) { _statusMessage.value = app.getString(R.string.sim_camera_resume); return }
        val run = simulatedRecordingEpoch.incrementAndGet()
        val started = android.os.SystemClock.elapsedRealtime()
        val first = framesEmitted()
        val admission = crop?.let { roi ->
            val source = stackFrameGeometry ?: run {
                _statusMessage.value = app.getString(R.string.planet_record_wait_lock)
                return
            }
            RecordingAdmission(PlanetRecordingWindow(source.first, source.second, roi, planetOutputBin()), started)
        }
        recordingAdmission = admission
        _recordingFrameCount.value = 0; _recordingDurationMs.value = 0; _recordingBytes.value = 0
        _isRecording.value = true
        _statusMessage.value = app.getString(R.string.sim_camera_recording)
        simulatedRecordingJob = viewModelScope.launch {
            try {
                while (isActive && _isRecording.value && camera.isCapturing.value &&
                    cameraManager.activeCamera === camera && simulatedRecordingEpoch.get() == run) {
                    delay(100)
                    if (admission == null) {
                        _recordingDurationMs.value = android.os.SystemClock.elapsedRealtime() - started
                        _recordingFrameCount.value = (framesEmitted() - first).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    }
                    val limit = _recordLimit.value
                    if (limit.type == RecordLimitType.TIME && _recordingDurationMs.value >= limit.value * 1000L ||
                        limit.type == RecordLimitType.FRAMES && _recordingFrameCount.value >= limit.value) break
                }
            } finally {
                if (simulatedRecordingEpoch.get() == run) {
                    synchronized(recordingEnqueueLock) {
                        _isRecording.value = false
                        recordingAdmission = null
                    }
                    planetTracking.recordingStopped()
                    simulatedRecordingJob = null
                    _statusMessage.value = app.getString(R.string.sim_camera_recording_done)
                }
            }
        }
    }

    fun startRecording() = startRecording(solarCadence = null)

    private fun startRecording(solarCadence: SolarFrameCadence?): Unit = synchronized(recordingLifecycleLock) {
        if (solarCadence == null && solarCaptureOwned) {
            _statusMessage.value = app.getString(R.string.solar_trial_task_busy)
            return@synchronized
        }
        val fmt = if (solarCadence == null) _recordFormat.value else RecordFormat.SER
        val source = cameraManager.activeCamera
        if (solarCadence != null && (source is SimulatedCamera ||
                source is com.indigo.mobileobservatory.simulation.VirtualCamera)
        ) return@synchronized
        FileLogger.i(TAG, "Recording requested format=$fmt camera=${source?.cameraInfo?.name} " +
            "roi=${source?.currentRoi} pixels=${source?.currentPixelFormat} capturing=${source?.isCapturing?.value} " +
            "cfaBusy=${_cameraCfaApplying.value} referenceBusy=${primaryCaptureOwner.get() != null} " +
            "recording=${_isRecording.value} writerBusy=${recordingWriteSession != null} license=${License.canRecord}")
        if (_cameraCfaApplying.value || _gainWriteInProgress.value || binningSwitching || pendingCaptureChanges.get() != 0) {
            _statusMessage.value = app.getString(R.string.camera_cfa_busy_settings)
            return@synchronized
        }
        if (primaryCaptureOwner.get() != null || source is QhyCamera && precisionGotoProgress.value.isActive) {
            _statusMessage.value = app.getString(R.string.polar_capture_busy)
            return
        }
        // A timed-out old worker still owns its file and queue until final cleanup returns.
        if (_isRecording.value) return
        if (recordingWriteSession != null || currentRecordingFile != null || hasOpenRecorder()) {
            _statusMessage.value = app.getString(R.string.recording_finishing)
            return
        }
        if (source == null || !source.isOpen.value) return
        if (_previewPaused.value || !source.isCapturing.value) {
            FileLogger.w(TAG, "Recording rejected: previewPaused=${_previewPaused.value} capturing=${source.isCapturing.value}")
            _statusMessage.value = app.getString(R.string.record_resume_capture)
            return
        }
        val tracking = if (solarCadence == null) planetTracking.recordingFrame(planetOutputBin()) else null
        if (tracking?.pause == true) {
            _statusMessage.value = app.getString(R.string.planet_record_wait_lock)
            return
        }
        when (source) {
            is SimulatedCamera -> { startSimulatedRecording(source, tracking?.crop) { source.framesEmitted }; return }
            is com.indigo.mobileobservatory.simulation.VirtualCamera -> {
                startSimulatedRecording(source, tracking?.crop) { source.framesEmitted }; return
            }
        }
        if (!License.canRecord) {
            _statusMessage.value = app.getString(R.string.trial_recording_disabled)
            return
        }
        try {
            val cam = cameraManager.activeCamera ?: return
            if (fmt == RecordFormat.FITS && cam is QhyCamera && cam.isContinuous16Capture) {
                _statusMessage.value = app.getString(R.string.polar_exposure_capture_busy)
                return
            }
            if (fmt != RecordFormat.MP4 &&
                (!cam.recordsLiveViewAsScience || cam.currentPixelFormat == PixelFormat.RGB24)) {
                _statusMessage.value = app.getString(R.string.dslr_live_view_not_science)
                return
            }
            val roi = cam.currentRoi
            val ts = winJuposTimestamp()
            val selection = if (solarCadence != null) CaptureSelection("Sun") else _captureSelection.value
            val target = selection.fileLabel
            val info = cam.cameraInfo
            val cameraShort = (info?.sensorName ?: info?.name)?.replace(" ", "")?.take(20) ?: "Camera"
            val filterName = currentFilterName()
            val filterPart = if (filterName != null) "-$filterName" else ""

            val rawFormat = CameraCfaLayout.effectiveFormat(cam.currentPixelFormat, _cameraCfa.value)
            val rawRecording = fmt == RecordFormat.SER || fmt == RecordFormat.PSER
            val captureKey = if (rawRecording) currentStackKey()?.rawCaptureKey() else null
            val geometry = stackFrameGeometry
            val rawTraits = if (rawRecording) (cameraCfaTraits(cam, _cameraCfa.value)
                ?: error(app.getString(R.string.stack_reason_layout))).copy(
                    roiX = roi.x, roiY = roi.y,
                    binning = (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1) else null
            if (rawRecording) check(geometry != null && geometry.third == rawFormat) { app.getString(R.string.stack_reason_wait) }
            val displayTraits = activePreviewTraits?.copy(bayerPatternAtOutput = true)
            val displayFormat = CameraCfaLayout.displayFormat(rawFormat, activePreviewTraits)
            val pixFmt = if (rawTraits != null) RawRecordingNormalizer.canonicalFormat(rawFormat, rawTraits)
                else if (displayTraits != null && displayTraits.alignment != com.indigo.mobileobservatory.stacking.SampleAlignment.AUTO)
                    RawRecordingNormalizer.canonicalFormat(displayFormat, displayTraits) else displayFormat
            recordingDisplayTraits = displayTraits
            val rawWidth = geometry?.first ?: roi.width
            val rawHeight = geometry?.second ?: roi.height
            val window = tracking?.crop?.let { crop ->
                PlanetRecordingWindow(rawWidth, rawHeight, crop, if (rawRecording) 1 else softwareBinning.factor)
            }
            rawRecordingLayout = if (rawTraits != null) RawRecordingLayout(
                window?.width ?: rawWidth, window?.height ?: rawHeight, rawFormat, rawTraits) else null
            val useSERForPser8bit = fmt == RecordFormat.PSER && pixFmt.nativeBits <= 8
            val effectiveExt = when {
                useSERForPser8bit -> "ser"
                fmt == RecordFormat.MP4 -> "mp4"
                fmt == RecordFormat.PSER -> "pser"
                fmt == RecordFormat.FITS -> "fits"
                else -> "ser"
            }
            val recordingsDir = checkNotNull(getRecordingsDir()) {
                app.getString(R.string.record_storage_unavailable)
            }
            val dir = File(recordingsDir, effectiveExt.uppercase())
            dir.mkdirs()
            check(dir.isDirectory) { app.getString(R.string.record_storage_unavailable) }
            val sessionName = "$ts-$target$filterPart-$cameraShort"
                .replace('/', '_')
                .replace('\\', '_')
            var file = if (fmt == RecordFormat.FITS) {
                File(dir, sessionName)
            } else {
                File(dir, "$sessionName.$effectiveExt")
            }
            // Short calibration recordings can finish within the same six-second name slot.
            // Never overwrite an earlier sequence or leave its provenance attached to new data.
            var suffix = 1
            while (file.exists()) {
                file = File(dir, if (fmt == RecordFormat.FITS) "$sessionName-${suffix++}" else "$sessionName-${suffix++}.$effectiveExt")
            }

            currentRecordingFile = file
            recordingCaptureKey = captureKey
            recordingCaptureChanged = rawRecording && (captureKey == null || autoExposureController.mode != AutoExposureMode.OFF)
            recordingCaptureTemperature = if (rawRecording) calibrationTemperature() else null
            recordingSaveToGallery = false
            // Persist invalid before opening: partial headers and startup failures must not
            // be mistaken for a legacy recording with merely unknown capture settings.
            if (rawRecording) CalibrationRecordingContext.invalidate(file, "recording_in_progress")
            when {
                fmt == RecordFormat.SER || useSERForPser8bit -> {
                    val ser = SERWriter(file)
                    serWriter = ser
                    ser.open(window?.width ?: rawWidth, window?.height ?: rawHeight, pixFmt, cam.cameraInfo?.name, filterName)
                }
                fmt == RecordFormat.PSER -> {
                    val pser = PSERWriter(file)
                    pserWriter = pser
                    pser.open(window?.width ?: rawWidth, window?.height ?: rawHeight, pixFmt, cam.cameraInfo?.name, filterName)
                }
                fmt == RecordFormat.MP4 -> {
                    val mp4 = Mp4Writer(file)
                    mp4.sampleTraits = displayTraits
                    mp4.wbRedGain = frameProcessor.wbRedGain
                    mp4.wbGreenGain = frameProcessor.wbGreenGain
                    mp4.wbBlueGain = frameProcessor.wbBlueGain
                    val recordFps = _fps.value.toInt().coerceIn(1, 60)
                    mp4Writer = mp4
                    mp4.open(window?.width ?: (rawWidth / softwareBinning.factor),
                        window?.height ?: (rawHeight / softwareBinning.factor), recordFps)
                }
                fmt == RecordFormat.FITS -> {
                    val fits = FitsSequenceWriter(file, imageType = selection.imageType)
                    applyFitsRecordingMeta(fits)
                    fits.configuredFormat = pixFmt
                    fitsSequenceWriter = fits
                    fits.open()
                }
            }

            _recordingFrameCount.value = 0
            _recordingBytes.value = 0
            _recordingDurationMs.value = 0
            recordDroppedFrames.set(0)
            synchronized(recordingEnqueueLock) {
                recordingAdmission = RecordingAdmission(window, android.os.SystemClock.elapsedRealtime())
                solarRecordingCadence = solarCadence
                _isRecording.value = true
            }
            val bitsInfo = if (fmt == RecordFormat.PSER && !useSERForPser8bit) " ${pixFmt.nativeBits}bit" else ""
            _statusMessage.value = if (useSERForPser8bit) {
                "REC [SER]: ${file.name} (8bit→SER)"
            } else {
                "REC [$effectiveExt$bitsInfo]: ${file.name}"
            }
            FileLogger.i(TAG, "Recording started ($effectiveExt ${pixFmt.name}): ${file.name}")
            startRecordWriteThread(solarCadence)
        } catch (e: Throwable) {
            FileLogger.e(TAG, "startRecording failed format=${_recordFormat.value}", e)
            recordingWriteSession?.fail("recording_start_failed", e)
            closeRecordingResources(saveToGallery = false)
            val detail = e.message.orEmpty()
            _statusMessage.value = if (fmt == RecordFormat.MP4) {
                app.getString(R.string.record_mp4_encoder_failed, detail)
            } else {
                app.getString(R.string.record_error_detail, detail)
            }
        }
    }

    internal fun solarCaptureKey(): StackSessionKey = solarCaptureKey(allowContinuousPreview = false)

    private fun solarCaptureKey(allowContinuousPreview: Boolean): StackSessionKey {
        val cam = checkNotNull(cameraManager.activeCamera) { "Connect the science camera." }
        check(cam !is SimulatedCamera && cam !is com.indigo.mobileobservatory.simulation.VirtualCamera &&
            cam.isOpen.value && cam.isCapturing.value && !_previewPaused.value
        ) { "Resume the live science camera preview." }
        val key = checkNotNull((currentStackKey() ?: if (allowContinuousPreview && cam is QhyCamera && cam.isContinuous16Capture &&
            pendingCaptureChanges.get() == 0 && !filterWheelMoving.value && autoExposureController.mode == AutoExposureMode.OFF) {
            captureSettingsSnapshot(cam)
        } else null)?.rawCaptureKey()) {
            if (cam is QhyCamera && cam.isContinuous16Capture) "Apply a spectral ROI before starting the solar scan."
            else "Wait for the current camera settings and disable auto exposure."
        }
        check(key.format.isMono && key.width >= 32 && key.height >= 8) { "Select a monochrome spectral ROI." }
        return key
    }

    internal suspend fun recommendSolarRoi(): Roi = withContext(Dispatchers.IO) {
        val camera = checkNotNull(cameraManager.activeCamera)
        val continuous = camera is QhyCamera && camera.isContinuous16Capture
        val key = solarCaptureKey(allowContinuousPreview = continuous)
        val generation = camera.scienceCaptureGeneration
        check(!_isRecording.value && !_recordingFinalizing.value && !_roiApplying.value)
        val snapshot = if (continuous && camera is QhyCamera) withQhyPreviewOwnership(camera) {
            check(solarCaptureKey(allowContinuousPreview = true) == key)
            withQhyCaptureStopped(camera) {
                com.indigo.mobileobservatory.camera.captureSingleExposureFrame(camera, timeoutMs = 10_000,
                    checkCamera = { check(cameraManager.activeCamera === camera && camera.isOpen.value) },
                    snapshot = { CameraCfaLayout.ownedSnapshot(CameraCfaLayout.interpret(it, _cameraCfa.value),
                        cameraCfaTraits(camera, _cameraCfa.value)) })
            }
        } else awaitFrameSnapshotWithTraits(5_000, "solar_roi")
        checkNotNull(snapshot) { app.getString(R.string.capture_snapshot_pending) }
        val frame = snapshot.frame
        check((continuous || frame.captureGeneration == generation) && frame.pixelFormat.isMono &&
            frame.width == key.width && frame.height == key.height &&
            snapshot.traits?.alignment == com.indigo.mobileobservatory.stacking.SampleAlignment.RIGHT)
        val file = File.createTempFile("solar-roi-", ".ser", app.cacheDir)
        try {
            val spectrum = com.indigo.mobileobservatory.solar.SolarScanNative.spectralRoiInput(frame)
            val writer = SERWriter(file)
            try {
                writer.open(spectrum.width, spectrum.height, spectrum.pixelFormat)
                writer.writeFrame(spectrum)
            } finally {
                writer.close()
            }
            val job = currentCoroutineContext()[Job]
            val analysis = com.indigo.mobileobservatory.solar.SolarScanNative.analyze(
                file, object : com.indigo.mobileobservatory.solar.SolarNativeObserver {
                    override fun isCancelled() = job?.isActive == false
                    override fun onProgress(value: Float) = Unit
                }
            )
            currentCoroutineContext().ensureActive()
            check(cameraManager.activeCamera === camera && (continuous || camera.scienceCaptureGeneration == generation) &&
                solarCaptureKey(allowContinuousPreview = continuous) == key && !_isRecording.value && !_recordingFinalizing.value && !_roiApplying.value)
            check(analysis.confidence > 0 && analysis.validColumns >= 8) {
                app.getString(R.string.solar_capture_line_missing)
            }
            val source = key.roi
            val top = (analysis.roiTop.toLong() * source.height / frame.height).toInt()
            val end = (analysis.roiTop + analysis.roiHeight).toLong() * source.height
            val bottom = ((end + frame.height - 1) / frame.height).toInt()
            source.copy(y = source.y + top, height = bottom - top)
        } finally {
            file.delete()
        }
    }

    internal val canSolarSweep: Boolean get() = mountModule.canSolarSweep

    internal suspend fun readSolarChord(key: StackSessionKey, source: File): Pair<com.indigo.mobileobservatory.solar.SolarSlitSample, Int> {
        check(solarCaptureKey() == key)
        val snapshot = checkNotNull(awaitFrameSnapshotWithTraits(2_000, "solar_center")) {
            app.getString(R.string.capture_snapshot_pending)
        }
        val frame = snapshot.frame
        check(solarCaptureKey() == key && frame.width == key.width && frame.height == key.height && frame.pixelFormat.isMono &&
            snapshot.traits?.alignment == com.indigo.mobileobservatory.stacking.SampleAlignment.RIGHT)
        val sample = com.indigo.mobileobservatory.solar.SolarScanNative.spectralRoiInput(frame)
        SERWriter(source).also { writer ->
            try {
                writer.open(sample.width, sample.height, sample.pixelFormat)
                writer.writeFrame(sample)
            } finally { writer.close() }
        }
        return com.indigo.mobileobservatory.solar.SolarScanNative.liveChord(source) to sample.width
    }

    internal suspend fun <T> withSolarCapture(operation: suspend () -> T): T {
        synchronized(recordingLifecycleLock) {
            check(!_isRecording.value && !_recordingFinalizing.value && recordingWriteSession == null &&
                currentRecordingFile == null && !hasOpenRecorder()) {
                app.getString(R.string.solar_trial_recording_busy)
            }
            synchronized(guideOperationLock) {
                val main = cameraManager.activeCamera
                check(!guideOwnsCamera() && !guideUsesPhysicalCamera(main) && primaryCaptureOwner.get() == null &&
                    pendingPrimaryWrites.none { isGuideCamera(main, it) } && auxiliaryCaptureOwned.compareAndSet(false, true)) {
                    app.getString(R.string.solar_trial_capture_busy)
                }
                auxiliaryOrSolarCamera = main
                solarCaptureOwned = true
                _auxiliaryCaptureBusy.value = true
            }
        }
        try {
            return operation()
        } finally {
            synchronized(recordingLifecycleLock) {
                solarCaptureOwned = false
                releaseAuxiliaryCapture()
            }
        }
    }

    internal suspend fun withSolarMount(operation: suspend (com.indigo.mobileobservatory.mount.SolarMountMotion) -> Unit) =
        withSolarCapture { mountModule.runSolarMotion(operation) }

    internal class SolarSerRecording(
        val file: File,
        internal val session: RecordingWriteSession<QueuedSample>,
        internal val cadence: SolarFrameCadence,
        internal val droppedAtStop: AtomicLong = AtomicLong()
    )

    internal fun startSolarSer(expected: StackSessionKey, measureTiming: Boolean = true): SolarSerRecording = synchronized(recordingLifecycleLock) {
        check(recordingWriteSession == null && currentRecordingFile == null && !_isRecording.value) {
            "Finish the current recording first."
        }
        check(solarCaptureKey() == expected) { "Camera settings changed. Repeat calibration." }
        val cadence = SolarFrameCadence(measureTiming)
        startRecording(cadence)
        val file = checkNotNull(currentRecordingFile) { _statusMessage.value.ifBlank { "Could not start SER recording." } }
        SolarSerRecording(file, checkNotNull(recordingWriteSession), cadence)
    }

    internal fun checkSolarSer(recording: SolarSerRecording, expected: StackSessionKey) {
        check(_isRecording.value && recordingWriteSession === recording.session &&
            !recording.session.hasFailed && !recordingCaptureChanged && solarCaptureKey() == expected
        ) { "SER capture stopped or the camera settings changed." }
    }

    internal suspend fun finishSolarSer(recording: SolarSerRecording) {
        synchronized(recordingLifecycleLock) {
            if (recordingWriteSession === recording.session) {
                closeRecordingResources(saveToGallery = false)
                recording.droppedAtStop.set(recordDroppedFrames.get())
            }
        }
        val outcome = withTimeout(15_000) { recording.session.awaitCompletion() }
        check(outcome.succeeded) { outcome.cause?.message ?: outcome.failure.orEmpty() }
    }

    fun stopRecording() {
        val wasSimulated = simulatedRecordingJob != null
        closeRecordingResources(saveToGallery = true)
        if (wasSimulated) _statusMessage.value = app.getString(R.string.sim_camera_recording_done)
    }

    private fun closeRecordingResources(saveToGallery: Boolean): RecordingWriteOutcome? {
        simulatedRecordingEpoch.incrementAndGet()
        simulatedRecordingJob?.cancel(); simulatedRecordingJob = null
        val session = synchronized(recordingLifecycleLock) {
            synchronized(recordingEnqueueLock) {
                _isRecording.value = false
                solarRecordingCadence = null
            }
            planetTracking.recordingStopped()
            recordingSaveToGallery = recordingSaveToGallery || saveToGallery
            recordingWriteSession?.also {
                _recordingFinalizing.value = true
                it.requestStop()
            } ?: run {
                // Opening failed before a worker could own the file. This is never success.
                if (currentRecordingFile != null || hasOpenRecorder()) {
                    val error = runCatching { closeRecorders() }.exceptionOrNull()
                    finishRecordingResources(RecordingWriteOutcome("recording_start_failed", error))
                } else {
                    recordingAdmission = null
                    rawRecordingLayout = null
                }
                null
            }
        }
        // Completion owns cleanup/status. UI callers return while the writer drains; the
        // SDK-settings coroutine awaits awaitCompletion before applying a new pixel layout.
        return session?.outcome
    }

    private fun finishRecordingResources(outcome: RecordingWriteOutcome) {
        val recordedFile = currentRecordingFile
        val captureKey = recordingCaptureKey
        if (recordedFile != null && recordedFile.extension.lowercase() in setOf("ser", "pser")) {
            runCatching {
                if (!outcome.succeeded)
                    CalibrationRecordingContext.invalidate(recordedFile, outcome.failure ?: "recording_failed")
                else if (recordingAdmission?.window?.preservesReadout == false)
                    CalibrationRecordingContext.invalidate(recordedFile, "moving_planet_roi")
                else if (recordingCaptureChanged || captureKey == null)
                    CalibrationRecordingContext.invalidate(recordedFile, "capture_settings_changed")
                else CalibrationRecordingContext.writeForRecording(recordedFile, captureKey, recordingCaptureTemperature)
            }.onFailure { error ->
                Log.w(TAG, "Recording capture context could not be finalized", error)
                runCatching { CalibrationRecordingContext.invalidate(recordedFile, "recording_context_failed") }
                    .onFailure { Log.w(TAG, "Recording context invalidation also failed", it) }
            }
        }
        // Release the library's busy gate only after the sidecar is final (or explicitly invalid).
        recordingAdmission = null
        currentRecordingFile = null
        recordingCaptureKey = null
        recordingCaptureChanged = false
        recordingCaptureTemperature = null
        rawRecordingLayout = null
        recordingDisplayTraits = null
        while (true) recordBufferPool.release((recordWriteQueue.poll() ?: break).frame.data)
        recordBufferPool.clear()
        if (outcome.succeeded && recordingSaveToGallery && recordedFile != null &&
            recordedFile.extension.equals("mp4", ignoreCase = true) && recordedFile.exists()) {
            viewModelScope.launch(Dispatchers.IO) {
                saveMp4ToGallery(recordedFile)
            }
        }
        recordingSaveToGallery = false
    }

    private fun hasOpenRecorder(): Boolean {
        return serWriter?.isOpen == true ||
            pserWriter?.isOpen == true ||
            mp4Writer?.isOpen == true ||
            fitsSequenceWriter?.isOpen == true
    }

    private fun applyFitsRecordingMeta(writer: FitsSequenceWriter) {
        val cam = cameraManager.activeCamera
        writer.exposureSeconds = (cam?.currentExposureUs ?: _exposureUs.value) / 1_000_000f
        writer.gain = cam?.currentGain ?: _gain.value
        val cap = cam?.gainCapability
        writer.gainKind = cap?.kind ?: GainControlKind.NATIVE_GAIN
        writer.gainLabel = cap?.label ?: "Gain"
        writer.gainUnit = cap?.unit
        writer.gainDbEquivalent = cam?.gainDbEquivalent(writer.gain)
        writer.cameraName = cam?.cameraInfo?.name ?: writer.cameraName
        writer.filterName = currentFilterName()
        writer.configuredFormat = cam?.let { CameraCfaLayout.effectiveFormat(it.currentPixelFormat, _cameraCfa.value) } ?: writer.configuredFormat
        writer.pixelSizeUm = cam?.cameraInfo?.pixelSizeUm
        writer.focalLengthMm = prefs.getFloat("plate_focal_length_mm", 0f).takeIf { it > 0f }
        writer.binning = _binning.value
    }

    private fun saveMp4ToGallery(mp4File: File) {
        val app = getApplication<Application>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, mp4File.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MobileObservatory")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = app.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    app.contentResolver.openOutputStream(uri)?.use { os ->
                        mp4File.inputStream().use { it.copyTo(os) }
                    }
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    app.contentResolver.update(uri, values, null, null)
                    Log.i(TAG, "MP4 saved to gallery: $uri")
                }
            } else {
                val moviesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "MobileObservatory"
                )
                moviesDir.mkdirs()
                val galleryFile = File(moviesDir, mp4File.name)
                mp4File.copyTo(galleryFile, overwrite = true)
                MediaScannerConnection.scanFile(
                    app, arrayOf(galleryFile.absolutePath), arrayOf("video/mp4")
                ) { path, uri -> Log.i(TAG, "MP4 scanned: $path -> $uri") }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to save MP4 to gallery: ${e.message}")
        }
    }

    fun capture() {
        if (isSimulationCamera(cameraManager.activeCamera)) {
            _statusMessage.value = app.getString(R.string.sim_camera_capture_done)
            return
        }
        if (primaryCaptureOwner.get() != null || cameraManager.activeCamera is QhyCamera && precisionGotoProgress.value.isActive) {
            _statusMessage.value = app.getString(R.string.polar_capture_busy)
            return
        }
        when (_captureFormat.value) {
            CaptureFormat.FITS -> captureFits()
            CaptureFormat.JPG -> captureJpg()
        }
    }

    suspend fun captureTempFitsForPlateSolve(requestedExposureUs: Float? = null, requestedGain: Float? = null,
        focalLengthMm: Float? = null, preferFullFrame: Boolean = false,
        restoreQhySettings: Boolean = false,
        onCaptureGeometry: (Roi, Int) -> Unit = { _, _ -> }): File? = withContext(Dispatchers.IO) {
        captureSettingsMutex.withLock {
            _virtualObservation.value?.let { session ->
                check(cameraManager.activeCamera === session.primary) { app.getString(R.string.polar_capture_no_camera) }
                check(!_isRecording.value) { app.getString(R.string.polar_exposure_capture_busy) }
                if (!tryClaimPrimaryCapture(session.primary))
                    rejectPolarCapture("capture_owned", R.string.polar_capture_owned)
                try {
                    _previewPaused.value = true
                    cancelPendingFrameSnapshot("polar_capture_started")
                    invalidatePreviewRun(); previewPipeline.stop(clearFrame = false); stopExposureTimer()
                    return@withLock session.capture(requestedExposureUs ?: session.primary.currentExposureUs, requestedGain)
                } finally {
                    if (cameraManager.activeCamera === session.primary) {
                        _exposureUs.value = session.primary.currentExposureUs
                        syncGainState(session.primary)
                    }
                    primaryCaptureOwner.set(null)
                }
            }
            val cam = cameraManager.activeCamera ?: error(app.getString(R.string.polar_capture_no_camera))
            check(cam.isOpen.value) { app.getString(R.string.polar_capture_no_camera) }
            check(cam.recordsLiveViewAsScience && cam.currentPixelFormat != PixelFormat.RGB24) {
                app.getString(R.string.dslr_live_view_not_science)
            }
            if (primaryCaptureOwner.get() != null) rejectPolarCapture("capture_owned", R.string.polar_capture_owned)
            frameSnapshots.currentState?.let { snapshot ->
                rejectPolarCapture("snapshot_${snapshot.phase.name.lowercase()}",
                    if (snapshot.phase == FrameSnapshotRequests.Phase.WAITING) R.string.capture_snapshot_pending
                    else R.string.capture_snapshot_finishing)
            }
            check(autoExposureController.mode == AutoExposureMode.OFF) { app.getString(R.string.polar_capture_manual_exposure) }
            check(!_isRecording.value && currentRecordingFile == null && stacking.live.state.value.phase != LiveStackPhase.RUNNING) {
                app.getString(R.string.polar_exposure_capture_busy)
            }
            if (requestedExposureUs != null) {
                check(requestedExposureUs.isFinite() && requestedExposureUs in cam.exposureRange.min..cam.hwExposureMaxUs) {
                    app.getString(R.string.polar_exposure_out_of_range, cam.exposureRange.min / 1_000_000f, cam.hwExposureMaxUs / 1_000_000f)
                }
            }
            if (pendingCaptureChanges.get() != 0) rejectPolarCapture("settings_pending", R.string.polar_settings_busy)
            if (!tryClaimPrimaryCapture(cam))
                rejectPolarCapture("capture_owned", R.string.polar_capture_owned)
            val deferPreview = restoreQhySettings && precisionGotoProgress.value.isActive
            val qhy = (cam as? QhyCamera)?.takeIf {
                restoreQhySettings && (it.supportsSingleExposure || it.canSwitchToMono16ForCentering)
            }
            val previewFormat = cam.currentPixelFormat
            val resumePreview = qhy != null && cam.isCapturing.value && !_previewPaused.value
            if (resumePreview && deferPreview && cam is QhyCamera) pausedQhyForCentering.set(cam)
            val previewExposure = cam.currentExposureUs
            val previewGain = cam.currentGain
            val previewLongExposure = cam.longExposureEnabled
            try {
                _previewPaused.value = true
                cancelPendingFrameSnapshot("polar_capture_started")
                invalidatePreviewRun()
                previewPipeline.stop(clearFrame = false)
                stopExposureTimer()
                scienceProvenance.clear()
                _scienceCaptureReady.value = false
                withContext(NonCancellable) { cam.stopCapture() }
                check(cam.isCaptureStopped) { app.getString(R.string.polar_capture_stop_failed) }
                currentCoroutineContext().ensureActive()
                if (qhy?.canSwitchToMono16ForCentering == true) {
                    check(qhy.setReadoutAndPixelFormat(null, PixelFormat.MONO16) && qhy.supportsSingleExposure) {
                        app.getString(R.string.wfp_reference_science)
                    }
                }
                if (requestedGain != null && requestedGain != cam.currentGain) {
                    val normalized = GainValueNormalizer.normalize(cam.gainCapability, requestedGain)
                    check(requestedGain.isFinite() && kotlin.math.abs(normalized - requestedGain) <= maxOf(1f, cam.gainCapability.step)) {
                        app.getString(R.string.solve_gain_invalid)
                    }
                    gainWriteMutex.withLock {
                        invalidateStackSettings()
                        cam.setGain(normalized)
                        syncGainState(cam)
                        check(kotlin.math.abs(cam.currentGain - normalized) <= maxOf(.01f, cam.gainCapability.step)) {
                            app.getString(R.string.solve_gain_invalid)
                        }
                    }
                }
                if (requestedExposureUs != null) {
                    if (requestedExposureUs != cam.currentExposureUs) {
                        invalidateStackSettings()
                        val previousLongExposure = cam.longExposureEnabled
                        var applied = false
                        try {
                            currentCoroutineContext().ensureActive()
                            exposureWriteMutex.withLock {
                                val longExposure = requestedExposureUs > ExposureLimits.SHORT_MAX_US
                                cam.longExposureEnabled = longExposure
                                _longExposureEnabled.value = longExposure
                                cam.setExposureTime(requestedExposureUs)
                                check(cameraManager.activeCamera === cam) { app.getString(R.string.polar_capture_no_camera) }
                                _exposureUs.value = cam.currentExposureUs
                                check(com.indigo.mobileobservatory.polar.PolarExposure.matchesReadback(requestedExposureUs, cam.currentExposureUs)) {
                                    app.getString(R.string.polar_exposure_not_applied, requestedExposureUs / 1_000_000f, cam.currentExposureUs / 1_000_000f)
                                }
                                applied = true
                            }
                        } finally {
                            if (!applied) {
                                cam.longExposureEnabled = previousLongExposure
                                _longExposureEnabled.value = previousLongExposure
                            }
                            refreshExposureUiLimits()
                        }
                    }
                }
                val previousRoi = cam.currentRoi
                val useFullFrame = preferFullFrame && cam.supportsHostRoi
                if (useFullFrame) {
                    cam.resetRoi()
                    _roi.value = cam.currentRoi
                }
                try {
                    if (useFullFrame && qhy != null) check(cam.currentRoi == qhy.fullFrameRoi) {
                        app.getString(R.string.polar_capture_settings_changed)
                    }
                    val exposure = cam.currentExposureUs
                    val gain = cam.currentGain
                    val roi = cam.currentRoi
                    val bin = _binning.value
                    val format = cam.currentPixelFormat
                    onCaptureGeometry(roi, cam.roiSensorScale)
                    val captured = acquireScienceExposure(cam, exposure, gain, roi, bin, format)
                    val frame = captured.frame
                    FileLogger.i("PolarCapture", "Single exposure complete; camera stopped before FITS/solve")
                    val dir = File(app.cacheDir, "polar_align").also { check(it.isDirectory || it.mkdirs()) }
                    val file = File(dir, "polar_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.fits")
                    val info = cam.cameraInfo
                    try {
                        fitsWriter.write(file = file, frame = frame, exposureSeconds = exposure / 1_000_000f,
                            gain = gain, gainKind = cam.gainCapability.kind, gainLabel = cam.gainCapability.label,
                            gainUnit = cam.gainCapability.unit, gainDbEquivalent = cam.gainDbEquivalent(gain),
                            cameraName = info?.name, filterName = currentFilterName(), configuredFormat = frame.pixelFormat,
                            pixelSizeUm = info?.pixelSizeUm,
                            focalLengthMm = focalLengthMm ?: prefs.getFloat("plate_focal_length_mm", 0f).takeIf { it > 0f }, binning = bin,
                            exposureStartedAt = captured.exposureStartedAt)
                        currentCoroutineContext().ensureActive()
                        FileLogger.i("PolarCapture", "Captured file=${file.absolutePath} bytes=${file.length()} frame=${frame.width}x${frame.height} timestamp=${frame.timestamp}")
                        file
                    } catch (failure: Throwable) { file.delete(); throw failure }
                } finally {
                    if (useFullFrame && cam.currentRoi != previousRoi &&
                        cameraManager.activeCamera === cam) {
                        cam.setRoi(previousRoi)
                        _roi.value = cam.currentRoi
                    }
                }
            } finally {
                try {
                    if (qhy != null) withContext(NonCancellable) {
                        if (cameraManager.activeCamera === qhy && qhy.isOpen.value && qhy.isCaptureStopped) {
                            if (qhy.currentPixelFormat != previewFormat && !qhy.setReadoutAndPixelFormat(null, previewFormat)) {
                                pausedQhyForCentering.compareAndSet(qhy, null)
                                _pixelFormat.value = qhy.currentPixelFormat
                                error(app.getString(R.string.polar_capture_settings_changed))
                            }
                            if (cam.currentExposureUs != previewExposure) cam.setExposureTime(previewExposure)
                            if (cam.currentGain != previewGain) cam.setGain(previewGain)
                            cam.longExposureEnabled = previewLongExposure
                            _longExposureEnabled.value = previewLongExposure
                            _exposureUs.value = cam.currentExposureUs
                            syncGainState(cam)
                            refreshExposureUiLimits()
                            if (resumePreview && !deferPreview) {
                                _previewPaused.value = false
                                restoreQhyCapturePreview(qhy)
                            }
                        }
                    }
                } finally { primaryCaptureOwner.set(null) }
            }
        }
    }

    private data class AuxiliaryCaptureContext(val camera: Camera, val info: CameraInfo, val roi: Roi,
        val gain: Float, val binning: Int, val roiSensorScale: Int, val focalLengthMm: Float?, val generation: Long,
        val acquisitionIdentity: String, val opticalRevision: com.indigo.mobileobservatory.pointing.PointingRepository.CaptureRevision)

    fun auxiliaryCalibrationFailure(error: Throwable): String {
        FileLogger.e(TAG, "Auxiliary optical sampling failed", error)
        val message = error.message.orEmpty()
        val resource = when {
            error is kotlinx.coroutines.TimeoutCancellationException -> R.string.wfa_retry_stable
            message.contains("Choose another direction") -> R.string.wfa_move_further
            message.contains("Validation error") || message.contains("roll validation") -> R.string.wfa_validation_failed
            message.contains("Stop recording") || message.contains("Pause the current capture") -> R.string.wfa_pause_capture
            else -> null
        }
        return resource?.let(app::getString) ?: if (message.any { it in '\u4e00'..'\u9fff' }) message
            else app.getString(R.string.wfa_stability_failed)
    }

    private fun auxiliaryFocalLengthMm(): Float? {
        val reader = object : com.indigo.mobileobservatory.astro.OpticsPrefReader {
            override fun getString(key: String, default: String?) = prefs.getString(key, default)
            override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
            override fun getFloat(key: String, default: Float) = prefs.getFloat(key, default)
            override fun contains(key: String) = prefs.contains(key)
        }
        val config = com.indigo.mobileobservatory.astro.PointingOpticsConfiguration.load(reader,
            secondaryGeometry = _guideCameraGeometry.value)
        val id = com.indigo.mobileobservatory.astro.OpticsTrainId.SECONDARY
        if (id in config.confirmedTrains) {
            val train = config.secondary
            return train.focalLengthMm(config.telescopes)?.takeIf { it.isFinite() && it > 0 }?.toFloat()
        }
        // The legacy explicit plate focal-length setting describes the guide optical path.
        // A planning overlay's built-in 500 mm default is never passed to astrometry.
        return prefs.getFloat("plate_focal_length_mm", 0f).takeIf { it.isFinite() && it > 0 }
    }

    private suspend fun <T> withAuxiliaryCapture(block: suspend (AuxiliaryCaptureContext,
        com.indigo.mobileobservatory.pointing.AuxiliaryFrameCollector) -> T): T {
        val cam = synchronized(guideOperationLock) {
            check(!guideOwnsCamera()) { app.getString(R.string.wfa_stop_guiding) }
            val guide = guideCameraManager.activeCamera
            check(!guideUsesPhysicalCamera(guide, includeGuidePreview = false)) { app.getString(R.string.wfa_wait_settings) }
            check(!guideCaptureBlocked() && auxiliaryCaptureOwned.compareAndSet(false, true)) {
                app.getString(R.string.wfa_capture_busy)
            }
            auxiliaryOrSolarCamera = guide
            _auxiliaryCaptureBusy.value = true
            guide
        }
        var collector: com.indigo.mobileobservatory.pointing.AuxiliaryFrameCollector? = null
        try {
            return withContext(Dispatchers.IO) {
                auxiliaryCaptureJob = currentCoroutineContext()[Job]
                check(d50Manager.status().installed) { app.getString(R.string.precision_goto_need_d50) }
                checkNotNull(cam) { app.getString(R.string.connect_guide_camera_first) }
                check(guideCameraManager.activeCamera === cam) { app.getString(R.string.wfa_camera_changed) }
                pointingRepository.observeConnectedCamera("secondary", CameraReferenceIdentity.of(cam))
                val opticalRevision = pointingRepository.captureRevision("secondary")
                check(cam.recordsLiveViewAsScience && cam.sciencePixelTraits != null && !cam.currentPixelFormat.isRgb &&
                    !cam.requiresHighBitScienceCapture) { app.getString(R.string.wfa_choose_raw) }
                check(cam.currentExposureUs in 500_000f..5_000_000f) { app.getString(R.string.wfa_exposure_range) }
                check(cam.isCapturing.value) { app.getString(R.string.wfa_resume_auxiliary) }
                val rawBytes = cam.currentRoi.width.toLong() * cam.currentRoi.height * cam.currentPixelFormat.bytesPerPixel
                val main = cameraManager.activeCamera
                val mainBytes = main?.let { it.currentRoi.width.toLong() * it.currentRoi.height * it.currentPixelFormat.bytesPerPixel } ?: 0
                val runtime = Runtime.getRuntime()
                val freeHeap = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
                check(freeHeap >= com.indigo.mobileobservatory.pointing.AuxiliaryCaptureMemoryBudget.requiredHeapBytes(rawBytes, mainBytes))
                    { app.getString(R.string.wfa_memory_budget) }
                val mainUsb = cameraManager.claimedUsbDevice
                check(mainUsb == null || !guideCameraManager.holdsUsbDevice(mainUsb)) { app.getString(R.string.select_different_guide_camera) }
                val captured = guideGainWriteMutex.withLock {
                    check(guideCameraManager.activeCamera === cam)
                    cam.stopCapture()
                    check(!cam.isCapturing.value) { app.getString(R.string.wfa_resume_auxiliary) }
                    val startedUtc = System.currentTimeMillis()
                    val started = android.os.SystemClock.elapsedRealtime()
                    val stream = com.indigo.mobileobservatory.pointing.AuxiliaryFrameCollector(started, startedUtc,
                        (cam.currentExposureUs / 1000).toLong(), rawBytes)
                    collector = stream; auxiliaryCollector.set(stream)
                    startGuidePreview()
                    AuxiliaryCaptureContext(cam, requireNotNull(cam.cameraInfo), cam.currentRoi, cam.currentGain,
                        (cam as? CameraBinningCapable)?.currentHardwareBin ?: 1, cam.roiSensorScale,
                        auxiliaryFocalLengthMm(), requireNotNull(cam.scienceCaptureGeneration), CameraReferenceIdentity.of(cam), opticalRevision) to stream
                }
                block(captured.first, captured.second)
            }
        } finally {
            collector?.let { auxiliaryCollector.compareAndSet(it, null); it.close() }
            auxiliaryCaptureJob = null
            releaseAuxiliaryCapture()
        }
    }

    private fun releaseAuxiliaryCapture() = synchronized(guideOperationLock) {
        auxiliaryOrSolarCamera = null
        auxiliaryCaptureOwned.set(false)
        _auxiliaryCaptureBusy.value = false
    }

    private fun checkAuxiliaryContext(context: AuxiliaryCaptureContext, raw: com.indigo.mobileobservatory.pointing.AuxiliaryRawSample) {
        check(guideCameraManager.activeCamera === context.camera && context.camera.scienceCaptureGeneration == context.generation &&
            pointingRepository.isCurrent(context.opticalRevision) && CameraReferenceIdentity.of(context.camera) == context.acquisitionIdentity &&
            raw.frame.captureGeneration == context.generation && context.camera.currentRoi == context.roi &&
            context.camera.currentGain == context.gain) { app.getString(R.string.wfa_camera_changed) }
    }

    /** A new verified auxiliary observation for push-to; this is never substituted for a main-camera plate. */
    suspend fun captureAuxiliaryReference(): com.indigo.mobileobservatory.pointing.OpticalObservation = withAuxiliaryCapture { context, stream ->
        val raw = withTimeout(30_000) { stream.receive() }
        checkAuxiliaryContext(context, raw)
        auxiliaryCollector.compareAndSet(stream, null); stream.close()
        val solved = solveReferenceFrame(raw.frame, raw.stamp, context.roi, context.info, context.gain,
            context.focalLengthMm, context.binning, "secondary", roiSensorScale = context.roiSensorScale,
            acquisitionIdentity = context.acquisitionIdentity, opticalRevision = context.opticalRevision)
        checkAuxiliaryContext(context, raw)
        solved
    }

    /** Fresh final plate, after two independent solves, with continuous raw motion coverage
     * throughout solver work. A slow final solve is still old; the caller keeps the 10 s limit. */
    suspend fun captureAuxiliaryStableReference(site: ObserverSite, trackingSky: Boolean = false):
        com.indigo.mobileobservatory.pointing.AuxiliaryStableReference = withAuxiliaryCapture { context, stream ->
        withTimeout(40_000) { coroutineScope {
            val evidence = ArrayList<com.indigo.mobileobservatory.pointing.OpticalFrameStability>()
            val latest = AtomicReference<com.indigo.mobileobservatory.pointing.AuxiliaryRawSample?>(null)
            suspend fun receive(): com.indigo.mobileobservatory.pointing.AuxiliaryRawSample {
                val raw = stream.receive(); checkAuxiliaryContext(context, raw)
                val psf = com.indigo.mobileobservatory.pointing.OpticalPsfSampler.sample(raw.frame, raw.traits)
                val frameEvidence = com.indigo.mobileobservatory.pointing.OpticalFrameStability(raw.frame.frameId,
                    raw.startElapsedMs, raw.endElapsedMs, raw.exposureDurationMs, context.generation,
                    raw.frame.width, raw.frame.height, psf, raw.earliestExposureElapsedMs)
                frameEvidence.validate()
                synchronized(evidence) {
                    check(evidence.size < 64) { app.getString(R.string.wfa_retry_stable) }
                    evidence += frameEvidence
                }
                latest.set(raw); return raw
            }
            // Keep the first frame: discarding it would leave the conservative exposure
            // interval without optical motion coverage. A delayed start is a retry.
            val initial = stream.receive()
            checkAuxiliaryContext(context, initial)
            val firstEvidence = com.indigo.mobileobservatory.pointing.OpticalFrameStability(initial.frame.frameId,
                initial.startElapsedMs, initial.endElapsedMs, initial.exposureDurationMs, context.generation,
                initial.frame.width, initial.frame.height, com.indigo.mobileobservatory.pointing.OpticalPsfSampler.sample(initial.frame, initial.traits), initial.earliestExposureElapsedMs)
            firstEvidence.validate(); evidence += firstEvidence; latest.set(initial)
            val producer = launch { while (true) receive() }
            val solved = ArrayList<com.indigo.mobileobservatory.pointing.OpticalStabilitySample>()
            var selected = initial
            repeat(3) { index ->
                if (index > 0) {
                    while (latest.get()?.frame?.frameId?.let { it > selected.frame.frameId } != true) delay(20)
                    selected = requireNotNull(latest.get())
                }
                val raw = selected
                val observation = solveReferenceFrame(raw.frame, raw.stamp, context.roi, context.info, context.gain,
                    context.focalLengthMm, context.binning, "secondary", roiSensorScale = context.roiSensorScale,
                    acquisitionIdentity = context.acquisitionIdentity, opticalRevision = context.opticalRevision)
                checkAuxiliaryContext(context, raw)
                val psf = synchronized(evidence) { evidence.first { it.frameId == raw.frame.frameId }.stars }
                solved += com.indigo.mobileobservatory.pointing.OpticalStabilitySample(observation, psf,
                    raw.startElapsedMs, raw.endElapsedMs, context.generation, raw.frame.frameId, raw.earliestExposureElapsedMs)
            }
            producer.cancel(); producer.join()
            auxiliaryCollector.compareAndSet(stream, null); stream.close()
            val frames = synchronized(evidence) { evidence.toList() }
            val observation = solved.last().observation
            val bound = com.indigo.mobileobservatory.pointing.OpticalPairStability.motionBound(frames,
                requireNotNull(observation.plateScaleDegPerPixel), solved.first().observation, site, trackingSky)
            val stability = com.indigo.mobileobservatory.pointing.OpticalPairStabilityEvidence(solved, frames, bound, site, trackingSky)
            stability.validate(observation, solved.first().observation)
            auxiliaryMotionMonitor.get()?.let {
                it.configure(solved.first(), certifiedQuiet = bound <= .02, observedElapsedMs = frames.last().endElapsedMs)
                _auxiliaryOpticalMotion.value = it.state
            }
            com.indigo.mobileobservatory.pointing.AuxiliaryStableReference(observation, stability)
        } }
    }

    /** Capture first, then solve. The callback marks actual main capture/eyepiece confirmation,
     * not the time a potentially lengthy ASTAP job finishes. All intermediate PSFs are kept. */
    suspend fun captureAuxiliaryCalibrationPair(site: ObserverSite, trackingSky: Boolean,
        captureReference: suspend ((com.indigo.mobileobservatory.pointing.ObservationStamp) -> Unit) ->
            com.indigo.mobileobservatory.pointing.OpticalObservation): com.indigo.mobileobservatory.pointing.CalibrationPair =
        withAuxiliaryCapture { context, stream -> coroutineScope {
            val frameEvidence = ArrayList<com.indigo.mobileobservatory.pointing.OpticalFrameStability>()
            suspend fun next(): com.indigo.mobileobservatory.pointing.AuxiliaryRawSample {
                val raw = stream.receive(); checkAuxiliaryContext(context, raw)
                val psf = com.indigo.mobileobservatory.pointing.OpticalPsfSampler.sample(raw.frame, raw.traits)
                val evidence = com.indigo.mobileobservatory.pointing.OpticalFrameStability(raw.frame.frameId,
                    raw.startElapsedMs, raw.endElapsedMs, raw.exposureDurationMs, context.generation,
                    raw.frame.width, raw.frame.height, psf, raw.earliestExposureElapsedMs)
                evidence.validate(); frameEvidence += evidence
                check(frameEvidence.size <= 64) { app.getString(R.string.wfa_retry_stable) }
                return raw
            }
            val referenceStamp = AtomicReference<com.indigo.mobileobservatory.pointing.ObservationStamp?>(null)
            // A delayed first delivery fails validation instead of hiding missing coverage.
            val first = withTimeout(30_000) {
                val raw = stream.receive()
                checkAuxiliaryContext(context, raw)
                val evidence = com.indigo.mobileobservatory.pointing.OpticalFrameStability(raw.frame.frameId,
                    raw.startElapsedMs, raw.endElapsedMs, raw.exposureDurationMs, context.generation,
                    raw.frame.width, raw.frame.height, com.indigo.mobileobservatory.pointing.OpticalPsfSampler.sample(raw.frame, raw.traits), raw.earliestExposureElapsedMs)
                evidence.validate(); frameEvidence += evidence; raw
            }
            val referenceTask = async { captureReference { stamp -> referenceStamp.set(stamp) } }
            lateinit var previous: com.indigo.mobileobservatory.pointing.AuxiliaryRawSample
            var latest = first
            withTimeout(30_000) {
                do {
                    previous = latest; latest = next()
                    // Fail promptly if the reference path failed before producing a time bracket.
                    if (referenceTask.isCompleted && referenceStamp.get() == null) referenceTask.await()
                } while (frameEvidence.size < 3 || referenceStamp.get()?.let {
                        latest.endElapsedMs >= it.elapsedMidpointMs + it.clockUncertaintyMs
                    } != true)
            }
            auxiliaryCollector.compareAndSet(stream, null); stream.close()
            val reference = referenceTask.await()
            check(reference.stamp == referenceStamp.get()) { app.getString(R.string.wfa_camera_changed) }
            val solved = listOf(first, previous, latest).map { raw ->
                currentCoroutineContext().ensureActive(); checkAuxiliaryContext(context, raw)
                val observation = solveReferenceFrame(raw.frame, raw.stamp, context.roi, context.info, context.gain,
                    context.focalLengthMm, context.binning, "secondary", roiSensorScale = context.roiSensorScale,
                    acquisitionIdentity = context.acquisitionIdentity, opticalRevision = context.opticalRevision)
                val psf = frameEvidence.first { it.frameId == raw.frame.frameId }.stars
                com.indigo.mobileobservatory.pointing.OpticalStabilitySample(observation, psf, raw.startElapsedMs,
                    raw.endElapsedMs, context.generation, raw.frame.frameId, raw.earliestExposureElapsedMs)
            }
            checkAuxiliaryContext(context, latest)
            val camera = solved[1].observation
            val bound = com.indigo.mobileobservatory.pointing.OpticalPairStability.motionBound(frameEvidence,
                requireNotNull(camera.plateScaleDegPerPixel), solved.first().observation, site, trackingSky)
            val stability = com.indigo.mobileobservatory.pointing.OpticalPairStabilityEvidence(solved, frameEvidence, bound, site, trackingSky)
            com.indigo.mobileobservatory.pointing.ReferencePairing.pair(camera, reference, site, trackingSky, bound, stability)
        } }

    private fun requirePointingReferenceReady(ownedByThisCapture: Boolean = false, expectedCamera: Camera? = null,
        singleExposure: SolveCaptureSettings? = null, databaseInstalled: Boolean? = null): Camera {
        val camera = cameraManager.activeCamera
        check(expectedCamera == null || camera === expectedCamera) { app.getString(R.string.wfp_configuration_changed) }
        val state = PointingReferenceState(camera?.let {
            PointingReferenceCameraState.of(it).copy(
                exposureUs = singleExposure?.exposureUs ?: it.currentExposureUs,
                canAcquireFreshReference = it is QhyCamera && it.isContinuous16Capture,
                canSwitchToHighBitStill = it is QhyCamera && it.canSwitchToMono16ForCentering,
                roi = if (singleExposure != null && it is QhyCamera && it.supportsHostRoi) it.fullFrameRoi else it.currentRoi
            )
        }, databaseInstalled ?: d50Manager.status().installed,
            recordingBusy = _isRecording.value || recordingWriteSession != null || currentRecordingFile != null,
            liveStackBusy = stacking.live.state.value.phase == LiveStackPhase.RUNNING,
            calibrationBusy = stacking.calibration.state.value.busy,
            referenceBusy = primaryCaptureOwner.get() != null && !ownedByThisCapture,
            snapshotBusy = frameSnapshots.currentState != null,
            settingsBusy = pendingCaptureChanges.get() != 0 || _gainWriteInProgress.value || binningSwitching,
            autoExposureOff = autoExposureController.mode == AutoExposureMode.OFF,
            previewPaused = _previewPaused.value, filterMoving = filterWheelMoving.value,
            rotatorMoving = rotatorConnected.value && rotatorMoving.value)
        if (singleExposure != null && camera != null) {
            check(singleExposure.exposureUs in camera.exposureRange.min..camera.hwExposureMaxUs) {
                app.getString(R.string.polar_exposure_out_of_range, camera.exposureRange.min / 1_000_000f, camera.hwExposureMaxUs / 1_000_000f)
            }
            singleExposure.gain?.let { gain ->
                check(gain in camera.gainCapability.min..camera.gainCapability.max) { app.getString(R.string.solve_gain_invalid) }
            }
        }
        val issue = PointingReferencePreflight.issue(state, singleExposure = singleExposure != null)
        check(issue == null) { app.getString(when (issue) {
            PointingReferenceIssue.CAMERA -> R.string.precision_goto_need_camera
            PointingReferenceIssue.DATABASE -> R.string.precision_goto_need_d50
            PointingReferenceIssue.BUSY -> R.string.wfp_reference_busy
            PointingReferenceIssue.SETTINGS -> R.string.wfp_reference_settings
            PointingReferenceIssue.SCIENCE_MODE -> R.string.wfp_reference_science
            PointingReferenceIssue.AUTO_EXPOSURE -> R.string.wfp_reference_ae
            PointingReferenceIssue.PREVIEW -> R.string.wfp_reference_preview
            PointingReferenceIssue.FILTER -> R.string.wfp_reference_filter
            PointingReferenceIssue.ROTATOR -> R.string.wfp_reference_rotator
            PointingReferenceIssue.OPTICAL_AXIS -> R.string.wfp_reference_axis
            PointingReferenceIssue.EXPOSURE -> R.string.wfp_reference_exposure
            null -> R.string.wfp_reference_busy
        }) }
        return requireNotNull(camera)
    }

    /** Explicit calibration capture: briefly owns an idle camera and brackets a fresh acquisition run.
     * A USB delivery timestamp is not called an exact exposure time; the whole bracket is retained.
     */
    suspend fun capturePointingReference(hintCoordinates: MountCoordinates? = null,
        onCaptured: (com.indigo.mobileobservatory.pointing.ObservationStamp) -> Unit = {}): OpticalObservation =
        capturePrimaryReference(hintCoordinates, onCaptured)

    internal suspend fun captureMainPushReference(expectedId: String): MainPushSnapshot {
        var imageWcs: SolvedImageWcs? = null
        val observation = capturePrimaryReference(null, {}, expectedId) { imageWcs = it }
        return MainPushSnapshot(observation, requireNotNull(imageWcs))
    }

    private suspend fun capturePrimaryReference(hintCoordinates: MountCoordinates?,
        onCaptured: (com.indigo.mobileobservatory.pointing.ObservationStamp) -> Unit,
        pushCameraId: String? = null, onPushWcs: ((SolvedImageWcs) -> Unit)? = null): OpticalObservation {
        val cam = synchronized(recordingLifecycleLock) {
            if (pushCameraId != null) requireMainPushAvailable(pushCameraId)
            val ready = requirePointingReferenceReady()
            check(tryClaimPrimaryCapture(ready)) { app.getString(R.string.wfp_reference_busy) }
            if (pushCameraId != null) mainPushSampling.set(true)
            ready
        }
        try {
            return withContext(Dispatchers.IO) {
                synchronized(recordingLifecycleLock) { requirePointingReferenceReady(ownedByThisCapture = true, expectedCamera = cam) }
                val info = requireNotNull(cam.cameraInfo)
                val referenceGain = cam.currentGain
                val referenceBinning = _binning.value
                val referenceRoiScale = cam.roiSensorScale
                val referenceIdentity = com.indigo.mobileobservatory.camera.CameraReferenceIdentity.of(cam)
                pointingRepository.observeConnectedCamera("primary", referenceIdentity)
                val opticalRevision = pointingRepository.captureRevision("primary")
                val referenceFocalLength = pointingOpticsConfiguration().primaryReferenceFocalLengthMm()
                val capture = captureSettingsMutex.withLock {
                    if (pushCameraId != null) requireMainPushAvailable(pushCameraId)
                    synchronized(recordingLifecycleLock) { requirePointingReferenceReady(ownedByThisCapture = true, expectedCamera = cam) }
                    val startedUtc = System.currentTimeMillis()
                    val started = android.os.SystemClock.elapsedRealtime()
                    val frame = if (cam is QhyCamera && cam.isContinuous16Capture) {
                        withQhySingleExposure(cam) { it.frame }
                    } else {
                        cam.stopCapture()
                        try { startPreview() } catch (t: Throwable) {
                            if (!cam.isCapturing.value && cameraManager.activeCamera === cam) runCatching { startPreview() }
                            throw t
                        }
                        val generation = requireNotNull(cam.scienceCaptureGeneration)
                        val fresh = awaitFrameSnapshot(PointingReferencePreflight.FRAME_TIMEOUT_MS, "pointing_reference")
                            ?: error(app.getString(R.string.precision_goto_no_frame))
                        check(fresh.captureGeneration == generation && cam.scienceCaptureGeneration == generation && cameraManager.activeCamera === cam)
                            { "Camera settings changed during reference capture" }
                        fresh
                    }
                    val ended = android.os.SystemClock.elapsedRealtime()
                    check(kotlin.math.abs((System.currentTimeMillis() - startedUtc) - (ended - started)) <= 250)
                        { "Clock changed during reference capture" }
                    val midpoint = (started + ended) / 2
                    val stamp = com.indigo.mobileobservatory.pointing.ObservationStamp(startedUtc + midpoint - started,
                        midpoint, (cam.currentExposureUs / 1000).toLong(), (ended - started + 1) / 2)
                    Triple(frame, stamp, cam.currentRoi)
                }
                val (frame, stamp, roi) = capture
                onCaptured(stamp)
                solveReferenceFrame(frame, stamp, roi, info, referenceGain,
                    referenceFocalLength, referenceBinning, "primary", hintCoordinates, referenceRoiScale, referenceIdentity, opticalRevision,
                    onPushWcs = onPushWcs).also { if (pushCameraId != null) requireMainPushAvailable(pushCameraId) }
            }
        } finally {
            synchronized(recordingLifecycleLock) {
                if (pushCameraId != null) mainPushSampling.set(false)
                primaryCaptureOwner.set(null)
            }
        }
    }

    private suspend fun solveReferenceFrame(frame: FrameData,
        stamp: com.indigo.mobileobservatory.pointing.ObservationStamp, roi: Roi,
        info: com.indigo.mobileobservatory.camera.CameraInfo, referenceGain: Float,
        focalLengthMm: Float?, binning: Int, opticalPath: String,
        hintCoordinates: MountCoordinates? = null, roiSensorScale: Int = 1,
        acquisitionIdentity: String = info.serialNumber.ifBlank { info.name },
        opticalRevision: com.indigo.mobileobservatory.pointing.PointingRepository.CaptureRevision,
        onPushWcs: ((SolvedImageWcs) -> Unit)? = null): OpticalObservation {
        check(pointingRepository.isCurrent(opticalRevision)) { app.getString(R.string.wfp_configuration_changed) }
        com.indigo.mobileobservatory.pointing.ReferencePixelMapper.sensorCenter(
            info.sensorWidth, info.sensorHeight, roi, roiSensorScale, frame.width, frame.height,
            info.opticalCenterX, info.opticalCenterY)
        val directory = if (onPushWcs != null) app.cacheDir else File(app.filesDir, "pointing/references").also { it.mkdirs() }
        val file = File(directory, "${opticalPath}_${stamp.utcMidpointMs}_${frame.frameId}.fits")
        try {
            fitsWriter.write(file = file, frame = frame, exposureSeconds = stamp.exposureDurationMs / 1000f, gain = referenceGain,
                cameraName = info.name, configuredFormat = frame.pixelFormat, pixelSizeUm = info.pixelSizeUm,
                focalLengthMm = focalLengthMm, binning = binning)
            val hint = FitsSolveHintReader.read(file)
            val solved = astapRunner.solve(file, hint.fovHeightDeg?.takeIf { it > 0 } ?: 0.0,
                mountCoordinates = hintCoordinates, searchRadiusDeg = if (hintCoordinates != null) 5.0 else null)
            val pushImage = if (onPushWcs != null && solved.success) requireNotNull(solved.imageWcs).also(onPushWcs) else null
            return recordSolvedReference(file, stamp, roi, info, frame.width, frame.height,
                opticalPath, roiSensorScale, acquisitionIdentity, opticalRevision, solved, pushImage)
        } finally {
            if (onPushWcs != null) {
                file.delete()
                File(directory, "${file.nameWithoutExtension}.json").delete()
            }
        }
    }

    private suspend fun recordSolvedReference(file: File, stamp: com.indigo.mobileobservatory.pointing.ObservationStamp,
        roi: Roi, info: CameraInfo, width: Int, height: Int, opticalPath: String, roiSensorScale: Int,
        acquisitionIdentity: String, opticalRevision: com.indigo.mobileobservatory.pointing.PointingRepository.CaptureRevision,
        solved: PlateSolveResult, mainPushWcs: SolvedImageWcs? = null): com.indigo.mobileobservatory.pointing.OpticalObservation {
        check(pointingRepository.isCurrent(opticalRevision)) { app.getString(R.string.wfp_configuration_changed) }
        val (axisX, axisY) = com.indigo.mobileobservatory.pointing.ReferencePixelMapper.sensorCenter(
            info.sensorWidth, info.sensorHeight, roi, roiSensorScale, width, height,
            info.opticalCenterX, info.opticalCenterY)
        check(solved.success) { solved.message }
        val header = com.indigo.mobileobservatory.astrometry.FitsHeaderReader.read(File(requireNotNull(solved.wcsHeaderPath)))
        val wcs = com.indigo.mobileobservatory.astrometry.OpticalWcs.parse(header)
        val pose = mainPushWcs?.poseAtImagePixel(com.indigo.mobileobservatory.astrometry.ImagePoint(axisX - 1, axisY - 1))
            ?: wcs.pose(axisX, axisY)
        val observation = com.indigo.mobileobservatory.pointing.OpticalObservation(file.nameWithoutExtension,
            if (opticalPath == "primary") com.indigo.mobileobservatory.pointing.OpticalIdentity("telescope", "axis", opticalPath)
            else com.indigo.mobileobservatory.pointing.OpticalIdentity(acquisitionIdentity, "sensor", opticalPath),
            stamp, pose.forward.direction(), pose,
            com.indigo.mobileobservatory.pointing.CameraGeometry(width, height, roi.x, roi.y, roi.width, roi.height,
                wcs.parity, axisX - 1, axisY - 1, "$acquisitionIdentity/sensor-center-frame-v1", roiSensorScale),
            // A conservative operational bound, not a measured plate-fit RMS. Independent
            // validation still measures the installation error before this can be used.
            maxOf(solved.rmsResidualDeg ?: .05, 2 * wcs.scaleDegPerPixel),
            if (opticalPath == "primary") com.indigo.mobileobservatory.pointing.OpticalObservationKind.MAIN_PLATE
            else com.indigo.mobileobservatory.pointing.OpticalObservationKind.AUXILIARY_PLATE,
            acquisitionDeviceId = acquisitionIdentity, plateScaleDegPerPixel = wcs.scaleDegPerPixel)
        File(file.parentFile, "${file.nameWithoutExtension}.json").writeText(org.json.JSONObject().apply {
            put("camera", observation.acquisitionDeviceId); put("utcMidpointMs", stamp.utcMidpointMs)
            put("elapsedMidpointMs", stamp.elapsedMidpointMs); put("timeUncertaintyMs", stamp.clockUncertaintyMs)
            put("axisFitsX", axisX); put("axisFitsY", axisY); put("raDeg", observation.direction.raDeg)
            put("roiSensorScale", roiSensorScale)
            put("decDeg", observation.direction.decDeg); put("uncertaintyDeg", observation.uncertaintyDeg)
            put("scaleDegPerPixel", observation.plateScaleDegPerPixel)
            put("uncertaintyBasis", if (solved.rmsResidualDeg == null) "conservative_operational_bound" else "solver_rms_with_pixel_floor")
        }.toString(2))
        currentCoroutineContext().ensureActive()
        val activeCamera = if (opticalPath == "primary") cameraManager.activeCamera else guideCameraManager.activeCamera
        check(activeCamera?.let(CameraReferenceIdentity::of) == acquisitionIdentity) { app.getString(R.string.wfp_configuration_changed) }
        synchronized(recordingLifecycleLock) {
            if (mainPushWcs != null) requireMainPushAvailable(acquisitionIdentity)
            pointingRepository.recordDirectObservation(observation, opticalRevision)
        }
        return observation
    }

    private suspend fun acquireScienceExposure(
        cam: Camera, exposure: Float, gain: Float, roi: Roi, bin: Int, format: PixelFormat
    ): TimedScienceExposure {
        val timeout = com.indigo.mobileobservatory.astrometry.plateSolveFrameWaitMs(exposure)
        val selection = loadCameraCfa(cam)
        return captureTimedScienceExposure(
            camera = cam, exposureUs = exposure, timeoutMs = timeout, elapsedMs = android.os.SystemClock::elapsedRealtime,
            checkCamera = {
                if (cameraManager.activeCamera !== cam || !cam.isOpen.value) throw DeviceUnavailable(app.getString(R.string.polar_capture_no_camera))
                check(cam.currentExposureUs == exposure && cam.currentGain == gain && cam.currentRoi == roi &&
                    cam.currentPixelFormat == format && _binning.value == bin) { app.getString(R.string.polar_capture_settings_changed) }
            },
            snapshot = { frame ->
                val interpreted = CameraCfaLayout.interpret(frame, selection)
                val traits = cameraCfaTraits(cam, selection)
                val processed = softwareBinning.apply(interpreted, traits)
                try { CameraCfaLayout.ownedSnapshot(processed, traits) }
                finally { if (processed.data !== interpreted.data) softwareBinning.release(processed.data) }
            }
        ) ?: error(app.getString(R.string.polar_capture_timeout, timeout / 1000, exposure / 1_000_000f,
            cam.lastCaptureError ?: app.getString(R.string.polar_capture_no_sdk_error)))
    }

    /** The caller holds the settings mutex and owns the camera for this exposure. */
    private suspend fun <T> withQhySingleExposure(cam: QhyCamera, useFrame: suspend (TimedScienceExposure) -> T): T =
        withQhyCaptureStopped(cam) {
            useFrame(acquireScienceExposure(cam, cam.currentExposureUs, cam.currentGain,
                cam.currentRoi, _binning.value, cam.currentPixelFormat))
        }

    private suspend fun <T> withQhyCaptureStopped(cam: QhyCamera, capture: suspend () -> T): T {
        invalidatePreviewRun()
        previewPipeline.stop(clearFrame = false)
        stopExposureTimer()
        scienceProvenance.clear()
        _scienceCaptureReady.value = false
        try {
            withContext(NonCancellable) { cam.stopCapture() }
            check(cam.isCaptureStopped) { app.getString(R.string.polar_capture_stop_failed) }
            currentCoroutineContext().ensureActive()
            return capture()
        } finally {
            withContext(NonCancellable) {
                if (cameraManager.activeCamera === cam && cam.isOpen.value && cam.isCaptureStopped && !_previewPaused.value) {
                    restoreQhyCapturePreview(cam)
                }
            }
        }
    }

    private fun restoreQhyCapturePreview(cam: QhyCamera) {
        try {
            startPreview()
            check(cam.isCapturing.value) { cam.lastCaptureError.orEmpty() }
        } catch (failure: Exception) {
            FileLogger.e(TAG, "Could not restore QHY preview", failure)
            _previewPaused.value = true
            _statusMessage.value = app.getString(R.string.capture_error_detail, failure.message.orEmpty())
        }
    }

    private val pausedQhyForCentering = AtomicReference<QhyCamera?>(null)

    private suspend fun resumeQhyAfterCentering(cam: QhyCamera) = withContext(Dispatchers.IO) {
        captureSettingsMutex.withLock {
            if (cameraManager.activeCamera === cam && cam.isOpen.value && cam.isCaptureStopped && _previewPaused.value) {
                _previewPaused.value = false
                restoreQhyCapturePreview(cam)
            }
        }
    }

    private suspend fun <T> withQhyPreviewOwnership(cam: QhyCamera, capture: suspend () -> T): T = captureSettingsMutex.withLock {
        synchronized(recordingLifecycleLock) {
            check(cameraManager.activeCamera === cam && cam.isOpen.value && cam.isCapturing.value &&
                !_previewPaused.value && !_isRecording.value && recordingWriteSession == null &&
                currentRecordingFile == null && frameSnapshots.currentState == null && pendingCaptureChanges.get() == 0 &&
                !precisionGotoProgress.value.isActive && autoExposureController.mode == AutoExposureMode.OFF &&
                tryClaimPrimaryCapture(cam)) {
                app.getString(R.string.polar_exposure_capture_busy)
            }
        }
        try { capture() }
        finally { primaryCaptureOwner.set(null) }
    }

    private suspend fun captureQhyFitsFrame(cam: QhyCamera): DisplayedScienceFrame = withQhyPreviewOwnership(cam) {
        val exposure = cam.currentExposureUs
        val gain = cam.currentGain
        withQhySingleExposure(cam) { capture ->
            DisplayedScienceFrame(capture.frame, cameraCfaTraits(cam, _cameraCfa.value), exposure, gain,
                capture.exposureStartedAt.toEpochMilli() + (exposure / 1000f).toLong())
        }
    }

    suspend fun captureSequenceLight(
        exposureSeconds: Double,
        gain: Int,
        offset: Int,
        destDir: File,
        binning: Int = 1,
        imageType: String = "LIGHT"
    ): SessionFrame = withContext(Dispatchers.IO) {
        if (!License.canRecord) throw DeviceUnavailable("trial")
        val cam = cameraManager.activeCamera ?: throw DeviceUnavailable("camera")
        if (!cam.recordsLiveViewAsScience || cam.currentPixelFormat == PixelFormat.RGB24) {
            throw DeviceUnavailable(app.getString(R.string.dslr_live_view_not_science))
        }
        val exposureUs = (exposureSeconds * 1_000_000.0).toFloat()
        require(exposureUs.isFinite() && exposureUs in cam.exposureRange.min..cam.hwExposureMaxUs) {
            app.getString(R.string.polar_exposure_out_of_range, cam.exposureRange.min / 1_000_000f, cam.hwExposureMaxUs / 1_000_000f)
        }
        val normalizedImageType = imageType.ifBlank { "LIGHT" }.uppercase()
        val filterName = currentFilterName()
        val (frame, actualExposure, file) = captureSettingsMutex.withLock {
            synchronized(recordingLifecycleLock) {
                if (_isRecording.value || recordingWriteSession != null || currentRecordingFile != null ||
                    stacking.live.state.value.phase == LiveStackPhase.RUNNING || frameSnapshots.currentState != null ||
                    pendingCaptureChanges.get() != 0 || autoExposureController.mode != AutoExposureMode.OFF ||
                    !tryClaimPrimaryCapture(cam)
                ) throw DeviceUnavailable(app.getString(R.string.polar_exposure_capture_busy))
            }
            val restart = cam.isCapturing.value
            try {
                if (cameraManager.activeCamera !== cam || !cam.isOpen.value) throw DeviceUnavailable("camera")
                invalidatePreviewRun()
                previewPipeline.stop(clearFrame = false)
                stopExposureTimer()
                withContext(NonCancellable) { cam.stopCapture() }
                currentCoroutineContext().ensureActive()
                check(cam.isCaptureStopped) { app.getString(R.string.polar_capture_stop_failed) }
                invalidateStackSettings(layoutChanged = binning != _binning.value)
                if (binningNeedsApply(cam, binning)) applyBinning(cam, binning)
                cam.longExposureEnabled = exposureUs > ExposureLimits.SHORT_MAX_US
                _longExposureEnabled.value = cam.longExposureEnabled
                exposureWriteMutex.withLock { cam.setExposureTime(exposureUs) }
                _exposureUs.value = cam.currentExposureUs
                check(com.indigo.mobileobservatory.polar.PolarExposure.matchesReadback(exposureUs, cam.currentExposureUs)) {
                    app.getString(R.string.polar_exposure_not_applied, exposureUs / 1_000_000f, cam.currentExposureUs / 1_000_000f)
                }
                if (gain >= 0) gainWriteMutex.withLock { cam.setGain(gain.toFloat()) }
                if (offset >= 0) {
                    val capable = cam as? CameraOffsetCapable ?: throw DeviceUnavailable("offset")
                    capable.setOffset(offset.toFloat())
                }
                syncGainState(cam)
                _offset.value = (cam as? CameraOffsetCapable)?.currentOffset
                val exposure = cam.currentExposureUs
                val actualGain = cam.currentGain
                val bin = _binning.value
                check(bin == binning) { "Binning $binning unavailable" }
                val captured = acquireScienceExposure(cam, exposure, actualGain, cam.currentRoi, bin, cam.currentPixelFormat)
                val frame = captured.frame
                val stamp = DateTimeFormatter.ofPattern("HHmmss").format(LocalDateTime.now())
                val stem = com.indigo.mobileobservatory.sequence.sequenceFileStem(
                    "$stamp-${normalizedImageType.lowercase()}-${filterName.orEmpty()}"
                )
                val output = com.indigo.mobileobservatory.sequence.writeSequenceFits(destDir, stem) { temp ->
                    val info = cam.cameraInfo
                    fitsWriter.write(file = temp, frame = frame, exposureSeconds = exposure / 1_000_000f,
                        gain = actualGain, gainKind = cam.gainCapability.kind, gainLabel = cam.gainCapability.label,
                        gainUnit = cam.gainCapability.unit, gainDbEquivalent = cam.gainDbEquivalent(actualGain),
                        cameraName = info?.name, filterName = filterName, configuredFormat = frame.pixelFormat,
                        pixelSizeUm = info?.pixelSizeUm, binning = bin, imageType = normalizedImageType,
                        focalLengthMm = prefs.getFloat("plate_focal_length_mm", 0f).takeIf { it > 0f },
                        exposureStartedAt = captured.exposureStartedAt)
                }
                Triple(frame, exposure / 1_000_000.0, output)
            } finally {
                try {
                    if (restart && cam.isCaptureStopped && !_previewPaused.value && cameraManager.activeCamera === cam) startPreview()
                } finally { primaryCaptureOwner.set(null) }
            }
        }
        val luma = monoLuma(frame.data, frame.width, frame.height, frame.pixelFormat.bytesPerPixel)
        SessionFrame(
            name = file.name,
            filter = filterName,
            exposureSeconds = actualExposure,
            hfr = luma?.let { image ->
                medianHalfLightRadius(image.pixels, image.width, image.height)?.times(image.scale)
            },
            starCount = luma?.let { countStars(it.pixels, it.width, it.height) }
        )
    }

    private val _autofocusProgress = MutableStateFlow(AutofocusProgress())
    internal val autofocusProgress = _autofocusProgress.asStateFlow()
    private var standaloneAutofocus: Job? = null

    internal fun autofocusSettings(): AutofocusSettings = AutofocusSettings(
        exposureSeconds = prefs.getFloat("autofocus_exposure_s", 2f).toDouble(),
        stepSize = prefs.getInt("autofocus_step_size", 50),
        offsetSteps = prefs.getInt("autofocus_offset_steps", 4),
        framesPerPosition = prefs.getInt("autofocus_frames_per_point", 1)
    ).takeIf { it.valid } ?: AutofocusSettings()

    internal fun startStandaloneAutofocus(settings: AutofocusSettings) {
        if (!settings.valid || autofocusProgress.value.running) return
        prefs.edit().putFloat("autofocus_exposure_s", settings.exposureSeconds.toFloat())
            .putInt("autofocus_step_size", settings.stepSize).putInt("autofocus_offset_steps", settings.offsetSteps)
            .putInt("autofocus_frames_per_point", settings.framesPerPosition).apply()
        _autofocusProgress.value = AutofocusProgress(AutofocusPhase.BASELINE)
        standaloneAutofocus = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = withContext(Dispatchers.IO) { captureAutofocusSweep(settings) }
                _autofocusProgress.value = result.copy(detail = _autofocusProgress.value.detail)
            } catch (cancel: CancellationException) {
                _autofocusProgress.update { it.copy(phase = AutofocusPhase.STOPPED) }
                throw cancel
            } catch (failure: Exception) {
                FileLogger.e(TAG, "Autofocus failed", failure)
                _autofocusProgress.update { it.copy(phase = AutofocusPhase.FAILED,
                    issue = (failure as? AutofocusFailure)?.issue, detail = it.detail ?: failure.message) }
            }
        }
    }

    internal fun stopStandaloneAutofocus() {
        val job = standaloneAutofocus ?: return
        if (!job.isActive) return
        _autofocusProgress.update { it.copy(phase = AutofocusPhase.STOPPING) }
        job.cancel()
    }

    internal fun sequenceStartBlockedByAutofocus(): Boolean {
        if (!autofocusProgress.value.running) return false
        _statusMessage.value = app.getString(R.string.autofocus_stop_before_sequence)
        return true
    }

    private suspend fun captureAutofocusSweep(settings: AutofocusSettings): AutofocusProgress = captureSettingsMutex.withLock {
        val cam = cameraManager.activeCamera ?: throw DeviceUnavailable(app.getString(R.string.autofocus_connect_camera))
        val deviceId = activeFocuserDeviceId.value
        val info = eafInfo.value
        check(eafConnected.value && deviceId != null && info != null && !eafMoving.value) {
            app.getString(R.string.autofocus_focuser_busy)
        }
        check(cam.isOpen.value && cam.recordsLiveViewAsScience && !cam.currentPixelFormat.isRgb) {
            app.getString(R.string.autofocus_raw_required)
        }
        val scope = currentCoroutineContext()
        val exposureUs = (settings.exposureSeconds * 1_000_000.0).toFloat()
        check(exposureUs in cam.exposureRange.min..cam.hwExposureMaxUs) {
            app.getString(R.string.polar_exposure_out_of_range, cam.exposureRange.min / 1_000_000f, cam.hwExposureMaxUs / 1_000_000f)
        }
        synchronized(recordingLifecycleLock) {
            check(!_isRecording.value && recordingWriteSession == null && currentRecordingFile == null &&
                stacking.live.state.value.phase != LiveStackPhase.RUNNING && frameSnapshots.currentState == null &&
                pendingCaptureChanges.get() == 0 && autoExposureController.mode == AutoExposureMode.OFF &&
                !precisionGotoProgress.value.isActive && (!SequenceFeature.ENABLED || !sequenceRuntime.running()) &&
                tryClaimPrimaryCapture(cam)) { app.getString(R.string.autofocus_capture_busy) }
        }
        val origin = eafPosition.value
        val limits = info.minPosition..info.maxPosition
        val oldExposure = cam.currentExposureUs
        val oldLongExposure = cam.longExposureEnabled
        val restorePreview = cam.isCapturing.value && !_previewPaused.value
        val filter = filterWheelPosition.value
        val filterDevice = activeFilterWheelDeviceId.value
        val filterConnected = filterWheelConnected.value
        val meter = AutofocusMeter()
        var moved = false
        fun sameFocuser() = eafConnected.value && activeFocuserDeviceId.value == deviceId
        fun checkOptics() {
            scope.ensureActive()
            check(sameFocuser()) { app.getString(R.string.autofocus_focuser_busy) }
            check(!filterWheelMoving.value && filterWheelPosition.value == filter &&
                activeFilterWheelDeviceId.value == filterDevice && filterWheelConnected.value == filterConnected) {
                app.getString(R.string.autofocus_filter_changed)
            }
        }
        suspend fun move(position: Int) {
            check(sameFocuser() && position in limits) { app.getString(R.string.autofocus_focuser_busy) }
            if (!eafMoving.value && eafPosition.value == position) return
            moved = true
            eafCtrl.moveTo(position)
            awaitStandaloneFocuser(sameDevice = ::sameFocuser) { !eafMoving.value && eafPosition.value == position }
        }
        try {
            invalidatePreviewRun()
            previewPipeline.stop(clearFrame = false)
            stopExposureTimer()
            scienceProvenance.clear()
            _scienceCaptureReady.value = false
            withContext(NonCancellable) { cam.stopCapture() }
            check(cam.isCaptureStopped) { app.getString(R.string.polar_capture_stop_failed) }
            checkOptics()
            check(cameraManager.activeCamera === cam && cam.isOpen.value) { app.getString(R.string.autofocus_connect_camera) }
            cam.longExposureEnabled = oldLongExposure || exposureUs > ExposureLimits.SHORT_MAX_US
            exposureWriteMutex.withLock { cam.setExposureTime(exposureUs) }
            val exposure = cam.currentExposureUs
            check(com.indigo.mobileobservatory.polar.PolarExposure.matchesReadback(exposureUs, exposure)) {
                app.getString(R.string.polar_exposure_not_applied, exposureUs / 1_000_000f, exposure / 1_000_000f)
            }
            val gain = cam.currentGain
            val roi = cam.currentRoi
            val bin = _binning.value
            val format = cam.currentPixelFormat
            runAutofocusSweep(origin, limits, settings,
                move = { checkOptics(); move(it) },
                measureFrame = {
                    checkOptics()
                    val captured = acquireScienceExposure(cam, exposure, gain, roi, bin, format)
                    checkOptics()
                    meter.measure(captured.snapshot, scope::ensureActive)
                },
                publish = { progress ->
                    _autofocusProgress.update { if (it.phase == AutofocusPhase.STOPPING) it else progress }
                })
        } catch (failure: Exception) {
            if (moved) withContext(NonCancellable) {
                if (!sameFocuser()) return@withContext
                eafCtrl.halt()
                try {
                    awaitStandaloneFocuser(sameDevice = ::sameFocuser) { !eafMoving.value }
                    if (failure !is CancellationException && _autofocusProgress.value.phase != AutofocusPhase.STOPPING) {
                        _autofocusProgress.update { it.copy(phase = AutofocusPhase.RETURNING) }
                        // A stop during the return must interrupt the move as well.
                        eafCtrl.moveTo(origin)
                        awaitStandaloneFocuser(sameDevice = ::sameFocuser) {
                            _autofocusProgress.value.phase == AutofocusPhase.STOPPING ||
                                (!eafMoving.value && eafPosition.value == origin)
                        }
                        if (_autofocusProgress.value.phase == AutofocusPhase.STOPPING && sameFocuser()) {
                            eafCtrl.halt()
                            awaitStandaloneFocuser(sameDevice = ::sameFocuser) { !eafMoving.value }
                        } else {
                            _autofocusProgress.update { it.copy(positionRestored = true) }
                        }
                    }
                } catch (restoreFailure: Exception) {
                    if (sameFocuser()) eafCtrl.halt()
                    _autofocusProgress.update { it.copy(detail = app.getString(R.string.autofocus_return_failed)) }
                    FileLogger.e(TAG, "Could not stop or return focuser", restoreFailure)
                }
            }
            throw failure
        } finally {
            try {
                withContext(NonCancellable) {
                    if (cameraManager.activeCamera === cam && cam.isOpen.value) {
                        check(cam.isCaptureStopped) { app.getString(R.string.polar_capture_stop_failed) }
                        cam.longExposureEnabled = oldLongExposure
                        if (cam.currentExposureUs != oldExposure) exposureWriteMutex.withLock { cam.setExposureTime(oldExposure) }
                        _exposureUs.value = cam.currentExposureUs
                        _longExposureEnabled.value = oldLongExposure
                        refreshExposureUiLimits()
                        if (restorePreview) {
                            startPreview()
                            check(cam.isCapturing.value) { cam.lastCaptureError ?: app.getString(R.string.autofocus_preview_failed) }
                        }
                    }
                }
            } catch (restoreFailure: Exception) {
                FileLogger.e(TAG, "Could not restore camera after autofocus", restoreFailure)
                _autofocusProgress.update {
                    it.copy(detail = listOfNotNull(it.detail, app.getString(R.string.autofocus_preview_failed)).joinToString("\n"))
                }
            } finally {
                meter.release()
                primaryCaptureOwner.compareAndSet(cam, null)
            }
        }
    }

    private suspend fun awaitStandaloneFocuser(sameDevice: () -> Boolean, reached: () -> Boolean) {
        val done = withTimeoutOrNull(30_000) {
            while (sameDevice() && !eafCommandFailed.value && !reached()) delay(100)
            sameDevice() && !eafCommandFailed.value && reached()
        }
        check(done == true) { app.getString(R.string.autofocus_focuser_busy) }
    }

    suspend fun moveFocuserAndWait(position: Int) {
        if (autofocusProgress.value.running) throw DeviceUnavailable(app.getString(R.string.autofocus_capture_busy))
        if (!eafConnected.value) throw DeviceUnavailable("focuser")
        eafMoveTo(position)
        val deadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < deadline) {
            if (abs(eafPosition.value - position) <= 2) return
            delay(200)
        }
        throw IllegalStateException("focuser")
    }

    suspend fun runSequenceAutofocus(destDir: File): AutofocusRun {
        if (!eafConnected.value) throw DeviceUnavailable("focuser")
        val origin = eafPosition.value
        val samples = mutableListOf<Pair<Int, Double>>()
        var bestPosition = origin
        var bestHfr = Double.POSITIVE_INFINITY
        for (delta in listOf(-200, -100, 0, 100, 200)) {
            val position = (origin + delta).coerceAtLeast(0)
            moveFocuserAndWait(position)
            val frame = captureSequenceLight(1.0, -1, -1, destDir)
            val hfr = frame.hfr ?: continue
            samples += position to hfr
            if (hfr < bestHfr) {
                bestHfr = hfr
                bestPosition = position
            }
        }
        if (samples.isEmpty()) {
            throw IllegalStateException("autofocus")
        }

        moveFocuserAndWait(bestPosition)
        return AutofocusRun(
            atMillis = System.currentTimeMillis(),
            temperatureC = connectedCameraTemperatureC(),
            filter = currentFilterName(),
            position = bestPosition,
            hfr = bestHfr,
            curve = samples
        )
    }

    private fun sequenceTargetAltitude(coordinates: Pair<Double, Double>?, instant: Instant = Instant.now()): Double? {
        val site = mountSite.value ?: return null
        val target = coordinates ?: return null
        return CoordinateTransform.j2000ToTopocentric(
            coordinates = EquatorialCoordinates(target.first * 15.0, target.second),
            instant = instant,
            site = ObserverSite(site.latitudeDeg, site.longitudeDeg),
            refraction = null
        ).altitudeDeg
    }

    private fun sequenceMinutesToMeridian(coordinates: Pair<Double, Double>?): Double? {
        val site = mountSite.value ?: return null
        val target = coordinates ?: sequenceRuntime.observingTarget()
        val lst = SkyWatcherEquatorialMath.localSiderealHours(site.longitudeDeg, Instant.now())
        val hourAngle = SkyWatcherEquatorialMath.hourAngleHours(lst, target.first)
        return -hourAngle * 60.0
    }

    private fun captureFits() {
        if (!License.canRecord) {
            _statusMessage.value = app.getString(R.string.trial_capture_disabled)
            return
        }
        val cam = cameraManager.activeCamera ?: return
        if (!cam.recordsLiveViewAsScience || cam.currentPixelFormat == PixelFormat.RGB24) {
            _statusMessage.value = app.getString(R.string.dslr_live_view_not_science)
            return
        }
        val filterName = currentFilterName()
        val selection = _captureSelection.value // Snapshot both labels before awaiting a frame.
        val target = selection.fileLabel
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val captureBin = _binning.value
                val gainCapability = cam.gainCapability
                val cameraInfo = cam.cameraInfo
                val save: suspend (DisplayedScienceFrame) -> Unit = { displayed ->
                    val frame = displayed.frame
                    val dir = File(
                        getApplication<Application>().getExternalFilesDir("captures"),
                        "FITS"
                    )
                    dir.mkdirs()
                    val ts = winJuposTimestamp()
                    val info = cameraInfo
                    val cameraShort = (info?.sensorName ?: info?.name)?.replace(" ", "")?.take(20) ?: "Camera"
                    val filterPart = if (filterName != null) "-$filterName" else ""
                    val file = File(dir, "$ts-$target$filterPart-$cameraShort.fits")
                    val focalLengthMm = prefs.getFloat("plate_focal_length_mm", 0f).takeIf { it > 0f }
                    fitsWriter.write(
                        file = file,
                        frame = frame,
                        exposureSeconds = displayed.exposureUs / 1_000_000f,
                        gain = displayed.gain,
                        gainKind = gainCapability.kind,
                        gainLabel = gainCapability.label,
                        gainUnit = gainCapability.unit,
                        gainDbEquivalent = cam.gainDbEquivalent(displayed.gain),
                        cameraName = info?.name,
                        filterName = filterName,
                        configuredFormat = frame.pixelFormat,
                        pixelSizeUm = info?.pixelSizeUm,
                        focalLengthMm = focalLengthMm,
                        binning = captureBin,
                        imageType = selection.imageType,
                        exposureStartedAt = java.time.Instant.ofEpochMilli(displayed.arrivalMs)
                            .minusMillis((displayed.exposureUs / 1000f).toLong())
                    )
                    withContext(Dispatchers.Main) {
                        showCaptureNotice(app.getString(R.string.saved_file, file.name))
                    }
                }
                if (cam is QhyCamera && cam.isContinuous16Capture) {
                    save(captureQhyFitsFrame(cam))
                } else awaitDisplayedScienceFrame(owner = "photo_fits", write = save)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Log.e(TAG, "captureFits failed", e)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = app.getString(R.string.capture_error_detail, e.message.orEmpty())
                }
            }
        }
    }

    private fun captureJpg() {
        if (!License.canRecord) {
            _statusMessage.value = app.getString(R.string.trial_capture_disabled)
            return
        }
        val cam = cameraManager.activeCamera ?: return
        val filterName = currentFilterName()
        val target = _captureSelection.value.fileLabel // Snapshot the capture task before awaiting a frame.
        val still = cam as? CameraStillCaptureCapable
        if (still != null && still.stillCaptureSupported) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val dir = File(
                        getApplication<Application>().getExternalFilesDir("captures"),
                        "JPG"
                    )
                    dir.mkdirs()
                    val ts = winJuposTimestamp()
                    val info = cam.cameraInfo
                    val cameraShort = (info?.sensorName ?: info?.name)?.replace(" ", "")?.take(20) ?: "Camera"
                    val filterPart = if (filterName != null) "-$filterName" else ""
                    val fileName = "$ts-$target$filterPart-$cameraShort.jpg"
                    val dest = File(dir, fileName)
                    val result = still.captureStill(DslrStillFormat.JPEG, dir)

                    val jpeg = result.jpegFile ?: error("Camera did not return a JPEG")
                    if (jpeg.canonicalPath != dest.canonicalPath) {
                        jpeg.copyTo(dest, overwrite = true)
                        if (jpeg.exists() && jpeg.canonicalPath != dest.canonicalPath) {
                            jpeg.delete()
                        }
                    }
                    saveJpegFileToGallery(dest, fileName)
                    withContext(Dispatchers.Main) {
                        showCaptureNotice(app.getString(R.string.saved_file, fileName))
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "captureJpg still failed", e)
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = app.getString(R.string.capture_error_detail, e.message.orEmpty())
                    }
                }
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Save the picture on screen, rendered with the live display recipe.
                awaitDisplayedScienceFrame(owner = "photo_jpg") { displayed ->
                    val frame = displayed.frame
                    val dir = File(
                        getApplication<Application>().getExternalFilesDir("captures"),
                        "JPG"
                    )
                    dir.mkdirs()
                    val ts = winJuposTimestamp()
                    val info = cam.cameraInfo
                    val cameraShort = (info?.sensorName ?: info?.name)?.replace(" ", "")?.take(20) ?: "Camera"
                    val filterPart = if (filterName != null) "-$filterName" else ""
                    val fileName = "$ts-$target$filterPart-$cameraShort.jpg"
                    val file = File(dir, fileName)

                    // Render the still with the live display recipe so the file matches
                    // the picture on screen: same white balance, stretch and LP700 mapping.
                    captureFrameProcessor.inheritDisplayStateFrom(frameProcessor)
                    captureFrameProcessor.writeFullResolutionJpeg(file, frame, displayed.traits)
                    FileLogger.i(TAG, "Saved JPG ${frame.width}x${frame.height}: $fileName")
                    saveJpegFileToGallery(file, fileName)

                    withContext(Dispatchers.Main) {
                        showCaptureNotice(app.getString(R.string.saved_file, fileName))
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                FileLogger.e(TAG, "captureJpg failed", e)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = app.getString(R.string.capture_error_detail, e.message.orEmpty())
                }
            }
        }
    }

    private fun saveJpegFileToGallery(jpegFile: File, fileName: String) {
        val app = getApplication<Application>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MobileObservatory")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = app.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    app.contentResolver.openOutputStream(uri)?.use { os ->
                        jpegFile.inputStream().use { it.copyTo(os) }
                    }
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    app.contentResolver.update(uri, values, null, null)
                    Log.i(TAG, "JPG saved to gallery: $uri")
                }
            } else {
                val picturesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "MobileObservatory"
                )
                picturesDir.mkdirs()
                val galleryFile = File(picturesDir, fileName)
                jpegFile.copyTo(galleryFile, overwrite = true)
                MediaScannerConnection.scanFile(
                    app, arrayOf(galleryFile.absolutePath), arrayOf("image/jpeg")
                ) { path, uri -> Log.i(TAG, "JPG scanned: $path -> $uri") }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to save JPG to gallery: ${e.message}")
        }
    }

    private fun fulfillFrameSnapshot(cameraFrame: FrameData, processed: FrameData, traits: PixelTraits?, runEpoch: Long) {
        frameSnapshots.fulfill(accept = { previewEpoch.isCurrent(runEpoch) && !_previewPaused.value }) { owner ->
            val frame = if (owner == "photo_jpg" || owner == "solar_roi" || owner == "solar_center") cameraFrame else processed
            CameraCfaLayout.ownedSnapshot(frame, traits)
        }
    }

    /**
     * Keeps one private copy of the science frame behind the current preview. A save
     * takes its own copy out under the same lock, so a file never mixes two frames.
     * Copying a full sensor frame for every preview frame would cost more than the
     * preview itself, so the copy rate follows a bandwidth budget. A long exposure
     * delivers one frame per exposure and is always copied in full.
     */
    private fun retainDisplayedScienceFrame(frame: FrameData, traits: PixelTraits?, exposureUs: Float,
                                            gain: Float, runEpoch: Long, softwareBin: Int, onDisk: Boolean, qhy: QhyCamera?) {
        if (frame.previewOnly) return
        val bytes = frame.width.toLong() * frame.height * frame.bytesPerPixel
        if (bytes <= 0 || bytes > frame.data.size || (!onDisk && bytes > MAX_DISPLAYED_FRAME_BYTES)) return
        val now = System.currentTimeMillis()
        val intervalMs = (bytes * 1000L / DISPLAYED_FRAME_COPY_BYTES_PER_SECOND)
            .coerceIn(MIN_DISPLAYED_FRAME_COPY_INTERVAL_MS, 1_000L)
        if (now - displayedFrameCopyAtMs < intervalMs) return
        try {
            synchronized(displayedFrameLock) {
                if (!previewEpoch.isCurrent(runEpoch)) return
                displayedFrameCopyAtMs = now
                if (onDisk) {
                    val cacheStartNs = System.nanoTime()
                    try {
                        val file = displayedFrameFile ?: openDisplayedFrameFile().also { displayedFrameFile = it }
                        displayedFrameValid = false
                        displayedFrameBuffer = null
                        file.seek(0)
                        file.write(frame.data, 0, bytes.toInt())
                        file.setLength(bytes)
                    } finally {
                        qhy?.recordFrameCacheIo(System.nanoTime() - cacheStartNs)
                    }
                } else {
                    displayedFrameFile?.close()
                    displayedFrameFile = null
                    val buffer = displayedFrameBuffer
                        ?.takeIf { it.size >= bytes }
                        ?: ByteArray(bytes.toInt()).also { displayedFrameBuffer = it }
                    frame.data.copyInto(buffer, 0, 0, bytes.toInt())
                }
                // The buffer now holds this frame together with the metadata of the
                // same frame. A save that starts after this point sees a consistent
                // image and matching exposure.
                displayedFrameWidth = frame.width
                displayedFrameHeight = frame.height
                displayedFrameFormat = frame.pixelFormat
                displayedFrameId = frame.frameId
                displayedFrameTimestamp = frame.timestamp
                displayedFrameTraits = traits
                displayedFrameExposureUs = exposureUs
                displayedFrameGain = gain
                displayedFrameSoftwareBin = softwareBin
                displayedFrameArrivalMs = System.currentTimeMillis()
                displayedFrameValid = true
            }
        } catch (failure: IOException) {
            FileLogger.w(TAG, "Could not cache current exposure: ${failure.message}")
        } catch (_: OutOfMemoryError) {
            // A still is a convenience; failing to keep the copy only disables it.
        }
    }

    private fun openDisplayedFrameFile(): RandomAccessFile {
        val path = File.createTempFile("current-exposure-", ".raw", app.cacheDir)
        try {
            val file = RandomAccessFile(path, "rw")
            // Android keeps the allocation alive through this descriptor after unlink.
            if (path.delete()) return file
            file.close()
            throw IOException("Could not unlink exposure cache")
        } finally {
            if (path.exists()) path.delete()
        }
    }

    private fun camExposureUs(): Float = cameraManager.activeCamera?.currentExposureUs ?: _exposureUs.value
    private fun camGain(): Float = cameraManager.activeCamera?.currentGain ?: _gain.value

    private fun clearDisplayedScienceFrame() {
        synchronized(displayedFrameLock) {
            displayedFrameValid = false
            displayedFrameBuffer = null
            runCatching { displayedFrameFile?.close() }
            displayedFrameFile = null
            displayedFrameCopyAtMs = 0
        }
    }

    private fun cancelPendingFrameSnapshot(reason: String) {
        val cancelled = frameSnapshots.cancel(reason) ?: return
        FileLogger.i("CaptureSnapshot", "Cancelled reason=$reason owner=${cancelled.owner} phase=${cancelled.phase}")
    }

    private suspend fun awaitFrameSnapshot(timeoutMs: Long = 45_000L, owner: String): FrameData? =
        awaitFrameSnapshotWithTraits(timeoutMs, owner)?.frame

    /**
     * Waits for the science frame behind the visible preview. A still is written from
     * that frame, so the saved image matches what the user was looking at. When no
     * frame has been retained yet, one is awaited and retained.
     *
     * The request is registered with the snapshot queue for the whole write, even
     * when a retained frame is already available. A pending still must stay visible
     * to the other capture paths, which use that queue to refuse a conflicting
     * request.
     */
    private suspend fun awaitDisplayedScienceFrame(
        owner: String,
        write: suspend (DisplayedScienceFrame) -> Unit
    ) {
        // A long exposure delivers its frame only after the shutter closed, so the
        // wait must cover the exposure length.
        val exposureUs = camExposureUs()
        val timeoutMs = (exposureUs / 1000f).toLong().coerceAtLeast(0L) + 45_000L
        var retained: DisplayedScienceFrame? = null
        frameSnapshots.hold(owner, timeoutMs, {
            check(!_cameraCfaApplying.value) { app.getString(R.string.camera_cfa_busy_settings) }
            check(!_previewPaused.value) { app.getString(R.string.capture_snapshot_paused) }
            check(cameraManager.activeCamera?.isCapturing?.value == true) { app.getString(R.string.polar_capture_interrupted) }
            FileLogger.i("CaptureSnapshot", "Waiting owner=$owner timeoutMs=$timeoutMs exposureUs=${_exposureUs.value}")
        }, {
            retained = copyDisplayedFrame(applySoftwareBin = owner != "photo_jpg")
            retained != null
        }) { snapshot ->
            val displayed = if (snapshot != null) {
                DisplayedScienceFrame(snapshot.frame, snapshot.traits, camExposureUs(), camGain(),
                    System.currentTimeMillis())
            } else {
                retained
            } ?: return@hold
            write(displayed)
        }
    }

    /**
     * Takes a private copy of the retained frame under the same lock the preview
     * thread uses, so the bytes and the metadata always belong to the same frame.
     */
    private fun copyDisplayedFrame(applySoftwareBin: Boolean): DisplayedScienceFrame? {
        return synchronized(displayedFrameLock) {
            val format = displayedFrameFormat ?: return@synchronized null
            val bytes = displayedFrameWidth.toLong() * displayedFrameHeight * format.bytesPerPixel
            if (!displayedFrameValid || bytes <= 0 || bytes > Int.MAX_VALUE) return@synchronized null
            val canonical = try {
                val disk = displayedFrameFile
                val buffer = displayedFrameBuffer ?: disk?.let {
                    ByteArray(bytes.toInt()).also { data ->
                        it.seek(0)
                        it.readFully(data)
                    }
                } ?: return@synchronized null
                val raw = FrameData(buffer, displayedFrameWidth, displayedFrameHeight, format,
                    displayedFrameId, displayedFrameTimestamp)
                val binned = if (applySoftwareBin)
                    softwareBinning.apply(raw, displayedFrameTraits, bin = displayedFrameSoftwareBin) else raw
                try {
                    if (disk != null && binned === raw) CameraCfaLayout.canonicalOwned(raw, displayedFrameTraits)
                    else CameraCfaLayout.ownedSnapshot(binned, displayedFrameTraits)
                }
                finally { if (binned !== raw) softwareBinning.release(binned.data) }
            } catch (failure: IOException) {
                throw IOException("Could not read current exposure", failure)
            } catch (oom: OutOfMemoryError) {
                if (displayedFrameFile != null) throw oom
                return@synchronized null
            }
            DisplayedScienceFrame(
                frame = canonical.frame,
                traits = canonical.traits,
                exposureUs = displayedFrameExposureUs,
                gain = displayedFrameGain,
                arrivalMs = displayedFrameArrivalMs)
        }
    }

    /** A save notice is shown once and then removed on its own. */
    private fun showCaptureNotice(message: String) {
        _captureNotice.value = message
        captureNoticeJob?.cancel()
        captureNoticeJob = viewModelScope.launch {
            delay(CAPTURE_NOTICE_MS)
            _captureNotice.value = ""
        }
    }

    private suspend fun awaitFrameSnapshotWithTraits(timeoutMs: Long = 45_000L, owner: String): CameraCfaLayout.Snapshot? =
        frameSnapshots.await(owner, timeoutMs) {
            check(!_cameraCfaApplying.value) { app.getString(R.string.camera_cfa_busy_settings) }
            check(!_previewPaused.value) { app.getString(R.string.capture_snapshot_paused) }
            check(cameraManager.activeCamera?.isCapturing?.value == true) { app.getString(R.string.polar_capture_interrupted) }
            FileLogger.i("CaptureSnapshot", "Waiting owner=$owner timeoutMs=$timeoutMs exposureUs=${_exposureUs.value}")
        }

    private fun rejectPolarCapture(reason: String, messageId: Int): Nothing {
        FileLogger.w("PolarCapture", "Preflight blocked reason=$reason snapshot=${frameSnapshots.currentState} " +
            "captureOwned=${primaryCaptureOwner.get() != null} pendingSettings=${pendingCaptureChanges.get()} " +
            "previewPaused=${_previewPaused.value} capturing=${cameraManager.activeCamera?.isCapturing?.value}")
        error(app.getString(messageId))
    }

    private fun updateFps() {
        frameCount++
        val now = System.nanoTime()
        val elapsed = (now - fpsTimestamp) / 1_000_000_000.0
        if (elapsed >= 1.0) {
            _fps.value = (frameCount / elapsed).toFloat()
            frameCount = 0
            fpsTimestamp = now
        }
    }

    private fun startExposureTimer() {
        exposureTimerJob?.cancel()
        lastFrameArrivalMs = System.currentTimeMillis()
        exposureTimerJob = viewModelScope.launch {
            try {
                while (true) {
                    val expUs = _exposureUs.value

                    val expMs = expUs / 1000f
                    if (expMs >= 1000f) {
                        val elapsed = System.currentTimeMillis() - lastFrameArrivalMs
                        val remaining = (expMs - elapsed).coerceAtLeast(0f)
                        val fraction = (elapsed / expMs).coerceIn(0f, 1f)
                        _exposureProgressFraction.value = fraction
                        _exposureCountdown.value = remaining / 1000f
                    } else {
                        _exposureProgressFraction.value = 0f
                        _exposureCountdown.value = 0f
                    }
                    kotlinx.coroutines.delay(100)
                }
            } catch (_: kotlinx.coroutines.CancellationException) { }
        }
    }

    private fun stopExposureTimer() {
        exposureTimerJob?.cancel()
        exposureTimerJob = null
        _exposureProgressFraction.value = 0f
        _exposureCountdown.value = 0f
    }

    internal fun onFrameArrived() {
        lastFrameArrivalMs = System.currentTimeMillis()
    }
}
