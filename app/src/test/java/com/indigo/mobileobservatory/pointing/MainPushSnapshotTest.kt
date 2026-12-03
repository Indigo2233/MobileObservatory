package com.indigo.mobileobservatory.pointing

import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.astrometry.ImagePoint
import com.indigo.mobileobservatory.astrometry.SolvedImageWcs
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class MainPushSnapshotTest {
    private val utc = Instant.parse("2026-12-03T06:00:00Z").toEpochMilli()
    private fun image(parity: Int) = requireNotNull(SolvedImageWcs.parse(mapOf(
        "PLTSOLVD" to "T", "CRVAL1" to "359.9", "CRVAL2" to "-23.4", "CRPIX1" to "200", "CRPIX2" to "50",
        "CD1_1" to (.002 * parity).toString(), "CD2_1" to (.001 * parity).toString(),
        "CD1_2" to "-.0012", "CD2_2" to ".0018"), 440, 260))

    private fun sky(wcs: SolvedImageWcs, x: Double, y: Double) =
        wcs.direction(ImagePoint(x, y)).let { SkyDirection(it.raDeg, it.decDeg) }

    private fun observation(wcs: SolvedImageWcs) = OpticalObservation("primary-42",
        OpticalIdentity("telescope", "axis", "primary"), ObservationStamp(utc, 20_000, 400, 600),
        sky(wcs, 55.0, 114.0), null, CameraGeometry(440, 260, axisPixelX = 55.0, axisPixelY = 114.0),
        .004, OpticalObservationKind.MAIN_PLATE, acquisitionDeviceId = "usb123")

    @Test fun verifiesActualAsymmetricCropWithBothParitiesAndUncertainEdges() {
        for (parity in listOf(-1, 1)) {
            val wcs = image(parity)
            val snapshot = MainPushSnapshot(observation(wcs), wcs)
            fun sample(x: Double, y: Double) = requireNotNull(snapshot.comparison(sky(wcs, x, y), null, null))
            assertEquals(0.0, sample(55.0, 114.0).separationDeg, 1e-9)
            assertTrue(sample(400.0, 200.0).inExposure)
            assertTrue(sample(400.0, 200.0).separationDeg > .5)
            assertFalse(sample(438.0, 200.0).inExposure)
            assertFalse(sample(-1.0, 128.0).inExposure)
            assertFalse(sample(228.0, 260.0).inExposure)
            assertFalse(snapshot.comparison(SkyDirection(179.9, 23.4), null, null)!!.inExposure)
        }
    }

    @Test fun mountEvidenceUsesOldestPossibleExposureTimeAndMatchingDeviceAndClock() {
        val wcs = image(1)
        val snapshot = MainPushSnapshot(observation(wcs), wcs)
        assertTrue(snapshot.freshFor("usb123", 29_400, utc + 9400))
        assertFalse(snapshot.freshFor("usb123", 29_401, utc + 9401))
        assertFalse(snapshot.freshFor("replacement", 20_601, utc + 601))
        assertFalse(snapshot.freshFor("usb123", 20_601, utc + 1300))
        assertFalse(snapshot.freshFor("usb123", 19_000, utc - 1000))
    }

    @Test fun lunarGoalUsesActualExposureInstantAndObserverRatherThanCatalogSnapshot() {
        val wcs = image(-1)
        val snapshot = MainPushSnapshot(observation(wcs), wcs)
        val site = ObserverSite(1.35, 103.82)
        val obsolete = SkyDirection(120.0, 18.0)
        assertNull(snapshot.comparison(obsolete, PushSolarBody.Moon, null))
        val expected = PushSolarBody.Moon.position(Instant.ofEpochMilli(utc), site)
        val result = snapshot.comparison(obsolete, PushSolarBody.Moon, site)!!
        assertEquals(expected, result.goal)
        assertNotEquals(obsolete.raDeg, result.goal.raDeg, 1e-3)
        assertNull(snapshot.comparison(null, null, site))
    }

    @Test fun auxOrWrongRoiCannotBeTreatedAsAMainMeasurement() {
        val wcs = image(-1)
        val obs = observation(wcs)
        assertThrows(IllegalArgumentException::class.java) { MainPushSnapshot(obs.copy(kind = OpticalObservationKind.AUXILIARY_PLATE), wcs) }
        assertThrows(IllegalArgumentException::class.java) { MainPushSnapshot(obs.copy(geometry = CameraGeometry(400, 300)), wcs) }
    }
}
