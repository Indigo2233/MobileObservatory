package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.guide.GuideCalibration
import com.indigo.mobileobservatory.guide.GuideCalibrationAdvisory
import com.indigo.mobileobservatory.guide.GuideCalibrationConfig
import com.indigo.mobileobservatory.guide.GuideCalibrationProgress
import com.indigo.mobileobservatory.guide.GuideCalibrator
import com.indigo.mobileobservatory.guide.GuideModule
import com.indigo.mobileobservatory.guide.GuideStar
import com.indigo.mobileobservatory.guide.GuideVector
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Device-reported state from :GU#, including both rate registers on independent-rate firmware. */
internal data class OnStepMotionStatus(
    val pier: Char, val still: Boolean, val pulseRate: Int, val manualRate: Int,
    val faultFree: Boolean, val trackingMode: Char?
) {
    companion object {
        fun decode(status: String): OnStepMotionStatus {
            check(('E' in status || 'K' in status) && 'A' !in status && 'p' in status && 'n' !in status &&
                status.none { it in "IPF" }) { "Unpark the equatorial mount and enable tracking." }
            val pier = if ('K' in status) 'K' else status.singleOrNull { it in "TW" }
            checkNotNull(pier) { "OnStep did not report the equatorial pier side." }
            val rates = status.takeLast(3)
            return OnStepMotionStatus(pier, 'N' in status && status.none { it in "Gghw" },
                rates.getOrNull(0)?.digitToIntOrNull() ?: -1, rates.getOrNull(1)?.digitToIntOrNull() ?: -1,
                rates.lastOrNull() == '0', status.firstOrNull { it in "O(k" })
        }
    }
}

/** A firmware-timed pulse followed by direction-specific stop and two independent idle reads. */
internal suspend fun withPlanetTrackingMount(
    read: suspend () -> OnStepMotionStatus,
    setRate: suspend (MountSlewRate) -> Unit,
    start: suspend (MountDirection, Int) -> Unit,
    stop: suspend (MountDirection) -> Unit,
    sameConnection: () -> Boolean,
    checkOwner: () -> Unit,
    operation: suspend (PlanetTrackingMount) -> Unit
) {
    checkOwner()
    val initial = read()
    check(initial.still && initial.faultFree && initial.manualRate in 0..9 && initial.pulseRate in 0..9) {
        "Wait for the mount to finish moving and confirm its guide rate."
    }
    // A low manual rate keeps MG bounded on mounts with shared rates as well as separate rates.
    // Choosing the existing pulse setting preserves the independent guide rate on restoration.
    val selected = if (initial.pulseRate <= 2) initial.pulseRate else 1
    val restoreRate = selected != initial.manualRate || selected != initial.pulseRate
    var rateCommandAttempted = false
    try {
        // GU reports axis 1 only. Reissue the preset even when that axis already shows it:
        // OnStepX can retain a separate custom DEC rate until Rn sets both axes together.
        checkOwner()
        rateCommandAttempted = true
        setRate(MountSlewRate.entries[selected])
        val expected = read()
        check(expected.still && expected.pier == initial.pier && expected.trackingMode == initial.trackingMode &&
            expected.faultFree && expected.manualRate in 0..2 && expected.pulseRate in 0..2 &&
            expected.manualRate == selected) { "Low guide rate was not confirmed." }

        suspend fun idle(): Boolean {
            checkOwner()
            val actual = read()
            check(actual.copy(still = expected.still) == expected) {
                "Mount side, tracking, guide rate or fault state changed. Calibrate again."
            }
            return actual.still
        }
        operation(PlanetTrackingMount { direction, duration ->
            require(duration in 20..5000)
            check(idle()) { "Mount is moving." }
            try {
                checkOwner()
                start(direction, duration)
                delay(duration.toLong())
            } finally {
                withContext(NonCancellable) { if (sameConnection()) stop(direction) }
            }
            val settled = withTimeoutOrNull(4_000L) {
                var consecutive = 0
                while (consecutive < 2) {
                    delay(100)
                    consecutive = if (idle()) consecutive + 1 else 0
                }
                true
            }
            check(settled == true) { "Mount did not settle after the pulse." }
        })
    } finally {
        if (rateCommandAttempted && restoreRate && sameConnection()) withContext(NonCancellable) {
            val current = read()
            // A hand controller may have taken over, or the mount may still be moving after
            // a stop failure. Never apply a faster manual rate to an unconfirmed moving axis.
            if (current.still && current.manualRate == selected && current.pulseRate in 0..2) {
                setRate(MountSlewRate.entries[initial.manualRate])
                val restored = read()
                check(restored.manualRate == initial.manualRate && restored.pulseRate == initial.pulseRate) {
                    "Could not restore the previous mount rate."
                }
            }
        }
    }
}

