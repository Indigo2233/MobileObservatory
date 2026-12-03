package com.indigo.mobileobservatory.ui.screens

import com.indigo.mobileobservatory.pointing.PushToGuidance
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PushChartProjectionTest {
    private fun checkSeparation(altA: Double, azA: Double, altB: Double, azB: Double) {
        val chart = PushChartProjection(altA, azA, altB, azB)
        val (ax, ay) = requireNotNull(chart.offsets(altA, azA))
        val (bx, by) = requireNotNull(chart.offsets(altB, azB))
        val expected = PushToGuidance.separationDeg(altA, azA, altB, azB)
        assertEquals(expected, hypot(bx - ax, by - ay), 1e-7)
        assertTrue(hypot(ax, ay) < chart.spanDeg / 2)
        assertTrue(hypot(bx, by) < chart.spanDeg / 2)
    }

    @Test fun bothHorizonMarkersRemainVisibleAcrossAlmostTheWholeSky() {
        checkSeparation(5.0, 0.0, 5.0, 179.0)
        checkSeparation(0.0, 0.0, 0.0, 180.0)
    }

    @Test fun oppositeAzimuthsAcrossZenithOrNadirStayPhysicallyClose() {
        checkSeparation(89.9, 0.0, 89.9, 180.0)
        checkSeparation(-89.9, 0.0, -89.9, 180.0)
        checkSeparation(90.0, 0.0, 90.0, 180.0)
    }

    @Test fun increasingAzimuthAcrossNorthMovesRight() {
        val chart = PushChartProjection(25.0, 359.0, 25.0, 1.0)
        assertTrue(requireNotNull(chart.offsets(25.0, 359.0)).first < 0)
        assertTrue(requireNotNull(chart.offsets(25.0, 1.0)).first > 0)
        checkSeparation(25.0, 359.0, 25.0, 1.0)
    }
}
