package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.ChannelOrder
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.stacking.SampleAlignment
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteOrder
import kotlin.math.*

class FocusMeterTest {
    private val meter = FocusMeter()

    private fun frame(w: Int = 96, h: Int = w, value: (Int, Int) -> Double) =
        FrameData(ByteArray(w * h) { i -> value(i % w, i / w).roundToInt().coerceIn(0, 255).toByte() },
            w, h, PixelFormat.MONO8, 1, 0)

    private fun star(x: Int, y: Int, cx: Double, cy: Double, sigma: Double, peak: Double): Double =
        peak * exp(-((x - cx).pow(2) + (y - cy).pow(2)) / (2 * sigma * sigma))

    private fun measure(frame: FrameData, mode: FocusTarget, region: Roi = Roi(0, 0, frame.width, frame.height),
                        traits: PixelTraits? = null) = meter.measure(frame, traits, region, mode)

    @Test fun nativeHfdAndPeakFollowFocusInsideChosenBox() {
        val region = Roi(48, 18, 40, 50)
        fun sample(sigma: Double): FocusReading {
            val frame = frame { x, y ->
                val flux = star(x, y, 64.3, 42.4, sigma, 620.0 / (sigma * sigma))
                6 + flux + star(x, y, 18.0, 40.0, 1.9, 248.0)
            }
            return measure(frame, FocusTarget.STAR, region)
        }
        val broad = sample(4.0)
        val narrow = sample(2.0)
        assertNull(narrow.issue)
        assertNull(broad.issue)
        assertEquals(2.355 * 2.0, narrow.detail!!.toDouble(), .45)
        assertEquals(2.355 * 4.0, broad.detail!!.toDouble(), 1.0)
        assertTrue(narrow.brightnessPercent!! > 3 * broad.brightnessPercent!!)
    }

    @Test fun rejectsBackgroundHotPixelsSaturationAndCroppedStar() {
        val noStar = frame { x, y -> if (x == 45 && y == 42) 255.0 else 14.0 }
        for (format in listOf(PixelFormat.MONO8, PixelFormat.BAYER_BG8)) {
            val reading = measure(noStar.copy(pixelFormat = format), FocusTarget.STAR)
            assertEquals(FocusIssue.NO_SIGNAL, reading.issue)
            assertNull(reading.detail)
        }
        val clipped = frame { x, y -> 8 + star(x, y, 45.0, 42.0, 3.0, 320.0) }
        assertEquals(FocusIssue.SATURATED, measure(clipped, FocusTarget.STAR).issue)
        assertNull(measure(clipped, FocusTarget.STAR).detail)
        val nearEdge = frame { x, y -> 8 + star(x, y, 45.0, 42.0, 3.0, 150.0) }
        assertEquals(FocusIssue.NO_SIGNAL, measure(nearEdge, FocusTarget.STAR, Roi(44, 20, 40, 40)).issue)
    }

    @Test fun nearbyHotPixelAndNeighbouringStarDoNotChangeSelectedObjectFlux() {
        val original = frame { x, y -> 6 + star(x, y, 42.4, 40.7, 2.6, 110.0) }
        val other = frame { x, y ->
            if (x == 18 && y == 24) 255.0 else 6 + star(x, y, 42.4, 40.7, 2.6, 110.0) +
                star(x, y, 63.8, 40.2, 3.5, 60.0)
        }
        val a = measure(original, FocusTarget.STAR)
        val b = measure(other, FocusTarget.STAR)
        assertNull(b.issue)
        assertEquals(a.detail!!, b.detail!!, .03f)
        assertEquals(a.brightnessPercent!!, b.brightnessPercent!!, .02f)
    }

    @Test fun planetaryDetailIncreasesWithSharperLimbAtEqualBrightness() {
        fun disk(edgeWidth: Double, radius: Double, side: Int = 96): FrameData = frame(side) { x, y ->
            8 + 185 / (1 + exp((hypot(x - side * .5, y - side * .5) - radius) / edgeWidth))
        }
        val soft = measure(disk(2.5, 22.0), FocusTarget.PLANET)
        val sharp = measure(disk(.35, 22.0), FocusTarget.PLANET)
        assertNull(sharp.issue)
        assertNull(soft.issue)
        assertTrue(sharp.detail!! > soft.detail!! * 1.4f)
        assertEquals(sharp.brightnessPercent!!, soft.brightnessPercent!!, 2f)
        val small = measure(disk(.55, 7.0, 192), FocusTarget.PLANET)
        assertNull(small.issue)
        assertTrue(small.detail!! > 0f)
        assertEquals(FocusIssue.NO_SIGNAL, measure(frame { _, _ -> 20.0 }, FocusTarget.PLANET).issue)
        assertEquals(FocusIssue.SATURATED, measure(frame { _, _ -> 255.0 }, FocusTarget.PLANET).issue)
    }

