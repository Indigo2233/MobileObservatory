package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.PixelTraits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Pixel coordinates in the delivered camera frame, before display sampling or software bin. */
data class FocusSelection(val sourceWidth: Int, val sourceHeight: Int, val region: Roi, val target: FocusTarget) {
    internal val previewRequest = NativePreviewRequest(sourceWidth, sourceHeight, region)
}

data class FocusTrace(val selection: FocusSelection? = null, val samples: List<FocusReading> = emptyList()) {
    companion object {
        const val MAX_SAMPLES = 60
    }
}

internal class FocusAssistSampler {
    /** Meter and acquisition signature belong exclusively to the serialized preview worker. */
    private class Session(val selection: FocusSelection) {
        val meter = FocusMeter()
        @Volatile var lastMeasuredNanos: Long? = null
        var format: PixelFormat? = null
        var traits: PixelTraits? = null
        var generation: Long? = null
    }

    @Volatile private var session: Session? = null
    private val trace = MutableStateFlow(FocusTrace())
    val state = trace.asStateFlow()
    val selection: FocusSelection? get() = session?.selection
    /** A software-binned overview only needs to keep its original buffer near the next measurement. */
    val needsNativeSource: Boolean get() {
        val active = session ?: return false
        val last = active.lastMeasuredNanos ?: return true
        return System.nanoTime() - last >= SAMPLE_INTERVAL_NANOS
    }

    @Synchronized
    fun apply(sourceWidth: Int, sourceHeight: Int, region: Roi, target: FocusTarget) {
        if (region.width !in FocusMeter.MIN_EDGE..FocusMeter.MAX_EDGE ||
            region.height !in FocusMeter.MIN_EDGE..FocusMeter.MAX_EDGE ||
            region.x < 0 || region.y < 0 || region.x.toLong() + region.width > sourceWidth ||
            region.y.toLong() + region.height > sourceHeight) return
        val selected = FocusSelection(sourceWidth, sourceHeight, region, target)
        session = Session(selected)
        trace.value = FocusTrace(selected)
    }

    @Synchronized
    fun clear() {
        if (session == null) return
        session = null
        trace.value = FocusTrace()
    }

    @Synchronized
    fun resetHistory() {
        val current = trace.value
        trace.value = current.copy(samples = current.samples.takeLast(1))
    }

    /** Returns true when the zoom tile should also refresh. Never retains the borrowed frame. */
    fun observe(selected: FocusSelection, frame: FrameData, traits: PixelTraits?, sourceWidth: Int, sourceHeight: Int,
                nowNanos: Long): Boolean {
        val active = session ?: return false
        if (active.selection !== selected || frame.previewOnly) return false
        if (sourceWidth != selected.sourceWidth || sourceHeight != selected.sourceHeight) {
            synchronized(this) { if (session === active) clear() }
            return false
        }
        // A preview submitted just before Apply may only own the software-binned buffer.
        if (frame.width != sourceWidth || frame.height != sourceHeight) return false
        if (active.format != null && (active.format != frame.pixelFormat || active.traits != traits ||
                active.generation != frame.captureGeneration)) {
            synchronized(this) { if (session === active) clear() }
            return false
        }
        val previous = active.lastMeasuredNanos
        if (previous != null && nowNanos - previous < SAMPLE_INTERVAL_NANOS) return false
        active.lastMeasuredNanos = nowNanos
        active.format = frame.pixelFormat
        active.traits = traits
        active.generation = frame.captureGeneration
        val reading = active.meter.measure(frame, traits, selected.region, selected.target)
        synchronized(this) {
            if (session !== active) return false
            val current = trace.value
            trace.value = current.copy(samples = current.samples.takeLast(FocusTrace.MAX_SAMPLES - 1) + reading)
        }
        return true
    }

    private companion object {
        const val SAMPLE_INTERVAL_NANOS = 250_000_000L
    }
}
