package com.indigo.mobileobservatory.stacking

import android.app.Application
import com.indigo.mobileobservatory.util.FileLogger
import com.indigo.mobileobservatory.util.FitsHeaderParser
import android.graphics.Bitmap
import android.net.Uri
import android.os.Debug
import android.provider.OpenableColumns
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.media.ExternalMediaImporter
import com.indigo.mobileobservatory.media.ExternalMediaImportException
import com.indigo.mobileobservatory.media.ExternalMediaImportError
import com.indigo.mobileobservatory.recording.SERReader
import com.indigo.mobileobservatory.recording.SerEndianConvention
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/** PLANETARY is the historic persisted name of the offline workflow; its target is separate. */
enum class StackMode { LIVE, PLANETARY }
enum class StackTaskPhase { EMPTY, READING, READY, REFERENCE_SELECTION, ANALYZING, ANALYZED, REGISTERING, STACKING, PROCESSING, EXPORTING, COMPLETE, CANCELLED, FAILED }

data class StackSourceInfo(val file: File, val width: Int, val height: Int, val channels: Int,
    val bits: Int, val frames: Long, val identity: String, val isBayer: Boolean = false,
    val headerColorId: Int = 0, val effectiveLayout: String = "MONO",
    val decodingIdentity: String = identity,
    val canOverrideCfa: Boolean = true, val fitsFiles: List<File> = emptyList(),
    val sensorFormat: PixelFormat? = null)

/** Small immutable description only. Never retain pixel buffers or calibration masters here. */
data class OfflineStackInputs(
    val sourceId: String,
    val region: PixelRoi,
    val softwareBin: Int,
    val calibrationIds: Map<CalibrationType, String>,
    val localAlignment: Boolean?,
    val selection: PlanetarySelection? = null
)

private fun OfflineStackSource.inputs(localAlignment: Boolean? = null) = OfflineStackInputs(
    info.identity, plan.region, plan.softwareBin, buildMap {
        calibration.bias?.let { put(CalibrationType.BIAS, it.descriptor.id) }
        calibration.dark?.let { put(CalibrationType.DARK, it.descriptor.id) }
        calibration.flat?.let { put(CalibrationType.FLAT, it.descriptor.id) }
    }, localAlignment
)

data class StackingTaskState(
    val phase: StackTaskPhase = StackTaskPhase.EMPTY,
    val completed: Long = 0,
    val total: Long = 0,
    val source: StackSourceInfo? = null,
    val histogram: List<Long> = emptyList(),
    val qualityFrames: Long = 0,
    val referenceFrame: Long = 0,
    val stats: PlanetaryStackStats? = null,
    val deepSkyStats: OfflineDeepSkyStats? = null,
    val message: String = "",
    val javaPeakBytes: Long = 0,
    val nativePeakBytes: Long = 0,
    val exportedFiles: List<String> = emptyList(),
    val analysisInputs: OfflineStackInputs? = null,
    val resultInputs: OfflineStackInputs? = null
) {
    val busy get() = phase in setOf(StackTaskPhase.READING, StackTaskPhase.REFERENCE_SELECTION,
        StackTaskPhase.ANALYZING,
        StackTaskPhase.REGISTERING, StackTaskPhase.STACKING, StackTaskPhase.PROCESSING, StackTaskPhase.EXPORTING)
}

data class StackProduct(val image: LinearImage, val weights: PixelWeights, val metadata: Map<String, String>)

/**
 * ViewModel-owned science workspace. A single CPU worker serializes analysis and accumulation;
 * a second worker renders at most one preview. No task owns an Activity or a camera connection.
 * Foreground-only processing: backgrounding pauses live capture consumption and cancels offline
 * work; configuration changes and page navigation keep the ViewModel and completed results.
 */
class StackingCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val captureTemperature: () -> Double? = { null },
    calibrationDirectory: File = File(app.filesDir, "stack-calibration"),
    private val heapUsageBytes: () -> Long = {
        val runtime = Runtime.getRuntime()
        runtime.totalMemory() - runtime.freeMemory()
    },
    private val isSourceBusy: (File) -> Boolean = { false }
) : Closeable {
    // Only short state transitions use this monitor; decoding/processing and joins happen outside.
    private val stateLock = Any()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "StackScience").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher()
    private val renderer = Executors.newSingleThreadExecutor { Thread(it, "StackPreview").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher()
    private val scienceScope = CoroutineScope(scope.coroutineContext + worker)
    private val _destination = MutableStateFlow<StackMode?>(null)
    val destination = _destination.asStateFlow()
    private val _liveTarget = MutableStateFlow(StackTarget.DEEP_SKY)
    val liveTarget = _liveTarget.asStateFlow()
    private val _offlineTarget = MutableStateFlow(StackTarget.PLANETARY)
    val offlineTarget = _offlineTarget.asStateFlow()
    private val _task = MutableStateFlow(StackingTaskState())
    val task = _task.asStateFlow()
    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview = _preview.asStateFlow()
    private val _sourcePreview = MutableStateFlow<Bitmap?>(null)
    val sourcePreview = _sourcePreview.asStateFlow()
    private val _livePreview = MutableStateFlow<Bitmap?>(null)
    val livePreview = _livePreview.asStateFlow()
    private val _showLiveStack = MutableStateFlow(true)
    val showLiveStack = _showLiveStack.asStateFlow()
    private val _processing = MutableStateFlow(StackProcessingParameters.preset(ProcessingPreset.NATURAL))
    val processing = _processing.asStateFlow()
    private val _demosaicAlgorithm = MutableStateFlow(DemosaicAlgorithm.DDFAPD)
    val demosaicAlgorithm = _demosaicAlgorithm.asStateFlow()
    private val _serCfaInterpretation = MutableStateFlow(SerCfaInterpretation.AUTO)
    val serCfaInterpretation = _serCfaInterpretation.asStateFlow()
    // Keep only small model statistics in state; full processed float images are not retained.
    private val _backgroundWarning = MutableStateFlow("")
    val backgroundWarning = _backgroundWarning.asStateFlow()
    private val _rendering = MutableStateFlow(false)
    val rendering = _rendering.asStateFlow()
    private val recipes = mutableMapOf<Triple<StackMode, StackTarget, ProcessingPreset>, StackProcessingParameters>()
    private val selectedPresets = mutableMapOf<Pair<StackMode, StackTarget>, ProcessingPreset>()
    private var pendingAutoStretchMode: StackMode? = null
    // Consumed only when an estimate is committed. Navigation/cancellation cannot steal the
    // initial opportunity; deliberate recipe edits do, even before the first accepted frame.
    private var liveAutoStretchEligible = true
    @Volatile private var activeMode = StackMode.LIVE
    @Volatile private var liveProduct: StackProduct? = null
    @Volatile private var planetaryProduct: StackProduct? = null
    @Volatile private var renderSerial = 0L
    private var renderJob: Job? = null
    private var taskJob: Job? = null
    private var taskSerial = 0L
    private var taskRunning = false
    private var pendingRenderMode: StackMode? = null
    private var foreground = true
    private var closed = false
    private var planetaryPreview: Bitmap? = null
    private var analysis: PlanetaryAnalysis? = null
    private var analysisIdentity = ""
    private var analysisCalibration: CalibrationSelection? = null
    private var analysisDemosaic: DemosaicAlgorithm? = null
    private var analysisRegion: PixelRoi? = null
    private var analysisBin = 1
    private var sourceFile: File? = null
    private var looseFitsFiles: List<File>? = null
    @Volatile private var editedSourceNeedsReload = false
    var endianConvention: SerEndianConvention = SerEndianConvention.COMPATIBILITY
        private set
    // Use one explicit layout for the sequence: dim left-aligned frames must not rescale differently.
    var sampleAlignment: SampleAlignment = SampleAlignment.RIGHT
        private set
    val heapLimitBytes: Long = Runtime.getRuntime().maxMemory()
    val memoryBudgetBytes: Long = StackMemoryBudget.forHeap(heapLimitBytes)
    private val activityManager = app.getSystemService(android.app.ActivityManager::class.java)
    private var physicalSampleAt = -1L
    private var physicalBudget = 0L
    private var admittedLiveSystemBudget = 0L

    // ROI sliders and readiness share one short-lived physical reading. Start/stack recheck.
    @Synchronized private fun systemBudget(retainedHeap: Long, refresh: Boolean = false): Long {
        val now = android.os.SystemClock.elapsedRealtime()
        if (refresh || physicalSampleAt < 0 || now - physicalSampleAt >= 1500L) {
            val info = android.app.ActivityManager.MemoryInfo()
            activityManager?.getMemoryInfo(info)
            physicalBudget = if (info.totalMem > 0L || info.availMem > 0L)
                StackMemoryBudget.forSystem(info.availMem, info.threshold, info.lowMemory)
            else memoryBudgetBytes
            physicalSampleAt = now
        }
        // The OS already observes resident masters. Plans include their managed storage.
        return if (physicalBudget > 0) physicalBudget + retainedHeap else 0L
    }

    val planningSystemBudget: Long get() = if (live.state.value.phase == LiveStackPhase.EMPTY)
        systemBudget(calibration.memoryBytes) else admittedLiveSystemBudget

    private val heapAdmission = StackHeapAdmission(heapLimitBytes, heapUsageBytes) {
        val before = heapUsageBytes()
        System.gc()
        FileLogger.i("Stacking", "Heap pressure recheck usedBefore=$before usedAfter=${heapUsageBytes()}")
    }
    private val cache = File(app.cacheDir, "stack-analysis")
    private val engine = PlanetaryStacker()
    @Volatile private var liveCalibration = CalibrationSelection()
    @Volatile private var liveCalibrationWarnings: List<String> = emptyList()
    @Volatile private var liveDecoderBytes = 0L
    private val liveDecoder = LiveFrameDecoder()
    private val backgroundModelCache = BackgroundModelCache()
    val live: LiveStackSession = LiveStackSession(
        scope = scienceScope,
        engineFactory = ::createLiveEngine,
        decode = { frame, key ->
            val fixedCalibration = liveCalibration
            val generation = liveGeneration()
            val cancelCheck = {
                if (closed || liveGeneration() != generation) throw CancellationException("stack_cancelled")
            }
            liveDecoder.decodeInput(frame, key, fixedCalibration, liveCapture(key), cancelCheck)
        },
        onSnapshot = { snapshot -> synchronized(stateLock) {
            // Validate and publish under the SAME monitor as resetLive. A delayed callback
            // cannot pass the epoch check and then repopulate a freshly reset workspace.
            if (snapshot == null || closed) {
                liveProduct = null
                _livePreview.value = null
                if (activeMode == StackMode.LIVE) _preview.value = null
            } else if (snapshot.state.generation == liveGeneration()) {
                val imageChanged = liveProduct?.image !== snapshot.image
                liveProduct = StackProduct(snapshot.image, snapshot.weights, liveMetadata(snapshot.state, snapshot.details))
                if (imageChanged && activeMode == StackMode.LIVE) scheduleRender(StackMode.LIVE, replaceRunning = false)
            }
        } },
        nativeHeapBytes = { Debug.getNativeHeapAllocatedSize() },
        requireAdditionalSystemMemory = ::requireLiveSystemMemory,
        onWorkerReset = {
            liveDecoder.release()
            heapAdmission.allocationsReleased()
        },
        queueCapacity = 1,
        previewMaxSide = LiveStackMemory.PREVIEW_MAX_SIDE,
        maxInFlightFrames = LiveStackMemory.MAX_IN_FLIGHT_FRAMES
    )

    val calibration = CalibrationCoordinator(app, scienceScope, stateLock, memoryBudgetBytes,
        lockReason = {
            val preparingFits = _offlineTarget.value == StackTarget.DEEP_SKY && _task.value.source?.fitsFiles?.isNotEmpty() == true
            if (closed || taskRunning || (sourceFile != null && !preparingFits) || analysis != null || planetaryProduct != null ||
                live.state.value.phase != LiveStackPhase.EMPTY) "calibration_reset_required" else null
        }, isSourceBusy = isSourceBusy, endian = { endianConvention }, alignment = { sampleAlignment }, directory = calibrationDirectory,
        validateFitsSelection = { selected, cancel ->
            _task.value.source?.fitsFiles.orEmpty().forEach { file ->
                cancel()
                val header = FitsHeaderParser.read(file)
                FitsCalibrationInput.validateLight(header, FitsSensorReader.Layout(header).geometry, selected)
            }
        })

    init {
        scope.launch { combine(live.state, task) { _, _ -> Unit }.collect { calibration.updateLock() } }
    }

    private fun liveCapture(key: StackSessionKey) = CalibrationCapture.from(key).copy(temperatureC = captureTemperature())

    private fun liveGeneration(): Long = live.state.value.generation

    private fun createLiveEngine(): LiveStackEngine {
        val budget = memoryBudgetBytes - liveDecoderBytes
        return if (live.state.value.key?.target == StackTarget.PLANETARY)
            LivePlanetaryEngine(budget, previewMaxSide = LiveStackMemory.PREVIEW_MAX_SIDE,
                requireAdditionalSystemMemory = ::requireLiveSystemMemory)
        else LiveDeepSkyEngine(budget, LiveStackMemory.PREVIEW_MAX_SIDE,
            requireAdditionalSystemMemory = ::requireLiveSystemMemory)
    }

    private fun requireLiveSystemMemory(requiredBytes: Long) {
        if (requiredBytes <= 0) return
        val available = systemBudget(retainedHeap = 0, refresh = true)
        FileLogger.i("Stacking", "Live system memory recheck required=$requiredBytes available=$available")
        if (available < requiredBytes) throw IllegalStateException("memory_budget")
    }

    fun open(mode: StackMode, file: File? = null) {
        synchronized(stateLock) {
            if (closed) return
            cancelRenderingLocked()
            activateModeLocked(mode)
            _destination.value = mode
            _preview.value = if (mode == StackMode.LIVE) _livePreview.value else planetaryPreview
            scheduleRender(mode)
        }
        if (mode == StackMode.PLANETARY) {
            if (file != null && (sourceFile != file || file.isDirectory || file.isFitsImage() ||
                    looseFitsFiles != null || _task.value.message == "source_changed")) loadFile(file)
            else if (editedSourceNeedsReload && live.state.value.phase == LiveStackPhase.EMPTY) sourceFile?.let(::reloadSource)
        }
    }

    fun leave() = synchronized(stateLock) {
        _destination.value = null
        rememberRecipeLocked(_processing.value)
        // Live stacking is a shared task. Navigation must not pause acquisition or
        // stop frames from reaching the running session.
        // Returning from an offline workspace must show the live result again, even if
        // opening that workspace could not run a task.
        if (activeMode != StackMode.LIVE && live.state.value.phase !in setOf(LiveStackPhase.EMPTY, LiveStackPhase.CLOSED)) {
            cancelRenderingLocked()
            activateModeLocked(StackMode.LIVE)
            _preview.value = _livePreview.value
            scheduleRender(StackMode.LIVE)
        }
    }

    private fun rememberRecipeLocked(parameters: StackProcessingParameters) {
        recipes[Triple(activeMode, target(activeMode), parameters.preset)] = parameters
        selectedPresets[activeMode to target(activeMode)] = parameters.preset
    }

    private fun activateModeLocked(mode: StackMode) {
        rememberRecipeLocked(_processing.value)
        if (activeMode == mode) return
        pendingAutoStretchMode = null
        activeMode = mode
        restoreRecipeLocked(mode)
    }
    private fun restoreRecipeLocked(mode: StackMode) {
        val preset = selectedPresets[mode to target(mode)] ?: ProcessingPreset.NATURAL
        _processing.value = recipes[Triple(mode, target(mode), preset)] ?: StackProcessingParameters.preset(preset)
    }

    fun target(mode: StackMode): StackTarget = if (mode == StackMode.LIVE) _liveTarget.value else _offlineTarget.value

    fun targetChangeNeedsReset(mode: StackMode): Boolean = synchronized(stateLock) {
        if (mode == StackMode.LIVE) live.state.value.phase != LiveStackPhase.EMPTY || liveProduct != null
        else taskRunning || analysis != null || planetaryProduct != null ||
            _task.value.phase !in setOf(StackTaskPhase.EMPTY, StackTaskPhase.READY)
    }

    /** Saving owns an immutable result independently of whichever workflow is visible. */
    fun targetChangeBlockedReason(mode: StackMode): String? = synchronized(stateLock) {
        when {
            taskRunning && _task.value.phase == StackTaskPhase.EXPORTING -> "stack_export_busy"
            mode == StackMode.LIVE && taskRunning -> "finish_offline_first"
            else -> null
        }
    }

    /** A confirmed switch discards the old science session before any new target can start. */
    fun setTarget(mode: StackMode, newTarget: StackTarget, resetConfirmed: Boolean = false): Boolean = synchronized(stateLock) {
        if (closed || calibration.state.value.busy) return false
        if (target(mode) == newTarget) return true
        targetChangeBlockedReason(mode)?.let { report(it); return false }
        if (targetChangeNeedsReset(mode) && !resetConfirmed) return false
        // Live export owns the same task/CPU worker. Do not let a live target change silently
        // cancel an unrelated offline job or reinterpret its immutable output metadata.
        if (mode == StackMode.LIVE && taskRunning) return false
        if (activeMode == mode) rememberRecipeLocked(_processing.value)
        cancelRenderingLocked()
        backgroundModelCache.clear()
        if (pendingAutoStretchMode == mode) pendingAutoStretchMode = null
        if (mode == StackMode.LIVE) {
            resetLive()
            _liveTarget.value = newTarget
        } else {
            _offlineTarget.value = newTarget
            planetaryProduct = null
            planetaryPreview = null; _sourcePreview.value = null
            if (activeMode == mode) _preview.value = null
            val retainedFile = sourceFile ?: _task.value.source?.file
            if (live.state.value.phase != LiveStackPhase.EMPTY) {
                // The live science worker owns acquisition. Dropping an offline analysis is
                // safe here because no offline worker can run concurrently, but re-reading
                // would fail the live admission gate and leave the old histogram behind.
                analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
                analysisIdentity = ""
                sourceFile = retainedFile
                _task.value = StackingTaskState(phase = if (retainedFile == null) StackTaskPhase.EMPTY else StackTaskPhase.READY,
                    source = _task.value.source?.takeIf { it.file == retainedFile })
            } else if (retainedFile != null) reloadSource(retainedFile) else clearPlanetary()
        }
        if (activeMode == mode) restoreRecipeLocked(mode)
        true
    }
    fun toggleLiveDisplay() { _showLiveStack.value = !_showLiveStack.value }
    fun hasPlanetaryWork(): Boolean = synchronized(stateLock) { taskRunning }
    fun hasResult(mode: StackMode = activeMode) = product(mode) != null
    private fun product(mode: StackMode) = if (mode == StackMode.LIVE) liveProduct else planetaryProduct

    /** New sessions share one heap-aware budget across readiness, planning and start.
     * A retained session already owns its accumulation; resume must not budget that allocation twice. */
    val liveMemoryBudgetBytes: Long
        get() = liveInputBudget(calibration.memoryBytes)

    private fun liveInputBudget(calibrationBytes: Long, requiredBytes: Long = 0): Long =
        if (live.state.value.phase == LiveStackPhase.EMPTY) availableBudget(calibrationBytes, requiredBytes) else memoryBudgetBytes

    fun liveInputIssue(key: StackSessionKey): String? {
        val calibrationBytes = calibration.memoryBytes
        val calibrated = calibration.enabled
        LiveStackAdmission.issue(key, memoryBudgetBytes, calibrationBytes, calibrated)?.let { return it }
        val working = LiveStackAdmission.workingBytes(key, calibrationBytes, calibrated)
        return LiveStackAdmission.issue(key, liveInputBudget(calibrationBytes, working), calibrationBytes, calibrated, planningSystemBudget)
    }

    fun liveInputBudgetSnapshot(key: StackSessionKey): LiveInputDiagnostic {
        val calibrationBytes = calibration.memoryBytes
        val calibrated = calibration.enabled
        val peak = LiveStackMemory.workingSet(key, calibrationBytes, calibrated)
        val working = peak.heapBytes
        val budget = liveInputBudget(calibrationBytes, working)
        val system = planningSystemBudget
        return LiveInputDiagnostic(
            issue = LiveStackAdmission.issue(key, budget, calibrationBytes, calibrated, system).orEmpty(),
            totalBytes = peak.totalBytes, systemBudgetBytes = system,
            input = key,
            budgetBytes = budget,
            workingBytes = working,
            calibrationBytes = calibrationBytes,
            retainedSession = live.state.value.phase != LiveStackPhase.EMPTY
        )
    }

    private fun availableBudget(retainedStackBytes: Long, requiredBytes: Long = 0): Long =
        heapAdmission.available(retainedStackBytes, requiredBytes, allowCollection = !Thread.holdsLock(stateLock))

    fun startLive(key: StackSessionKey) {
        // Finish any pressure-driven collection before acquiring the task/render publication lock.
        if (!closed && live.state.value.phase == LiveStackPhase.EMPTY) liveInputIssue(key)
        startLiveLocked(key)
    }

    private fun startLiveLocked(key: StackSessionKey) = synchronized(stateLock) {
        if (closed) return
        FileLogger.i("Stacking", "Live requested input=${key.width}x${key.height} format=${key.format} " +
            "hardwareBin=${key.hardwareBin} softwareBin=${key.softwareBin} target=${key.target} " +
            "demosaic=${key.demosaicAlgorithm} budget=$liveMemoryBudgetBytes ceiling=$memoryBudgetBytes " +
            "calibrationBytes=${calibration.memoryBytes} nativeCalibrationBytes=${calibration.nativeBytes}")
        // Button recomposition can lag a rapid second tap; starting is idempotent here.
        if (live.state.value.phase != LiveStackPhase.EMPTY) return
        if (key.target != _liveTarget.value) { report("stack_target_changed"); return }
        if (key.demosaicAlgorithm != _demosaicAlgorithm.value) { report("demosaic_changed"); return }
        liveInputIssue(key)?.let { report(it); return }
        if (taskRunning || planetaryProduct != null) {
            report("finish_offline_first")
            return
        }
        val selectedCalibration = try { calibration.snapshot() } catch (error: Exception) {
            report(error.message ?: "calibration_failed"); return
        }
        val available = liveInputBudget(selectedCalibration.heapBytes)
        val physical = systemBudget(selectedCalibration.heapBytes, refresh = true)
        LiveStackAdmission.issue(key, available, selectedCalibration.heapBytes, selectedCalibration.enabled, physical)?.let {
            FileLogger.i("Stacking", "Live heap admission available=$available ceiling=$memoryBudgetBytes")
            report(it)
            return
        }
        val traits = key.pixelTraits.copy(roiX = key.sensorRoiX, roiY = key.sensorRoiY, binning = key.hardwareBin)
        val geometry = try { CalibrationGeometry.from(key.width, key.height, key.format, traits) }
            catch (error: Exception) { report(error.message ?: "calibration_geometry_mismatch"); return }
        val capture = liveCapture(key)
        try { selectedCalibration.validate(geometry, capture) }
        catch (error: Exception) { report(error.message ?: "calibration_settings_mismatch"); return }
        val decoderBytes = LiveFrameDecoder.overheadBytes(key, selectedCalibration.heapBytes, selectedCalibration.enabled) +
            key.width.toLong() * key.height * key.format.bytesPerPixel * LiveStackMemory.MAX_IN_FLIGHT_FRAMES
        activateModeLocked(StackMode.LIVE)
        liveCalibration = selectedCalibration
        liveCalibrationWarnings = selectedCalibration.unknownWarnings(geometry, capture)
        admittedLiveSystemBudget = physical
        liveDecoderBytes = decoderBytes
        live.start(key)
        _task.value = _task.value.copy(message = "", exportedFiles = emptyList())
    }

    fun acceptFrame(frame: FrameData, key: StackSessionKey) { live.offer(frame, key) }
    fun resetLive() = synchronized(stateLock) {
        if (taskRunning && _task.value.phase == StackTaskPhase.EXPORTING) {
            report("stack_export_busy")
            return@synchronized
        }
        cancelRenderingLocked()
        backgroundModelCache.clear()
        if (pendingAutoStretchMode == StackMode.LIVE) pendingAutoStretchMode = null
        liveAutoStretchEligible = true
        live.reset()
        // The accumulated product owns a full-resolution Float image. Keeping it after a
        // reset leaves that array live, so the next session's budget is computed against
        // memory that no longer produces a result.
        liveProduct = null
        _livePreview.value = null
        if (activeMode == StackMode.LIVE) _preview.value = null
        liveCalibration = CalibrationSelection()
        liveCalibrationWarnings = emptyList()
        liveDecoderBytes = 0L
        // The previous workspace's arrays are unreachable now. Collect them and re-admit
        // the heap, otherwise the next session's budget still measures the retired
        // session and its ROI comes out smaller than the one just used.
        heapAdmission.allocationsReleased()
    }

    /** One-shot display adaptation on the existing renderer; raw accumulation is unchanged. */
    fun autoStretch() = synchronized(stateLock) {
        if (closed) return
        if (product(activeMode) == null) { report("auto_stretch_unavailable"); return }
        if (activeMode == StackMode.LIVE) liveAutoStretchEligible = false
        pendingAutoStretchMode = activeMode
        scheduleRender(activeMode)
    }

    private fun userChangedRecipeLocked() {
        pendingAutoStretchMode = null
        if (activeMode == StackMode.LIVE) liveAutoStretchEligible = false
    }

    fun selectPreset(preset: ProcessingPreset) = synchronized(stateLock) {
        userChangedRecipeLocked()
        rememberRecipeLocked(_processing.value)
        _processing.value = recipes[Triple(activeMode, target(activeMode), preset)] ?: StackProcessingParameters.preset(preset)
        rememberRecipeLocked(_processing.value)
        scheduleRender(activeMode)
    }

    fun updateProcessing(parameters: StackProcessingParameters) = synchronized(stateLock) {
        userChangedRecipeLocked()
        _processing.value = parameters
        rememberRecipeLocked(parameters)
        scheduleRender(activeMode)
    }

    fun resetProcessing() = updateProcessing(StackProcessingParameters.preset(_processing.value.preset))

    /** A decoder choice is part of the scientific input, not a display recipe. */
    fun setDemosaicAlgorithm(algorithm: DemosaicAlgorithm): Unit = synchronized(stateLock) {
        if (closed || algorithm == _demosaicAlgorithm.value) return
        if (live.state.value.phase != LiveStackPhase.EMPTY) { report("reset_live_first"); return }
        if (taskRunning || renderJob != null || calibration.state.value.busy) { report("demosaic_busy"); return }
        cancelRenderingLocked()
        _demosaicAlgorithm.value = algorithm
        analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
        planetaryProduct = null; planetaryPreview = null; _sourcePreview.value = null
        if (activeMode == StackMode.PLANETARY) _preview.value = null
        val file = sourceFile
        _task.update { it.copy(phase = if (file == null) StackTaskPhase.EMPTY else StackTaskPhase.READY,
            completed = 0, total = 0, histogram = emptyList(), qualityFrames = 0, referenceFrame = 0,
            stats = null, deepSkyStats = null, message = "", exportedFiles = emptyList(),
            analysisInputs = null, resultInputs = null) }
        // Reserve the reload before releasing the monitor; Analyze cannot use the old decode.
        if (file != null) reloadSource(file)
    }

    fun setDecodeOptions(endian: SerEndianConvention, alignment: SampleAlignment): Unit = synchronized(stateLock) {
        if (closed || (endian == endianConvention && alignment == sampleAlignment)) return
        if (live.state.value.phase != LiveStackPhase.EMPTY) { report("reset_live_first"); return }
        if (taskRunning || renderJob != null || calibration.state.value.busy) { report("demosaic_busy"); return }
        require(alignment != SampleAlignment.AUTO) { "Choose an explicit sequence bit alignment" }
        endianConvention = endian
        sampleAlignment = alignment
        sourceFile?.let(::reloadSource)
    }

    /** Reinterpret raw sensor samples, invalidate scientific products, and rebuild the preview. */
    fun setSerCfaInterpretation(interpretation: SerCfaInterpretation): Unit = synchronized(stateLock) {
        if (closed || interpretation == _serCfaInterpretation.value) return
        if (live.state.value.phase != LiveStackPhase.EMPTY) { report("reset_live_first"); return }
        if (taskRunning || renderJob != null || calibration.state.value.busy) { report("demosaic_busy"); return }
        if (_task.value.source?.canOverrideCfa == false && interpretation != SerCfaInterpretation.AUTO) {
            report("cfa_rgb_not_raw"); return
        }
        cancelRenderingLocked()
        _serCfaInterpretation.value = interpretation
        analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
        planetaryProduct = null; planetaryPreview = null; _sourcePreview.value = null
        if (activeMode == StackMode.PLANETARY) _preview.value = null
        val file = sourceFile
        _task.update { it.copy(phase = if (file == null) StackTaskPhase.EMPTY else StackTaskPhase.READY,
            completed = 0, total = 0, histogram = emptyList(), qualityFrames = 0, referenceFrame = 0,
            stats = null, deepSkyStats = null, message = "", exportedFiles = emptyList(),
            analysisInputs = null, resultInputs = null) }
        if (file != null) reloadSource(file)
    }

    fun loadFile(file: File) = runTask(StackTaskPhase.READING) { prepareSource(file, null) }

    fun loadFitsFiles(files: List<File>) {
        val selected = files.distinct().toList()
        if (selected.isEmpty()) return
        runTask(StackTaskPhase.READING) {
            check(selected.all { it.isFile && it.isFitsImage() }) { "stack_fits_invalid" }
            prepareSource(selected.first(), selected)
        }
    }

    private fun reloadSource(file: File) {
        val selected = looseFitsFiles
        runTask(StackTaskPhase.READING) { prepareSource(file, selected) }
    }

    private suspend fun CoroutineScope.prepareSource(file: File, selected: List<File>?) {
        ensureOfflineAvailable()
        check(!isSourceBusy(file) && selected.orEmpty().none(isSourceBusy)) { "recording_active" }
        // Re-decoding the same source must not reset the user's ROI fields in the UI.
        val oldTask = _task.value
        val retainedSource = oldTask.source?.takeIf { it.identity == sourceIdentity(file, fitsMembers(file, selected)) }
        analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
        planetaryProduct = null
        sourceFile = null
        looseFitsFiles = selected
        editedSourceNeedsReload = false
        synchronized(stateLock) {
            planetaryPreview = null; _sourcePreview.value = null
            if (activeMode == StackMode.PLANETARY) _preview.value = null
        }
        _task.value = StackingTaskState(phase = StackTaskPhase.READING, source = retainedSource)
        sourceFile = file // Retain a chosen file even if Auto cannot understand its CFA declaration.
        source(file).use { source ->
            val info = source.info
            // Keep a validated source selectable when the chosen decoder exceeds the budget
            // or fails to decode. The user can then select a cheaper algorithm and retry.
            sourceFile = file
            _task.value = StackingTaskState(phase = StackTaskPhase.READING, source = info)
            // Selecting a large recording must show a bounded full-field preview before
            // science admission, so the user can actually choose a crop or software Bin.
            val bitmap = if (source is SerSource) {
                source.reader.readPreviewBitmap(0, maxPixels = 262_144) { ensureActive() }
                    ?: error(source.reader.lastError ?: "read_failed")
            } else previewFitsFrame(info.fitsFiles.first()) { ensureActive() }
            ensureActive()
            publishPlanetaryPreview(bitmap, sourceImage = true)
            sourceFile = file
            _task.value = StackingTaskState(phase = StackTaskPhase.READY, source = info)
        }
    }

    fun refreshEditedSource(file: File) = synchronized(stateLock) {
        val current = sourceFile ?: return
        if (current.absoluteFile != file.absoluteFile && looseFitsFiles.orEmpty().none { it.absoluteFile == file.absoluteFile }) return
        // Old products own their original source snapshot and become stale after editing.
        if (live.state.value.phase == LiveStackPhase.EMPTY) reloadSource(current)
        else editedSourceNeedsReload = true
    }

    fun importFiles(uris: List<Uri>) {
        if (uris.size == 1) importFile(uris.single())
        else if (uris.isNotEmpty()) runTask(StackTaskPhase.READING) { importFitsSequence(uris.distinct()) }
    }

    private suspend fun CoroutineScope.importFitsSequence(uris: List<Uri>) {
        val root = app.getExternalFilesDir("recordings") ?: error("storage_unavailable")
        val parent = File(root, "FITS")
        check(parent.isDirectory || parent.mkdirs()) { "storage_unavailable" }
        val token = UUID.randomUUID().toString()
        val staging = File(parent, ".partial-$token")
        val target = File(parent, "FITS-$token")
        check(staging.mkdir()) { "storage_unavailable" }
        try {
            _task.update { it.copy(total = uris.size.toLong(), completed = 0) }
            for ((index, uri) in uris.withIndex()) {
                ensureActive()
                try { ExternalMediaImporter.importFitsFrame(app, uri, staging) }
                catch (failure: ExternalMediaImportException) {
                    error(when (failure.reason) {
                        ExternalMediaImportError.NO_SPACE, ExternalMediaImportError.TOO_LARGE -> "storage_full"
                        ExternalMediaImportError.UNSUPPORTED -> "stack_fits_only_import"
                        else -> "stack_fits_invalid"
                    })
                }
                _task.update { it.copy(completed = index + 1L) }
            }
            ensureActive()
            check(staging.renameTo(target)) { "storage_unavailable" }
            prepareSource(target, null)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun importFile(uri: Uri) = runTask(StackTaskPhase.READING) {
        ensureOfflineAvailable()
        var displayName = "import.ser"
        var declaredSize = -1L
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { displayName = cursor.getString(it) ?: displayName }
                cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let { declaredSize = cursor.getLong(it) }
            }
        }
        val extension = ExternalMediaImporter.supportedExtension(displayName, app.contentResolver.getType(uri)?.lowercase())
        if (extension == "fit" || extension == "fits") {
            importFitsSequence(listOf(uri))
            return@runTask
        }
        val recordings = app.getExternalFilesDir("recordings") ?: error("storage_unavailable")
        val dir = File(recordings, if (displayName.endsWith(".pser", true)) "PSER" else "SER")
        check(dir.isDirectory || dir.mkdirs()) { "storage_unavailable" }
        check(declaredSize < 0 || dir.usableSpace > declaredSize + 16L * 1024 * 1024) { "storage_full" }
        val safeName = displayName.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").takeLast(100)
        val target = File(dir, "import-${UUID.randomUUID()}-$safeName")
        val partial = File(dir, target.name + ".partial")
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        _task.update { it.copy(completed = copied, total = maxOf(0L, declaredSize)) }
                    }
                }
            } ?: error("source_unreadable")
            // Validate the recording before publishing the import, but defer processing
            // budget checks: a valid file may fit a cheaper demosaic algorithm.
            try {
                serSource(partial).use { }
            } catch (failure: IllegalStateException) {
                if (_serCfaInterpretation.value != SerCfaInterpretation.AUTO || failure.message != "cfa_unknown_header") throw failure
                // A valid single-sample container with missing CFA metadata can be retained
                // for the user's explicit choice. This inspection never decodes any pixels.
                SERReader(partial, endianConvention, SerCfaInterpretation.MONO).use { reader ->
                    check(reader.open()) { reader.lastError ?: "invalid_source" }
                }
            }
            check(partial.renameTo(target)) { "storage_unavailable" }
            analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
            planetaryProduct = null
            sourceFile = null
            looseFitsFiles = null
            synchronized(stateLock) {
                planetaryPreview = null; _sourcePreview.value = null
                if (activeMode == StackMode.PLANETARY) _preview.value = null
            }
            _task.value = StackingTaskState(phase = StackTaskPhase.READING)
            sourceFile = target
            serSource(target).use {
                sourceFile = target
                _task.value = StackingTaskState(phase = StackTaskPhase.READING, source = it.info)
                val bitmap = it.reader.readPreviewBitmap(0, maxPixels = 262_144) { ensureActive() }
                    ?: error(it.reader.lastError ?: "read_failed")
                ensureActive()
                publishPlanetaryPreview(bitmap, sourceImage = true)
                sourceFile = target
                _task.value = StackingTaskState(phase = StackTaskPhase.READY, source = it.info)
            }
        } finally { partial.delete() }
    }

    fun analyze(roi: PixelRoi?, localAlignment: Boolean, softwareBin: Int = 1) = runTask(StackTaskPhase.ANALYZING) {
        ensureOfflineAvailable()
        check(_offlineTarget.value == StackTarget.PLANETARY) { "stack_target_changed" }
        val file = sourceFile ?: error("choose_source")
        check(!isSourceBusy(file)) { "recording_active" }
        analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
        planetaryProduct = null
        _task.update { it.copy(histogram = emptyList(), qualityFrames = 0, referenceFrame = 0,
            stats = null, deepSkyStats = null, analysisInputs = null, resultInputs = null) }
        source(file, roi, softwareBin).use { source ->
            checkBudget(source)
            check(_task.value.source?.identity == source.info.identity) { "source_changed" }
            val options = PlanetaryOptions(localAlignment = localAlignment,
                memoryBudgetBytes = memoryBudgetBytes - source.processingOverheadBytes)
            val result = engine.analyze(source, options, cache, control())
            try {
                synchronized(stateLock) {
                    ensureActive()
                    check(_offlineTarget.value == StackTarget.PLANETARY) { "stack_target_changed" }
                    analysis = result
                    analysisIdentity = source.info.decodingIdentity
                    analysisCalibration = source.calibration
                    analysisDemosaic = source.algorithm
                    analysisRegion = source.plan.region
                    analysisBin = softwareBin
                    _task.update { it.copy(phase = StackTaskPhase.ANALYZED, source = source.info,
                        analysisInputs = source.inputs(localAlignment),
                        histogram = result.histogram.toList(), qualityFrames = result.validFrames,
                        referenceFrame = result.referenceFrame, message = "",
                        completed = result.frameCount, total = result.frameCount) }
                }
            }
            catch (failure: Throwable) { result.close(); throw failure }
        }
    }

    fun stack(selection: PlanetarySelection) = runTask(StackTaskPhase.REGISTERING) {
        ensureOfflineAvailable()
        check(_offlineTarget.value == StackTarget.PLANETARY) { "stack_target_changed" }
        val file = sourceFile ?: error("choose_source")
        check(!isSourceBusy(file)) { "recording_active" }
        val quality = analysis ?: error("analyze_first")
        // Keep the display bitmap, but release the previous full-resolution product before
        // allocating another stack. Export and rendering were already joined by runTask.
        planetaryProduct = null
        _task.update { it.copy(resultInputs = null, stats = null) }
        source(file, analysisRegion, analysisBin).use { source ->
            checkBudget(source)
            check(source.info.decodingIdentity == analysisIdentity) { "source_changed" }
            check(source.calibration === analysisCalibration) { "calibration_changed_analyze_again" }
            check(source.algorithm == analysisDemosaic) { "demosaic_changed_analyze_again" }
            val result = engine.stack(source, quality, selection, control())
            ensureActive()
            check(sourceIdentity(file, fitsMembers(file, looseFitsFiles)) == source.info.identity) { "source_changed" }
            val stats = result.stats.copy(estimatedPeakBytes = source.plan.workingBytes)
            val meta = linkedMapOf(
                "kind" to "planetary", "workflow" to "offline", "target" to "planetary",
                "estimatedTotalBytes" to source.plan.workingSet().totalBytes.toString(),
                "source" to file.name, "sourceIdentity" to source.info.identity,
                "decodingIdentity" to source.info.decodingIdentity,
                "cfaInterpretation" to source.interpretation.name,
                "headerColorId" to source.info.headerColorId.toString(),
                "effectiveSensorLayout" to source.info.effectiveLayout,
                "frameCount" to stats.stackedFrames.toString(), "exposureSeconds" to stats.effectiveExposureSeconds.toString(),
                "unknownExposureFrames" to stats.framesWithUnknownExposure.toString(),
                "inputFormat" to source.inputFormat, "exposureSource" to source.exposureSource,
                "demosaicAlgorithm" to if (source.info.isBayer) source.algorithm.name else "NONE",
                "demosaicScratchBytes" to source.demosaicScratchBytes.toString(),
                "qualitySelection" to JSONObject().apply { put("percent", selection.percent); put("count", selection.count ?: JSONObject.NULL) }.toString(),
                "registration" to JSONObject().apply {
                    put("referenceFrame", stats.referenceFrame); put("alignmentPoints", stats.alignmentPoints)
                    put("modeCounts", JSONObject(stats.modeCounts.mapKeys { it.key.name }))
                    put("rejections", JSONObject(stats.rejectionCounts.mapKeys { it.key.name }))
                    put("meanCorrelation", stats.meanCorrelation); put("selectedFrames", stats.selectedFrames)
                    put("elapsedMillis", stats.elapsedMillis); put("estimatedPeakBytes", stats.estimatedPeakBytes)
                    put("localRequested", quality.options.localAlignment)
                    put("roi", quality.options.roi?.let { JSONArray(listOf(it.left, it.top, it.width, it.height)) } ?: JSONObject.NULL)
                    put("quality", "noise-corrected smoothed gradient within ROI; global frame ranking")
                }.toString()
            )
            if (source is SerSource) {
                meta["byteOrderConvention"] = endianConvention.name
                meta["sampleAlignment"] = sampleAlignment.name
            }
            meta.putAll(source.calibrationMetadata())
            synchronized(stateLock) {
                ensureActive()
                check(_offlineTarget.value == StackTarget.PLANETARY) { "stack_target_changed" }
                planetaryProduct = StackProduct(result.image, result.weights, meta)
                _task.update { it.copy(phase = StackTaskPhase.COMPLETE, stats = stats, deepSkyStats = null,
                    resultInputs = it.analysisInputs?.copy(selection = selection), message = "") }
                scheduleRender(StackMode.PLANETARY)
            }
        }
    }

    fun stackDeepSky(roi: PixelRoi? = null, softwareBin: Int = 1) =
        runTask(StackTaskPhase.REFERENCE_SELECTION) {
        ensureOfflineAvailable()
        check(_offlineTarget.value == StackTarget.DEEP_SKY) { "stack_target_changed" }
        val file = sourceFile ?: error("choose_source")
        check(!isSourceBusy(file)) { "recording_active" }
        analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
        planetaryProduct = null
        _task.update { it.copy(histogram = emptyList(), qualityFrames = 0, referenceFrame = 0,
            stats = null, deepSkyStats = null, analysisInputs = null, resultInputs = null) }
        source(file, roi, softwareBin).use { source ->
            checkBudget(source)
            check(_task.value.source?.identity == source.info.identity) { "source_changed" }
            val result = OfflineDeepSkyStacker().stack(source,
                DeepSkyConfig(memoryBudgetBytes = memoryBudgetBytes),
                checkCancelled = { ensureActive() },
                progress = { stage, completed, total, stats ->
                    ensureActive()
                    _task.update {
                        it.copy(
                            phase = when (stage) {
                                OfflineDeepSkyPhase.REFERENCE -> StackTaskPhase.REFERENCE_SELECTION
                                OfflineDeepSkyPhase.STACKING -> StackTaskPhase.STACKING
                            },
                            completed = completed,
                            total = total,
                            qualityFrames = stats.accepted.toLong()
                        )
                    }
                    recordMemory()
                }, decoderWorkingBytes = source.processingOverheadBytes - source.calibration.heapBytes,
                retainedCalibrationBytes = source.calibration.heapBytes)
            ensureActive()
            check(sourceIdentity(file, fitsMembers(file, looseFitsFiles)) == source.info.identity) { "source_changed" }
            val stats = result.stats
            val memory = source.plan.deepSkyMemory()
            val meta = linkedMapOf(
                "kind" to "offline_deep_sky", "workflow" to "offline", "target" to "deep_sky",
                "algorithm" to "rigid_star_ransac_online_welford_sigma",
                "source" to file.name, "sourceIdentity" to source.info.identity,
                "decodingIdentity" to source.info.decodingIdentity,
                "cfaInterpretation" to source.interpretation.name,
                "headerColorId" to source.info.headerColorId.toString(),
                "effectiveSensorLayout" to source.info.effectiveLayout,
                "frameCount" to stats.stack.accepted.toString(),
                "exposureSeconds" to stats.stack.exposureSeconds.toString(),
                "unknownExposureFrames" to stats.unknownExposureFrames.toString(),
                "exposureSource" to source.exposureSource, "inputFormat" to source.inputFormat,
                "demosaicAlgorithm" to if (source.info.isBayer) source.algorithm.name else "NONE",
                "demosaicScratchBytes" to source.demosaicScratchBytes.toString(),
                "qualitySelection" to "all_frames_passing_star_field_and_registration_checks",
                "memoryEstimate" to JSONObject().apply {
                    put("stackingBytes", memory.stackingBytes); put("accumulatorBytes", memory.accumulatorBytes)
                    put("totalPeakBytes", source.plan.workingSet().totalBytes)
                    put("previewBytes", memory.previewBytes)
                    put("exportBytes", memory.exportBytes); put("peakBytes", memory.peakBytes)
                    put("inputOwnership", "reused_caller_buffer")
                    put("resultOwnership", "copied_from_native_accumulator")
                }.toString(),
                "registration" to JSONObject().apply {
                    put("referenceFrame", stats.referenceFrame)
                    put("referencePolicy", "quality_and_registration_stability_preselection")
                    stats.referenceQuality?.let { quality ->
                        put("candidateFrames", OfflineDeepSkyStacker.referenceIndices(stats.inputFrames).size)
                        put("score", quality.score)
                        put("stars", quality.starCount)
                        put("medianElongation", quality.elongation)
                        put("background", quality.background)
                        put("noise", quality.noise)
                        put("relativeStarFlux", quality.relativeStarFlux)
                        put("registrationSuccess", quality.registrationSuccess)
                        put("registrationRmsPx", quality.registrationRmsPx)
                        put("comparedFrames", quality.comparedFrames)
                    }
                    put("inputFrames", stats.inputFrames); put("acceptedFrames", stats.stack.accepted)
                    put("rejectedFrames", stats.stack.rejected); put("rejections", JSONObject(stats.rejectionCounts.mapKeys { it.key.name }))
                    put("registrationRmsPx", stats.stack.registrationRmsPx); put("rotationDegrees", stats.stack.rotationDegrees)
                    put("stars", stats.stack.stars); put("rejectedPixelSamples", stats.stack.rejectedPixelSamples)
                    put("elapsedMillis", stats.elapsedMillis); put("estimatedWorkingBytes", stats.stack.estimatedWorkingBytes)
                }.toString(),
                "rejectionLimit" to DeepSkyStacker.REJECTION_LIMITATION,
                "frameLimit" to DeepSkyStacker.FRAME_LIMITATION
            )
            if (source is SerSource) {
                meta["byteOrderConvention"] = endianConvention.name
                meta["sampleAlignment"] = sampleAlignment.name
            }
            meta.putAll(source.calibrationMetadata())
            synchronized(stateLock) {
                ensureActive()
                check(_offlineTarget.value == StackTarget.DEEP_SKY) { "stack_target_changed" }
                planetaryProduct = StackProduct(result.image, result.weights, meta)
                _task.update { it.copy(phase = StackTaskPhase.COMPLETE, deepSkyStats = stats, stats = null,
                    resultInputs = source.inputs(),
                    qualityFrames = stats.stack.accepted.toLong(), referenceFrame = stats.referenceFrame, message = "") }
                scheduleRender(StackMode.PLANETARY)
            }
        }
    }

    fun clearPlanetary() = runTask(StackTaskPhase.EMPTY) {
        backgroundModelCache.clear()
        analysis?.close(); analysis = null
        analysisCalibration = null
        analysisDemosaic = null
        planetaryProduct = null; sourceFile = null; looseFitsFiles = null
        synchronized(stateLock) {
            planetaryPreview = null; _sourcePreview.value = null
            if (activeMode == StackMode.PLANETARY) _preview.value = null
        }
        _task.value = StackingTaskState()
    }

    fun export(): Unit = synchronized(stateLock) {
        val mode = activeMode
        val displayed = product(mode) ?: run { report("no_result"); return }
        val parameters = _processing.value
        val capturedTarget = target(mode)
        val capturedLiveGeneration = if (mode == StackMode.LIVE) liveGeneration() else -1L
        val adapt = needsAutoStretchLocked(mode, parameters)
        val allRecipes = ProcessingPreset.values().associate { preset -> preset.name to
            StackResultMetadata.parameters(if (preset == parameters.preset) parameters else
                recipes[Triple(mode, target(mode), preset)] ?: StackProcessingParameters.preset(preset)) }
        runTask(StackTaskPhase.EXPORTING) {
            fun save(image: LinearSamples, weights: PixelWeights, productMetadata: Map<String, String>) {
                // The live worker holds accumulation for the full export. The scientific image
                // retains native dimensions even though the displayed product is a small preview.
                // Reserve EXPORTING immediately, including automatic display adaptation. Navigation
                // can no longer cancel a Save request by cancelling its former preview renderer.
                val effective = if (adapt) StackAutoStretch.estimate(image, parameters, weights, backgroundModelCache) { !isActive }
                    ?: parameters else parameters
                ensureActive()
                synchronized(stateLock) {
                    ensureActive()
                    if (adapt && (mode != StackMode.LIVE || capturedLiveGeneration == liveGeneration())) {
                        if (mode == StackMode.LIVE) liveAutoStretchEligible = false
                        if (pendingAutoStretchMode == mode) pendingAutoStretchMode = null
                        // Preserve edits made after Save. The output still uses the captured recipe;
                        // an unchanged workspace adopts it so its preview agrees with the PNG.
                        if (activeMode == mode && target(mode) == capturedTarget && _processing.value == parameters) {
                            _processing.value = effective
                            rememberRecipeLocked(effective)
                        } else if (recipes[Triple(mode, capturedTarget, parameters.preset)] == parameters) {
                            recipes[Triple(mode, capturedTarget, parameters.preset)] = effective
                        }
                    }
                }
                val processed = StackPostProcessor.prepareExport(image, effective, backgroundModelCache) { !isActive }
                val root = app.getExternalFilesDir("captures") ?: error("storage_unavailable")
                val fitsDir = File(root, "FITS").also { check(it.isDirectory || it.mkdirs()) }
                val pngDir = File(root, "JPG").also { check(it.isDirectory || it.mkdirs()) }
                val expectedBytes = image.pixelCount.toLong() * image.channels * 6L + 16L * 1024 * 1024
                check(root.usableSpace >= expectedBytes) { "storage_full" }
                val stem = "stack-${productMetadata["workflow"] ?: mode.name.lowercase()}-${productMetadata["target"] ?: "planetary"}-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}-${effective.preset.name.lowercase()}"
                val fits = File(fitsDir, "$stem-linear.fits")
                val png = File(pngDir, "$stem.png")
                val recipe = File(pngDir, "$stem.json")
                val metadata = productMetadata + mapOf(
                    "schema" to "indigo-stack-1", "linearFits" to fits.name, "processedPng" to png.name, "processedPngBits" to "16",
                    "processing" to StackResultMetadata.processing(processed).toString(),
                    "comparisonRecipes" to JSONObject(allRecipes + (effective.preset.name to StackResultMetadata.parameters(effective))).toString(),
                    "width" to image.width.toString(), "height" to image.height.toString(),
                    "channels" to image.channels.toString(), "pixelScale" to "normalized_linear_0_to_1",
                    "weightMin" to weights.minimum.toString(),
                    "weightMax" to weights.maximum.toString(),
                    "weightEncoding" to weights.encoding
                )
                // Publish the linear source last, after the display image and recipe are complete.
                StackExportTransaction(listOf(recipe, png, fits)).use { output ->
                    StackFitsWriter.write(output.temporary(fits), image, metadata) { ensureActive() }
                    _task.update { it.copy(completed = 1, total = 3) }
                    StackPngExport.write(output.temporary(png), processed) { ensureActive() }
                    _task.update { it.copy(completed = 2, total = 3) }
                    java.io.FileOutputStream(output.temporary(recipe)).use { stream ->
                        stream.write(JSONObject(metadata).toString(2).toByteArray(Charsets.UTF_8)); stream.fd.sync()
                    }
                    output.commit { ensureActive() }
                    _task.update { it.copy(phase = StackTaskPhase.COMPLETE, completed = 3, total = 3,
                        exportedFiles = listOf(fits, png, recipe).map(File::getAbsolutePath), message = "export_success") }
                }
            }
            if (mode == StackMode.LIVE) live.withExportSnapshot(capturedLiveGeneration) {
                save(it.image, it.weights, liveMetadata(it.state, it.details))
            } else save(displayed.image, displayed.weights, displayed.metadata)
        }
    }

    fun cancel(reason: String = "cancelled") = synchronized(stateLock) {
        taskJob?.cancel(CancellationException(reason))
        cancelRenderingLocked()
    }

    fun cancelRendering() = synchronized(stateLock) {
        userChangedRecipeLocked()
        cancelRenderingLocked()
    }

    fun onBackground() = synchronized(stateLock) {
        foreground = false
        live.pause("background_paused")
        cancel("background_cancelled")
        calibration.cancel()
    }

    fun onForeground() = synchronized(stateLock) {
        foreground = true
        if (!closed) scheduleRender(activeMode)
    }

    fun report(reason: String) {
        if (reason.isNotBlank() && _task.value.message != reason) FileLogger.i("Stacking", "Message mode=$activeMode: $reason")
        _task.update { it.copy(message = reason) }
    }

    private fun publishPlanetaryPreview(bitmap: Bitmap, sourceImage: Boolean = false) = synchronized(stateLock) {
        if (closed) bitmap.recycle() else {
            if (sourceImage) _sourcePreview.value = bitmap
            planetaryPreview = bitmap
            if (activeMode == StackMode.PLANETARY) _preview.value = bitmap
        }
    }

    private fun cancelRenderingLocked() {
        renderSerial++
        pendingRenderMode = null
        renderJob?.cancel()
    }

    private fun scheduleRender(mode: StackMode, replaceRunning: Boolean = true) = synchronized(stateLock) {
        if (closed || !foreground || activeMode != mode || product(mode) == null) return
        pendingRenderMode = mode
        if (replaceRunning) {
            renderSerial++
            renderJob?.cancel()
        }
        startPendingRenderLocked()
    }

    private fun needsAutoStretchLocked(mode: StackMode, parameters: StackProcessingParameters): Boolean =
        pendingAutoStretchMode == mode ||
            (mode == StackMode.LIVE && liveAutoStretchEligible && parameters.preset != ProcessingPreset.RAW)

    /** At most one running render and one conflated mode token, never a queue of image copies.
     * Live snapshots do not cancel a slow render; the next render picks the latest product.
     * Recipe/mode/reset changes cancel it and cannot publish the old recipe afterward.
     */
    private fun startPendingRenderLocked() {
        if (closed || !foreground || taskRunning || renderJob != null) return
        val mode = pendingRenderMode ?: return
        pendingRenderMode = null
        if (mode != activeMode) return
        val snapshot = product(mode) ?: return
        val p = _processing.value
        val adapt = needsAutoStretchLocked(mode, p)
        val serial = renderSerial
        val liveEpoch = if (mode == StackMode.LIVE) liveGeneration() else -1L
        _rendering.value = true
        val job = scope.launch(renderer, start = CoroutineStart.LAZY) {
            try {
                delay(120)
                val estimated = if (adapt) StackAutoStretch.estimate(snapshot.image, p, snapshot.weights, backgroundModelCache) {
                    !isActive || serial != renderSerial
                } else null
                ensureActive()
                val effective = synchronized(stateLock) {
                    if (closed || !foreground || serial != renderSerial || activeMode != mode ||
                        (mode == StackMode.LIVE && liveEpoch != liveGeneration())) throw CancellationException("Obsolete display recipe")
                    if (adapt) {
                        if (mode == StackMode.LIVE) liveAutoStretchEligible = false
                        if (pendingAutoStretchMode == mode) pendingAutoStretchMode = null
                        if (estimated != null) {
                            rememberRecipeLocked(p)
                            _processing.value = estimated
                            rememberRecipeLocked(estimated)
                            report("")
                        } else report("auto_stretch_unavailable")
                    }
                    estimated ?: p
                }
                val result = StackPostProcessor.prepare(snapshot.image, effective, backgroundModelCache) { !isActive || serial != renderSerial }
                ensureActive()
                val bitmap = StackBitmap.create(result, OfflineDeepSkyMemory.PREVIEW_MAX_SIDE) { ensureActive() }
                synchronized(stateLock) {
                    if (!closed && foreground && serial == renderSerial && activeMode == mode &&
                        (mode != StackMode.LIVE || liveEpoch == liveGeneration())) {
                        _preview.value = bitmap
                        if (mode == StackMode.LIVE) _livePreview.value = bitmap else planetaryPreview = bitmap
                        _backgroundWarning.value = result.background?.takeIf { !it.applied }?.reason.orEmpty()
                    } else bitmap.recycle()
                }
            } catch (_: CancellationException) {
            } catch (error: Exception) {
                report(error.message ?: "processing_failed")
            } catch (_: OutOfMemoryError) {
                report("memory_budget")
            }
        }
        renderJob = job
        job.invokeOnCompletion {
            synchronized(stateLock) {
                if (renderJob === job) {
                    renderJob = null
                    _rendering.value = false
                    startPendingRenderLocked()
                }
            }
        }
        job.start()
    }

    private fun runTask(phase: StackTaskPhase, action: suspend CoroutineScope.() -> Unit): Unit = synchronized(stateLock) {
        if (closed) return
        if (calibration.state.value.busy && phase != StackTaskPhase.EMPTY) { report("calibration_busy"); return }
        if (phase !in setOf(StackTaskPhase.EXPORTING, StackTaskPhase.EMPTY) && live.state.value.phase != LiveStackPhase.EMPTY) {
            report("reset_live_first")
            return
        }
        val serial = ++taskSerial
        // Requests for an old offline image must not be applied to a replacement source/stack.
        if (phase != StackTaskPhase.EXPORTING && pendingAutoStretchMode == StackMode.PLANETARY) pendingAutoStretchMode = null
        val previous = taskJob
        previous?.cancel()
        taskRunning = true // Reserve synchronously, before another button can start live capture.
        val oldRender = renderJob
        cancelRenderingLocked()
        _task.update { it.copy(phase = phase, completed = 0, total = 0, message = "", exportedFiles = emptyList()) }
        fun failed(next: StackTaskPhase, message: String) = synchronized(stateLock) {
            if (serial == taskSerial) _task.update { it.copy(phase = next, message = message) }
        }
        val job = scienceScope.launch(start = CoroutineStart.LAZY) {
            try {
                previous?.join()
                oldRender?.join()
                ensureActive()
                synchronized(stateLock) {
                    if (serial == taskSerial) _task.update { it.copy(phase = phase, completed = 0, total = 0, message = "") }
                }
                action()
            }
            catch (error: CancellationException) { failed(StackTaskPhase.CANCELLED, error.message ?: "cancelled") }
            catch (error: Exception) {
                FileLogger.e("Stacking", "Task failed phase=$phase source=${_task.value.source?.width}x${_task.value.source?.height}", error)
                failed(StackTaskPhase.FAILED, error.message ?: "processing_failed")
            }
            catch (error: OutOfMemoryError) {
                FileLogger.e("Stacking", "Task exhausted memory phase=$phase budget=$memoryBudgetBytes", error)
                failed(StackTaskPhase.FAILED, "memory_budget")
            }
            finally { recordMemory() }
        }
        taskJob = job
        job.invokeOnCompletion { cause -> synchronized(stateLock) {
            if (serial == taskSerial) {
                taskRunning = false
                calibration.updateLock()
                if (cause is CancellationException) failed(StackTaskPhase.CANCELLED, cause.message ?: "cancelled")
                if (!closed && foreground) scheduleRender(activeMode, replaceRunning = false)
            }
        } }
        job.start()
    }

    private fun ensureOfflineAvailable() {
        check(live.state.value.phase == LiveStackPhase.EMPTY) { "reset_live_first" }
    }

    private fun checkBudget(source: OfflineStackSource) {
        FileLogger.i("Stacking", "Offline input=${source.info.width}x${source.info.height} region=${source.plan.region} " +
            "bin=${source.plan.softwareBin} output=${source.width}x${source.height} estimate=${source.plan.workingBytes} " +
            "budget=$memoryBudgetBytes heapLimit=$heapLimitBytes target=${source.plan.target}")
        val available = availableBudget(source.calibration.heapBytes, source.plan.workingBytes)
        val system = systemBudget(source.calibration.heapBytes, refresh = true)
        FileLogger.i("Stacking", "Offline admission heap=$available system=$system estimate=${source.plan.workingSet()}")
        source.plan.issue(available, system)?.let { error(it) }
    }

    fun offlinePlan(region: PixelRoi? = null, softwareBin: Int = 1): OfflineRegionPlan? {
        val info = _task.value.source ?: return null
        return runCatching { OfflineRegionPlan(info.width, info.height,
            info.sensorFormat ?: _serCfaInterpretation.value.sensorFormat(info.headerColorId, info.bits),
            region ?: PixelRoi(0, 0, info.width, info.height), _demosaicAlgorithm.value, _offlineTarget.value,
            softwareBin, calibration.memoryBytes, calibration.enabled) }.getOrNull()
    }

    private fun CoroutineScope.control() = PlanetaryControl(checkCancelled = { ensureActive() }, progress = { progress ->
        ensureActive()
        _task.update { it.copy(phase = when (progress.phase) {
            PlanetaryPhase.READ -> if (it.phase == StackTaskPhase.ANALYZING || it.phase == StackTaskPhase.READING) StackTaskPhase.ANALYZING else it.phase
            PlanetaryPhase.ANALYZE -> StackTaskPhase.ANALYZING
            PlanetaryPhase.REGISTER -> StackTaskPhase.REGISTERING
            PlanetaryPhase.STACK -> StackTaskPhase.STACKING
            PlanetaryPhase.COMPLETE -> StackTaskPhase.COMPLETE
        }, completed = progress.completed, total = progress.total) }
        recordMemory()
    })

    private fun recordMemory() {
        val java = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        val native = Debug.getNativeHeapAllocatedSize()
        _task.update { it.copy(javaPeakBytes = maxOf(java, it.javaPeakBytes), nativePeakBytes = maxOf(native, it.nativePeakBytes)) }
    }

    private fun fitsMembers(file: File, selected: List<File>?): List<File>? = when {
        selected != null -> selected
        file.isDirectory -> fitsSequenceMembers(file)
        file.isFitsImage() -> listOf(file)
        else -> null
    }

    private fun sourceIdentity(file: File, frames: List<File>?): String {
        if (frames == null) return identity(file)
        val digest = MessageDigest.getInstance("SHA-256")
        frames.forEach { member ->
            digest.update("${member.canonicalPath}\u0000${member.length()}\u0000${member.lastModified()}\u0000".toByteArray())
        }
        return "${file.canonicalPath}|${file.length()}|${file.lastModified()}|fits:" +
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private suspend fun CoroutineScope.source(file: File, region: PixelRoi? = null, softwareBin: Int = 1): OfflineStackSource {
        val frames = fitsMembers(file, looseFitsFiles) ?: return serSource(file, region, softwareBin)
        check(frames.isNotEmpty()) { "stack_fits_empty" }
        check(frames.none(isSourceBusy)) { "recording_active" }
        return FitsSequenceStackSource(file, frames, sourceIdentity(file, frames), _demosaicAlgorithm.value,
            region, softwareBin, _offlineTarget.value, calibration.snapshot()) { ensureActive() }
    }

    private suspend fun CoroutineScope.serSource(file: File, region: PixelRoi? = null, softwareBin: Int = 1): SerSource =
        SerSource(file, endianConvention, sampleAlignment, calibration.snapshot(), _demosaicAlgorithm.value,
            _serCfaInterpretation.value, region, softwareBin, _offlineTarget.value) { ensureActive() }

    private class SerSource(file: File, endian: SerEndianConvention, alignment: SampleAlignment,
        override val calibration: CalibrationSelection, override val algorithm: DemosaicAlgorithm,
        override val interpretation: SerCfaInterpretation,
        region: PixelRoi?, softwareBin: Int, target: StackTarget,
        private val cancelCheck: () -> Unit) : OfflineStackSource {
        val reader = SERReader(file, endian, interpretation).apply { sampleAlignment = alignment }
        private val decodeWorkspace = SerRegionDecoder.Workspace()
        override val info: StackSourceInfo
        private val capture: CalibrationCapture
        private val geometry: CalibrationGeometry
        override val plan: OfflineRegionPlan
        val calibrationOverheadBytes: Long
        override val inputFormat get() = "${reader.header?.colorId}/${info.bits}bit"
        override val exposureSource get() = "validated_capture_sidecar_or_unknown"
        init {
            try {
                check(reader.open()) { reader.lastError ?: "invalid_source" }
                val header = reader.header!!
                geometry = CalibrationGeometry.from(header.width, header.height, reader.sensorFormat, reader.sensorTraits)
                plan = OfflineRegionPlan(header.width, header.height, reader.sensorFormat,
                    region ?: PixelRoi(0, 0, header.width, header.height), algorithm, target, softwareBin,
                    calibration.heapBytes, calibration.enabled)
                val fileIdentity = identity(file)
                info = StackSourceInfo(file, header.width, header.height,
                    if (reader.sensorFormat.isMono) 1 else 3, header.pixelDepth, header.frameCount.toLong(), fileIdentity,
                    reader.sensorFormat.isBayer, header.colorId, geometry.layout,
                    interpretation.decodingIdentity(fileIdentity, endian.name, alignment.name, algorithm.name) +
                        "|region=${plan.region}|bin=$softwareBin",
                    header.colorId in 0..99)
                capture = if (calibration.enabled) CalibrationCoordinator.recordingCapture(file)
                    else runCatching { CalibrationCoordinator.recordingCapture(file) }.getOrDefault(CalibrationCapture())
                calibration.validate(geometry, capture)
                calibrationOverheadBytes = plan.calibrationOverheadBytes
            } catch (failure: Throwable) { reader.close(); throw failure }
        }
        override fun readFrame(index: Long): LinearImage {
            require(index in 0 until frameCount && index <= Int.MAX_VALUE)
            cancelCheck()
            return SerRegionDecoder.read(reader, index.toInt(), plan, calibration, geometry, capture, decodeWorkspace, cancelCheck)
        }
        override fun readFrameInto(index: Long, destination: FloatArray): LinearImage = readInto(index, destination, false)
        override fun readLuminanceInto(index: Long, destination: FloatArray): LinearImage = readInto(index, destination, true)
        private fun readInto(index: Long, destination: FloatArray, luminance: Boolean): LinearImage {
            require(index in 0 until frameCount && index <= Int.MAX_VALUE)
            cancelCheck()
            return SerRegionDecoder.readInto(reader, index.toInt(), plan, calibration, geometry, capture,
                decodeWorkspace, destination, luminance, cancelCheck)
        }
        override fun exposureSeconds(index: Long): Double = capture.exposureUs?.div(1_000_000.0) ?: 0.0
        override fun calibrationMetadata() = calibration.metadata() + mapOf(
            "sourceWidth" to info.width.toString(), "sourceHeight" to info.height.toString(),
            "sourceRegion" to JSONArray(listOf(plan.region.left, plan.region.top, plan.region.width, plan.region.height)).toString(),
            "softwareBin" to plan.softwareBin.toString(), "processingDomain" to "native_tiles_calibrate_demosaic_then_bin",
            "calibrationWorkingBytes" to calibrationOverheadBytes.toString(),
            "calibrationUnknownSettings" to JSONArray(calibration.unknownWarnings(geometry, capture)).toString()
        )
        override fun close() { try { reader.close() } finally { decodeWorkspace.release() } }
    }

    private fun liveMetadata(s: LiveStackState, details: Map<String, Any>): Map<String, String> {
        return details.mapValues { (_, value) -> when (value) {
            is Map<*, *> -> JSONObject(value).toString()
            is Collection<*> -> JSONArray(value).toString()
            else -> value.toString()
        } } + liveCalibration.metadata() + mapOf(
            "calibrationHeapBytes" to liveCalibration.heapBytes.toString(),
            "calibrationNativeBytes" to liveCalibration.nativeBytes.toString(),
            "calibrationUnknownSettings" to JSONArray(liveCalibrationWarnings).toString(),
            "demosaicAlgorithm" to (s.key?.takeIf { it.format.isBayer }?.demosaicAlgorithm?.name ?: "NONE"),
            "demosaicScratchBytes" to (s.key?.let { LiveFrameDecoder.plan(it).demosaicScratchBytes } ?: 0).toString(),
            "decoderWorkingBytes" to liveDecoderBytes.toString(),
            "decodedInputBytes" to (s.key?.let(LiveFrameDecoder::outputStorageBytes) ?: 0).toString(),
            "estimatedTotalBytes" to (s.key?.let { LiveStackMemory.workingSet(it, liveCalibration.heapBytes, liveCalibration.enabled).totalBytes } ?: 0).toString(),
            "estimatedWorkingBytes" to (s.key?.let {
                LiveStackAdmission.workingBytes(it, liveCalibration.heapBytes, liveCalibration.enabled)
            } ?: 0).toString(),
            "processingDomain" to "native_tiles_calibrate_demosaic_then_bin",
            "previewMaxSide" to LiveStackMemory.PREVIEW_MAX_SIDE.toString(),
            "sourceWidth" to (s.key?.width ?: 0).toString(),
            "sourceHeight" to (s.key?.height ?: 0).toString(),
            "hardwareBin" to (s.key?.hardwareBin ?: 1).toString(),
            "softwareBin" to (s.key?.softwareBin ?: 1).toString(),
            "kind" to if (s.key?.target == StackTarget.PLANETARY) "live_planetary" else "live_deep_sky",
            "workflow" to "live", "target" to if (s.key?.target == StackTarget.PLANETARY) "planetary" else "deep_sky",
            "source" to s.key?.camera.orEmpty(), "captureSettings" to s.key.toString(),
            "frameCount" to s.accepted.toString(), "exposureSeconds" to s.exposureSeconds.toString(),
            "received" to s.received.toString(), "rejected" to s.rejected.toString(), "queueDropped" to s.dropped.toString(),
            "registrationRmsPx" to if (s.key?.target == StackTarget.PLANETARY) "not_measured" else s.rmsPixels.toString(),
            "rotationDegrees" to if (s.key?.target == StackTarget.PLANETARY) "not_measured" else s.rotationDegrees.toString(),
            (if (s.key?.target == StackTarget.PLANETARY) "alignmentPoints" else "stars") to s.stars.toString(),
            "exposureSource" to "verified_acquisition_generation",
            "javaPeakBytes" to s.javaPeakBytes.toString(), "nativePeakBytes" to s.nativePeakBytes.toString()
        )
    }

    override fun close() {
        val jobs = synchronized(stateLock) {
            if (closed) return
            closed = true
            foreground = false
            cancelRenderingLocked()
            taskJob?.cancel()
            backgroundModelCache.clear()
            calibration.close()
            live.close()
            liveProduct = null; planetaryProduct = null; planetaryPreview = null; _sourcePreview.value = null
            _preview.value = null; _livePreview.value = null
            taskJob to renderJob
        }
        // Defer index cleanup until the running single worker has observed cancellation.
        CoroutineScope(worker + SupervisorJob()).launch {
            jobs.first?.join(); jobs.second?.join(); live.awaitClosed(); calibration.awaitClosed()
            analysis?.close(); analysis = null; analysisCalibration = null; analysisDemosaic = null
            liveCalibration = CalibrationSelection()
            worker.close(); renderer.close()
        }
    }

    companion object {
        private fun identity(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val block = ByteArray(64 * 1024)
                var remaining = 1024 * 1024
                while (remaining > 0) {
                    val read = input.read(block, 0, minOf(block.size, remaining))
                    if (read < 0) break
                    digest.update(block, 0, read); remaining -= read
                }
            }
            return "${file.canonicalPath}|${file.length()}|${file.lastModified()}|prefix-sha256:${digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }}"
        }
    }
}