    @Test fun leftAlignedBigEndianBgrAndColorMosaicUseLinearSensorScale() {
        val mono = frame { x, y -> 4 + star(x, y, 49.3, 47.8, 3.2, 175.0) }
        val ref = measure(mono, FocusTarget.STAR)
        val bytes = ByteArray(mono.width * mono.height * 6)
        for (i in mono.data.indices) {
            val value = mono.data[i].toInt() and 255
            // Only the blue channel varies; ensure BGR interpretation weights it as blue.
            val word = ((value * 4095 / 255) shl 4)
            bytes[i * 6] = (word ushr 8).toByte()
            bytes[i * 6 + 1] = word.toByte()
        }
        val bgr = measure(mono.copy(data = bytes, pixelFormat = PixelFormat.RGB48), FocusTarget.STAR,
            traits = PixelTraits(validBits = 12, alignment = SampleAlignment.LEFT, byteOrder = ByteOrder.BIG_ENDIAN,
                channelOrder = ChannelOrder.BGR))
        assertNull(bgr.issue)
        val expectedDiameter = requireNotNull(ref.detail)
        assertEquals(expectedDiameter, bgr.detail!!, .4f)
        assertEquals(ref.brightnessPercent!! * .0722f, bgr.brightnessPercent!!, .1f)

        val cfa = frame { x, y ->
            val amplitude = when ((y and 1) * 2 + (x and 1)) { 0 -> 180.0; 3 -> 35.0; else -> 110.0 }
            5 + star(x, y, 49.3, 47.8, 3.2, amplitude)
        }.copy(pixelFormat = PixelFormat.BAYER_RG8)
        val cfaReading = measure(cfa, FocusTarget.STAR)
        assertNull(cfaReading.issue)
        assertEquals(expectedDiameter, cfaReading.detail!!, .55f)
    }

    @Test fun clippedRgbPlanetIsFlaggedEvenWhenLuminanceIsFarBelowWhite() {
        val disk = frame { x, y -> if (hypot(x - 48.0, y - 48.0) < 18) 255.0 else 4.0 }
        val rgb = ByteArray(disk.data.size * 3)
        for (i in disk.data.indices) rgb[i * 3] = disk.data[i]
        val reading = measure(disk.copy(data = rgb, pixelFormat = PixelFormat.RGB24), FocusTarget.PLANET)
        assertEquals(FocusIssue.SATURATED, reading.issue)
        assertNull(reading.detail)
        assertEquals(21.26f, reading.brightnessPercent!!, .1f)
    }

    @Test fun featurelessClippedFieldsAndEmptySkyGiveDifferentGuidanceInBothModes() {
        val white = frame { _, _ -> 255.0 }
        val rgb = ByteArray(white.data.size * 3) { i -> if (i % 3 == 0) 255.toByte() else 0 }
        val redCells = frame { x, y -> if (x % 2 == 0 && y % 2 == 0) 255.0 else 0.0 }
        val empty = frame { x, y -> if (y == 24 && (x == 12 || x == 21 || x == 30)) 255.0 else 10.0 }
        for (mode in FocusTarget.entries) {
            val samples = listOf(white to 100f, white.copy(data = rgb, pixelFormat = PixelFormat.RGB24) to 21.26f,
                redCells.copy(pixelFormat = PixelFormat.BAYER_RG8) to 25f)
            for ((f, peak) in samples) {
                val r = measure(f, mode)
                assertEquals(FocusIssue.SATURATED, r.issue)
                assertNull(r.detail)
                assertEquals(peak, r.brightnessPercent!!, .1f)
            }
            assertEquals(FocusIssue.NO_SIGNAL, measure(empty, mode).issue)
        }
    }
    @Test fun detectsPackedAdcWhiteInASixteenBitContainer() {
        for (white in listOf(65472, 65520, 65532)) {
            val bytes = ByteArray(48 * 48 * 2) { i -> if (i % 2 == 0) white.toByte() else (white ushr 8).toByte() }
            val frame = FrameData(bytes, 48, 48, PixelFormat.MONO16, 1, 0)
            for (mode in FocusTarget.entries) {
                val sample = measure(frame, mode, traits = PixelTraits(validBits = 16, alignment = SampleAlignment.RIGHT))
                assertEquals(FocusIssue.SATURATED, sample.issue)
                assertNull(sample.detail)
                assertEquals(white * 100f / 65535f, sample.brightnessPercent!!, .001f)
            }
        }
    }
    @Test fun invalidFramesAndRegionsNeverProduceCurvePoints() {
        val f = frame { _, _ -> 1.0 }
        for (roi in listOf(Roi(-1, 0, 32, 32), Roi(80, 80, 20, 20), Roi(0, 0, 0, 0), Roi(0, 0, 999, 999))) {
            assertEquals(FocusIssue.INVALID_FRAME, measure(f, FocusTarget.STAR, roi).issue)
        }
        assertEquals(FocusIssue.INVALID_FRAME, measure(f.copy(previewOnly = true), FocusTarget.PLANET).issue)
        assertEquals(FocusIssue.INVALID_FRAME, measure(f.copy(data = ByteArray(5)), FocusTarget.STAR).issue)
        meter.release()
        assertEquals(FocusIssue.NO_SIGNAL, measure(f, FocusTarget.STAR).issue)
    }
}
