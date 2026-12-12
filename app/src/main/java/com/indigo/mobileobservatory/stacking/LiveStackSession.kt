package com.indigo.mobileobservatory.stacking

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.Closeable
import java.util.ArrayDeque

/** Science-affecting settings. A changed key can never be mixed into a session. */
data class StackSessionKey(
    val camera: String,
    val width: Int,
    val height: Int,
    val format: PixelFormat,
    val roi: Roi,
    val hardwareBin: Int,
    val softwareBin: Int,
    val exposureUs: Double,
    val gain: Float,
    val filter: String,
    val readout: String,
    val offset: Float? = null,
    val pixelTraits: PixelTraits = PixelTraits(alignment = SampleAlignment.RIGHT),
    val demosaicAlgorithm: DemosaicAlgorithm = DemosaicAlgorithm.DDFAPD,
    val target: StackTarget = StackTarget.DEEP_SKY,
    val sensorOriginX: Int = 0,
    val sensorOriginY: Int = 0
) {
    val sensorRoiX: Int get() = sensorOriginX + roi.x
    val sensorRoiY: Int get() = sensorOriginY + roi.y

    /** Raw SER capture is independent of the subsequent CFA interpolation choice. */
    fun rawRecordingKey(): StackSessionKey =
        if (demosaicAlgorithm == DemosaicAlgorithm.BILINEAR && target == StackTarget.DEEP_SKY) this
        else copy(demosaicAlgorithm = DemosaicAlgorithm.BILINEAR, target = StackTarget.DEEP_SKY)

    /** Software binning is applied after the raw frame is written and cannot alter its bytes. */
    fun rawCaptureKey(): StackSessionKey = if (softwareBin == 1) rawRecordingKey()
        else copy(demosaicAlgorithm = DemosaicAlgorithm.BILINEAR, target = StackTarget.DEEP_SKY, softwareBin = 1)
}

enum class LiveStackPhase { EMPTY, RUNNING, PAUSING, PAUSED, RESET_REQUIRED, FAILED, CLOSED }

data class LiveStackState(
    val phase: LiveStackPhase = LiveStackPhase.EMPTY,
    val received: Long = 0,
    val accepted: Long = 0,
    val rejected: Long = 0,
    val dropped: Long = 0,
    val duplicates: Long = 0,
    val exposureSeconds: Double = 0.0,
    val stars: Int = 0,
    val rmsPixels: Double = 0.0,
    val rotationDegrees: Double = 0.0,
    val processingMs: Double = 0.0,
    val javaPeakBytes: Long = 0,
    val nativePeakBytes: Long = 0,
    val reason: String = "",
    val key: StackSessionKey? = null,
    val generation: Long = 0,
    val imageVersion: Long = 0
)

/** Read-only pixels. Published previews are owned; export views are borrowed only for the
 * serialized export callback and must never escape it. */
data class LiveStackSnapshot(
    val image: LinearImage,
    val weights: PixelWeights,
    val state: LiveStackState,
    val details: Map<String, Any> = emptyMap()
)

data class LiveExportSource(
    val image: LinearSamples, val weights: PixelWeights, val state: LiveStackState,
    val details: Map<String, Any>
)

data class LiveFrameOutcome(
    val accepted: Boolean,
    val stars: Int,
    val rmsPixels: Double,
    val rotationDegrees: Double,
    val reason: String = "",
    val requiresReset: Boolean = false
)

/** Evaluated on the science worker before another frame enters the engine. */
data class LiveCaptureLimit(
    val frames: Long? = null,
    val exposureSeconds: Double? = null
) {
    fun reached(acceptedFrames: Long, accumulatedExposureSeconds: Double): Boolean =
        frames?.let { acceptedFrames >= it } == true ||
            exposureSeconds?.let { accumulatedExposureSeconds >= it } == true
}

