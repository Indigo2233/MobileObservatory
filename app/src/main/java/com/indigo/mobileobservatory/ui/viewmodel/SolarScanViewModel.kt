package com.indigo.mobileobservatory.ui.viewmodel

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.os.Environment
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.media.MediaUsageRegistry
import com.indigo.mobileobservatory.media.SolarPngGallery
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.PrecisionGotoMath
import com.indigo.mobileobservatory.mount.SolarSweepControl
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import com.indigo.mobileobservatory.recording.MediaCategory
import com.indigo.mobileobservatory.recording.MediaLibrary
import com.indigo.mobileobservatory.recording.SERReader
import com.indigo.mobileobservatory.recording.VideoFileInfo
import com.indigo.mobileobservatory.sequence.SequenceEphemeris
import com.indigo.mobileobservatory.solar.SolarOutputProduct
import com.indigo.mobileobservatory.solar.SolarLineSeed
import com.indigo.mobileobservatory.solar.SolarBandingAxis
import com.indigo.mobileobservatory.solar.SolarCorrectionReport
import com.indigo.mobileobservatory.solar.SolarDisplayTone
import com.indigo.mobileobservatory.solar.SolarMemorySampleSummary
import com.indigo.mobileobservatory.solar.SolarReconstructionSettings
import com.indigo.mobileobservatory.solar.SolarScanConfiguration
import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarScanLegRecord
import com.indigo.mobileobservatory.solar.SolarScanPhase
import com.indigo.mobileobservatory.solar.SolarScanRepository
import com.indigo.mobileobservatory.solar.SolarScanTaskRecord
import com.indigo.mobileobservatory.solar.SolarScanNative
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarSlitModeRecord
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import com.indigo.mobileobservatory.solar.SolarSourceDispositionState
import com.indigo.mobileobservatory.solar.SolarSourceIdentity
import com.indigo.mobileobservatory.solar.SolarSpectrumAnalysis
import com.indigo.mobileobservatory.solar.SolarSourcePolicy
import com.indigo.mobileobservatory.solar.SolarReconstructionSummary
import com.indigo.mobileobservatory.solar.SolarNativeObserver
import com.indigo.mobileobservatory.solar.NativeSolarAnalysis
import com.indigo.mobileobservatory.solar.NativeSolarPreview
import com.indigo.mobileobservatory.solar.SolarRoi
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SOLAR_REPEAT_SWEEP_COUNTS
import com.indigo.mobileobservatory.solar.findSolarCenter
import com.indigo.mobileobservatory.solar.reverseSolar
import com.indigo.mobileobservatory.util.FileLogger
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

internal enum class SolarHistoryAction { TRASH, RESTORE, DELETE }

internal const val SOLAR_MOUNT_TEST_MS = 10_000L

data class SolarScanUiState(
    val files: List<VideoFileInfo> = emptyList(),
    val selectedFile: File? = null,
    val preview: Bitmap? = null,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val analysis: SolarSpectrumAnalysis? = null,
    val lineSeed: SolarLineSeed? = null,
    val configuration: SolarScanConfiguration,
    val reconstructionSettings: SolarReconstructionSettings = SolarReconstructionSettings(),
    val runs: List<SolarScanTaskRecord> = emptyList(),
    val trashedRuns: List<SolarScanTaskRecord> = emptyList(),
    val historyUpdating: Boolean = false,
    val historyMessage: String? = null,
    val busy: Boolean = false,
    val progress: Float = 0f,
    val phase: SolarScanPhase = SolarScanPhase.IDLE,
    val currentLeg: Int = 0,
    val totalLegs: Int = 0,
    val currentDirection: SolarScanDirection? = null,
    val completedLegs: Int = 0,
    val hardwareActive: Boolean = false,
    val mountTesting: Boolean = false,
    val appTimedSweep: Boolean = false,
    val trialMoving: Boolean = false,
    val manualTrialPreparing: Boolean = false,
    val manualTrialRecording: Boolean = false,
    val lastManualTrialFile: File? = null,
    val slitMode: SolarSlitMode = SolarSlitMode.OFF,
    val slitTracking: SolarSlitModeRecord? = null,
    val slitHistory: List<SolarSlitReport> = emptyList(),
    val message: String? = null,
    val lastReconstruction: SolarScanTaskRecord? = null
)

private data class RecordedSolarLeg(
    val sweep: SolarCapturedSweep,
    val slitTracking: SolarSlitModeRecord,
    val slitReports: List<SolarSlitReport>
)

internal fun isCurrentSolarPreview(
    selected: File?,
    requested: File,
    jobActive: Boolean,
    generation: Long,
    currentGeneration: Long
): Boolean = jobActive &&
    generation == currentGeneration &&
    selected?.absoluteFile == requested.absoluteFile

internal class SolarReconstructionSettingsSession(
    initial: SolarReconstructionSettings,
    private val persist: (SolarReconstructionSettings) -> Unit
) {
    private var draft = initial

    @Synchronized
    fun edit(transform: (SolarReconstructionSettings) -> SolarReconstructionSettings):
        SolarReconstructionSettings {
        draft = transform(draft)
        return draft
    }

    @Synchronized
    fun markUsed(settings: SolarReconstructionSettings): SolarReconstructionSettings {
        draft = settings
        persist(settings)
        return draft
    }
}

class SolarScanViewModel(application: Application) : AndroidViewModel(application) {
    private val recordingsDir = application.getExternalFilesDir("recordings")?.apply { mkdirs() }
    private val capturesDir = application.getExternalFilesDir("captures")?.apply { mkdirs() }
    private val preferences = application.getSharedPreferences("solar_scan", Application.MODE_PRIVATE)
    private val repository = if (recordingsDir != null && capturesDir != null &&
        recordingsDir.isDirectory && capturesDir.isDirectory
    ) SolarScanRepository(
        recordingsDir,
        capturesDir,
        recoveryPermits = File(application.filesDir, "solar-disposition")
    ) else null
    private val initialConfiguration = loadConfiguration() ?: defaultConfiguration()
    private val initialReconstruction = loadReconstructionSettings()
    private val reconstructionSettingsSession = SolarReconstructionSettingsSession(
        initialReconstruction,
        ::saveReconstructionSettings
    )
    private val preparedConfiguration = initialConfiguration.copy(
        products = initialReconstruction.products
    )
    private val _state = MutableStateFlow(
        SolarScanUiState(
            configuration = preparedConfiguration,
            reconstructionSettings = initialReconstruction,
            message = if (repository == null) application.getString(
                R.string.solar_scan_message_storage_unavailable
            ) else null
        )
    )
    val state: StateFlow<SolarScanUiState> = _state.asStateFlow()
    private var operation: Job? = null
    private var previewOperation: Job? = null
    private val previewGeneration = AtomicLong()
    private var trialFinish: CompletableDeferred<Unit>? = null
    private var calibratedSetup: SolarCaptureSetup? = null
    private val _trials = MutableStateFlow<List<SolarCapturedSweep>>(emptyList())
    internal val trials = _trials.asStateFlow()

    fun setSlitMode(mode: SolarSlitMode) {
        _state.update {
            if (it.busy || it.slitMode == mode) it
            else it.copy(slitMode = mode, slitTracking = null, slitHistory = emptyList())
        }
    }

    private fun publishSlit(report: SolarSlitReport, tracking: SolarSlitModeRecord? = null) {
        _state.update { it.copy(slitTracking = tracking, slitHistory = it.slitHistory + report) }
    }

