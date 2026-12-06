package com.indigo.mobileobservatory.solar

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountCoordinates
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import com.indigo.mobileobservatory.sequence.SequenceEphemeris
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong

/** Tangent-plane coordinates in arcseconds for an equatorial, north-south slit. */
internal data class SolarPoint(val west: Double, val north: Double) {
    fun endpoint(instant: Instant): SolarScanEndpoint {
        val sun = SequenceEphemeris.sunEquatorial(instant)
        val ra = sun.raDeg - west / (3600.0 * cos(Math.toRadians(sun.decDeg)))
        return SolarScanEndpoint(ra.mod(360.0) / 15.0, sun.decDeg + north / 3600.0)
    }
    companion object {
        fun from(coordinates: MountCoordinates, instant: Instant): SolarPoint {
            val sun = SequenceEphemeris.sunEquatorial(instant)
            val westDegrees = (sun.raDeg - coordinates.raDeg + 180.0).mod(360.0) - 180.0
            return SolarPoint(westDegrees * 3600.0 * cos(Math.toRadians(sun.decDeg)),
                (coordinates.decDeg - sun.decDeg) * 3600.0)
        }
    }
}

internal const val SOLAR_ENDPOINT_TOLERANCE = 90.0
internal const val SOLAR_PAIR_EAST_WEST_TOLERANCE = 240.0
internal const val SOLAR_PAIR_NORTH_TOLERANCE = 60.0
internal const val SOLAR_NORTH_TOLERANCE = 30.0
internal const val SOLAR_MAX_TRIAL_MS = 12_000L
internal val SOLAR_REPEAT_SWEEP_COUNTS = 2..SolarScanPreflightEvaluator.MAX_LEGS
internal const val SOLAR_MAX_WEST_OFFSET = 2_700.0
internal val SOLAR_EAST_OR_WEST_START = 900.0..2_400.0
internal const val SOLAR_START_NORTH_LIMIT = 600.0

/** Measures source delivery intervals before the writer's queue changes their timing. */
internal class SolarFrameCadence(private val measureTiming: Boolean = true) {
    private var lastTimestamp: Long? = null
    private val timestamps = mutableListOf<Long>()
    private val baseline = mutableListOf<Long>()
    private var timestampsInOrder = true
    private var maximumGapNs = 0L
    private var allowedGapNs = 0L
    private var typicalGapNs = 0L

    @Synchronized
    fun observe(deliveredAtNs: Long) {
        // Hand-driven SERs are reconstructed from the file and can run much longer than a timed trial.
        if (!measureTiming) return
        lastTimestamp?.let { previous ->
            val gap = deliveredAtNs - previous
            if (gap <= 0) timestampsInOrder = false
            else if (allowedGapNs == 0L) {
                if (baseline.size < 120) baseline.add(gap)
            } else {
                maximumGapNs = maxOf(maximumGapNs, gap)
            }
        }
        lastTimestamp = deliveredAtNs
        timestamps.add(deliveredAtNs)
    }

    @Synchronized
    fun finishBaseline() {
        if (baseline.size < 7) throw SolarSweepFailure(R.string.solar_trial_frame_baseline)
        val typical = baseline.sorted()[baseline.size / 2]
        if (typical > TimeUnit.MILLISECONDS.toNanos(125))
            throw SolarSweepFailure(R.string.solar_trial_frame_rate, false, 1e9 / typical)
        // The Android callback clock includes USB delivery and scheduling delays.
        allowedGapNs = maxOf(typical + typical * 3 / 4, TimeUnit.MILLISECONDS.toNanos(16))
        typicalGapNs = typical
    }

    @Synchronized
    fun briefSignalGapFrames(): Int {
        check(typicalGapNs > 0)
        return (TimeUnit.MILLISECONDS.toNanos(25) / typicalGapNs).toInt().coerceIn(0, 32)
    }

    @Synchronized
    fun checkContinuous() {
        checkGap(maximumGapNs)
    }

    private fun checkGap(gapNs: Long) {
        if (!timestampsInOrder) throw SolarSweepFailure(R.string.solar_trial_frame_order)
        check(allowedGapNs > 0)
        if (gapNs > allowedGapNs)
            throw SolarSweepFailure(R.string.solar_trial_frame_gap, false, gapNs / 1e6, allowedGapNs / 1e6)
    }

