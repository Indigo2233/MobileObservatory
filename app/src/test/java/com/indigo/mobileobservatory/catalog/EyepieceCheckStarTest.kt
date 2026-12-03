package com.indigo.mobileobservatory.catalog

import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.astro.TopocentricCoordinates
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EyepieceCheckStarTest {
    private val instant = Instant.parse("2026-12-03T04:00:00Z")
    private val site = ObserverSite(31.0, 120.0)

    private fun entry(name: String, alt: Double, az: Double, type: String = "Star", mag: Double? = 1.0): CatalogObject {
        val eq = CoordinateTransform.topocentricToJ2000(TopocentricCoordinates(alt, az), instant, site, null)
        return CatalogObject(name, name, type, eq.raDeg / 15.0, eq.decDeg, mag)
    }

    private fun catalog(vararg objects: CatalogObject) = object : DeepSkyCatalog {
        override fun all() = objects.toList()
        override fun findById(id: String) = objects.firstOrNull { it.id == id }
        override fun search(query: String) = emptyList<CatalogObject>()
    }

    @Test fun picksTheNearestVisibleBrightStarAcrossNorthAndSkipsPoorReferences() {
        val target = entry("M 33", 16.0, 359.0, "Galaxy", 5.7)
        val nearby = entry("Reference", 17.0, 1.0, mag = 2.0)
        val low = entry("Too low", 14.5, 359.0)
        val faint = entry("Faint", 16.0, 359.5, mag = 4.3)
        val unknown = entry("No magnitude", 16.0, 359.0, mag = null)
        val diffuse = entry("Nebula", 16.0, 359.0, "Nebula", 1.5)
        val alternate = entry("Further", 22.0, 359.0)
        val pleiades = entry("M 45", 16.0, 359.0, "Open Cluster", 1.2)
        val source = catalog(target, low, faint, unknown, diffuse, alternate, nearby, pleiades)
        assertEquals(nearby, source.eyepieceCheckStar("M 33 · Triangulum", site, instant))
        assertNull(source.eyepieceCheckStar("Reference", site, instant))
        assertNull(source.eyepieceCheckStar("M 45", site, instant))
        assertNull(source.eyepieceCheckStar("Moon", site, instant))
    }

    @Test fun neverSendsTheObserverToAnotherRegionOrFromBelowTheHorizon() {
        val target = entry("M 51", 70.0, 90.0, "Galaxy", 8.4)
        val below = entry("Below", -2.0, 0.0, "Cluster", 7.0)
        val far = entry("Far", 16.0, 0.0)
        val source = catalog(target, below, far)
        assertNull(source.eyepieceCheckStar(target.name, site, instant))
        assertNull(source.eyepieceCheckStar(below.name, site, instant))
    }

    @Test fun usesTheGuidedPositionAndDoesNotRecommendBrightStarsForTheMoon() {
        val catalogPosition = entry("Diffuse object", 58.0, 140.0, "Galaxy")
        val alignedGuide = entry("Actual target", 30.0, 270.0, "Galaxy")
        val reference = entry("Nearby", 32.0, 270.0)
        val source = catalog(catalogPosition, reference)
        val actual = EquatorialCoordinates(alignedGuide.raHours * 15, alignedGuide.decDeg)
        assertNull(source.eyepieceCheckStar(catalogPosition.name, site, instant))
        assertEquals(reference, source.eyepieceCheckStar(catalogPosition.name, site, instant, actual))
        assertNull(source.eyepieceCheckStar("Moon", site, instant, actual, PushSolarBody.Moon))
    }
}
