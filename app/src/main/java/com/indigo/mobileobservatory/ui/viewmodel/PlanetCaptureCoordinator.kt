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

internal data class PlanetCaptureFrame(val crop: Roi? = null, val pause: Boolean = false) {
    companion object {
        val UNTRACKED = PlanetCaptureFrame()
        val HOLD = PlanetCaptureFrame(pause = true)
    }
}

internal enum class PlanetPhase { OFF, SEARCH, TOO_LARGE, SOFTWARE, ARM, CALIBRATING, READY, FAILED }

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
    val detail: String = "", val diagnostics: PlanetDiagnostics = PlanetDiagnostics(),
    val detectionIntervalMs: Int = 200, val outputBin: Int = 1, val hasFreshMountTarget: Boolean = false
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
    private var detector: PlanetTracker? = null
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
    private var admission = PlanetCaptureFrame.UNTRACKED
    private var heldFrame = PlanetCaptureFrame.HOLD
    private var fixedForRecording = false
    private var recordingLayoutChanged = false
    private var intervalMs = 200
    private var lastSeen = 0L
    private var layout: PixelTraits? = null
    private var lastOutputBin = 1
    private var format: PixelFormat? = null
    private var generation: Long? = null

    @Synchronized fun configure(next: PlanetTrackingMode, size: Double, intervalMs: Int = this.intervalMs) {
        require(intervalMs in 100..500)
        if (mode == next && size == fraction) {
            this.intervalMs = intervalMs
            mutableUi.value = mutableUi.value.copy(detectionIntervalMs = intervalMs)
            return
        }
        reset()
        this.intervalMs = intervalMs
        fraction = size.coerceIn(1.0 / 3, 1.0)
        mode = next
        admission = PlanetCaptureFrame(pause = enabled)
        mutableUi.value = PlanetCaptureUi(mode, fraction, if (enabled) PlanetPhase.SEARCH else PlanetPhase.OFF,
            detectionIntervalMs = intervalMs)
    }

    private fun disarmMount() {
        epoch++
        job?.cancel()
        job = null
        drive = PlanetPhase.ARM
        detail = ""
        diagnostics = PlanetDiagnostics()
    }

    @Synchronized fun reset(keepSoftwareTracking: Boolean = false) {
        // A camera setting can finish restarting just after the user selected mount assist.
        // Preserve an unarmed choice. Active calibration and pulses belong to the old readout.
        val nextMode = when {
            !keepSoftwareTracking || !enabled -> PlanetTrackingMode.OFF
            drive == PlanetPhase.ARM && job == null -> mode
            else -> PlanetTrackingMode.SOFTWARE
        }
        disarmMount()
        mode = nextMode
        layout = null
        format = null
        generation = null
        lastOutputBin = 1
        heldFrame = PlanetCaptureFrame.HOLD
        fixedForRecording = false
        recordingLayoutChanged = false
        lastSeen = 0
        if (enabled) detector?.reset() else detector = null
        samples.value = PlanetSample(number = samples.value.number + 1)
        admission = PlanetCaptureFrame(pause = enabled)
        mutableUi.value = PlanetCaptureUi(mode, fraction, if (enabled) PlanetPhase.SEARCH else PlanetPhase.OFF,
            detectionIntervalMs = intervalMs)
    }

    /** The open writer keeps its dimensions and last valid sensor position until this clip ends. */
    @Synchronized fun stopFollowingForRecording() {
        if (!enabled) return
        disarmMount()
        mode = PlanetTrackingMode.OFF
        detector = null
        admission = PlanetCaptureFrame.UNTRACKED
        fixedForRecording = true
        mutableUi.value = mutableUi.value.copy(mode = mode, phase = PlanetPhase.OFF,
            target = null, crop = heldFrame.crop, hasFreshMountTarget = false, detail = "", diagnostics = diagnostics)
    }

    /** Finishing a clip releases its mount lease and leaves software tracking available if selected. */
    @Synchronized fun recordingStopped() {
        if (fixedForRecording) { reset(); return }
        recordingLayoutChanged = false
        leaveCapture()
    }

    /** STOP or leaving capture cancels mount motion without changing the current writer's crop. */
    @Synchronized fun leaveCapture() {
        if (mode != PlanetTrackingMode.CONTINUOUS) return
        disarmMount()
        mode = PlanetTrackingMode.SOFTWARE
        val current = mutableUi.value
        val crop = admission.crop
        val target = current.target
        val phase = when {
            target == null -> PlanetPhase.SEARCH
            crop == null || !PlanetFraming.fits(crop, target) -> PlanetPhase.TOO_LARGE
            else -> PlanetPhase.SOFTWARE
        }
        admission = PlanetCaptureFrame(crop, phase != PlanetPhase.SOFTWARE)
        mutableUi.value = current.copy(mode = mode, phase = phase, detail = "", diagnostics = diagnostics)
    }

    @Synchronized fun recordingFrame(outputBin: Int? = null): PlanetCaptureFrame {
        val latest = samples.value
        return if (enabled && (outputBin != null && lastOutputBin != outputBin ||
                clock() - latest.receivedMs > maxOf(1500L, 3 * latest.exposureMs)))
            admission.copy(pause = true) else admission
    }

    @Synchronized fun onFrame(frame: FrameData, traits: PixelTraits?, recording: Boolean, exposureUs: Long,
        readoutAgeMs: Long = 0, outputBin: Int = 1): PlanetCaptureFrame {
        if (!enabled && !(recording && fixedForRecording)) return PlanetCaptureFrame.UNTRACKED
        val previous = samples.value
        if (recording && recordingLayoutChanged) return PlanetCaptureFrame.HOLD
        val changed = previous.width != frame.width || previous.height != frame.height ||
            layout != traits || format != frame.pixelFormat || generation != frame.captureGeneration || lastOutputBin != outputBin
        if (fixedForRecording) {
            if (changed) recordingLayoutChanged = true
            return if (changed) PlanetCaptureFrame.HOLD else heldFrame
        }
        val now = clock()
        if (changed) {
            detector?.reset()
            heldFrame = PlanetCaptureFrame.HOLD
            admission = heldFrame
            // A new generation can retain its dimensions but use a different physical ROI or CFA.
            // Never append it to the existing writer even after a new target is acquired.
            if (recording && previous.width > 0) recordingLayoutChanged = true
            if (job != null) fail("Camera ROI changed")
        }
        if (recording && recordingLayoutChanged) return heldFrame
        if (!changed && now - previous.receivedMs < intervalMs) {
            // Only fresh measurements wake the mount; the recorder still receives each frame.
            return if (recording) heldFrame else admission
        }

        layout = traits
        lastOutputBin = outputBin
        format = frame.pixelFormat
        generation = frame.captureGeneration
        val tracker = detector ?: PlanetTracker().also { detector = it }
        val target = tracker.measure(frame, traits, now - previous.receivedMs)
        val output = PlanetFraming.size(frame.width, frame.height, fraction, outputBin)
        val crop = target?.takeIf { output.width > 0 && output.height > 0 }?.let {
            PlanetFraming.crop(frame.width, frame.height, output.width, output.height, it, outputBin)
        }
        val fits = target != null && crop != null && PlanetFraming.fits(crop, target)
        if (fits) heldFrame = PlanetCaptureFrame(crop)
        val freshTarget = target?.takeIf { fits && readoutAgeMs <= 500 }
        if (freshTarget != null) lastSeen = now
        val sample = PlanetSample(previous.number + 1, now, now - readoutAgeMs.coerceIn(0L, now),
            (exposureUs / 1000).coerceAtLeast(0), freshTarget, frame.width, frame.height)
        if (drive == PlanetPhase.READY && freshTarget == null && now - lastSeen > maxOf(500L, 2 * sample.exposureMs)) fail("")
        val phase = when {
            drive == PlanetPhase.FAILED || drive == PlanetPhase.CALIBRATING -> drive
            target == null -> PlanetPhase.SEARCH
            !fits -> PlanetPhase.TOO_LARGE
            mode == PlanetTrackingMode.SOFTWARE -> PlanetPhase.SOFTWARE
            else -> drive
        }
        admission = PlanetCaptureFrame(crop, !fits || drive == PlanetPhase.CALIBRATING)
        samples.value = sample
        val shownCrop = if (recording) heldFrame.crop else crop
        mutableUi.value = PlanetCaptureUi(mode, fraction, phase, frame.width, frame.height, target,
            shownCrop, detail, diagnostics, intervalMs, outputBin, freshTarget != null)
        return if (recording) heldFrame else admission
    }

    @Synchronized private fun fail(message: String) {
        epoch++
        job?.cancel()
        job = null
        drive = PlanetPhase.FAILED
        detail = message
        mutableUi.value = mutableUi.value.copy(phase = drive, detail = detail)
    }

    @Synchronized fun arm() {
        if (mode != PlanetTrackingMode.CONTINUOUS || job != null || !mountAvailable) return
        if (samples.value.target == null || clock() - samples.value.readoutMs !in 0L..500L) {
            mutableUi.value = mutableUi.value.copy(hasFreshMountTarget = false)
            return
        }
        val token = ++epoch
        drive = PlanetPhase.CALIBRATING
        admission = admission.copy(pause = true)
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
                    val progress = PlanetCorrectionTrend(maxAttempts = 6)
                    while (true) {
                        val s = withTimeout(maxOf(5000, samples.value.exposureMs * 4 + 1000)) {
                            // StateFlow can replay the last frame after a cooldown or a slow device read.
                            samples.first { it.number > cursor && it.target != null && clock() - it.readoutMs in 0L..500L }
                        }
                        cursor = s.number
                        val p = s.target!!
                        val destination = PlanetFraming.correction(s.width, s.height, p)
                        if (destination == null) {
                            progress.reset()
                            continue
                        }
                        val before = hypot(p.x - destination.x, p.y - destination.y)
                        synchronized(this@PlanetCaptureCoordinator) {
                            if (epoch != token) throw CancellationException()
                            diagnostics = diagnostics.copy(destination = destination, beforePx = before, afterPx = null)
                        }
                        val moved = session.correct(calibration, (p.x - destination.x).toFloat(), (p.y - destination.y).toFloat())
                        val observed = settled()
                        cursor = observed.number
                        val q = observed.target!!
                        val after = hypot(q.x - destination.x, q.y - destination.y)
                        synchronized(this@PlanetCaptureCoordinator) {
                            if (epoch != token) throw CancellationException()
                            diagnostics = diagnostics.copy(afterPx = after, corrections = diagnostics.corrections + if (moved) 1 else 0)
                        }
                        if (PlanetFraming.correction(s.width, s.height, q) == null) {
                            progress.reset()
                        } else {
                            check(progress.converging(before, after, moved)) { "Position did not converge" }
                        }
                        delay(700)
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