/** Lives for one owned mount operation. All positions are in the main camera's acquisition ROI. */
internal class PlanetTrackingMount(private val pulseAndSettle: suspend (MountDirection, Int) -> Unit) {
    private val guide = GuideModule()
    private var currentCalibration: GuideCalibration? = null

    suspend fun calibrate(measure: suspend () -> GuideVector,
        onProgress: (GuideCalibrationProgress) -> Unit = {}): GuideCalibration {
        currentCalibration = null
        var totalMs = 0
        val config = GuideCalibrationConfig(steps = 8, distancePx = 32f, initialPulseMs = 250)
        val calibrator = GuideCalibrator(config, pulse = { direction, requested ->
            // A very slow response can request a long return. Bound cumulative travel too.
            val duration = requested.coerceAtLeast(20)
            totalMs += duration
            check(totalMs <= 40_000) { "Main camera calibration exceeded its pulse budget." }
            pulseAndSettle(direction, duration)
        }, measure = {
            val point = measure()
            check(point.x.isFinite() && point.y.isFinite()) { "Planet lost during calibration." }
            listOf(GuideStar(point.x, point.y, snr = 1f))
        }, progress = onProgress)
        val calibration = checkNotNull(withTimeoutOrNull(180_000) { calibrator.run().calibration }) {
            "Main camera calibration timed out."
        }
        val east = hypot(calibration.eastXPerMs, calibration.eastYPerMs)
        val north = hypot(calibration.northXPerMs, calibration.northYPerMs)
        val determinant = calibration.eastXPerMs * calibration.northYPerMs - calibration.eastYPerMs * calibration.northXPerMs
        check(abs(determinant) >= .5f * east * north &&
            GuideCalibrationAdvisory.REVERSE_RESPONSE !in calibration.advisories &&
            GuideCalibrationAdvisory.FIT_RESIDUAL !in calibration.advisories &&
            calibration.raReturnResidualPx <= .5f * calibration.eastTravelPx &&
            calibration.decReturnResidualPx <= .5f * calibration.northTravelPx) {
            "Unreliable main camera calibration. Check the planet and mount response."
        }
        currentCalibration = calibration
        return calibration
    }

    /** Apply at most one axis from this observation. The caller must remeasure after settling. */
    suspend fun correct(cal: GuideCalibration, dx: Float, dy: Float, edge: Boolean): Boolean {
        check(cal === currentCalibration) { "Calibrate with this main camera first." }
        val (eastMs, northMs) = checkNotNull(guide.projectError(cal, dx, dy))
        check(eastMs.isFinite() && northMs.isFinite()) { "Invalid planetary offset." }
        val gain = if (edge) 1f else .65f
        val cap = if (edge) 5000 else 350
        val ra = abs(eastMs) * cal.eastRatePxPerSec >= abs(northMs) * cal.northRatePxPerSec
        val signedMs = if (ra) eastMs else northMs
        val ms = (abs(signedMs) * gain).coerceAtMost(cap.toFloat()).roundToInt()
        if (ms < 20) return false
        val direction = if (ra) {
            if (signedMs > 0) MountDirection.EAST else MountDirection.WEST
        } else {
            if (signedMs > 0) MountDirection.NORTH else MountDirection.SOUTH
        }
        pulseAndSettle(direction, ms)
        return true
    }
}
