package com.indigo.mobileobservatory.guide

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.mount.MountDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.exp

class GuideWorkbenchTest {
    @Test fun calibrationFitsMultipleStepsAndMeasuresReversalBacklash() = runTest {
        var x = 100f; var y = 100f
        var last: MountDirection? = null; var slack = 0
        val runner = GuideCalibrator(GuideCalibrationConfig(), pulse = { direction, ms ->
            if (last != direction) { slack = if (direction == MountDirection.SOUTH) 1800 else 600; last = direction }
            val motion = (ms - slack).coerceAtLeast(0); slack = (slack - ms).coerceAtLeast(0)
            when (direction) {
                MountDirection.EAST -> x += motion * .004f
                MountDirection.WEST -> x -= motion * .004f
                MountDirection.NORTH -> y += motion * .006f
                MountDirection.SOUTH -> y -= motion * .006f
            }
        }, measure = { listOf(GuideStar(x, y, 20f, 100f)) })
        val result = runner.run()
        val raEffectiveFraction = 1f - 600f / (result.calibration.eastSteps * result.calibration.pulseMs)
        assertEquals(.004f * raEffectiveFraction, result.calibration.eastXPerMs, .0001f)
        assertEquals(.006f, result.calibration.northYPerMs, .0001f)
        assertTrue(result.calibration.eastSteps >= 4); assertTrue(result.calibration.northSteps >= 4)
        assertTrue(result.calibration.eastTravelPx >= 25f); assertTrue(result.calibration.northTravelPx >= 25f)
        assertEquals(1800f, result.calibration.decBacklashMs.toFloat(), 160f)
        assertTrue(result.calibration.fitResidualPx < .1f)
    }

    @Test fun calibrationFailsWithNoMotionInsteadOfProducingAMatrix() = runTest {
        val runner = GuideCalibrator(GuideCalibrationConfig(), { _, _ -> }, { listOf(GuideStar(100f, 100f, 20f)) })
        try { runner.run(); fail("Stationary mount accepted") } catch (_: IllegalStateException) { }
    }

    @Test fun aReturnOffsetIsReportedWithoutRejectingTheMeasuredAxes() = runTest {
        assertReturnAdvisory(crossAxisDrift = true)
    }

    @Test fun asymmetricForwardAndReverseRatesCannotBeMisreportedAsBacklash() = runTest {
        assertReturnAdvisory(crossAxisDrift = false)
    }

    private suspend fun assertReturnAdvisory(crossAxisDrift: Boolean) {
        var x = 100f; var y = 100f
        val calibrator = GuideCalibrator(GuideCalibrationConfig(), { direction, ms ->
            when (direction) {
                MountDirection.EAST -> x += ms * .004f
                MountDirection.WEST -> {
                    x -= ms * if (crossAxisDrift) .004f else .002f
                    if (crossAxisDrift) y += ms * .002f
                }
                MountDirection.NORTH -> y += ms * .006f
                MountDirection.SOUTH -> y -= ms * .006f
            }
        }, { listOf(GuideStar(x, y, 20f, 100f)) })
        val result = calibrator.run().calibration
        assertTrue(result.advisories.isNotEmpty())
        assertTrue(result.raReturnResidualPx > 2f)
        assertEquals(0, result.raBacklashMs)
    }

    @Test fun gaussianProfileMeasuresHalfFluxRadiusFromBackgroundSubtractedRawPixels() {
        val size = 64
        val frame = FrameData(ByteArray(size * size) { index ->
            val dx = index % size - 32.0; val dy = index / size - 32.0
            (10 + 180 * exp(-(dx * dx + dy * dy) / 8)).toInt().toByte()
        }, size, size, PixelFormat.BAYER_RG8, 1, 0)
        val profile = GuideStarAnalysis.measure(frame, GuideStar(32f, 32f, 20f))!!
        assertEquals(2.35f, profile.hfrPx, .3f)
        assertTrue(profile.flux > 4000); assertEquals(190f, profile.peak, .01f)
        assertTrue(profile.encircledEnergy.zipWithNext().all { it.first <= it.second })
        assertEquals(1f, profile.encircledEnergy.last(), .001f)
        assertEquals(profile.width * profile.height, profile.pixels.size)
    }

    @Test fun viewportCoordinatesStayInsideSourceAndRoundTripAfterZoomAndPan() {
        val viewport = GuideViewport(1000f, 600f, 640, 480, 2f, 35f, -17f)
        val screen = viewport.toScreen(173f, 219f)
        val source = viewport.toImage(screen.x, screen.y)!!
        assertEquals(173f, source.x, .001f); assertEquals(219f, source.y, .001f)
        assertNull(viewport.toImage(-5000f, -5000f))
        assertFalse(viewport.contains(641f, 20f))
    }

    @Test fun quarterTurnsKeepSourceCoordinatesAndRejectLetterboxingOnAnUltrawidePhone() {
        val star = GuideStar(384f, 270f, 20f)
        val expectedPositions = listOf(
            GuideVector(684f, 270f), GuideVector(810f, 684f),
            GuideVector(1836f, 810f), GuideVector(270f, 1836f)
        )
        for ((turn, expected) in expectedPositions.withIndex()) {
            val portrait = turn % 2 == 1
            val viewport = GuideViewport(if (portrait) 1080f else 2520f, if (portrait) 2520f else 1080f,
                1920, 1080, quarterTurns = turn)
            assertEquals("Both axes must keep the 16:9 sensor scale", 1f, viewport.scale, .001f)
            assertEquals(expected, viewport.toScreen(star.x, star.y))
            assertEquals(GuideVector(star.x, star.y), viewport.toImage(expected.x, expected.y))
            assertEquals(star, viewport.starAt(listOf(star), expected.x + 4f, expected.y, 8f))
            if (portrait) {
                assertNull(viewport.toImage(540f, 299f))
                assertNull(viewport.toImage(540f, 2221f))
            } else {
                assertNull(viewport.toImage(299f, 540f))
                assertNull(viewport.toImage(2221f, 540f))
            }
        }
    }

    @Test fun graphUsesFixedSampleSpacingAndTheSameWindowForBothPlots() {
        val history = (1..240).map { GuideHistoryPoint(it.toLong(), it.toFloat(), 0f) }
        val window = GuidePlotWindow(history, 100)
        assertEquals(100, window.points.size); assertEquals(141L, window.points.first().timestampMs)
        assertEquals(1f / 99, GuidePlotWindow(history.take(3), 100).xFraction(1), .00001f)
        assertEquals(2f / 99, GuidePlotWindow(history.take(3), 100).xFraction(2), .00001f)
        assertEquals(2.062648f, GuideStarAnalysis.arcsecPerPixel(3f, 300f)!!, .0001f)
        assertNull(GuideStarAnalysis.arcsecPerPixel(3f, 0f))
    }

    @Test fun plotRmsUsesTheVisibleSamplesOwnMeanWithoutOlderHistory() {
        val old = List(100) { GuideHistoryPoint(it.toLong() + 1, 1000f, -1000f) }
        val recent = List(50) { sample ->
            val sign = if (sample % 2 == 0) -1f else 1f
            GuideHistoryPoint(sample.toLong() + 101, 10f + sign, -20f + 2 * sign)
        }
        val window = GuidePlotWindow(old + recent, 50)
        val rms = GuideModule().rms(window.points)
        assertEquals(101L, window.points.first().timestampMs)
        assertEquals(1f, rms.raPx, .00001f)
        assertEquals(2f, rms.decPx, .00001f)
        assertEquals(kotlin.math.sqrt(5.0).toFloat(), rms.totalPx, .00001f)
    }
}
