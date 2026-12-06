package com.indigo.mobileobservatory.ui.viewmodel

import android.app.Application
import android.os.SystemClock
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.media.MediaUsageRegistry
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarSweepControl
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import com.indigo.mobileobservatory.mount.SolarSweepRate
import com.indigo.mobileobservatory.mount.SolarMountMotion
import com.indigo.mobileobservatory.pointing.MountModelRevision
import com.indigo.mobileobservatory.solar.SOLAR_EAST_OR_WEST_START
import com.indigo.mobileobservatory.solar.SOLAR_MAX_TRIAL_MS
import com.indigo.mobileobservatory.solar.SOLAR_MAX_WEST_OFFSET
import com.indigo.mobileobservatory.solar.SOLAR_NORTH_TOLERANCE
import com.indigo.mobileobservatory.solar.SOLAR_START_NORTH_LIMIT
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SolarNativeObserver
import com.indigo.mobileobservatory.solar.SolarScanNative
import com.indigo.mobileobservatory.solar.SolarSpectrumAnalysis
import com.indigo.mobileobservatory.solar.SolarSweepTiming
import com.indigo.mobileobservatory.solar.SolarTrialCoverage
import com.indigo.mobileobservatory.solar.SolarTrialMotion
import com.indigo.mobileobservatory.solar.solarSign
import com.indigo.mobileobservatory.stacking.StackSessionKey
import com.indigo.mobileobservatory.util.FileLogger
import java.io.File
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class SolarCaptureSetup(
    val key: StackSessionKey,
    val mount: MountModelRevision,
    val rate: SolarSweepRate,
    val pier: Char,
    val sweepControl: SolarSweepControl
)

internal data class SolarCapturedSweep(
    val motion: SolarTrialMotion,
    val file: File,
    val coverage: SolarTrialCoverage,
    val startedAt: Instant,
    val timing: SolarSweepTiming,
    val analysis: SolarSpectrumAnalysis,
    val sweepControl: SolarSweepControl,
    val sourceBytes: Long = file.length(),
    val sourceModified: Long = file.lastModified()
)

internal class SolarHardwareCapture(
    private val camera: CameraViewModel,
    val setup: SolarCaptureSetup,
    private val mount: SolarMountMotion,
    private val inspectSpectrum: (File, SolarNativeObserver) -> SolarSpectrumAnalysis
) {
    suspend fun capture(
        direction: MountDirection,
        calibration: SolarTrialMotion?,
        finishTrial: CompletableDeferred<Unit>?,
        onMoving: () -> Unit,
        onSettling: () -> Unit,
        onChecking: () -> Unit,
        targetWest: Double? = calibration?.end?.west
    ): SolarCapturedSweep {
        mount.prepare()
        readStart(direction, calibration)
        val recording = camera.startSolarSer(setup.key)
        val startedAt: Instant
        val motion = try {
            awaitBlankFrames(recording)
            val start = readStart(direction, calibration)
            val motionLimit = calibration?.adjustedMotionMs(start, checkNotNull(targetWest)) ?: SOLAR_MAX_TRIAL_MS
            startedAt = Instant.now()
            val during = sweep(recording, direction, start, calibration, targetWest, motionLimit, finishTrial, onMoving)
            recording.cadence.checkContinuous()
            onSettling()
            check(awaitSolarMountStop(mount) { camera.checkSolarSer(recording, setup.key) }) {
                camera.getApplication<Application>().getString(R.string.solar_trial_stop_unconfirmed)
            }
            mount.verifyTracking()
            val end = readPoint()
            check(calibration == null || calibration.meetsEnd(end, start, checkNotNull(targetWest))) {
                "The stopped position differs from the calibrated endpoint."
            }
            awaitBlankFrames(recording)
            camera.checkSolarSer(recording, setup.key)
            SolarTrialMotion(direction, start, end, during)
        } finally {
            withContext(NonCancellable) { camera.finishSolarSer(recording) }
        }
        currentCoroutineContext().ensureActive()
        onChecking()
        check(recording.droppedAtStop.get() == 0L) { "The SER writer dropped frames. Reduce the ROI or frame rate." }
        val recordingJob = checkNotNull(currentCoroutineContext()[Job])
        val observer = object : SolarNativeObserver {
            override fun isCancelled() = !recordingJob.isActive
            override fun onProgress(value: Float) = Unit
        }
        return MediaUsageRegistry.acquire(recording.file, waitForExclusive = false).use {
            val coverage = SolarScanNative.trialCoverage(recording.file, observer, recording.cadence.briefSignalGapFrames())
            check(coverage.hasSlitMargin) {
                camera.getApplication<Application>().getString(R.string.solar_slit_coverage_margin,
                    coverage.leftMargin, coverage.rightMargin)
            }
            val analysis = inspectSpectrum(recording.file, observer)
            currentCoroutineContext().ensureActive()
            SolarCapturedSweep(motion, recording.file, coverage, startedAt, recording.cadence.timing(coverage), analysis,
                mount.sweepControl)
        }
    }

    private suspend fun sweep(
        recording: CameraViewModel.SolarSerRecording,
        direction: MountDirection,
        start: SolarPoint,
        calibration: SolarTrialMotion?,
        targetWest: Double?,
        motionLimit: Long,
        finishTrial: CompletableDeferred<Unit>?,
        onMoving: () -> Unit
    ): Long = runTimedSolarSweep(
        mount, direction, motionLimit, finishTrial, SystemClock::elapsedRealtime,
        message = { camera.getApplication<Application>().getString(it) },
        beforeStart = {
            camera.checkSolarSer(recording, setup.key)
            recording.cadence.finishBaseline()
            recording.cadence.checkContinuous()
        },
        onMoving = onMoving,
        monitorMotion = { started ->
            var lastFrames = camera.recordingFrameCount.value
            var lastFrameAt = SystemClock.elapsedRealtime()
            while (true) {
                camera.checkSolarSer(recording, setup.key)
                recording.cadence.checkContinuous()
                val frames = camera.recordingFrameCount.value
                if (frames != lastFrames) {
                    lastFrames = frames
                    lastFrameAt = SystemClock.elapsedRealtime()
                }
                check(SystemClock.elapsedRealtime() - lastFrameAt < 1_500) { "No new SER frames." }
                val position = readPoint()
                check(abs(position.west) <= SOLAR_MAX_WEST_OFFSET &&
                    (position.west - start.west) * direction.solarSign >= -45.0 &&
                    abs(position.north - start.north) <= SOLAR_NORTH_TOLERANCE &&
                    (calibration == null || calibration.withinSweep(position, start, checkNotNull(targetWest)))
                ) { "The mount left the allowed sweep corridor." }
                mount.rate.checkTravel(SystemClock.elapsedRealtime() - started,
                    (position.west - start.west) * direction.solarSign)
                delay(100)
            }
        }
    )

    private suspend fun awaitBlankFrames(recording: CameraViewModel.SolarSerRecording) {
        val begin = SystemClock.elapsedRealtime()
        val target = camera.recordingFrameCount.value + 8
        check(withTimeoutOrNull(4_000) {
            do {
                camera.checkSolarSer(recording, setup.key)
                if (camera.recordingFrameCount.value >= target && SystemClock.elapsedRealtime() - begin >= 1_000) {
                    return@withTimeoutOrNull true
                }
                delay(40)
            } while (true)
        } == true) { "Timed out waiting for SER frames." }
    }

    private suspend fun readPoint(): SolarPoint = SolarPoint.from(mount.read(), Instant.now())

    private suspend fun readStart(direction: MountDirection, calibration: SolarTrialMotion?): SolarPoint {
        val coordinates = mount.read()
        val instant = Instant.now()
        val point = SolarPoint.from(coordinates, instant)
        try {
            requireSolarTrialStart(point, direction)
            check(calibration == null || calibration.matchesStart(point)) {
                "The mount is outside the calibrated starting position."
            }
        } catch (failure: IllegalStateException) {
            FileLogger.w("SolarScan", "Rejected sweep start: direction=$direction utc=$instant " +
                "raHours=${coordinates.raHours} decDeg=${coordinates.decDeg} westArcsec=${point.west} northArcsec=${point.north}")
            throw failure
        }
        return point
    }
}

