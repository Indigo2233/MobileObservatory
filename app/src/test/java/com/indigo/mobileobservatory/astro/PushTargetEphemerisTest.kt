package com.indigo.mobileobservatory.astro

import com.indigo.mobileobservatory.pointing.PushToGuidance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class PushTargetEphemerisTest {
    private val site = ObserverSite(1.35, 103.82, 15.0)
    private val midnight = Instant.parse("2026-12-03T00:00:00Z")

    @Test fun moonAndJupiterFollowTopocentricAstrometricHorizonsPositions() {
        // JPL Horizons, observer table quantity 1, ICRF astrometric RA/Dec in degrees.
        // CENTER=coord@399, SITE_COORD=103.82,1.35,0.015; 00:00 and 12:00 UTC.
        fun compare(body: PushSolarBody, at: Instant, ra: Double, dec: Double) {
            val actual = body.position(at, site)
            assertEquals(ra, actual.raDeg, PushSolarBody.MARGIN_DEG)
            assertEquals(dec, actual.decDeg, PushSolarBody.MARGIN_DEG)
        }
        val noon = midnight.plusSeconds(43_200)
        compare(PushSolarBody.Moon, midnight, 180.44738, -3.65734)
        compare(PushSolarBody.Moon, noon, 185.96392, -6.44084)
        compare(PushSolarBody.Jupiter, midnight, 148.99453, 13.45010)
        compare(PushSolarBody.Jupiter, noon, 149.01097, 13.44642)
    }

    @Test fun eyepieceGuidanceUsesObserverParallaxAndRequiresARecognizedId() {
        // At 06:00 UTC in Singapore the Moon is close to the horizon. Horizons gives a
        // measurable east-west parallax here; near transit at 00:00 it is much smaller.
        val horizonTime = midnight.plusSeconds(6 * 3600L)
        val local = PushSolarBody.Moon.position(horizonTime, site)
        val center = PushSolarBody.Moon.position(horizonTime, null)
        val expected = PushToGuidance.separationDeg(-5.09207, 182.30750, -5.05935, 183.24789)
        assertEquals(expected, PushToGuidance.separationDeg(local.decDeg, local.raDeg, center.decDeg, center.raDeg),
            PushSolarBody.MARGIN_DEG)
        assertEquals(PushSolarBody.Moon, PushSolarBody.fromId("Moon"))
        assertNull(PushSolarBody.fromId("Moon Nebula"))
    }
}
