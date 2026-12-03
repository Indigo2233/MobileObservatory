package com.indigo.mobileobservatory.pointing

import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class WideFieldPositionAngleTest {
    @Test fun quickPointingIgnoresASpuriousHandsetHeadingAndRejectsAWeakOpticalMatch() {
        val site = ObserverSite(35.0, 20.0)
        val base = request(site, Instant.parse("2026-12-02T20:47:39Z"), 47.0)
        val wrongDirection = Direction3.fromAltAz(-70.0, 155.0)
        val wrongPrior = CameraAttitudePrior.fromOpticalAxis(wrongDirection, null, base.observationTime, site)
        val solved = WideFieldSolver.solvePhotograph(base.copy(imuDirection = wrongDirection, attitudePrior = wrongPrior))
        assertTrue(solved.message, solved.success)
        assertEquals(40.0, solved.raDeg!!, .03)
        assertEquals(20.0, solved.decDeg!!, .03)
        assertFalse(solved.quality.usedImuPrior)
        assertFalse(WideFieldSolveQuality(matchedStars = 9, rmsResidualDeg = .28436).supportsQuickPointing())
        assertFalse(WideFieldSolveQuality(matchedStars = 5, rmsResidualDeg = .01).supportsQuickPointing())
    }

    @Test fun firstUseTrialFindsMirrorWithoutPriorsAndKeepsUncertainParityUnspecified() {
        val base = request(ObserverSite(30.0, 120.0), Instant.parse("2026-08-12T14:00:00Z"), 47.0)
            .copy(site = null)
        val (direct, directParity) = WideFieldSolver.solveTrial(base, false)
        assertTrue(direct.success); assertEquals(false, directParity)
        val reflected = base.copy(extraction = base.extraction.copy(stars = base.extraction.stars.map {
            it.copy(x = base.frameWidth - 1f - it.x)
        }))
        val (solved, parity) = WideFieldSolver.solveTrial(reflected, false, extraBudgetMs = 4_000L)
        assertTrue(solved.message, solved.success)
        assertEquals(true, parity)
        assertEquals(40.0, solved.raDeg!!, .03); assertEquals(20.0, solved.decDeg!!, .03)
        assertTrue(shortestRotationDeltaDeg(47.0, solved.rotationDeg!!) < .03)
        assertFalse(solved.quality.usedImuPrior)
        val (outOfBudget, unknown) = WideFieldSolver.solveTrial(reflected, false, extraBudgetMs = 0L)
        assertFalse(outOfBudget.success); assertNull(unknown)
        val sparse = reflected.copy(extraction = reflected.extraction.copy(stars = reflected.extraction.stars.take(4)))
        assertNull(WideFieldSolver.solveTrial(sparse, true).second)
        val twins = base.catalog.stars + base.catalog.stars.map { it.copy(raDeg = (it.raDeg + 180) % 360) }
        val (ambiguous, suggested) = WideFieldSolver.solveTrial(base.copy(catalog = PhoneBrightStarCatalog.of(twins)), false)
        assertEquals(WideFieldSolveFailure.AMBIGUOUS_CANDIDATE, ambiguous.failure); assertNull(suggested)
    }

    @Test fun quickLandmarkFindsOffAxisCatalogStarWithNoSiteInBothMirrorModes() {
        val site = ObserverSite(30.0, 120.0)
        val request = request(site, Instant.parse("2026-08-12T14:00:00Z"), 47.0).copy(site = null)
        val solution = WideFieldSolver.solve(request)
        assertTrue(solution.message, solution.success)
        val star = request.extraction.stars[1]
        val expectedStar = request.catalog.stars[1]
        val expected = SkyDirection(expectedStar.raDeg, expectedStar.decDeg).vector()
        for (mirrored in listOf(false, true)) {
            val parity = if (mirrored) ImageParity.MIRRORED else ImageParity.NORMAL
            val geometry = CameraGeometry(request.frameWidth, request.frameHeight,
                parity = parity, intrinsicsFingerprint = "same-optics")
            val frame = QuickPushFrame("rear", "rear/wide", geometry, 200)
            val result = PhoneSkySolveResult(true, "OK", skySolution = solution, quickFrame = frame)
            val x = if (mirrored) geometry.width - 1.0 - star.x else star.x.toDouble()
            val alignment = QuickPushAlignment("rear", mirrored, 42, "rear/wide", "same-optics",
                geometry.width, geometry.height, x, star.y.toDouble())
            val reloaded = QuickPushAlignment.decode(alignment.encode())!!
            assertEquals(alignment, reloaded)
            assertTrue(expected.angleDeg(reloaded.project(result, 300)!!.vector()) < 0.03)
            assertNull(reloaded.project(result, 10_200))
            assertNull(reloaded.project(result, 199))
            assertNull(reloaded.project(result.copy(exposureMotionDeg = 1.0), 300))
            assertNull(reloaded.project(result.copy(inputFrameCount = 2), 300))
            assertNull(reloaded.project(result.copy(quickFrame = frame.copy(physicalLensId = "rear/tele")), 300))
            assertNull(reloaded.project(result.copy(quickFrame = frame.copy(
                geometry = geometry.copy(intrinsicsFingerprint = "different-crop"))), 300))
        }
        assertNull(QuickPushAlignment.decode("""{"schema":9}"""))
    }

    @Test fun localAndBlindImageUpUseTheSameJ2000PositionAngleAtDifferentSitesAndTimes() {
        val cases = listOf(ObserverSite(30.0, 120.0) to Instant.parse("2026-08-12T14:00:00Z"),
            ObserverSite(-33.0, 18.0) to Instant.parse("2026-12-22T21:00:00Z"))
        for ((site, instant) in cases) for (roll in listOf(0.0, 47.0)) {
            val request = request(site, instant, roll)
            val center = CoordinateTransform.j2000ToTopocentric(EquatorialCoordinates(40.0, 20.0), instant, site, null)
            val local = WideFieldSolver.solve(request.copy(imuDirection = Direction3.fromAltAz(center.altitudeDeg, center.azimuthDeg)))
            val blind = WideFieldSolver.solve(request)
            assertTrue("local: ${local.message}", local.success); assertTrue("blind: ${blind.message}", blind.success)
            assertTrue(local.quality.usedImuPrior); assertFalse(local.quality.blindFallbackUsed)
            assertTrue(shortestRotationDeltaDeg(roll, local.rotationDeg!!) < .03)
            assertTrue(shortestRotationDeltaDeg(roll, blind.rotationDeg!!) < .03)
            assertTrue(shortestRotationDeltaDeg(local.rotationDeg!!, blind.rotationDeg!!) < .03)
            assertEquals(40.0, local.raDeg!!, .03); assertEquals(20.0, local.decDeg!!, .03)
            assertNotNull(local.quality.diagnostics?.localElapsedNanos)
        }
    }

    @Test fun persistentAndRuntimeIndexesGiveTheSameSolutionAndAmbiguityDecision() {
        val site = ObserverSite(30.0, 120.0); val instant = Instant.parse("2026-08-12T14:00:00Z")
        val base = request(site, instant, 47.0)
        fun indexed(stars: List<PhoneCatalogStar>) = PhoneBrightStarCatalog.indexed(stars) { bucket ->
            ByteArrayInputStream(ByteArrayOutputStream().also {
                WideFieldIndexCodec.write(it, stars, bucket, WideFieldTriangleIndex.build(stars, bucket))
            }.toByteArray())
        }
        val runtime = WideFieldSolver.solve(base)
        val asset = WideFieldSolver.solve(base.copy(catalog = indexed(base.catalog.stars)))
        assertEquals(runtime.raDeg, asset.raDeg); assertEquals(runtime.decDeg, asset.decDeg)
        assertEquals(runtime.rotationDeg, asset.rotationDeg); assertEquals(runtime.quality.matchedStars, asset.quality.matchedStars)
        assertTrue(asset.quality.diagnostics!!.indexLoads.all { it.origin == "asset" })
        val twins = base.catalog.stars + base.catalog.stars.map { it.copy(raDeg = (it.raDeg + 180) % 360) }
        val ambiguous = WideFieldSolver.solve(base.copy(catalog = indexed(twins)))
        assertFalse(ambiguous.success); assertEquals(WideFieldSolveFailure.AMBIGUOUS_CANDIDATE, ambiguous.failure)
    }

    private fun request(site: ObserverSite, instant: Instant, roll: Double): WideFieldSolveRequest {
        val width = 1600; val height = 1200; val fovW = 40.0; val fovH = 30.0
        val points = listOf(40.0 to 20.0, 30.0 to 25.0, 50.0 to 16.0, 35.0 to 10.0, 47.0 to 29.0, 55.0 to 23.0)
        val catalog = points.mapIndexed { i, p -> PhoneCatalogStar(p.first, p.second, 1.0 + i * .2, i, null) }
        val r = Math.toRadians(40.0); val d = Math.toRadians(20.0); val theta = Math.toRadians(roll)
        val center = doubleArrayOf(cos(d) * cos(r), cos(d) * sin(r), sin(d))
        val east = doubleArrayOf(-sin(r), cos(r), 0.0)
        val north = doubleArrayOf(-cos(r) * sin(d), -sin(r) * sin(d), cos(d))
        fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }
        val stars = catalog.mapIndexed { i, star ->
            val ra = Math.toRadians(star.raDeg); val dec = Math.toRadians(star.decDeg)
            val v = doubleArrayOf(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
            val tx = dot(v, east) / dot(v, center); val ty = dot(v, north) / dot(v, center)
            val x = tx * cos(theta) - ty * sin(theta); val y = tx * sin(theta) + ty * cos(theta)
            ExtractedStar(((1 - x / tan(Math.toRadians(fovW / 2))) * width / 2 - 0.5).toFloat(),
                ((1 - y / tan(Math.toRadians(fovH / 2))) * height / 2 - 0.5).toFloat(), 1000f - i, 500f, 100f - i, 10f)
        }
        return WideFieldSolveRequest(StarExtractionResult(stars, 32, 5f, null, 10f, 1f), width, height,
            fovW, fovH, instant, site, PhoneBrightStarCatalog.of(catalog))
    }
}