    internal fun startTrial(camera: CameraViewModel, direction: MountDirection) {
        if (_state.value.busy || operation?.isCompleted == false || repository == null) return
        val finish = CompletableDeferred<Unit>()
        trialFinish = finish
        launchHardware(1) { observer, _ ->
            _state.update { it.copy(currentDirection = direction.scanDirection()) }
            val key = camera.solarCaptureKey()
            camera.withSolarMount { mount ->
                _state.update { it.copy(appTimedSweep = mount.sweepControl == SolarSweepControl.APP) }
                val setup = SolarCaptureSetup(key, mount.revision, mount.rate, mount.pier, mount.sweepControl)
                if (calibratedSetup != setup) _trials.value = emptyList()
                calibratedSetup = setup
                val result = SolarHardwareCapture(camera, setup, mount, ::inspectSweepSpectrum).capture(
                    direction, null, finish,
                    onMoving = { _state.update { it.copy(trialMoving = true, phase = SolarScanPhase.RECORDING) } },
                    onSettling = { _state.update { it.copy(trialMoving = false, phase = SolarScanPhase.SETTLING) } },
                    onChecking = { _state.update { it.copy(phase = SolarScanPhase.ANALYZING) } }
                )
                currentCoroutineContext().ensureActive()
                if (_state.value.slitMode != SolarSlitMode.OFF) {
                    val profile = result.slitProfile(observer)
                    publishSlit(profile.report(0, direction, profile, SolarSlitStatus.REFERENCE)
                        .copy(sourceName = result.file.name))
                }
                _trials.update { previous -> previous.filter { it.motion.direction != direction } + result }
                _state.update { it.copy(completedLegs = 1) }
            }
            getApplication<Application>().getString(R.string.solar_hardware_trial_saved)
        }
    }

    internal fun testMountMotion(camera: CameraViewModel, direction: MountDirection) {
        require(direction == MountDirection.EAST || direction == MountDirection.WEST)
        if (_state.value.manualTrialPreparing || camera.mountBusy.value || camera.mountMotionState.value.isActive) return
        launchHardware(0, mountTest = true) { _, _ ->
            val app = getApplication<Application>()
            val directionLabel = app.getString(if (direction == MountDirection.WEST) R.string.solar_mount_test_west
                else R.string.solar_mount_test_east)
            var result = ""
            camera.withSolarMount { mount ->
                _state.update { it.copy(appTimedSweep = mount.sweepControl == SolarSweepControl.APP) }
                mount.prepare()
                val start = mount.read()
                val duration = runTimedSolarSweep(
                    mount, direction, SOLAR_MOUNT_TEST_MS, finishTrial = null, elapsedRealtime = SystemClock::elapsedRealtime,
                    message = { app.getString(it) }, beforeStart = {},
                    onMoving = { _state.update { it.copy(message = directionLabel) } }, monitorMotion = {}
                )
                _state.update { it.copy(phase = SolarScanPhase.SETTLING, message = null) }
                check(awaitSolarMountStop(mount)) { app.getString(R.string.solar_trial_stop_unconfirmed) }
                val distance = PrecisionGotoMath.angularSeparationDeg(start, mount.read()) * 3_600.0
                FileLogger.i("SolarScan", "Mount test: direction=$direction rate=R${mount.rate.mountRate.index} " +
                    "control=${mount.sweepControl} durationMs=$duration travelArcsec=$distance")
                result = app.getString(R.string.solar_mount_test_result, directionLabel, mount.rate.mountRate.index,
                    duration / 1_000.0, distance)
            }
            result
        }
    }

    internal fun centerSun(camera: CameraViewModel) {
        if (_state.value.manualTrialPreparing || camera.mountBusy.value || camera.mountMotionState.value.isActive) return
        launchHardware(0) { _, _ ->
            val app = getApplication<Application>()
            val key = camera.solarCaptureKey()
            val source = File.createTempFile("solar-center-", ".ser", app.cacheDir)
            try {
                camera.withSolarMount { mount ->
                    mount.prepare()
                    _state.update { it.copy(appTimedSweep = mount.sweepControl == SolarSweepControl.APP,
                        phase = SolarScanPhase.MOVING_TO_START,
                        message = app.getString(R.string.solar_center_find_limbs)) }
                    val origin = SolarPoint.from(mount.read(), Instant.now())
                    suspend fun offset(): SolarPoint = SolarPoint.from(mount.read(), Instant.now()).let {
                        SolarPoint(it.west - origin.west, it.north - origin.north)
                    }.also {
                        if (abs(it.west) > 2_650 || abs(it.north) > 750)
                            throw SolarSweepFailure(R.string.solar_center_limit)
                    }
                    val speed = mutableMapOf<MountDirection, Double>()
                    val positioning = mount.copy(start = mount.startPositioning)
                    val located = withTimeoutOrNull(240_000) {
                        findSolarCenter(::offset, move = { direction, distance ->
                            val ra = direction == MountDirection.WEST || direction == MountDirection.EAST
                            val sign = if (direction == MountDirection.WEST || direction == MountDirection.NORTH) 1 else -1
                            fun axis(point: SolarPoint) = if (ra) point.west else point.north
                            val start = axis(offset())
                            var remaining = distance
                            for (attempt in 0..9) {
                                if (abs(remaining) <= 12.0) break
                                check(camera.solarCaptureKey() == key)
                                val actualDirection = if (remaining > 0) direction else when (direction) {
                                    MountDirection.EAST -> MountDirection.WEST
                                    MountDirection.WEST -> MountDirection.EAST
                                    MountDirection.NORTH -> MountDirection.SOUTH
                                    MountDirection.SOUTH -> MountDirection.NORTH
                                }
                                val before = axis(offset())
                                val estimate = speed[actualDirection]
                                val ms = (abs(remaining) / (estimate ?: 0.35)).roundToInt()
                                    .coerceIn(30, if (estimate == null) 240 else 1_600)
                                val elapsed = runTimedSolarSweep(positioning, actualDirection, ms.toLong(), null,
                                    SystemClock::elapsedRealtime, { app.getString(it) }, {}, {},
                                    monitorMotion = {
                                        while (true) {
                                            offset()
                                            delay(100)
                                        }
                                    })
                                check(awaitSolarMountStop(mount)) { app.getString(R.string.solar_trial_stop_unconfirmed) }
                                val after = axis(offset())
                                val moved = (after - before) * sign * if (remaining > 0) 1 else -1
                                if (moved < -8.0 || (attempt >= 2 && moved < 1.0))
                                    throw SolarSweepFailure(R.string.solar_center_no_motion)
                                if (moved >= 3.0) speed[actualDirection] = moved / elapsed.coerceAtLeast(1)
                                remaining = distance - (after - start) * sign
                            }
                            if (abs(remaining) > 20.0) throw SolarSweepFailure(R.string.solar_center_no_motion)
                        }, sample = { camera.readSolarChord(key, source) }, onDeclination = {
                            _state.update { it.copy(message = app.getString(R.string.solar_center_find_dec)) }
                        })
                        true
                    }
                    if (located != true) throw SolarSweepFailure(R.string.solar_center_limit)
                    currentCoroutineContext().ensureActive()
                    check(camera.solarCaptureKey() == key)
                    calibratedSetup = null
                    _trials.value = emptyList()
                    mount.syncSun()
                }
            } finally {
                source.delete()
            }
            app.getString(R.string.solar_center_synced)
        }
    }

