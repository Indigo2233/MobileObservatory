package com.indigo.mobileobservatory.solar

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import kotlin.math.abs

/** Coordinates are relative to the starting mount position, in arcseconds. */
internal suspend fun findSolarCenter(
    read: suspend () -> SolarPoint,
    move: suspend (MountDirection, Double) -> Unit,
    sample: suspend () -> Pair<SolarSlitSample, Int>,
    onDeclination: () -> Unit
) {
    suspend fun chord(): Pair<SolarSlitSample, Int> {
        val first = sample()
        val second = sample()
        if (first.first.issue == SolarSlitIssue.CLIPPED || second.first.issue == SolarSlitIssue.CLIPPED)
            throw SolarSweepFailure(R.string.solar_center_clipped)
        if (first.first.issue != second.first.issue || first.second != second.second)
            throw SolarSweepFailure(R.string.solar_center_unstable)
        if (second.first.issue != null && second.first.issue != SolarSlitIssue.LOW_SIGNAL)
            throw SolarSweepFailure(R.string.solar_center_unstable)
        val firstCenter = first.first.center
        val secondCenter = second.first.center
        if (firstCenter != null && secondCenter != null) {
            val firstWidth = first.first.right!! - first.first.left!!
            val secondWidth = second.first.right!! - second.first.left!!
            if (abs(firstCenter - secondCenter) > 12 || abs(firstWidth - secondWidth) > maxOf(12.0, firstWidth * 0.08))
                throw SolarSweepFailure(R.string.solar_center_unstable)
        }
        return second
    }

    suspend fun moveWestTo(target: Double) {
        val displacement = target - read().west
        if (abs(displacement) > 12) move(if (displacement > 0) MountDirection.WEST else MountDirection.EAST, abs(displacement))
    }

    // Begin with a visible spectrum, so a dark frame during the bounded search can identify a limb.
    val initial = chord().first
    if (initial.center == null) throw SolarSweepFailure(R.string.solar_center_no_signal)
    var widest = initial.right!! - initial.left!!
    suspend fun limb(sign: Int): Double {
        var lit = read().west
        for (step in 1..10) {
            moveWestTo(sign * step * 240.0)
            var position = read().west
            val observed = chord().first
            if (observed.center != null) {
                widest = maxOf(widest, observed.right!! - observed.left!!)
                lit = position
                continue
            }
            var dark = position
            moveWestTo((position + sign * 90.0).coerceIn(-2_500.0, 2_500.0))
            if (chord().first.center != null) throw SolarSweepFailure(R.string.solar_center_unstable)
            repeat(3) {
                moveWestTo((lit + dark) / 2)
                position = read().west
                val refined = chord().first
                if (refined.center == null) dark = position else {
                    lit = position
                    widest = maxOf(widest, refined.right!! - refined.left!!)
                }
            }
            return (lit + dark) / 2
        }
        throw SolarSweepFailure(R.string.solar_center_limb_missing)
    }
    val east = limb(-1)
    moveWestTo(0.0)
    if (chord().first.center == null) throw SolarSweepFailure(R.string.solar_center_unstable)
    val west = limb(1)
    if (west - east !in 1_400.0..2_200.0) throw SolarSweepFailure(R.string.solar_center_limb_missing)
    val center = (east + west) / 2
    moveWestTo(center)
    if (abs(read().west - center) > 30) throw SolarSweepFailure(R.string.solar_center_unstable)
    onDeclination()
    fun centerError(value: Pair<SolarSlitSample, Int>): Double {
        val signal = value.first
        val mid = signal.center ?: throw SolarSweepFailure(R.string.solar_center_no_signal)
        if (signal.right!! - signal.left!! < 0.9 * widest)
            throw SolarSweepFailure(R.string.solar_center_unstable)
        return mid - (value.second - 1) / 2.0
    }

    val observed = chord()
    val tolerance = maxOf(6.0, observed.second * 0.005)
    val error = centerError(observed)
    if (abs(error) <= tolerance) return

    // A small probe determines the optical orientation and the measured pixels per arcsecond.
    val before = read().north
    move(MountDirection.NORTH, 45.0)
    var nextError = centerError(chord())
    val travelled = read().north - before
    val slope = (nextError - error) / travelled
    if (travelled < 15 || !slope.isFinite() || abs(nextError - error) < 3)
        throw SolarSweepFailure(R.string.solar_center_unstable)
    repeat(6) {
        if (abs(nextError) <= tolerance) {
            if (abs(read().west - center) > 30) throw SolarSweepFailure(R.string.solar_center_unstable)
            return
        }
        val correction = (-nextError / slope).coerceIn(-120.0, 120.0)
        move(if (correction > 0) MountDirection.NORTH else MountDirection.SOUTH, abs(correction).coerceAtLeast(12.0))
        nextError = centerError(chord())
    }
    if (abs(nextError) > tolerance || abs(read().west - center) > 30)
        throw SolarSweepFailure(R.string.solar_center_unstable)
}
