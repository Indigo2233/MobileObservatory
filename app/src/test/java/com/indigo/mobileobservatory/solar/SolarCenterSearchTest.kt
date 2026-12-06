package com.indigo.mobileobservatory.solar

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class SolarCenterSearchTest {
    @Test fun findsTheLongestChordAndCentersDeclinationInBothOpticalOrientations() = runTest {
        for (orientation in listOf(-1, 1)) {
            var position = SolarPoint(0.0, 0.0)
            var centeredDeclination = false
            findSolarCenter(read = { position }, move = { direction, distance ->
                position = when (direction) {
                    MountDirection.WEST -> position.copy(west = position.west + distance)
                    MountDirection.EAST -> position.copy(west = position.west - distance)
                    MountDirection.NORTH -> position.copy(north = position.north + distance)
                    MountDirection.SOUTH -> position.copy(north = position.north - distance)
                }
            }, sample = {
                val x = (position.west - 460.0) / 960.0
                val center = 999.5 + (position.north - 130.0) * orientation * 0.8
                val half = 700 * sqrt((1 - x * x).coerceAtLeast(0.0))
                val chord = if (half < 8) SolarSlitSample(null, null, SolarSlitIssue.LOW_SIGNAL)
                    else SolarSlitSample(center - half, center + half, null)
                chord to 2_000
            }, onDeclination = { centeredDeclination = true })
            assertTrue(centeredDeclination)
            assertTrue(abs(position.west - 460.0) <= 30)
            assertTrue(abs(position.north - 130.0) <= 13)
        }
    }

    @Test fun blankPreviewIssuesNoMovement() = runTest {
        val failure = runCatching {
            findSolarCenter({ SolarPoint(0.0, 0.0) }, { _, _ -> error("Unexpected move") },
                { SolarSlitSample(null, null, SolarSlitIssue.LOW_SIGNAL) to 2_000 }, {})
        }.exceptionOrNull() as SolarSweepFailure
        assertEquals(R.string.solar_center_no_signal, failure.messageRes)
    }
}
