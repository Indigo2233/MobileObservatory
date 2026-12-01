package com.indigo.mobileobservatory.ui.viewmodel

import android.os.SystemClock
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.guide.GuideVector
import com.indigo.mobileobservatory.guide.GuideCalibrationPhase
import com.indigo.mobileobservatory.mount.MountModule
import com.indigo.mobileobservatory.mount.PlanetTrackingMount
import com.indigo.mobileobservatory.planet.*
import com.indigo.mobileobservatory.stacking.PixelTraits
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlin.math.hypot

internal data class PlanetCaptureFrame(val crop: Roi? = null, val pause: Boolean = false)

internal enum class PlanetPhase { OFF, SEARCH, TOO_LARGE, SOFTWARE, ARM, CALIBRATING, READY, RETURNING, FAILED }

internal data class PlanetDiagnostics(
    val axis: GuideCalibrationPhase? = null, val step: Int = 0,
    val destination: PlanetAim? = null, val corrections: Int = 0,
    val beforePx: Double? = null, val afterPx: Double? = null
)

internal data class PlanetCaptureUi(
    val mode: PlanetTrackingMode = PlanetTrackingMode.OFF,
    val fraction: Double = 0.5,
    val phase: PlanetPhase = PlanetPhase.OFF,
    val width: Int = 0, val height: Int = 0,
    val target: PlanetObservation? = null, val crop: Roi? = null,
    val detail: String = "", val diagnostics: PlanetDiagnostics = PlanetDiagnostics()
)

private data class PlanetSample(
    val number: Long = 0, val receivedMs: Long = 0, val readoutMs: Long = 0, val exposureMs: Long = 0,
    val target: PlanetObservation? = null, val width: Int = 0, val height: Int = 0
)

/** Distances are measured after settling. A capped pulse can shift a distant planet by less than one pixel. */
internal class PlanetCorrectionTrend(private val maxAttempts: Int) {
    private var referencePx: Double? = null
    private var attempts = 0

    fun reset() {
        referencePx = null
        attempts = 0
    }

    fun converging(beforePx: Double, afterPx: Double, moved: Boolean): Boolean {
        val reference = referencePx ?: beforePx.also { referencePx = it }
        if (moved && reference - afterPx >= 1.5) {
            referencePx = afterPx
            attempts = 0
            return true
        }
        attempts++
        // Give subpixel motion time to emerge from seeing. Two steps taking the planet
        // measurably farther away stop early, even in the short-pulse continuous mode.
        return attempts < maxAttempts && (attempts < 2 || afterPx - reference < 3.0)
    }
}

