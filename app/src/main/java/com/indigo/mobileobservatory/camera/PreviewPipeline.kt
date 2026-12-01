package com.indigo.mobileobservatory.camera

import android.graphics.Bitmap
import android.os.Debug
import com.indigo.mobileobservatory.stacking.PixelTraits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A rendered preview frame. Sequence forces StateFlow emission for a reused Bitmap. */
data class PreviewFrame(
    val bitmap: Bitmap,
    val sequence: Long,
    val sourceWidth: Int = bitmap.width,
    val sourceHeight: Int = bitmap.height,
    val nativeTile: NativePreviewTile? = null
)

data class PreviewPerformanceStats(
    val receivedFrames: Long = 0,
    val renderedFrames: Long = 0,
    val droppedFrames: Long = 0,
    val averageProcessingMs: Double = 0.0,
    val renderedFps: Double = 0.0,
    val nativeHeapBytes: Long = 0,
    val javaHeapBytes: Long = 0,
    val gcCount: Int = 0
)

/**
 * Owns preview backpressure, rendering cadence, and performance measurements.
 * Producers never wait for conversion: when rendering falls behind, only the newest frame survives.
 */
class PreviewPipeline internal constructor(
    private val scope: CoroutineScope,
    private val renderFrame: (FrameData) -> Bitmap,
    targetFps: Int,
    private val renderWithTraits: ((FrameData, PixelTraits?) -> Bitmap)? = null,
    private val nativeRenderer: NativePreviewRenderer? = null,
    private val setRenderActive: ((Boolean) -> Unit)? = null
) {
    constructor(scope: CoroutineScope, processor: FrameProcessor, targetFps: Int, nativePixels: Boolean = false) :
        this(scope, { processor.frameToBitmap(it) }, targetFps, processor::frameToBitmap,
            if (nativePixels) NativePreviewRenderer(processor) else null, processor::setPreviewStreamActive)

    private data class PreviewSample(
        val frame: FrameData, val traits: PixelTraits?, val sourceWidth: Int, val sourceHeight: Int,
        val nativeSource: FrameData?
    )

    @Volatile internal var nativeRequest: NativePreviewRequest? = null
    internal val focusAssist = FocusAssistSampler()
    internal val needsNativeSource: Boolean get() = nativeRequest != null || focusAssist.needsNativeSource

    private val frameIntervalMs = (1_000L / targetFps.coerceIn(1, 60)).coerceAtLeast(1L)
    private val lifecycleLock = Any()
    // A cancelled waiting successor must not allow a third worker to overtake a still
    // converting predecessor. FrameProcessor owns reusable, non-thread-safe buffers.
    private val rendererMutex = Mutex()
    private val latestFrame = LatestFrameSlot<PreviewSample>()
    private val _frame = MutableStateFlow<PreviewFrame?>(null)
    private val _performance = MutableStateFlow(PreviewPerformanceStats())
    private var acceptingFrames = false
    private var generation = 0L
    private var recycleBuffer: (ByteArray) -> Unit = {}
    private var renderJob: Job? = null

    val frame: StateFlow<PreviewFrame?> = _frame.asStateFlow()
    val performance: StateFlow<PreviewPerformanceStats> = _performance.asStateFlow()

    fun submit(frame: FrameData, traits: PixelTraits? = null, expectedGeneration: Long? = null,
               rejectedRecycler: ((ByteArray) -> Unit)? = null, sourceWidth: Int = frame.width,
               sourceHeight: Int = frame.height, nativeSource: FrameData? = null) {
        val discarded: PreviewSample?
        val recycler: (ByteArray) -> Unit
        synchronized(lifecycleLock) {
            val sample = PreviewSample(frame, traits, sourceWidth, sourceHeight, nativeSource)
            val accepted = acceptingFrames && (expectedGeneration == null || expectedGeneration == generation)
            discarded = if (accepted) latestFrame.offer(sample) else sample
            recycler = if (accepted) recycleBuffer else rejectedRecycler ?: recycleBuffer
        }
        discarded?.let { releaseSample(it, recycler) }
    }

    fun start(
        paused: () -> Boolean = { false },
        onProcessed: (FrameData) -> Unit = {},
        recycleBuffer: (ByteArray) -> Unit = {},
        beforeRender: () -> Unit = {}
    ): Long = start(paused, onProcessed, recycleBuffer, beforeRender, readRetainedRegion = null)

    internal fun start(
        paused: () -> Boolean,
        onProcessed: (FrameData) -> Unit = {},
        recycleBuffer: (ByteArray) -> Unit = {},
        beforeRender: () -> Unit = {},
        readRetainedRegion: ((NativePreviewRequest, NativePreviewRenderer, Long, Long) -> NativePreviewRenderer.Input?)?
    ): Long = synchronized(lifecycleLock) {
        stopLocked(clearFrame = false)
        val predecessor = renderJob
        this.recycleBuffer = recycleBuffer
        acceptingFrames = true
        val sessionGeneration = generation
        val sessionRecycler = recycleBuffer
        renderJob = scope.launch(Dispatchers.Default) {
            predecessor?.join()
            rendererMutex.withLock {
                synchronized(lifecycleLock) {
                    ensureActive()
                    if (generation == sessionGeneration) setRenderActive?.invoke(true)
                }
                nativeRenderer?.clear()
                beforeRender()
                var sequence = _frame.value?.sequence ?: 0L
                var rendered = 0L
                var processingNanos = 0L
                var sampleRendered = 0L
                var sampleStartedNanos = System.nanoTime()
                var lastNativeRequest: NativePreviewRequest? = null
                var lastFrameId = 0L
                var lastFrameTimestamp = 0L
                while (isActive) {
                    val iterationStarted = System.nanoTime()
                    if (!paused()) {
                        var focus: FocusSelection? = null
                        val source = synchronized(lifecycleLock) {
                            if (isActive && generation == sessionGeneration) {
                                focus = focusAssist.selection
                                latestFrame.takeLatest()
                            } else null
                        }
                        if (source != null) {
                            try {
                                val processingStarted = System.nanoTime()
                                val bitmap = renderWithTraits?.invoke(source.frame, source.traits) ?: renderFrame(source.frame)
                                val native = source.nativeSource ?: source.frame
                                val selected = focus
                                val measured = selected != null && focusAssist.observe(selected, native, source.traits,
                                    source.sourceWidth, source.sourceHeight, processingStarted)
                                val focusRequest = selected?.takeIf { it === focusAssist.selection }?.previewRequest
                                val request = focusRequest ?: nativeRequest
                                val detail = if (focusRequest != null && !measured && request == lastNativeRequest) {
                                    _frame.value?.nativeTile
                                } else renderNative(request, bitmap) { renderer, region ->
                                    renderer.copyRegion(native, source.traits, region)
                                        ?: readRetainedRegion?.invoke(region, renderer, native.frameId, native.timestamp)
                                }
                                lastNativeRequest = request
                                ensureActive()
                                processingNanos += System.nanoTime() - processingStarted
                                synchronized(lifecycleLock) {
                                    if (isActive && generation == sessionGeneration) {
                                        rendered++
                                        sampleRendered++
                                        sequence++
                                        lastFrameId = source.frame.frameId
                                        lastFrameTimestamp = source.frame.timestamp
                                        _frame.value = PreviewFrame(bitmap, sequence, source.sourceWidth, source.sourceHeight, detail)
                                        onProcessed(source.frame)
                                    }
                                }
                            } catch (oom: OutOfMemoryError) {
                                android.util.Log.e("PreviewPipeline", "OOM rendering ${source.frame.width}x${source.frame.height}", oom)
                            } finally {
                                releaseSample(source, sessionRecycler)
                            }
                        } else if (rendered > 0L && nativeRenderer != null) {
                            // During a long exposure, move the viewport over the frame already retained for stills.
                            val request = focus?.previewRequest ?: nativeRequest
                            if (request != lastNativeRequest) {
                                lastNativeRequest = request
                                val previous = _frame.value
                                if (previous != null && (request == null ||
                                        (request.width == previous.sourceWidth && request.height == previous.sourceHeight))) {
                                    val detail = renderNative(request, previous.bitmap) { renderer, region ->
                                        readRetainedRegion?.invoke(region, renderer, lastFrameId, lastFrameTimestamp)
                                    }
                                    synchronized(lifecycleLock) {
                                        if (isActive && generation == sessionGeneration && (detail != null || request == null)) {
                                            sequence++
                                            _frame.value = previous.copy(sequence = sequence, nativeTile = detail)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val now = System.nanoTime()
                    val sampleNanos = now - sampleStartedNanos
                    if (sampleNanos >= STATS_INTERVAL_NANOS) {
                        val stats = PreviewPerformanceStats(
                            receivedFrames = latestFrame.received,
                            renderedFrames = rendered,
                            droppedFrames = latestFrame.dropped,
                            averageProcessingMs = if (rendered == 0L) 0.0 else
                                processingNanos.toDouble() / rendered / 1_000_000.0,
                            renderedFps = sampleRendered * 1_000_000_000.0 / sampleNanos,
                            nativeHeapBytes = Debug.getNativeHeapAllocatedSize(),
                            javaHeapBytes = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(),
                            gcCount = Debug.getRuntimeStats()["art.gc.gc-count"]?.toIntOrNull() ?: 0
                        )
                        synchronized(lifecycleLock) {
                            if (isActive && generation == sessionGeneration) _performance.value = stats
                        }
                        sampleRendered = 0L
                        sampleStartedNanos = now
                    }

                    val elapsedMs = (System.nanoTime() - iterationStarted) / 1_000_000L
                    delay((frameIntervalMs - elapsedMs).coerceAtLeast(1L))
                }
            }
        }
        sessionGeneration
    }

    fun stop(clearFrame: Boolean = true) = synchronized(lifecycleLock) {
        stopLocked(clearFrame)
    }

    private fun stopLocked(clearFrame: Boolean) {
        generation++
        acceptingFrames = false
        focusAssist.clear()
        renderJob?.cancel()
        setRenderActive?.invoke(false)
        // Keep the predecessor until its synchronous conversion has returned. stop()
        // remains non-blocking, while the next worker waits before reusing its buffers.
        latestFrame.clear()?.let { releaseSample(it, recycleBuffer) }
        recycleBuffer = {}
        if (clearFrame) _frame.value = null
    }

    fun close() = stop()

    private inline fun renderNative(request: NativePreviewRequest?, overview: Bitmap,
        read: (NativePreviewRenderer, NativePreviewRequest) -> NativePreviewRenderer.Input?): NativePreviewTile? {
        val renderer = nativeRenderer ?: return null
        if (request == null || (overview.width == request.width && overview.height == request.height)) {
            renderer.clear()
            return null
        }
        return try {
            read(renderer, request)?.let(renderer::render)
        } catch (oom: OutOfMemoryError) {
            renderer.clear()
            android.util.Log.e("PreviewPipeline", "OOM rendering native preview region ${request.region}", oom)
            null
        } catch (invalid: IllegalArgumentException) {
            android.util.Log.e("PreviewPipeline", "Invalid native preview frame", invalid)
            null
        } catch (failure: java.io.IOException) {
            android.util.Log.e("PreviewPipeline", "Could not read retained preview region", failure)
            null
        }
    }

    private fun releaseSample(sample: PreviewSample, recycler: (ByteArray) -> Unit) {
        releaseFrame(sample.frame, recycler)
        sample.nativeSource?.takeIf { it.data !== sample.frame.data }?.let { releaseFrame(it, recycler) }
    }

    private fun releaseFrame(frame: FrameData, recycler: (ByteArray) -> Unit) {
        try {
            recycler(frame.data)
        } catch (_: Throwable) {
            // Buffer recycling must never terminate capture or preview processing.
        }
    }

    private companion object {
        const val STATS_INTERVAL_NANOS = 1_000_000_000L
    }
}
