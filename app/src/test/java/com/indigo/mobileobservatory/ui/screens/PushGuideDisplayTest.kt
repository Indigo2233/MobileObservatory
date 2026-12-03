package com.indigo.mobileobservatory.ui.screens

import com.indigo.mobileobservatory.astro.TopocentricCoordinates
import com.indigo.mobileobservatory.pointing.PushToGuidance
import org.junit.Assert.*
import org.junit.Test

class PushGuideDisplayTest {
    private fun sky(alt: Double, az: Double = 0.0) = TopocentricCoordinates(alt, az)

    @Test fun jitterHoldsTheDrawingButNeverCrossesTheEyepieceEdge() {
        val target = sky(30.0)
        assertEquals(sky(32.0), displayedGuideAxis(sky(32.0), sky(32.12), target, 1.0))
        assertEquals(sky(32.3), displayedGuideAxis(sky(32.0), sky(32.3), target, 1.0))
        // A new estimate just outside the field must replace one just inside.
        assertEquals(sky(30.51), displayedGuideAxis(sky(30.49), sky(30.51), target, 1.0))
        // A narrow eyepiece cannot borrow the display tolerance of a wide one.
        assertEquals(sky(32.04), displayedGuideAxis(sky(32.0), sky(32.04), target, .1))
        assertEquals(sky(32.04), displayedGuideAxis(null, sky(32.04), target, .1))
    }

    @Test fun aNorthCrossingDoesNotCauseAThreeHundredDegreeJump() {
        val old = sky(30.0, 359.96)
        val current = sky(30.0, .02)
        assertEquals(old, displayedGuideAxis(old, current, sky(20.0, 20.0), 1.0))
    }

    @Test fun aManualEquatorialPointsEastInRaAndNorthInDeclination() {
        val eq = ManualGuideAxes.EQUATORIAL
        // On the equator the meridian at the zenith is the celestial equator.
        val meridian = eq.project(sky(90.0), 0.0)
        val east = eq.project(sky(80.0, 90.0), 0.0)
        val west = eq.project(sky(80.0, 270.0), 0.0)
        val north = eq.project(sky(80.0, 0.0), 0.0)
        assertEquals(10.0, PushToGuidance.shortestAzimuthDelta(meridian.longitudeDeg, east.longitudeDeg), 1e-8)
        assertEquals(-10.0, PushToGuidance.shortestAzimuthDelta(meridian.longitudeDeg, west.longitudeDeg), 1e-8)
        assertEquals(10.0, north.latitudeDeg - meridian.latitudeDeg, 1e-8)
        assertEquals(0.0, east.latitudeDeg, 1e-8)
        // Local physical directions in Dob mode are independent of the phone's orientation.
        assertEquals(GuideAxisPoint(80.0, 270.0), ManualGuideAxes.ALT_AZ.project(sky(80.0, 270.0), -35.0))
    }

    @Test fun equatorialGuidanceCrossesRaZeroWithTheSameSignsInBothHemispheres() {
        val instant = java.time.Instant.parse("2026-12-03T04:00:00Z")
        for (latitude in listOf(-35.0, 35.0)) {
            val site = com.indigo.mobileobservatory.astro.ObserverSite(latitude, 125.0)
            val project = com.indigo.mobileobservatory.astro.CoordinateTransform.fieldProjector(instant, site)
            val current = com.indigo.mobileobservatory.astro.EquatorialCoordinates(359.0, -30.0)
            val goal = com.indigo.mobileobservatory.astro.EquatorialCoordinates(1.0, -29.0)
            val a = ManualGuideAxes.EQUATORIAL.project(project(current), latitude)
            val b = ManualGuideAxes.EQUATORIAL.project(project(goal), latitude)
            assertEquals(2.0, PushToGuidance.shortestAzimuthDelta(a.longitudeDeg, b.longitudeDeg), .02)
            assertEquals(1.0, b.latitudeDeg - a.latitudeDeg, .02)
        }
    }

    @Test fun arrivingZoomsToTheRealFieldDiameterInsteadOfAFixedWideChart() {
        val far = PushChartProjection(30.0, 10.0, 70.0, 10.0, 2.0)
        val near = PushChartProjection(69.8, 10.0, 70.0, 10.0, 2.0)
        val narrow = PushChartProjection(70.0, 10.0, 70.0, 10.0, .4)
        assertTrue(far.spanDeg > 40.0)
        assertEquals(2.0, near.spanDeg, 1e-9)
        assertEquals(.4, narrow.spanDeg, 1e-9)
    }
}
