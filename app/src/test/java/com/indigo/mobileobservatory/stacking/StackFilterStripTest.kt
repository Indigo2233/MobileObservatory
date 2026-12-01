package com.indigo.mobileobservatory.stacking

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StackFilterStripTest {
    @Test fun automaticBackgroundAndStarDetectionReadStripsInRowOrder() {
        val w = 971; val h = 773
        val pixels = FloatArray(w*h) { p ->
            val x = p % w; val y = p / w
            .1f + .2f*x/w + .13f*y/h + .00002f*((x*37 + y*19) % 31)
        }
        for (cy in 40 until h-12 step 61) for (cx in 39 until w-12 step 127) {
            for (dy in -4..4) for (dx in -4..4) {
                pixels[(cy+dy)*w+cx+dx] += (.1 * kotlin.math.exp(-(dx*dx + dy*dy)/4.0)).toFloat()
            }
        }
        val dense = LinearImage(w, h, 1, pixels)
        var reads = 0
        val stripes = PlanetaryExportRows(w, h, 1) { first, rows, step, output, _ ->
            assertEquals(1, step)
            reads++
            pixels.copyInto(output, 0, w * first, w * (first + rows))
        }
        val expected = StarRegistration.detect(dense)
        assertTrue(expected.stars.isNotEmpty())
        assertEquals(expected, StarRegistration.detect(stripes))
        val strips = (h + PlanetaryExportRows.STRIP_ROWS - 1) / PlanetaryExportRows.STRIP_ROWS
        assertTrue("star detection read $reads strips", reads <= 5 * strips)
        reads = 0
        val bg = BackgroundParameters()
        val model = BackgroundGradient.estimate(dense, bg)
        assertTrue(model.applied)
        assertEquals(model, BackgroundGradient.estimate(stripes, bg))
        assertTrue("automatic background read $reads strips", reads <= 10 * strips)
    }
    @Test fun allFilterCombinationsMatchWholeImageIncludingHalosAndShortFinalStrip() {
        for (channels in listOf(1, 3)) {
            val random = Random(429)
            val input = LinearImage(249, 243, channels, FloatArray(249 * 243 * channels) { random.nextFloat() * 1.2f - .1f })
            val expected = FloatArray(input.width * channels)
            val actual = FloatArray(expected.size)
            for (sharpen in listOf(0.0, 1.5)) for (contrast in listOf(0.0, .75)) {
                val recipe = StackProcessingParameters(sharpening = sharpen, localContrast = contrast,
                    background = BackgroundParameters(enabled = false), redBalance = .85, blueBalance = 1.1,
                    displayVersion = 2)
                val full = StackPostProcessor.prepare(input, recipe)
                val striped = StackPostProcessor.prepareExport(input, recipe, null) { false }
                assertEquals(0, striped.workingPlaneCount)
                for (y in input.height - 1 downTo 0) {
                    full.writeRow(y, expected)
                    striped.writeRow(y, actual)
                    assertArrayEquals("Row $y, $channels channels", expected, actual, 0f)
                }
            }
        }
    }
}