/** Testable engine boundary. Called only by the single session worker. */
interface LiveStackEngine : AutoCloseable {
    override fun close() = Unit
    fun add(image: LinearImage, exposureSeconds: Double, cancelled: () -> Boolean): LiveFrameOutcome
    fun add(image: LinearSamples, exposureSeconds: Double, cancelled: () -> Boolean): LiveFrameOutcome {
        require(image is LinearImage) { "compact_input_unsupported" }
        return add(image, exposureSeconds, cancelled)
    }
    fun snapshot(state: LiveStackState): LiveStackSnapshot?
    fun previewSnapshot(state: LiveStackState, maxSide: Int): LiveStackSnapshot? = snapshot(state)
    /** Read only on the science worker, with ingestion/accumulation held until export returns. */
    fun exportSnapshot(state: LiveStackState): LiveStackSnapshot? = snapshot(state)
    fun exportSource(state: LiveStackState): LiveExportSource? = exportSnapshot(state)?.let {
        LiveExportSource(it.image, it.weights, state, it.details)
    }
    /** Additional resident memory created while preparing an export source. */
    fun exportAdditionalMemoryBytes(): Long = 0L
    /** Release any export-only arrays exposed through [exportSource]. */
    fun releaseExportSource() = Unit
    /** Small current statistics only; rejection updates must not copy accumulated image arrays. */
    fun snapshotDetails(): Map<String, Any>? = null
}

/**
 * Takes a private byte copy BEFORE the camera gives its buffer to PreviewPipeline.
 * Configurable bounded ownership; production admits one queued/processing input in total.
 * No bitmap, white balance, LP750 or preview stretch enters the science pipeline.
 * Reset changes an epoch, so an old in-flight result cannot repopulate a new stack.
 */