    @Synchronized
    fun timing(coverage: SolarTrialCoverage): SolarSweepTiming {
        check(timestamps.size == coverage.frames && coverage.frames >= 2) {
            "The SER frame count differs from the accepted camera timestamps."
        }
        for (index in (coverage.firstDiskFrame + 1) until coverage.endDiskFrame) {
            checkGap(timestamps[index] - timestamps[index - 1])
        }
        val durationNs = timestamps.last() - timestamps.first()
        val crossingNs = timestamps[coverage.endDiskFrame - 1] - timestamps[coverage.firstDiskFrame]
        return SolarSweepTiming(
            framesPerSecond = (timestamps.size - 1) * 1e9 / durationNs,
            diskCrossingMs = TimeUnit.NANOSECONDS.toMillis(crossingNs).coerceAtLeast(1)
        )
    }
}

internal data class SolarSweepTiming(val framesPerSecond: Double, val diskCrossingMs: Long)

internal data class SolarTrialCoverage(
    val frames: Int,
    val width: Int,
    val firstDiskFrame: Int,
    val endDiskFrame: Int,
    val firstColumn: Int,
    val lastColumn: Int,
    val weakFrames: Int = 0
) {
    val leftMargin: Int get() = firstColumn
    val rightMargin: Int get() = width - 1 - lastColumn
    val hasSlitMargin: Boolean get() = minOf(leftMargin, rightMargin) >= 8
}

internal data class SolarTrialMotion(
    val direction: MountDirection,
    val start: SolarPoint,
    val end: SolarPoint,
    val motionMs: Long
) {
    private val sign: Int get() = direction.solarSign
    private val distance: Double get() = (end.west - start.west) * sign

    init {
        require(direction == MountDirection.WEST || direction == MountDirection.EAST)
        // App-timed sweeps include stop-command latency in the measured duration.
        // The deadline is enforced before sending the motion command.
        require(motionMs >= 500 &&
            -start.west * sign in SOLAR_EAST_OR_WEST_START && end.west * sign in SOLAR_EAST_OR_WEST_START &&
            abs(end.north - start.north) <= SOLAR_NORTH_TOLERANCE
        ) { "The trial must cross the disk in the selected direction with both ends outside it." }
    }

    fun matchesStart(actual: SolarPoint): Boolean =
        -actual.west * sign in SOLAR_EAST_OR_WEST_START &&
            abs(actual.west - start.west) <= SOLAR_PAIR_EAST_WEST_TOLERANCE &&
            abs(actual.north - start.north) <= SOLAR_PAIR_NORTH_TOLERANCE

    fun meetsEnd(actual: SolarPoint, actualStart: SolarPoint, targetWest: Double): Boolean =
        abs(actual.west - targetWest) <= SOLAR_ENDPOINT_TOLERANCE &&
            abs(actual.north - actualStart.north) <= SOLAR_NORTH_TOLERANCE

    private fun estimatedMotionMs(startWest: Double, targetWest: Double): Long =
        (motionMs * (targetWest - startWest) * sign / distance).roundToLong()

    fun adjustedMotionMs(actualStart: SolarPoint, targetWest: Double = end.west): Long {
        require(matchesStart(actualStart))
        require(targetWest * sign in SOLAR_EAST_OR_WEST_START)
        val adjusted = estimatedMotionMs(actualStart.west, targetWest)
        check(adjusted in 500..SOLAR_MAX_TRIAL_MS) { "The corrected sweep exceeds the calibrated time limit." }
        return adjusted
    }

    fun withinSweep(actual: SolarPoint, actualStart: SolarPoint = start, targetWest: Double = end.west): Boolean =
        (actual.west - actualStart.west) * sign in -SOLAR_ENDPOINT_TOLERANCE..(
            (targetWest - actualStart.west) * sign + SOLAR_ENDPOINT_TOLERANCE
        ) && abs(actual.north - actualStart.north) <= SOLAR_NORTH_TOLERANCE

    fun pairOffset(reverse: SolarTrialMotion): SolarPoint = SolarPoint(
        maxOf(abs(start.west - reverse.end.west), abs(end.west - reverse.start.west)),
        maxOf(abs(start.north - reverse.end.north), abs(end.north - reverse.start.north))
    )

    fun pairsWith(reverse: SolarTrialMotion): Boolean =
        direction != reverse.direction && pairOffset(reverse).let {
            it.west <= SOLAR_PAIR_EAST_WEST_TOLERANCE && it.north <= SOLAR_PAIR_NORTH_TOLERANCE
        }

    fun canReturnTo(reverse: SolarTrialMotion): Boolean =
        estimatedMotionMs(start.west, reverse.start.west) in 500..SOLAR_MAX_TRIAL_MS

}

internal val MountDirection.solarSign: Int get() = when (this) {
    MountDirection.WEST -> 1
    MountDirection.EAST -> -1
    else -> error("Solar sweeps use only the RA axis.")
}

internal fun MountDirection.reverseSolar(): MountDirection =
    if (solarSign == 1) MountDirection.EAST else MountDirection.WEST