    internal fun finishTrial() {
        if (_state.value.trialMoving) {
            trialFinish?.complete(Unit)
            _state.update { it.copy(trialMoving = false) }
        }
    }

    internal fun prepareManualTrial() {
        if (_state.value.busy || operation?.isCompleted == false || repository == null) return
        _state.update { it.copy(manualTrialPreparing = true) }
    }

    internal fun leaveManualTrialPreparation() {
        _state.update { it.copy(manualTrialPreparing = false) }
    }

    internal fun holdTrialMove(camera: CameraViewModel, direction: MountDirection, token: String, manual: Boolean) {
        val current = _state.value
        val allowed = if (manual) current.manualTrialPreparing || current.manualTrialRecording
            else !current.busy && !current.manualTrialPreparing
        if (allowed) camera.holdSolarManualMove(direction, token, raOnly = current.manualTrialRecording)
    }

    internal fun startManualTrialRecording(camera: CameraViewModel) {
        if (!_state.value.manualTrialPreparing || _state.value.busy || operation?.isCompleted == false ||
            repository == null || camera.mountBusy.value || camera.mountMotionState.value.isActive
        ) return
        val finish = CompletableDeferred<Unit>()
        trialFinish = finish
        launchHardware(1, manualTrial = true) { _, _ ->
            currentCoroutineContext().ensureActive()
            val key = camera.solarCaptureKey()
            val recording = camera.withSolarCapture {
                val recording = camera.startSolarSer(key, measureTiming = false)
                FileLogger.i("SolarScan", "Manual trial recording opened: ${recording.file.name}")
                awaitManualSolarTrial(finish,
                    onReady = { _state.update { it.copy(manualTrialRecording = true, phase = SolarScanPhase.RECORDING) } },
                    checkRecording = { camera.checkSolarSer(recording, key) },
                    closeRecording = {
                        _state.update { it.copy(manualTrialRecording = false) }
                        camera.finishSolarSer(recording)
                    }
                )
                recording
            }
            currentCoroutineContext().ensureActive()
            val app = getApplication<Application>()
            check(SERReader(recording.file).use { it.open() }) {
                app.getString(R.string.solar_manual_trial_unreadable, recording.file.name)
            }
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(lastManualTrialFile = recording.file, completedLegs = 1) }
            app.getString(R.string.solar_manual_trial_saved, recording.file.name)
        }
    }

    internal fun finishManualTrial() {
        if (_state.value.manualTrialRecording && trialFinish?.complete(Unit) == true) {
            _state.update { it.copy(manualTrialRecording = false, phase = SolarScanPhase.COMMITTING) }
        }
    }

    internal fun startReciprocating(camera: CameraViewModel, count: Int, deleteSerAfterReconstruction: Boolean) {
        val current = _state.value
        if (current.busy || operation?.isCompleted == false) return
        if (!checkReconstructionSettings(current.reconstructionSettings)) return
        val setup = calibratedSetup ?: return
        val pair = _trials.value
        if (count !in SOLAR_REPEAT_SWEEP_COUNTS || pair.size != 2 || !pair[0].motion.pairsWith(pair[1].motion)) return
        val repository = repository ?: return
        val sourcePolicy = if (deleteSerAfterReconstruction) SolarSourcePolicy.DELETE_AFTER_COMMIT else SolarSourcePolicy.KEEP
        val settings = current.reconstructionSettings.let {
            if (deleteSerAfterReconstruction) it.copy(products = it.products + SolarOutputProduct.SAMPLED_FITS) else it
        }
        val baseConfiguration = current.configuration
        launchHardware(count) { observer, probePositionUncertain ->
            val key = camera.solarCaptureKey()
            val captures = mutableListOf<RecordedSolarLeg>()
            camera.withSolarMount { mount ->
                check(setup == SolarCaptureSetup(key, mount.revision, mount.rate, mount.pier, mount.sweepControl)) {
                    "The capture or mount configuration changed. Repeat both trials."
                }
                check(mount.sweepControl != SolarSweepControl.APP || current.slitMode != SolarSlitMode.AUTO) {
                    getApplication<Application>().getString(R.string.solar_trial_app_timing_slit_mode)
                }
                check(current.slitMode == SolarSlitMode.AUTO || pair[0].motion.canReturnTo(pair[1].motion) &&
                    pair[1].motion.canReturnTo(pair[0].motion)) {
                    getApplication<Application>().getString(R.string.solar_trial_pair_time)
                }
                _state.update { it.copy(appTimedSweep = mount.sweepControl == SolarSweepControl.APP) }
                val position = SolarPoint.from(mount.read(), Instant.now())
                val startingTrial = checkNotNull(pair.find { it.motion.matchesStart(position) }) {
                    "Manually return to either calibrated starting position."
                }
                if (current.slitMode == SolarSlitMode.AUTO)
                    SolarSlitMotion.requireProbeStart(position, startingTrial.motion)
                var next = startingTrial.motion.direction
                val capture = SolarHardwareCapture(camera, setup, mount, ::inspectSweepSpectrum)
                val reserve = pair.maxOf { it.file.length() }
                check(reserve > 0 && pair.all { it.file.isFile }) {
                    "Both calibration SER recordings must still be available."
                }
                val extraSweeps = if (current.slitMode == SolarSlitMode.AUTO) 2 else 0
                check(checkNotNull(recordingsDir).usableSpace / reserve / 2 >= count + extraSweeps) {
                    "Insufficient space for the requested SER recordings."
                }
                suspend fun record(direction: MountDirection): SolarCapturedSweep {
                    val motion = pair.first { it.motion.direction == direction }.motion
                    val returnStart = pair.first { it.motion.direction != direction }.motion.start
                    _state.update { it.copy(phase = SolarScanPhase.RECORDING, currentDirection = direction.scanDirection()) }
                    return capture.capture(direction, motion, null, onMoving = {},
                        onSettling = { _state.update { it.copy(phase = SolarScanPhase.SETTLING) } },
                        onChecking = { _state.update { it.copy(phase = SolarScanPhase.ANALYZING) } },
                        targetWest = if (current.slitMode == SolarSlitMode.AUTO) motion.end.west else returnStart.west)
                }
                val pendingReports = mutableListOf<SolarSlitReport>()
                val slit = if (current.slitMode == SolarSlitMode.OFF) null else SolarSlitSession(
                    current.slitMode,
                    pair.associate { it.motion.direction to it.slitProfile(observer) },
                    SolarSlitMotion(mount, onProbePositionUncertain = probePositionUncertain::set) {
                        check(camera.solarCaptureKey() == key)
                    },
                    observer
                ) { report, tracking ->
                    pendingReports += report
                    publishSlit(report, tracking)
                }
                if (current.slitMode == SolarSlitMode.AUTO) {
                    _state.update { it.copy(currentLeg = 0) } // The qualification pair is outside the requested count.
                    checkNotNull(slit).qualify(next, pair.first { it.motion.direction == next }, ::record)
                }
                repeat(count) { index ->
                    val trial = pair.first { it.motion.direction == next }
                    _state.update { it.copy(currentLeg = index + 1) }
                    val sweep = record(next)
                    val tracking = slit?.finishLeg(index + 1, sweep, trial, finalLeg = index + 1 == count)
                        ?: SolarSlitModeRecord()
                    // Qualification reports belong to the first formal sweep.
                    captures += RecordedSolarLeg(sweep, tracking, pendingReports.toList())
                    pendingReports.clear()
                    _state.update { it.copy(completedLegs = captures.size) }
                    next = next.reverseSolar()
                }
            }
            val config = baseConfiguration.copy(
                exposureUs = key.exposureUs.roundToInt().toLong().coerceAtLeast(1),
                roi = SolarRoi(key.roi.x, key.roi.y, key.width, key.height),
                pixelBytes = key.format.bytesPerPixel,
                legCount = 1,
                continuous = false,
                sourcePolicy = sourcePolicy,
                products = settings.products
            )
            val app = getApplication<Application>()
            val batchId = repository.newTaskId()
            reconstructionSettingsSession.markUsed(current.reconstructionSettings)
            var galleryFailures = 0
            var deletionFailures = 0
            captures.forEachIndexed { index, (sweep, slitTracking, slitReports) ->
                currentCoroutineContext().ensureActive()
                val number = index + 1
                val direction = sweep.motion.direction.scanDirection()
                _state.update {
                    it.copy(phase = SolarScanPhase.RECONSTRUCTING, currentLeg = number, currentDirection = direction)
                }
                val taskId = repository.newTaskId(sweep.startedAt)
                val staging = repository.createStaging(taskId)
                try {
                    val legSettings = settings.copy(flipVertical = settings.flipVertical xor direction.flipVertical)
                    val output = File(staging, "products").apply { mkdirs() }
                    val leg = MediaUsageRegistry.acquire(sweep.file, waitForExclusive = false).use {
                        check(sweep.file.length() == sweep.sourceBytes && sweep.file.lastModified() == sweep.sourceModified) {
                            "The recorded SER changed after validation."
                        }
                        val identity = SolarSourceIdentity.of(sweep.file)
                        val memoryTrace = ReconstructionMemoryTrace(::readSystemMemoryHeadroom)
                        val native = SolarScanNative.reconstruct(sweep.file, output, legSettings,
                            memoryTrace.nativeHeadroomBytes(), useChineseWarnings(), object : SolarNativeObserver by observer {
                                override fun onProgress(value: Float) {
                                    memoryTrace.sampleFromProgress()
                                    _state.update { it.copy(progress = (index + value) / count) }
                                }
                            })
                        SolarScanLegRecord(number, direction, identity, sweep.coverage.frames, 0,
                            native.toDomain(sweep.file, legSettings, memoryTrace.summary()),
                            SolarSourceDispositionState.KEPT, analysis = sweep.analysis, reconstructionSettings = legSettings,
                            slitReports = slitReports, slitTracking = slitTracking)
                    }
                    val motion = sweep.motion
                    val coverage = sweep.coverage
                    File(staging, "coverage.txt").writeText(
                        "${sweep.file.name} ${motion.direction} ${motion.motionMs} ms control=${setup.sweepControl} " +
                            "start=${motion.start} end=${motion.end} " +
                            "diskFrames=[${coverage.firstDiskFrame},${coverage.endDiskFrame}) " +
                            "diskCrossingMs=${sweep.timing.diskCrossingMs} fps=${sweep.timing.framesPerSecond} " +
                            "left=${coverage.leftMargin} px right=${coverage.rightMargin} px weakFrames=${coverage.weakFrames}",
                        Charsets.UTF_8
                    )
                    currentCoroutineContext().ensureActive()
                    _state.update { it.copy(phase = SolarScanPhase.COMMITTING) }
                    val start = motion.start.endpoint(sweep.startedAt)
                    val end = motion.end.endpoint(sweep.startedAt.plusMillis(motion.motionMs))
                    val legConfig = config.copy(
                        endpointA = if (direction == SolarScanDirection.A_TO_B) start else end,
                        endpointB = if (direction == SolarScanDirection.A_TO_B) end else start,
                        scanDurationMs = motion.motionMs,
                        diskCrossingMs = sweep.timing.diskCrossingMs,
                        frameRate = sweep.timing.framesPerSecond
                    )
                    var committed = repository.commit(staging, taskId, SolarScanTaskRecord(
                        taskId, sweep.startedAt.toString(), Instant.now().toString(),
                        app.getString(R.string.solar_hardware_leg_result, number, count), legConfig, sweep.analysis, settings,
                        listOf(leg), sourcePolicy, leg.reconstruction?.warnings.orEmpty(),
                        staging, batchId = batchId
                    )).record
                    if (deleteSerAfterReconstruction) {
                        val job = currentCoroutineContext()
                        committed = repository.disposeCommittedSources(
                            committed,
                            dispositionWarnings = { legs ->
                                if (legs.any { it.sourceDisposition == SolarSourceDispositionState.FAILED })
                                    listOf(app.getString(R.string.solar_scan_warning_source_disposition_failed))
                                else emptyList()
                            },
                            commitDisposition = { delete -> job.ensureActive(); delete() },
                            checkActive = { job.ensureActive() }
                        )
                        if (committed.legs.single().sourceDisposition != SolarSourceDispositionState.DELETED) deletionFailures++
                    }
                    galleryFailures += exportCommittedPngs(committed)
                } finally {
                    staging.deleteRecursively()
                }
            }
            val message = reconstructionSavedMessage(galleryFailures)
            if (deletionFailures == 0) message
            else "$message\n${app.getString(R.string.solar_hardware_ser_delete_failed, deletionFailures)}"
        }
    }

    private suspend fun exportCommittedPngs(record: SolarScanTaskRecord): Int {
        val app = getApplication<Application>()
        val job = currentCoroutineContext()
        var failures = 0
        for (leg in record.legs) {
            val result = leg.reconstruction ?: continue
            for (product in SolarOutputProduct.entries) {
                if (product == SolarOutputProduct.LINEAR_FITS || product == SolarOutputProduct.SAMPLED_FITS) continue
                val file = result.pathFor(product)?.let(::File) ?: continue
                job.ensureActive()
                try {
                    SolarPngGallery.save(app, file) { job.ensureActive() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failures++
                    FileLogger.e("SolarScan", "Failed to export ${file.name} to the system gallery", error)
                }
            }
        }
        return failures
    }

    private fun reconstructionSavedMessage(galleryFailures: Int): String {
        val app = getApplication<Application>()
        val saved = app.getString(R.string.solar_scan_message_saved)
        return if (galleryFailures == 0) saved
        else "$saved\n${app.getString(R.string.solar_gallery_failed_count, galleryFailures)}"
    }

    private fun inspectSweepSpectrum(file: File, observer: SolarNativeObserver): SolarSpectrumAnalysis =
        SolarScanNative.analyze(file, observer).toDomain().also {
            check(it.confidence > 0.0) { "Could not confirm the spectral line in the SER recording." }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun launchHardware(count: Int, manualTrial: Boolean = false, mountTest: Boolean = false,
        run: suspend (SolarNativeObserver, AtomicBoolean) -> String) {
        if (_state.value.busy || operation?.isCompleted == false || (!mountTest && repository == null)) return
        _state.update { it.copy(busy = true, hardwareActive = true, mountTesting = mountTest, message = null, progress = 0f,
            phase = SolarScanPhase.PREFLIGHT, currentLeg = 1, totalLegs = count, completedLegs = 0,
            currentDirection = null, slitTracking = it.slitTracking.takeIf { mountTest },
            slitHistory = if (mountTest) it.slitHistory else emptyList(),
            lastManualTrialFile = it.lastManualTrialFile.takeIf { mountTest },
            manualTrialPreparing = false, manualTrialRecording = false) }
        operation = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            val job = checkNotNull(coroutineContext[Job])
            val app = getApplication<Application>()
            // STOP may cancel the mount owner and the observer through separate jobs.
            val probePositionUncertain = AtomicBoolean(false)
            fun failureMessage(message: String) = if (probePositionUncertain.get())
                "$message\n${app.getString(R.string.solar_slit_check_position_hint)}" else message
            try {
                if (!mountTest) startupMaintenance.join()
                val message = run(operationObserver(job) { }, probePositionUncertain)
                _state.update { it.copy(phase = SolarScanPhase.COMPLETED, message = message, progress = 1f) }
            } catch (_: CancellationException) {
                _state.update { it.copy(phase = SolarScanPhase.CANCELLED,
                    message = failureMessage(app.getString(if (mountTest) R.string.solar_mount_test_cancelled
                        else R.string.solar_hardware_cancelled))) }
            } catch (error: Exception) {
                FileLogger.e("SolarScan", when {
                    mountTest -> "Mount test failed"
                    manualTrial -> "Manual trial failed"
                    else -> "Timed scan failed"
                }, error)
                val reason = when (error) {
                    is SolarSweepFailure -> app.getString(error.messageRes, *error.details)
                    is SolarSlitMotionFailure -> app.getString(error.reason)
                    else -> error.message.orEmpty()
                }
                val message = when {
                    mountTest -> app.getString(R.string.solar_mount_test_failed, reason)
                    (error as? SolarSweepFailure)?.offerManual == true -> reason
                    manualTrial -> app.getString(R.string.solar_trial_manual_failed, reason)
                    else -> app.getString(R.string.solar_hardware_failed, reason)
                }
                _state.update { it.copy(phase = if (job.isActive) SolarScanPhase.FAILED else SolarScanPhase.CANCELLED,
                    message = failureMessage(message)) }
            } finally {
                try {
                    if (!mountTest) runCatching { refreshInternal() }
                } finally {
                    trialFinish = null
                    _state.update { it.copy(busy = false, hardwareActive = false, mountTesting = false,
                        appTimedSweep = false, trialMoving = false,
                        manualTrialRecording = false) }
                }
            }
        }
    }

    private val startupMaintenance = viewModelScope.launch(Dispatchers.IO) {
        val repository = repository ?: return@launch
        runCatching {
            repository.cleanupIncompleteSources()
            repository.recoverStaging()
            repository.cleanOrphanedRecoveryPermits(
                storageMounted = {
                    Environment.getExternalStorageState(checkNotNull(capturesDir)) == Environment.MEDIA_MOUNTED
                },
                activeTaskId = { null }
            )
            repository.reconcilePendingDispositions()
            refreshInternal()
        }.onFailure { error ->
            FileLogger.e("SolarScan", "Startup maintenance failed", error)
            _state.update {
                it.copy(
                    message = getApplication<Application>().getString(
                        R.string.solar_scan_message_maintenance_failed,
                        error.message.orEmpty()
                    )
                )
            }
        }
    }

    fun refresh() {
        if (_state.value.busy) return
        viewModelScope.launch(Dispatchers.IO) { refreshInternal() }
    }

    internal fun updateHistory(ids: List<String>, action: SolarHistoryAction) {
        val repository = repository ?: return
        if (ids.isEmpty() || _state.value.busy || _state.value.historyUpdating) return
        _state.update { it.copy(historyUpdating = true, historyMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                startupMaintenance.join()
                val changed = ids.distinct().filter { id ->
                    runCatching {
                        when (action) {
                            SolarHistoryAction.TRASH -> repository.trashResult(id)
                            SolarHistoryAction.RESTORE -> repository.restoreResult(id)
                            SolarHistoryAction.DELETE -> repository.deleteTrashedResult(id)
                        }
                    }.onFailure { FileLogger.e("SolarScan", "History update failed for $id", it) }
                        .getOrDefault(false)
                }.toSet()
                refreshInternal()
                val remaining = ids.distinct().size - changed.size
                val message = getApplication<Application>().getString(
                    if (remaining > 0) R.string.solar_history_partial
                    else when (action) {
                        SolarHistoryAction.TRASH -> R.string.solar_history_trashed
                        SolarHistoryAction.RESTORE -> R.string.solar_history_restored
                        SolarHistoryAction.DELETE -> R.string.solar_history_deleted
                    },
                    changed.size, remaining
                )
                _state.update {
                    it.copy(
                        historyMessage = message,
                        lastReconstruction = it.lastReconstruction?.takeUnless { run ->
                            action != SolarHistoryAction.RESTORE && run.id in changed
                        }
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                FileLogger.e("SolarScan", "Could not refresh solar history", error)
                _state.update { it.copy(historyMessage = getApplication<Application>().getString(R.string.solar_history_failed)) }
            } finally {
                _state.update { it.copy(historyUpdating = false) }
            }
        }
    }

    fun selectSource(file: File) {
        if (_state.value.busy) return
        val requested = file.absoluteFile
        val generation = previewGeneration.incrementAndGet()
        previewOperation?.cancel()
        _state.update {
            it.copy(
                selectedFile = requested,
                preview = null,
                sourceWidth = 0,
                sourceHeight = 0,
                analysis = null,
                lineSeed = null,
                lastReconstruction = null,
                message = null
            )
        }
        previewOperation = viewModelScope.launch(Dispatchers.IO) {
            val previewJob = checkNotNull(coroutineContext[Job])
            try {
                val native = SolarScanNative.preview(
                    requested,
                    operationObserver(previewJob) { Unit }
                )
                val preview = previewBitmap(native)
                _state.update { current ->
                    if (isCurrentSolarPreview(
                            current.selectedFile,
                            requested,
                            previewJob.isActive,
                            generation,
                            previewGeneration.get()
                        )
                    ) {
                        current.copy(
                            preview = preview,
                            sourceWidth = native.width,
                            sourceHeight = native.height,
                            message = null
                        )
                    } else {
                        current
                    }
                }
            } catch (cancelled: CancellationException) {
                // A newer selection owns the preview state.
            } catch (error: Throwable) {
                _state.update { current ->
                    if (isCurrentSolarPreview(
                            current.selectedFile,
                            requested,
                            previewJob.isActive,
                            generation,
                            previewGeneration.get()
                        )
                    ) {
                        current.copy(
                            message = getApplication<Application>().getString(
                                R.string.solar_scan_message_source_open_failed,
                                error.message.orEmpty()
                            )
                        )
                    } else {
                        current
                    }
                }
            } finally {
                if (previewOperation === previewJob) previewOperation = null
            }
        }
    }

    fun analyzeSelected(seed: SolarLineSeed? = null) {
        val file = _state.value.selectedFile ?: return
        if (_state.value.busy || operation?.isCompleted == false) return
        _state.update {
            it.copy(
                busy = true,
                progress = 0f,
                phase = SolarScanPhase.ANALYZING,
                currentLeg = 0,
                totalLegs = 0,
                currentDirection = null,
                message = null
            )
        }
        operation = viewModelScope.launch(Dispatchers.IO) {
            val operationJob = checkNotNull(coroutineContext[Job])
            try {
                val analysis = SolarScanNative.analyze(
                    file,
                    operationObserver(operationJob) { value ->
                        _state.update { it.copy(progress = value) }
                    },
                    seed
                ).toDomain()
                _state.update {
                    it.copy(
                        analysis = analysis,
                        lineSeed = seed,
                        busy = false,
                        progress = 1f,
                        phase = SolarScanPhase.IDLE,
                        message = null
                    )
                }
            } catch (cancelled: CancellationException) {
                _state.update {
                    it.copy(
                        busy = false,
                        progress = 0f,
                        phase = SolarScanPhase.CANCELLED,
                        message = getApplication<Application>().getString(
                            R.string.solar_scan_message_analysis_cancelled
                        )
                    )
                }
            } catch (error: Throwable) {
                if (!operationJob.isActive) {
                    _state.update {
                        it.copy(
                            busy = false,
                            progress = 0f,
                            phase = SolarScanPhase.CANCELLED,
                            message = getApplication<Application>().getString(
                                R.string.solar_scan_message_analysis_cancelled
                            )
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        busy = false,
                        progress = 0f,
                        phase = SolarScanPhase.FAILED,
                        message = getApplication<Application>().getString(
                            R.string.solar_scan_message_analysis_failed,
                            error.message.orEmpty()
                        )
                    )
                }
            }
        }
    }

    fun reconstructSelected() {
        val current = _state.value
        val file = current.selectedFile ?: return
        if (current.busy || operation?.isCompleted == false) return
        if (!checkReconstructionSettings(current.reconstructionSettings)) return
        val repository = repository ?: run {
            _state.update {
                it.copy(
                    message = getApplication<Application>().getString(
                        R.string.solar_scan_message_storage_unavailable
                    )
                )
            }
            return
        }
        _state.update {
            it.copy(
                busy = true,
                progress = 0f,
                phase = SolarScanPhase.RECONSTRUCTING,
                lastReconstruction = null,
                currentLeg = 0,
                totalLegs = 0,
                currentDirection = null,
                message = null
            )
        }
        operation = viewModelScope.launch(Dispatchers.IO) {
            val operationJob = checkNotNull(coroutineContext[Job])
            val taskId = repository.newTaskId()
            var staging: File? = null
            var sourceLease: AutoCloseable? = null
            try {
                startupMaintenance.join()
                sourceLease = MediaUsageRegistry.acquire(file, waitForExclusive = false)
                val identity = SolarSourceIdentity.of(file)
                val analysis = current.analysis ?: SolarScanNative.analyze(
                    file, operationObserver(operationJob) { }, current.lineSeed
                ).toDomain()
                reconstructionSettingsSession.markUsed(current.reconstructionSettings)
                staging = repository.createStaging(taskId)
                val output = File(staging, "products").apply { mkdirs() }
                val memoryTrace = ReconstructionMemoryTrace(::readSystemMemoryHeadroom)
                val native = SolarScanNative.reconstruct(
                    source = file,
                    outputDirectory = output,
                    settings = current.reconstructionSettings,
                    memoryHeadroomBytes = memoryTrace.nativeHeadroomBytes(),
                    chinese = useChineseWarnings(),
                    observer = operationObserver(operationJob) { value ->
                        memoryTrace.sampleFromProgress()
                        _state.update { it.copy(progress = value) }
                    },
                    seed = current.lineSeed
                )
                val summary = native.toDomain(
                    file,
                    current.reconstructionSettings,
                    memoryTrace.summary()
                )
                ensureActive(operationJob, "Solar reconstruction cancelled.")
                val record = SolarScanTaskRecord(
                    id = taskId,
                    createdAtUtc = Instant.now().toString(),
                    completedAtUtc = Instant.now().toString(),
                    title = file.nameWithoutExtension,
                    configuration = current.configuration.copy(
                        roi = SolarRoi(width = analysis.trace.width, height = current.sourceHeight.coerceAtLeast(analysis.suggestedRoi.bottom))
                    ),
                    analysis = analysis,
                    reconstructionSettings = current.reconstructionSettings,
                    legs = listOf(
                        SolarScanLegRecord(
                            number = 1,
                            direction = SolarScanDirection.UNKNOWN,
                            source = identity,
                            recordingFrames = summary.sourceFrames,
                            droppedFrames = 0,
                            reconstruction = summary,
                            sourceDisposition = SolarSourceDispositionState.KEPT,
                            analysis = analysis,
                            reconstructionSettings = current.reconstructionSettings,
                            lineSeed = current.lineSeed
                        )
                    ),
                    sourcePolicy = SolarSourcePolicy.KEEP,
                    warnings = summary.warnings,
                    resultDirectory = staging
                )
                ensureActive(operationJob, "Solar reconstruction cancelled.")
                _state.update { it.copy(phase = SolarScanPhase.COMMITTING) }
                val committed = repository.commit(staging, taskId, record)
                staging = null
                refreshInternal()
                _state.update { it.copy(lastReconstruction = committed.record) }
                val galleryFailures = exportCommittedPngs(committed.record)
                _state.update {
                    it.copy(
                        busy = false,
                        analysis = analysis,
                        progress = 1f,
                        phase = SolarScanPhase.COMPLETED,
                        message = reconstructionSavedMessage(galleryFailures),
                        lastReconstruction = committed.record
                    )
                }
            } catch (cancelled: CancellationException) {
                _state.update {
                    it.copy(
                        busy = false,
                        progress = 0f,
                        phase = SolarScanPhase.CANCELLED,
                        message = getApplication<Application>().getString(
                            R.string.solar_scan_message_reconstruction_cancelled
                        )
                    )
                }
            } catch (error: Throwable) {
                if (!operationJob.isActive) {
                    _state.update {
                        it.copy(
                            busy = false,
                            progress = 0f,
                            phase = SolarScanPhase.CANCELLED,
                            message = getApplication<Application>().getString(
                                R.string.solar_scan_message_reconstruction_cancelled
                            )
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        busy = false,
                        progress = 0f,
                        phase = SolarScanPhase.FAILED,
                        message = getApplication<Application>().getString(
                            R.string.solar_scan_message_reconstruction_failed,
                            error.message.orEmpty()
                        )
                    )
                }
            } finally {
                sourceLease?.close()
                staging?.deleteRecursively()
            }
        }
    }

    private fun checkReconstructionSettings(settings: SolarReconstructionSettings): Boolean {
        if (settings.hasRequiredDispersion) return true
        val message = getApplication<Application>().getString(R.string.solar_reconstruct_doppler_hint)
        _state.update { it.copy(message = message) }
        return false
    }

    fun cancel() {
        val running = operation ?: return
        if (!_state.value.busy || running.isCompleted) return
        _state.update {
            if (it.busy && running.isActive) it.copy(phase = SolarScanPhase.STOPPING) else it
        }
        running.cancel(CancellationException("User cancelled solar scan"))
    }

    internal fun cancelHardware() {
        leaveManualTrialPreparation()
        if (_state.value.hardwareActive) cancel()
    }

    fun updateReconstruction(transform: (SolarReconstructionSettings) -> SolarReconstructionSettings) {
        _state.update {
            val next = reconstructionSettingsSession.edit(transform)
            val configuration = it.configuration.copy(products = next.products)
            saveConfiguration(configuration)
            it.copy(
                reconstructionSettings = next,
                configuration = configuration,
            )
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    @Synchronized
    private fun refreshInternal() {
        val files = MediaLibrary.list(
            recordingsDir,
            capturesDir,
            MediaCategory.SER_PSER
        ).filter { it.format == "SER" }
        val runs = repository?.listTasks().orEmpty()
        val trashed = repository?.listTrashedTasks().orEmpty()
        _state.update { it.copy(files = files, runs = runs, trashedRuns = trashed) }
    }

    private fun defaultConfiguration(): SolarScanConfiguration {
        val now = Instant.now()
        val sun = SequenceEphemeris.sunEquatorial(now)
        val dec = sun.decDeg
        val halfHours = 0.7 / maxOf(0.1, cos(Math.toRadians(dec))) / 15.0
        val centerHours = sun.raDeg / 15.0
        return SolarScanConfiguration(
            endpointA = com.indigo.mobileobservatory.solar.SolarScanEndpoint(
                (centerHours - halfHours).mod(24.0),
                dec
            ),
            endpointB = com.indigo.mobileobservatory.solar.SolarScanEndpoint(
                (centerHours + halfHours).mod(24.0),
                dec
            ),
            roi = com.indigo.mobileobservatory.solar.SolarRoi(width = 320, height = 48)
        )
    }

    private fun saveConfiguration(configuration: SolarScanConfiguration) {
        preferences.edit()
            .putString("endpoint_a", "${configuration.endpointA.raHours},${configuration.endpointA.decDegrees}")
            .putString("endpoint_b", "${configuration.endpointB.raHours},${configuration.endpointB.decDegrees}")
            .putLong("scan_duration_ms", configuration.scanDurationMs)
            .putLong("disk_crossing_ms", configuration.diskCrossingMs)
            .putFloat("disk_diameter_arcsec", configuration.diskDiameterArcsec.toFloat())
            .putFloat("start_blank_arcsec", configuration.startBlankArcsec.toFloat())
            .putFloat("end_blank_arcsec", configuration.endBlankArcsec.toFloat())
            .putFloat("position_uncertainty_arcsec", configuration.positionUncertaintyArcsec.toFloat())
            .putFloat("frame_rate", configuration.frameRate.toFloat())
            .putLong("exposure_us", configuration.exposureUs)
            .putInt("roi_width", configuration.roi.width)
            .putInt("roi_height", configuration.roi.height)
            .putInt("pixel_bytes", configuration.pixelBytes)
            .putInt("leg_count", configuration.legCount)
            .putBoolean("continuous", configuration.continuous)
            .putString("source_policy", configuration.sourcePolicy.name)
            .putStringSet("products", configuration.products.map { it.name }.toSet())
            .apply()
    }

    private fun saveReconstructionSettings(settings: SolarReconstructionSettings) {
        preferences.edit()
            .putFloat("line_shift", settings.lineShiftPixels.toFloat())
            .putBoolean("flip_horizontal", settings.flipHorizontal)
            .putBoolean("flip_vertical", settings.flipVertical)
            .putInt("rotation", settings.rotationDegrees)
            .putInt("frame_stride", settings.frameStride)
            .putBoolean("correct_disk", settings.correctDisk)
            .putBoolean("invert_prominences", settings.invertProminences)
            .putInt("prominence_strength", settings.prominenceStrength)
            .putInt("clahe_strength", settings.claheStrength)
            .putString("display_tone", settings.displayTone.name)
            .putString("wavelength_angstrom", settings.wavelengthAngstrom.toString())
            .putString("dispersion_angstrom_per_pixel", settings.dispersionAngstromPerPixel.toString())
            .putString("wing_offset_pixels", settings.wingOffsetPixels.toString())
            .putString("crop_factor", settings.cropFactor?.toString())
            .putString("scan_banding", settings.scanCorrection.bandingAxis.name)
            .putInt("scan_banding_width", settings.scanCorrection.bandingWidthPixels ?: 0)
            .putBoolean("scan_align_rows", settings.scanCorrection.alignScanRows)
            .putBoolean(
                "scan_oscillation",
                settings.scanCorrection.correctPeriodicOscillation
            )
            .putBoolean("flat_synthetic", settings.flat.synthetic)
            .putInt("flat_synthetic_strength", settings.flat.syntheticStrength)
            .putString("flat_physical_path", settings.flat.physicalSourcePath)
            .putStringSet("output_products", settings.products.map { it.name }.toSet())
            .apply()
    }

    private fun loadConfiguration(): SolarScanConfiguration? = runCatching {
        fun endpoint(key: String): com.indigo.mobileobservatory.solar.SolarScanEndpoint {
            val fields = preferences.getString(key, null)?.split(',') ?: error("missing endpoint")
            require(fields.size == 2)
            return com.indigo.mobileobservatory.solar.SolarScanEndpoint(
                fields[0].toDouble(),
                fields[1].toDouble()
            )
        }
        SolarScanConfiguration(
            endpointA = endpoint("endpoint_a"),
            endpointB = endpoint("endpoint_b"),
            scanDurationMs = preferences.getLong("scan_duration_ms", 6_000),
            diskCrossingMs = preferences.getLong("disk_crossing_ms", 4_500),
            diskDiameterArcsec = preferences.getFloat("disk_diameter_arcsec", 1_920f).toDouble(),
            startBlankArcsec = preferences.getFloat("start_blank_arcsec", 60f).toDouble(),
            endBlankArcsec = preferences.getFloat("end_blank_arcsec", 60f).toDouble(),
            positionUncertaintyArcsec = preferences.getFloat(
                "position_uncertainty_arcsec",
                30f
            ).toDouble(),
            frameRate = preferences.getFloat("frame_rate", 200f).toDouble(),
            exposureUs = preferences.getLong("exposure_us", 3_000),
            roi = com.indigo.mobileobservatory.solar.SolarRoi(
                width = preferences.getInt("roi_width", 320),
                height = preferences.getInt("roi_height", 48)
            ),
            pixelBytes = preferences.getInt("pixel_bytes", 2),
            legCount = preferences.getInt("leg_count", 2),
            continuous = preferences.getBoolean("continuous", false),
            sourcePolicy = preferences.getString("source_policy", null)
                ?.let(SolarSourcePolicy::valueOf)
                ?: SolarSourcePolicy.KEEP,
            products = preferences.getStringSet("products", null)
                ?.map(SolarOutputProduct::valueOf)
                ?.toSet()
                ?: setOf(SolarOutputProduct.DISPLAY_PNG, SolarOutputProduct.LINEAR_FITS)
        )
    }.getOrNull()

    private fun loadReconstructionSettings(): SolarReconstructionSettings = runCatching {
        SolarReconstructionSettings(
            lineShiftPixels = preferences.getFloat("line_shift", 0f).toDouble(),
            flipHorizontal = preferences.getBoolean("flip_horizontal", false),
            flipVertical = preferences.getBoolean("flip_vertical", false),
            rotationDegrees = preferences.getInt("rotation", 0),
            frameStride = preferences.getInt("frame_stride", 1),
            correctDisk = preferences.getBoolean("correct_disk", true),
            invertProminences = preferences.getBoolean("invert_prominences", false),
            prominenceStrength = preferences.getInt("prominence_strength", 100),
            claheStrength = preferences.getInt(
                "clahe_strength", SolarReconstructionSettings.DEFAULT_CLAHE_STRENGTH
            ).coerceIn(0, 100),
            displayTone = SolarDisplayTone.entries.find { it.name == preferences.getString("display_tone", null) }
                ?: SolarDisplayTone.STANDARD,
            wavelengthAngstrom = preferences.getString("wavelength_angstrom", null)?.toDoubleOrNull() ?: 0.0,
            dispersionAngstromPerPixel = preferences.getString("dispersion_angstrom_per_pixel", null)?.toDoubleOrNull() ?: 0.0,
            wingOffsetPixels = preferences.getString("wing_offset_pixels", null)?.toDoubleOrNull() ?: 2.0,
            cropFactor = preferences.getString("crop_factor", null)?.toDoubleOrNull(),
            scanCorrection = com.indigo.mobileobservatory.solar.SolarScanCorrectionSettings(
                bandingAxis = preferences.getString("scan_banding", null)
                    ?.let {
                        runCatching { com.indigo.mobileobservatory.solar.SolarBandingAxis.valueOf(it) }
                            .getOrNull()
                    }
                    ?: com.indigo.mobileobservatory.solar.SolarBandingAxis.OFF,
                bandingWidthPixels = preferences.getInt("scan_banding_width", 0)
                    .takeIf { it > 0 },
                alignScanRows = preferences.getBoolean("scan_align_rows", false),
                correctPeriodicOscillation = preferences.getBoolean("scan_oscillation", false)
            ),
            flat = com.indigo.mobileobservatory.solar.SolarFlatSettings(
                synthetic = preferences.getBoolean("flat_synthetic", false),
                syntheticStrength = preferences.getInt("flat_synthetic_strength", 100),
                physicalSourcePath = preferences.getString("flat_physical_path", null)
                    ?.takeIf { it.isNotBlank() }
            ),
            products = preferences.getStringSet("output_products", null)
                ?.map(SolarOutputProduct::valueOf)
                ?.toSet()
                ?: setOf(SolarOutputProduct.DISPLAY_PNG, SolarOutputProduct.LINEAR_FITS)
        )
    }.getOrDefault(SolarReconstructionSettings())

    private fun previewBitmap(data: NativeSolarPreview): Bitmap {
        require(data.pixels.size >= data.width * data.height)
        val sourceWidth = data.width
        val sourceHeight = data.height
        val maxWidth = 1_024
        val width = sourceWidth.coerceAtMost(maxWidth)
        val height = (sourceHeight.toDouble() * width / sourceWidth)
            .roundToInt()
            .coerceAtLeast(1)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val sourceY = (y.toLong() * sourceHeight / height).toInt().coerceAtMost(sourceHeight - 1)
            for (x in 0 until width) {
                val sourceX = (x.toLong() * sourceWidth / width).toInt().coerceAtMost(sourceWidth - 1)
                val value = data.pixels[sourceY * sourceWidth + sourceX].toInt() and 255
                pixels[y * width + x] = -0x1000000 or (value shl 16) or (value shl 8) or value
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun NativeSolarAnalysis.toDomain(): SolarSpectrumAnalysis {
        require(traceRows.size == width)
        return SolarSpectrumAnalysis(
            trace = com.indigo.mobileobservatory.solar.SolarTrace(
                width = width,
                constantRow = traceConstant,
                linear = traceLinear,
                quadratic = traceQuadratic,
                illuminatedFirst = illuminatedFirst,
                illuminatedLast = illuminatedLast
            ),
            confidence = confidence,
            lineDepth = lineDepth,
            suggestedRoi = com.indigo.mobileobservatory.solar.SolarRoi(
                y = roiTop,
                width = width,
                height = roiHeight
            ),
            validColumns = validColumns,
            residualPixels = residualPixels
        )
    }

    private fun com.indigo.mobileobservatory.solar.NativeSolarReconstruction.toDomain(
        source: File,
        settings: SolarReconstructionSettings,
        memory: SolarMemorySampleSummary
    ): SolarReconstructionSummary {
        val extra = SolarOutputProduct.entries.filter { it.nativeMask >= 8 }
            .zip(additionalPaths.asList()).mapNotNull { (product, path) -> path?.let { product to it } }.toMap()
        val paths = mapOf(
            SolarOutputProduct.DISPLAY_PNG to displayPng,
            SolarOutputProduct.LINEAR_PNG to linearPng,
            SolarOutputProduct.LINEAR_FITS to linearFits
        ) + extra
        val missing = settings.products - paths.filterValues { path ->
            path != null && File(path).let { it.isFile && it.length() > 0 }
        }.keys
        check(missing.isEmpty()) {
            getApplication<Application>().getString(R.string.solar_scan_missing_products, missing.joinToString()) +
                warnings.joinToString(separator = "\n", prefix = "\n")
        }
        val integrity = settings.products.associateWith { product ->
            com.indigo.mobileobservatory.solar.SolarProductIntegrity.of(File(checkNotNull(paths[product])))
        }
        return SolarReconstructionSummary(
            source = source.name,
            displayPng = displayPng,
            linearPng = linearPng,
            linearFits = linearFits,
            extraProducts = extra,
            width = width,
            height = height,
            frameStride = frameStride,
            sourceFrames = sourceFrames,
            warnings = warnings.toList(),
            corrections = SolarCorrectionReport(
                geometryApplied = geometryCorrectionApplied,
                bandingApplied = when (scanBandingApplied) {
                    1 -> SolarBandingAxis.VERTICAL
                    2 -> SolarBandingAxis.HORIZONTAL
                    3 -> SolarBandingAxis.AUTO
                    else -> SolarBandingAxis.OFF
                },
                bandingWidthPixels = scanBandingWidthPixels.takeIf { it > 0 },
                scanRowsAligned = scanRowsAligned,
                oscillationPeriodPixels = oscillationPeriodPixels.takeIf { oscillationDetected },
                oscillationAmplitudePixels = oscillationAmplitudePixels.takeIf {
                    oscillationDetected
                },
                syntheticFlatStrength = syntheticFlatStrength.takeIf { it > 0 },
                physicalFlatApplied = physicalFlatApplied
            ),
            memory = memory,
            integrity = integrity,
            completedAtUtc = Instant.now().toString()
        )
    }

    private fun readSystemMemoryHeadroom(): Long? {
        val manager = getApplication<Application>().getSystemService(ActivityManager::class.java)
            ?: return null
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return (info.availMem - info.threshold).coerceAtLeast(0L)
    }

    private fun ensureActive(job: Job, message: String) {
        if (!job.isActive) throw CancellationException(message)
    }

    private class ReconstructionMemoryTrace(
        private val readHeadroom: () -> Long?
    ) {
        private val firstSampledAtUtc = Instant.now().toString()
        private val initialHeadroom = readHeadroom()
        private var lastSampleElapsedMs = SystemClock.elapsedRealtime()
        private var sampleCount = if (initialHeadroom == null) 0 else 1
        private var maxIntervalMs = 0L

        fun nativeHeadroomBytes(): Long =
            initialHeadroom ?: SolarScanNative.UNKNOWN_SYSTEM_MEMORY_HEADROOM

        fun sampleFromProgress() {
            val now = SystemClock.elapsedRealtime()
            val interval = now - lastSampleElapsedMs
            if (interval < 1_000L) return
            lastSampleElapsedMs = now
            if (readHeadroom() == null) return
            sampleCount++
            maxIntervalMs = maxOf(maxIntervalMs, interval)
        }

        fun summary(): SolarMemorySampleSummary = SolarMemorySampleSummary(
            headroomBytes = initialHeadroom,
            firstSampledAtUtc = firstSampledAtUtc,
            sampleCount = sampleCount,
            maxIntervalMs = maxIntervalMs
        )
    }

    private fun operationObserver(
        operationJob: Job,
        stopRequested: () -> Boolean = { false },
        onProgress: (Float) -> Unit
    ): SolarNativeObserver = object : SolarNativeObserver {
        override fun isCancelled(): Boolean = stopRequested() || !operationJob.isActive
        override fun onProgress(value: Float) = onProgress(value)
    }

    private fun useChineseWarnings(): Boolean =
        getApplication<Application>().resources.configuration.locales[0].language
            .startsWith("zh", ignoreCase = true)

}