class LiveStackSession(
    scope: CoroutineScope,
    private val engineFactory: () -> LiveStackEngine,
    private val decode: (FrameData, StackSessionKey) -> LinearSamples,
    private val onSnapshot: (LiveStackSnapshot?) -> Unit,
    private val nativeHeapBytes: () -> Long = { 0L },
    private val nowNanos: () -> Long = System::nanoTime,
    private val queueCapacity: Int = 2,
    private val maxInputBytes: Long = MAX_INPUT_BYTES,
    private val onWorkerReset: () -> Unit = {},
    private val requireAdditionalSystemMemory: (Long) -> Unit = {},
    private val previewMaxSide: Int? = null,
    private val maxInFlightFrames: Int = queueCapacity + 1
) : Closeable {
    // One RGB48 packet at the supported pixel ceiling. Admission budgets its actual layout.
    companion object {
        const val MAX_INPUT_BYTES = LinearImage.MAX_PIXELS * 6
        const val CAPTURE_LIMIT_REASON = "capture_limit_reached"
    }
    private data class Packet(val frame: FrameData, val key: StackSessionKey, val generation: Long)
    private val lock = Any()
    private val queue = ArrayDeque<Packet>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _state = MutableStateFlow(LiveStackState())
    val state: StateFlow<LiveStackState> = _state.asStateFlow()
    @Volatile private var epoch = 0L
    @Volatile private var closed = false
    private var lastFrameId: Long? = null
    @Volatile var latestSnapshot: LiveStackSnapshot? = null
        private set
    private var workerEpoch = -1L
    private var engine: LiveStackEngine? = null
    private var lastPublish = 0L
    private var processingPacket = false
    private var exporting = false
    @Volatile private var captureLimit: LiveCaptureLimit? = null
    @Volatile private var captureLimitRevision = 0L
    private var appliedCaptureLimitRevision = 0L
    private val engineAdmissionLock = Any()
    private val job: Job

    init {
        require(queueCapacity in 1..4)
        require(maxInFlightFrames in 1..queueCapacity + 1)
        require(previewMaxSide == null || previewMaxSide > 0)
        job = scope.launch {
            try { for (signal in wake) {
                while (!closed) {
                    applyCaptureLimitRevisionOnWorker()
                    val packet = synchronized(lock) {
                        if (workerEpoch != epoch) {
                            releaseEngine()
                            workerEpoch = epoch
                        }
                        queue.pollFirst()?.also { processingPacket = true }
                    }
                    if (packet == null) {
                        applyCaptureLimitRevisionOnWorker()
                        finishPause()
                        break
                    }
                    try { process(packet) } finally { synchronized(lock) { processingPacket = false } }
                    // Free the invalidated engine before yielding to an offline job on the
                    // same dispatcher. Otherwise that job could retain both accumulators.
                    synchronized(lock) {
                        if (workerEpoch != epoch) { releaseEngine(); workerEpoch = epoch }
                    }
                    // Give snapshot exports and lifecycle work a turn even at a saturated input FPS.
                    yield()
                }
            } } finally { releaseEngine() }
        }
    }

    private fun releaseEngine() {
        engine?.close()
        engine = null
        onWorkerReset()
    }

    fun start(key: StackSessionKey) = synchronized(lock) {
        check(!closed)
        val old = _state.value
        check(old.phase == LiveStackPhase.EMPTY) { "Reset the previous live session first" }
        require(key.exposureUs.isFinite() && key.exposureUs > 0) { "Exposure must be known" }
        require(key.width > 0 && key.height > 0)
        lastFrameId = null
        _state.value = LiveStackState(phase = LiveStackPhase.RUNNING, key = key, generation = epoch)
        val reachedAtStart = captureLimit?.reached(0, 0.0) == true
        if (reachedAtStart) _state.value = _state.value.copy(
            phase = LiveStackPhase.PAUSING,
            reason = CAPTURE_LIMIT_REASON
        )
        wake.trySend(Unit)
    }

    /** Returns immediately without retaining camera-owned bytes on every path. */
    fun offer(frame: FrameData, key: StackSessionKey) {
        synchronized(lock) {
            val old = _state.value
            if (old.phase != LiveStackPhase.RUNNING || closed) return
            if (captureLimit?.reached(old.accepted, old.exposureSeconds) == true) {
                val queued = queue.size
                queue.clear()
                _state.value = old.copy(
                    phase = LiveStackPhase.PAUSING,
                    dropped = old.dropped + queued,
                    reason = CAPTURE_LIMIT_REASON
                )
                wake.trySend(Unit)
                return
            }
            if (key != old.key || frame.width != key.width || frame.height != key.height || frame.pixelFormat != key.format) {
                invalidateLocked("settings_changed")
                return
            }
            var next = old.copy(received = old.received + 1)
            if (lastFrameId?.let { frame.frameId <= it } == true) {
                _state.value = next.copy(duplicates = next.duplicates + 1)
                return
            }
            lastFrameId = frame.frameId
            val pixels = frame.width.toLong() * frame.height
            val length = pixels * frame.bytesPerPixel
            if (!LiveStackAdmission.outputFitsPixelLimit(frame.width, frame.height, key.softwareBin) ||
                pixels > maxInputBytes / frame.bytesPerPixel || length > frame.data.size) {
                _state.value = next.copy(phase = LiveStackPhase.FAILED, reason = "input_budget")
                queue.clear()
                return
            }
            if (exporting || queue.size >= queueCapacity ||
                queue.size + (if (processingPacket) 1 else 0) >= maxInFlightFrames) {
                _state.value = next.copy(dropped = next.dropped + 1)
                return
            }
            try {
                val owned = frame.copy(data = frame.data.copyOf(length.toInt()))
                queue.addLast(Packet(owned, key, epoch))
                _state.value = next
            } catch (_: OutOfMemoryError) {
                _state.value = next.copy(phase = LiveStackPhase.FAILED, reason = "memory_budget")
                queue.clear()
            }
        }
        wake.trySend(Unit)
    }

    fun pause(reason: String = "") = synchronized(lock) {
        if (_state.value.phase == LiveStackPhase.RUNNING) {
            val queued = queue.size
            queue.clear()
            _state.value = _state.value.copy(
                phase = LiveStackPhase.PAUSING,
                dropped = _state.value.dropped + queued,
                reason = reason
            )
            wake.trySend(Unit)
        }
    }

    /** Publishes a new limit; the science worker applies it at the next frame boundary. */
    fun updateCaptureLimit(limit: LiveCaptureLimit?) {
        captureLimit = limit
        captureLimitRevision++
        wake.trySend(Unit)
    }

    private fun applyCaptureLimitRevisionOnWorker() {
        val revision = captureLimitRevision
        if (revision == appliedCaptureLimitRevision) return
        synchronized(engineAdmissionLock) {
            synchronized(lock) {
                if (revision == appliedCaptureLimitRevision) return
                val old = _state.value
                val limit = captureLimit
                val reached = limit?.reached(old.accepted, old.exposureSeconds) == true
                if (old.phase == LiveStackPhase.PAUSED || old.phase == LiveStackPhase.PAUSING) {
                    // Changing the ceiling does not itself request a restart.
                    if (reached && old.reason.isEmpty()) _state.value = old.copy(reason = CAPTURE_LIMIT_REASON)
                    else if (!reached && old.reason == CAPTURE_LIMIT_REASON) _state.value = old.copy(reason = "")
                } else if (old.phase == LiveStackPhase.RUNNING && reached) {
                    val queued = queue.size
                    queue.clear()
                    _state.value = old.copy(
                        phase = LiveStackPhase.PAUSING,
                        dropped = old.dropped + queued,
                        reason = CAPTURE_LIMIT_REASON
                    )
                }
                appliedCaptureLimitRevision = revision
            }
        }
    }

    /** The SDK may restart its frame counter at one after capture stops. Call only after the
     * previous capture has stopped and before starting its replacement. Normal stack pause/
     * resume keeps the deduplication baseline; a capture restart preserves all accumulated data. */
    fun onCaptureRestarted() = synchronized(lock) {
        if (!closed && _state.value.phase in setOf(LiveStackPhase.PAUSING, LiveStackPhase.PAUSED)) {
            lastFrameId = null
        }
    }

    fun resume(key: StackSessionKey): Boolean = synchronized(lock) {
        if (_state.value.phase != LiveStackPhase.PAUSED) return false
        if (key != _state.value.key) {
            invalidateLocked("settings_changed")
            return false
        }
        val paused = _state.value
        if (captureLimit?.reached(paused.accepted, paused.exposureSeconds) == true) {
            _state.value = paused.copy(reason = CAPTURE_LIMIT_REASON)
            return false
        }
        _state.value = paused.copy(phase = LiveStackPhase.RUNNING, reason = "")
        true
    }

    /** Parameter writes and disconnect call this BEFORE changing the camera. */
    fun invalidate(reason: String = "settings_changed") = synchronized(lock) {
        if (_state.value.phase !in setOf(LiveStackPhase.EMPTY, LiveStackPhase.CLOSED)) invalidateLocked(reason)
    }

    private fun invalidateLocked(reason: String) {
        val discarded = queue.size
        queue.clear()
        _state.value = _state.value.copy(phase = LiveStackPhase.RESET_REQUIRED, reason = reason,
            dropped = _state.value.dropped + discarded)
        wake.trySend(Unit)
    }

    fun reset() {
        synchronized(lock) {
            epoch++
            queue.clear()
            lastFrameId = null
            latestSnapshot = null
            captureLimit = null
            captureLimitRevision++
            appliedCaptureLimitRevision = captureLimitRevision
            _state.value = LiveStackState(generation = epoch)
        }
        onSnapshot(null)
        wake.trySend(Unit)
    }

    private fun process(packet: Packet) {
        val started = nowNanos()
        try {
            val current = synchronized(lock) { _state.value }
            if (current.phase != LiveStackPhase.RUNNING ||
                captureLimit?.reached(current.accepted, current.exposureSeconds) == true) {
                if (current.phase == LiveStackPhase.RUNNING) {
                    pause(CAPTURE_LIMIT_REASON)
                }
                return
            }
            val decoded = decode(packet.frame, packet.key)
            if (epoch != packet.generation || closed) return
            val finalCheck = synchronized(lock) {
                val state = _state.value
                val reachesLimit = captureLimit?.reached(state.accepted, state.exposureSeconds) == true
                if (state.phase != LiveStackPhase.RUNNING) return@synchronized false
                if (reachesLimit) {
                    pause(CAPTURE_LIMIT_REASON)
                    false
                } else {
                    packet.generation
                }
            }
            if (finalCheck == false) return
            val outcome = synchronized(engineAdmissionLock) {
                val state = _state.value
                if (state.phase != LiveStackPhase.RUNNING) {
                    null
                } else {
                    val currentEngine = engine ?: engineFactory().also { engine = it }
                    currentEngine.add(decoded, packet.key.exposureUs / 1_000_000.0) {
                        val currentState = synchronized(lock) { _state.value }
                        closed || epoch != packet.generation ||
                            captureLimit?.reached(currentState.accepted, currentState.exposureSeconds) == true
                    }
                }
            }
            if (outcome == null) {
                synchronized(lock) {
                    val state = _state.value
                    if (state.phase == LiveStackPhase.RUNNING &&
                        captureLimit?.reached(state.accepted, state.exposureSeconds) == true) {
                        pause(CAPTURE_LIMIT_REASON)
                    }
                }
                return
            }
            synchronized(lock) {
                if (epoch != packet.generation || closed) return
                val old = _state.value
                // Invalidation keeps the last completed snapshot; never publish an in-flight
                // image whose science settings may have been changing during its exposure.
                if (old.phase == LiveStackPhase.RESET_REQUIRED) return
                val javaBytes = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
                _state.value = old.copy(
                    accepted = old.accepted + if (outcome.accepted) 1 else 0,
                    imageVersion = old.imageVersion + if (outcome.accepted) 1 else 0,
                    rejected = old.rejected + if (outcome.accepted) 0 else 1,
                    exposureSeconds = old.exposureSeconds + if (outcome.accepted) packet.key.exposureUs / 1_000_000.0 else 0.0,
                    stars = outcome.stars,
                    rmsPixels = outcome.rmsPixels,
                    rotationDegrees = outcome.rotationDegrees,
                    processingMs = (nowNanos() - started) / 1_000_000.0,
                    javaPeakBytes = maxOf(old.javaPeakBytes, javaBytes),
                    nativePeakBytes = maxOf(old.nativePeakBytes, nativeHeapBytes()),
                    reason = if (old.phase == LiveStackPhase.PAUSING) old.reason else outcome.reason
                )
                if (outcome.requiresReset) invalidateLocked(outcome.reason)
            }
            val limitReached = synchronized(lock) {
                val state = _state.value
                if (state.phase == LiveStackPhase.RUNNING &&
                    captureLimit?.reached(state.accepted, state.exposureSeconds) == true) {
                    pause(CAPTURE_LIMIT_REASON)
                    true
                } else {
                    false
                }
            }
            if (nowNanos() - lastPublish >= 1_000_000_000L || latestSnapshot == null || limitReached) {
                publish(packet.generation)
            }
        } catch (_: java.util.concurrent.CancellationException) {
            // Reset/close discards this generation and its engine.
        } catch (error: Exception) {
            fail(packet.generation, error.message ?: "processing_failed")
        } catch (_: OutOfMemoryError) {
            fail(packet.generation, "memory_budget")
        } finally {
            synchronized(lock) {
                val updated = _state.value
                if (updated.phase == LiveStackPhase.RUNNING &&
                    captureLimit?.reached(updated.accepted, updated.exposureSeconds) == true) {
                    pause(CAPTURE_LIMIT_REASON)
                }
            }
        }
    }

    private fun fail(generation: Long, reason: String) = synchronized(lock) {
        if (epoch != generation || closed) return@synchronized
        queue.clear()
        _state.value = _state.value.copy(phase = LiveStackPhase.FAILED, reason = reason)
    }

    private fun publish(generation: Long) {
        val snapshotState = _state.value
        if (generation != epoch || snapshotState.phase == LiveStackPhase.RESET_REQUIRED) return
        val previous = latestSnapshot
        // Rejections change statistics, not accumulated pixels. Keep the immutable arrays
        // shared and let consumers distinguish statistics from a new image version.
        val snapshot = if (previous != null && previous.state.generation == generation &&
            previous.state.imageVersion == snapshotState.imageVersion) previous.copy(state = snapshotState,
                details = engine?.snapshotDetails() ?: previous.details)
        else (previewMaxSide?.let { engine?.previewSnapshot(snapshotState, it) }
            ?: engine?.snapshot(snapshotState)) ?: return
        synchronized(lock) {
            if (generation != epoch || closed || _state.value.phase == LiveStackPhase.RESET_REQUIRED) return
            latestSnapshot = snapshot
            lastPublish = nowNanos()
        }
        onSnapshot(snapshot)
    }

    /** The caller must be running on the same serialized science dispatcher as [process].
     * No native-size snapshot survives this callback. Reset invalidates the generation while
     * an already borrowed result remains readable until this worker finishes the export. */
    internal fun <T> withExportSnapshot(generation: Long, action: (LiveExportSource) -> T): T {
        val exportState = synchronized(lock) {
            check(!closed && generation == epoch && !exporting) { "settings_changed" }
            exporting = true
            val old = _state.value
            _state.value = old.copy(dropped = old.dropped + queue.size)
            queue.clear()
            _state.value
        }
        try {
            // Both preview rendering and this worker's last add have completed before export.
            // Its decoder RGB/sensor buffers are no longer needed.
            onWorkerReset()
            val exportEngine = engine ?: error("no_result")
            try {
                requireAdditionalSystemMemory(exportEngine.exportAdditionalMemoryBytes())
                val snapshot = exportEngine.exportSource(exportState) ?: error("no_result")
                return action(snapshot)
            } finally {
                exportEngine.releaseExportSource()
            }
        } finally {
            synchronized(lock) { exporting = false }
            wake.trySend(Unit)
        }
    }

    private fun finishPause() {
        if (_state.value.phase != LiveStackPhase.PAUSING) return
        publish(epoch)
        synchronized(lock) {
            if (_state.value.phase == LiveStackPhase.PAUSING) _state.value = _state.value.copy(phase = LiveStackPhase.PAUSED)
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            epoch++
            queue.clear()
            latestSnapshot = null
            _state.value = _state.value.copy(phase = LiveStackPhase.CLOSED)
        }
        wake.close()
        job.cancel()
        onSnapshot(null)
    }

    internal suspend fun awaitClosed() { job.join() }
}
