package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SOLAR_SLIT_PULSE_MS
import com.indigo.mobileobservatory.mount.SolarMountMotion
import com.indigo.mobileobservatory.solar.SOLAR_EAST_OR_WEST_START
import com.indigo.mobileobservatory.solar.SOLAR_ENDPOINT_TOLERANCE
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SolarTrialMotion
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class SolarSlitProbe<T>(val sample: T, val northArcsec: Double, val pulseMs: Int)

internal class SolarSlitMotionFailure(val reason: Int) : IllegalStateException("Solar slit motion check failed ($reason)")

/** DEC motion is allowed only at a stationary off-disk endpoint, inside the existing solar owner. */
internal class SolarSlitMotion(private val mount: SolarMountMotion, private val checkCamera: () -> Unit) {
    suspend fun <T> probe(trial: SolarTrialMotion, collectShifted: suspend () -> T): SolarSlitProbe<T> {
        val before = atEndpoint(trial.start)
        val expectedReturn = trial.end.north + before.north - trial.start.north
        if (abs(before.north - trial.start.north) > RETURN_TOLERANCE ||
            maxOf(before.north, expectedReturn) + 18.0 > 600.0)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_start)
        val pulseMs = SOLAR_SLIT_PULSE_MS.last
        val shifted = pulse(before, pulseMs)
        val northArcsec = shifted.north - before.north
        if (northArcsec !in 4.0..18.0) throw SolarSlitMotionFailure(R.string.solar_slit_motion_response)
        val sample = collectShifted()
        // A failed sweep or global STOP must never start another motor command in cleanup.
        val far = atEndpoint(trial.end)
        if (abs(far.north - expectedReturn - northArcsec) > RETURN_TOLERANCE)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
        val returned = pulse(far, -pulseMs)
        if (returned.north >= far.north || abs(returned.north - far.north + northArcsec) > RETURN_TOLERANCE ||
            abs(returned.north - expectedReturn) > RETURN_TOLERANCE)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_return)
        return SolarSlitProbe(sample, northArcsec, pulseMs)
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

    private suspend fun atEndpoint(anchor: SolarPoint): SolarPoint {
        currentCoroutineContext().ensureActive()
        checkCamera()
        mount.prepare()
        val point = readPoint()
        val atExpectedPosition = abs(point.west - anchor.west) <= SOLAR_ENDPOINT_TOLERANCE &&
            abs(point.north - anchor.north) <= MAX_ENDPOINT_OFFSET
        if (abs(point.west) !in SOLAR_EAST_OR_WEST_START || abs(point.north) > 600.0 || !atExpectedPosition)
            throw SolarSlitMotionFailure(R.string.solar_slit_motion_endpoint)
        return point
    }

    private suspend fun pulse(before: SolarPoint, signedMs: Int): SolarPoint {
        mount.withCenteringRate { moveDeclination(signedMs) }
        checkCamera()
        return readPoint().also {
            if (!(abs(it.west - before.west) <= 6.0 && abs(it.north - before.north) <= 18.0))
                throw SolarSlitMotionFailure(R.string.solar_slit_motion_response)
        }
    }

    private suspend fun moveDeclination(signedMs: Int) {
        val direction = if (signedMs > 0) MountDirection.NORTH else MountDirection.SOUTH
        checkCamera()
        currentCoroutineContext().ensureActive()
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
