package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SOLAR_SLIT_PULSE_MS
import com.indigo.mobileobservatory.mount.SolarMountMotion
import com.indigo.mobileobservatory.solar.SOLAR_EAST_OR_WEST_START
import com.indigo.mobileobservatory.solar.SOLAR_START_NORTH_LIMIT
import com.indigo.mobileobservatory.solar.SOLAR_ENDPOINT_TOLERANCE
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SolarTrialMotion
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal data class SolarSlitProbe<T>(val sample: T, val northArcsec: Double, val pulseMs: Int)

internal class SolarSlitMotionFailure(val reason: Int) : IllegalStateException("Solar slit motion check failed ($reason)")

/** DEC motion is allowed only at a stationary off-disk endpoint, inside the existing solar owner. */
internal class SolarSlitMotion(
    private val mount: SolarMountMotion,
    private val onProbePositionUncertain: (Boolean) -> Unit = {},
    private val checkCamera: () -> Unit
) {
    suspend fun <T> probe(trial: SolarTrialMotion, collectShifted: suspend () -> T): SolarSlitProbe<T> {
        val before = readStationaryPoint()
        requireProbeStart(before, trial)
        val expectedReturn = trial.end.north + before.north - trial.start.north
        val pulseMs = SOLAR_SLIT_PULSE_MS.last
        val shifted = pulse(before, pulseMs) { onProbePositionUncertain(true) }
        val northArcsec = shifted.north - before.north
        if (northArcsec !in 4.0..18.0) throw SolarSlitMotionFailure(R.string.solar_slit_motion_response)
        val sample: T
        val far: SolarPoint
        try {
            sample = collectShifted()
            far = atEndpoint(trial.end)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // An acquisition failure may occur before the RA sweep starts or after it finishes.
            // Re-read both axes under the original mount lease. STOP must still cancel a return.
            try {
                withTimeout(10_000) {
                    val point = readStationaryPoint()
                    val target = when {
                        atEndpoint(point, trial.start) -> before.north
                        atEndpoint(point, trial.end) -> expectedReturn
                        else -> throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
                    }
                    returnAndVerify(point, target, northArcsec, pulseMs)
                }
            } catch (recoveryFailure: Exception) {
                if (recoveryFailure !== failure) failure.addSuppressed(recoveryFailure)
            }
            throw failure
        }
        // Outside the recovery handler: never replay a south pulse with an uncertain acknowledgement.
        returnAndVerify(far, expectedReturn, northArcsec, pulseMs)
        return SolarSlitProbe(sample, northArcsec, pulseMs)
    }

    private suspend fun returnAndVerify(from: SolarPoint, targetNorth: Double, northArcsec: Double, pulseMs: Int) {
        if (abs(from.north - targetNorth - northArcsec) > RETURN_TOLERANCE)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
        val returned = pulse(from, -pulseMs)
        if (returned.north >= from.north || abs(returned.north - from.north + northArcsec) > RETURN_TOLERANCE ||
            abs(returned.north - targetNorth) > RETURN_TOLERANCE)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_return)
        onProbePositionUncertain(false)
    }

    suspend fun correct(signedMs: Int, anchor: SolarPoint, expectedArcsec: Double): Double {
        require(abs(signedMs) in SOLAR_SLIT_PULSE_MS)
        require(expectedArcsec.isFinite() && abs(expectedArcsec) <= 18.0 && expectedArcsec * signedMs > 0.0)
        val before = atEndpoint(anchor)
        if (abs(before.north + expectedArcsec) > 600.0 ||
            abs(before.north + expectedArcsec - anchor.north) > MAX_ENDPOINT_OFFSET)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
        val after = pulse(before, signedMs)
        val measured = after.north - before.north
        if (abs(after.north - anchor.north) > MAX_ENDPOINT_OFFSET || measured * expectedArcsec <= 0 ||
            abs(measured - expectedArcsec) > maxOf(2.0, abs(expectedArcsec) * 0.4))
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_response)
        return measured
    }

    private suspend fun readStationaryPoint(): SolarPoint {
        currentCoroutineContext().ensureActive()
        checkCamera()
        mount.prepare()
        return readPoint()
    }

    private suspend fun atEndpoint(anchor: SolarPoint): SolarPoint {
        val point = readStationaryPoint()
        if (!atEndpoint(point, anchor))
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
        return point
    }

    private suspend fun pulse(before: SolarPoint, signedMs: Int, onStarting: () -> Unit = {}): SolarPoint {
        mount.withCenteringRate { moveDeclination(signedMs, onStarting) }
        checkCamera()
        return readPoint().also {
            if (!(abs(it.west - before.west) <= 6.0 && abs(it.north - before.north) <= 18.0))
                throw SolarSlitMotionFailure(R.string.solar_slit_motion_response)
        }
    }

    private suspend fun moveDeclination(signedMs: Int, onStarting: () -> Unit) {
        val direction = if (signedMs > 0) MountDirection.NORTH else MountDirection.SOUTH
        checkCamera()
        currentCoroutineContext().ensureActive()
        onStarting()
        try {
            mount.startDeclination(direction, abs(signedMs))
            delay(abs(signedMs).toLong()) // firmware owns this deadline even if acknowledgement is lost
        } finally {
            withContext(NonCancellable) {
                try {
                    mount.stop(direction)
                } catch (failure: Exception) {
                    runCatching { mount.abort() }
                    throw failure
                }
            }
        }
        val settled = withTimeoutOrNull(3_000) {
            while (!mount.isStill()) delay(75)
            true
        }
        if (settled != true) throw SolarSlitMotionFailure(R.string.solar_slit_motion_stop)
        mount.verifyTracking()
    }

    private suspend fun readPoint() = SolarPoint.from(mount.read(), Instant.now())

    companion object {
        private const val RETURN_TOLERANCE = 3.0 // arcsec
        private const val MAX_ENDPOINT_OFFSET = 24.0 // inside the scan's existing 30 arcsec corridor

        private fun atEndpoint(point: SolarPoint, anchor: SolarPoint): Boolean =
            abs(point.west) in SOLAR_EAST_OR_WEST_START && abs(point.north) <= SOLAR_START_NORTH_LIMIT &&
                abs(point.west - anchor.west) <= SOLAR_ENDPOINT_TOLERANCE &&
                abs(point.north - anchor.north) <= MAX_ENDPOINT_OFFSET

        fun requireProbeStart(point: SolarPoint, trial: SolarTrialMotion) {
            if (!atEndpoint(point, trial.start))
                throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
            val offset = point.north - trial.start.north
            if (abs(offset) > RETURN_TOLERANCE ||
                maxOf(point.north, trial.end.north + offset) + 18.0 > SOLAR_START_NORTH_LIMIT)
                throw SolarSlitMotionFailure(R.string.solar_slit_motion_start)
        }

        /** Positive milliseconds mean north. Null means that a single bounded correction is unsuitable. */
        fun planCorrection(residualPx: Double, responsePx: Double, probeMs: Int): Int? {
            if (!residualPx.isFinite() || !responsePx.isFinite() || abs(responsePx) < 2.0 ||
                probeMs !in SOLAR_SLIT_PULSE_MS) return null
            if (abs(residualPx) <= 1.0) return 0
            val ms = -residualPx / responsePx * probeMs
            if (abs(ms) > probeMs) return null
            val rounded = ms.roundToInt()
            return if (abs(rounded) >= SOLAR_SLIT_PULSE_MS.first) rounded else 0
        }
    }
}