internal fun requireSolarTrialStart(point: SolarPoint, direction: MountDirection) {
    val offset = -point.west * direction.solarSign
    if (offset !in SOLAR_EAST_OR_WEST_START) {
        val message = if (direction == MountDirection.WEST) R.string.solar_trial_start_east
            else R.string.solar_trial_start_west
        throw SolarSweepFailure(message, false, offset / 60.0, SOLAR_EAST_OR_WEST_START.start / 60.0,
            SOLAR_EAST_OR_WEST_START.endInclusive / 60.0)
    }
    if (!(abs(point.north) <= SOLAR_START_NORTH_LIMIT)) {
        throw SolarSweepFailure(R.string.solar_trial_start_declination, false, point.north / 60.0,
            SOLAR_START_NORTH_LIMIT / 60.0)
    }
}

internal suspend fun awaitSolarMountStop(mount: SolarMountMotion, checkCapture: () -> Unit = {}): Boolean =
    withTimeoutOrNull(3_000) {
        while (!mount.isStill()) {
            checkCapture()
            delay(100)
        }
        true
    } == true

internal suspend fun runTimedSolarSweep(
    mount: SolarMountMotion,
    direction: MountDirection,
    motionLimit: Long,
    finishTrial: CompletableDeferred<Unit>?,
    elapsedRealtime: () -> Long,
    message: (Int) -> String,
    beforeStart: () -> Unit,
    onMoving: () -> Unit,
    monitorMotion: suspend (Long) -> Unit
): Long = coroutineScope {
    val appTimed = mount.sweepControl == SolarSweepControl.APP
    currentCoroutineContext().ensureActive()
    beforeStart()
    val started: Long
    val stopped: Long
    try {
        started = mount.start(direction, motionLimit.toInt())
        onMoving()
        val monitor = launch { monitorMotion(started) }
        try {
            val remaining = (motionLimit - (elapsedRealtime() - started)).coerceAtLeast(0)
            if (finishTrial == null) {
                // A firmware pulse finishes independently of its acknowledgement latency.
                delay(if (appTimed) remaining else motionLimit)
            } else {
                check(withTimeoutOrNull(remaining) { finishTrial.await() } != null) {
                    message(R.string.solar_trial_time_limit)
                }
            }
        } finally {
            monitor.cancel()
        }
    } finally {
        stopped = withContext(NonCancellable) {
            try {
                mount.stop(direction)
            } catch (failure: Exception) {
                runCatching { mount.abort() }
                if (appTimed) throw IllegalStateException(message(R.string.solar_trial_stop_unconfirmed), failure)
                throw failure
            }
        }
    }
    if (finishTrial == null && !appTimed) motionLimit else {
        val duration = stopped - started
        check(finishTrial == null || duration < motionLimit) { message(R.string.solar_trial_time_limit) }
        duration
    }
}