/** Owns one main-camera calibration. Detector, admission decision and trigger share the frame callback lock. */
internal class PlanetCaptureCoordinator(
    private val scope: CoroutineScope,
    private val available: () -> Boolean,
    private val withMount: suspend (busy: () -> Boolean, operation: suspend (PlanetTrackingMount) -> Unit) -> Unit,
    private val clock: () -> Long,
    private val dispatcher: CoroutineDispatcher
) {
    constructor(scope: CoroutineScope, mount: MountModule, canMove: () -> Boolean) : this(
        scope, { mount.canPlanetTrack && canMove() }, mount::runPlanetTracking,
        SystemClock::elapsedRealtime, Dispatchers.Default
    )
    private val detector = PlanetTracker()
    private val mutableUi = MutableStateFlow(PlanetCaptureUi())
    val ui = mutableUi.asStateFlow()
    private val samples = MutableStateFlow(PlanetSample())
    @Volatile private var mode = PlanetTrackingMode.OFF
    val enabled get() = mode != PlanetTrackingMode.OFF
    val mountAvailable get() = available()
    private var fraction = 0.5
    private var drive = PlanetPhase.ARM
    private var detail = ""
    private var diagnostics = PlanetDiagnostics()
    private var epoch = 0L
    private var job: Job? = null
    private var admission = PlanetCaptureFrame()
    private var aim: PlanetAim? = null
    private var lastUiMs = 0L
    private var lastSeen = 0L
    private var layout: PixelTraits? = null
    private var lastOutputBin = 1
    private var format: PixelFormat? = null
    private var generation: Long? = null

    @Synchronized fun configure(next: PlanetTrackingMode, size: Double) {
        if (mode == next && size == fraction) return
        reset()
        fraction = size.coerceIn(1.0 / 3, 1.0)
        mode = next
        admission = PlanetCaptureFrame(pause = enabled)
        mutableUi.value = PlanetCaptureUi(mode, fraction, if (enabled) PlanetPhase.SEARCH else PlanetPhase.OFF)
    }

    @Synchronized fun reset() {
        epoch++
        job?.cancel()
        job = null
        mode = PlanetTrackingMode.OFF
        drive = PlanetPhase.ARM
        detail = ""
        diagnostics = PlanetDiagnostics()
        aim = null
        lastSeen = 0
        detector.reset()
        samples.value = PlanetSample(number = samples.value.number + 1)
        admission = PlanetCaptureFrame()
        mutableUi.value = PlanetCaptureUi(fraction = fraction)
    }

    /** Releasing the recording/page cancels its mount lease, including any pending edge return. */
    @Synchronized fun recordingStopped() {
        if (mode == PlanetTrackingMode.CONTINUOUS || mode == PlanetTrackingMode.EDGE) {
            configure(PlanetTrackingMode.SOFTWARE, fraction)
        }
    }

    @Synchronized fun leaveCapture() {
        if (job != null) fail("")
    }

    @Synchronized fun recordingFrame(outputBin: Int? = null): PlanetCaptureFrame {
        val latest = samples.value
        return if (enabled && (outputBin != null && lastOutputBin != outputBin ||
                clock() - latest.receivedMs > maxOf(1500L, 3 * latest.exposureMs)))
            admission.copy(pause = true) else admission
    }

    @Synchronized fun onFrame(frame: FrameData, traits: PixelTraits?, recording: Boolean, exposureUs: Long,
        readoutAgeMs: Long = 0, outputBin: Int = 1): PlanetCaptureFrame {
        if (!enabled) return admission
        val now = clock()
        val previous = samples.value
        if (previous.width > 0 && (previous.width != frame.width || previous.height != frame.height ||
                layout != traits || format != frame.pixelFormat || generation != frame.captureGeneration)) {
            detector.reset()
            if (job != null) fail("Camera ROI changed")
        }
        layout = traits
        lastOutputBin = outputBin
        format = frame.pixelFormat
        generation = frame.captureGeneration
        val measured = detector.measure(frame, traits)
        val target = measured.takeIf { mode == PlanetTrackingMode.SOFTWARE || readoutAgeMs <= 500 }
        val output = PlanetFraming.size(frame.width, frame.height, fraction, outputBin)
        val crop = target?.takeIf { output.width > 0 && output.height > 0 }?.let {
            PlanetFraming.crop(frame.width, frame.height, output.width, output.height, it, outputBin)
        }
        val fits = target != null && crop != null && PlanetFraming.fits(crop, target)
        if (fits) lastSeen = now
        val sample = PlanetSample(previous.number + 1, now, now - readoutAgeMs.coerceIn(0L, now),
            (exposureUs / 1000).coerceAtLeast(0),
            target?.takeIf { fits }, frame.width, frame.height)
        if (drive == PlanetPhase.READY && !fits && now - lastSeen > maxOf(500L, 2 * sample.exposureMs)) fail("")
        if (drive == PlanetPhase.RETURNING && !fits && now - lastSeen > maxOf(2000L, 3 * sample.exposureMs)) fail("")
        if (drive == PlanetPhase.READY && mode == PlanetTrackingMode.EDGE && fits && recording) {
            val destination = PlanetFraming.correction(mode, frame.width, frame.height, target!!, crop)
            if (destination != null) {
                // Close admission on this very frame, before waking the motion coroutine.
                aim = destination
                drive = PlanetPhase.RETURNING
            }
        }
        val phase = when {
            drive == PlanetPhase.FAILED || drive == PlanetPhase.CALIBRATING || drive == PlanetPhase.RETURNING -> drive
            target == null -> PlanetPhase.SEARCH
            !fits -> PlanetPhase.TOO_LARGE
            mode == PlanetTrackingMode.SOFTWARE -> PlanetPhase.SOFTWARE
            else -> drive
        }
        admission = PlanetCaptureFrame(crop, phase != PlanetPhase.SOFTWARE && phase != PlanetPhase.READY)
        samples.value = sample
        if (now - lastUiMs >= 120 || mutableUi.value.phase != phase) {
            lastUiMs = now
            mutableUi.value = PlanetCaptureUi(mode, fraction, phase, frame.width, frame.height, target, crop, detail, diagnostics)
        }
        return admission
    }

    @Synchronized private fun fail(message: String) {
        epoch++
        job?.cancel()
        job = null
        aim = null
        drive = PlanetPhase.FAILED
        detail = message
        admission = admission.copy(pause = true)
        mutableUi.value = mutableUi.value.copy(phase = drive, detail = detail)
    }

    @Synchronized fun arm() {
        if (mode != PlanetTrackingMode.CONTINUOUS && mode != PlanetTrackingMode.EDGE || job != null ||
            !mountAvailable || samples.value.target == null) return
        val token = ++epoch
        val selected = mode
        drive = PlanetPhase.CALIBRATING
        detail = ""
        diagnostics = PlanetDiagnostics()
        mutableUi.value = mutableUi.value.copy(phase = drive, detail = "", diagnostics = diagnostics)
        job = scope.launch(dispatcher) {
            try {
                withMount({ synchronized(this@PlanetCaptureCoordinator) { epoch != token } || !available() }) { session ->
                    val calibration = session.calibrate(measure = {
                        val p = settled().target!!
                        GuideVector(p.x.toFloat(), p.y.toFloat())
                    }, onProgress = { progress ->
                        synchronized(this@PlanetCaptureCoordinator) {
                            if (epoch == token) diagnostics = diagnostics.copy(axis = progress.phase, step = progress.step)
                        }
                    })
                    synchronized(this@PlanetCaptureCoordinator) {
                        if (epoch != token) throw CancellationException()
                        drive = PlanetPhase.READY
                        diagnostics = PlanetDiagnostics()
                    }
                    var cursor = samples.value.number
                    val edge = selected == PlanetTrackingMode.EDGE
                    val progress = PlanetCorrectionTrend(maxAttempts = if (edge) 2 else 6)
                    var returnSteps = 0
                    var returnStart = 0L
                    while (true) {
                        val s = withTimeout(maxOf(5000, samples.value.exposureMs * 4 + 1000)) {
                            // StateFlow can replay the last frame after a cooldown or a slow device read.
                            samples.first { it.number > cursor && it.target != null && clock() - it.readoutMs in 0L..500L }
                        }
                        cursor = s.number
                        val p = s.target!!
                        val destination = if (edge) synchronized(this@PlanetCaptureCoordinator) { aim }
                            else PlanetFraming.correction(selected, s.width, s.height, p)
                        if (destination == null) {
                            progress.reset()
                            continue
                        }
                        if (edge) {
                            if (returnSteps == 0) returnStart = clock()
                            check(++returnSteps <= 32 && clock() - returnStart < 90_000L) { "Return travel limit reached" }
                        }
                        val before = hypot(p.x - destination.x, p.y - destination.y)
                        synchronized(this@PlanetCaptureCoordinator) {
                            if (epoch != token) throw CancellationException()
                            diagnostics = diagnostics.copy(destination = destination, beforePx = before, afterPx = null)
                        }
                        val moved = session.correct(calibration, (p.x - destination.x).toFloat(), (p.y - destination.y).toFloat(), edge)
                        val observed = settled()
                        cursor = observed.number
                        val q = observed.target!!
                        val after = hypot(q.x - destination.x, q.y - destination.y)
                        synchronized(this@PlanetCaptureCoordinator) {
                            if (epoch != token) throw CancellationException()
                            diagnostics = diagnostics.copy(afterPx = after, corrections = diagnostics.corrections + if (moved) 1 else 0)
                        }
                        val tolerance = maxOf(3.0, minOf(s.width, s.height) * 0.035)
                        if (after <= tolerance || (!edge && PlanetFraming.correction(selected, s.width, s.height, q) == null)) {
                            progress.reset()
                            returnSteps = 0
                            if (edge) synchronized(this@PlanetCaptureCoordinator) {
                                if (epoch != token) throw CancellationException()
                                aim = null
                                drive = PlanetPhase.READY
                            }
                        } else {
                            check(progress.converging(before, after, moved)) { "Position did not converge" }
                        }
                        if (!edge) delay(700)
                    }
                }
            } catch (e: Exception) {
                synchronized(this@PlanetCaptureCoordinator) { if (epoch == token) fail(e.localizedMessage.orEmpty()) }
            }
        }
    }

    /** Reject frames already in flight at stop. Require three fresh positions with small scatter. */
    private suspend fun settled(): PlanetSample {
        val initial = samples.value
        val earliest = clock() + initial.exposureMs + 180
        return withTimeout(maxOf(5000L, initial.exposureMs * 7 + 2000)) {
            var cursor = initial.number
            var first: PlanetObservation? = null
            var stable = 0
            var current: PlanetSample
            do {
                current = samples.first { it.number > cursor }
                cursor = current.number
                val p = current.target
                if (p == null || current.number < initial.number + 3 || current.readoutMs < earliest) {
                    stable = 0
                    first = null
                    continue
                }
                val anchor = first
                if (anchor == null || hypot(anchor.x - p.x, anchor.y - p.y) > maxOf(1.5, p.radius * 0.05)) {
                    first = p
                    stable = 0
                }
                stable++
            } while (stable < 3)
            current
        }
    }
}
