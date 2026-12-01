package com.indigo.mobileobservatory.planet

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.stacking.SampleAlignment
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PlanetTrackerTest {
    private fun positioned(width: Int, height: Int, fraction: Double, p: PlanetObservation, bin: Int = 1): Roi {
        val size = PlanetFraming.size(width, height, fraction, bin)
        return PlanetFraming.crop(width, height, size.width, size.height, p, bin)
    }
    private fun frame(id: Long, center: Int = 70, radius: Int = 12, format: PixelFormat = PixelFormat.MONO8,
                      moonX: Int? = null, moonRadius: Int = 3, width: Int = 156, height: Int = 94): FrameData {
        val data = ByteArray(width * height * format.bytesPerPixel)
        for (y in 0 until height) for (x in 0 until width) {
            fun disk(cx: Int, r: Int): Boolean {
                val dx = x - cx
                val dy = y - height / 2
                return dx * dx + dy * dy <= r * r
            }
            var level = 10 + (x * 37 + y * 29) % 4
            if (disk(center, radius)) level += 100 + (y % 3) * 20
            if (moonX != null && disk(moonX, moonRadius)) level += 150
            if (x == 13 && y == 13) level = 255
            if (format.isBayer) level = level * (3 + ((x and 1) xor (y and 1))) / 4
            val index = (y * width + x) * format.bytesPerPixel
            val bytes = if (format.isHighBit) 2 else 1
            for (c in 0 until if (format.isRgb) 3 else 1) {
                val sample = level shl (format.nativeBits - 8)
                data[index + c * bytes] = sample.toByte()
                if (bytes == 2) data[index + c * bytes + 1] = (sample ushr 8).toByte()
            }
        }
        return FrameData(data, width, height, format, id, id * 15)
    }

    @Test fun centerIsMeasuredAcrossRawFormatsDespiteMoonAndHotPixel() {
        for (format in listOf(PixelFormat.MONO8, PixelFormat.MONO12, PixelFormat.BAYER_RG8,
                PixelFormat.BAYER_GB16, PixelFormat.RGB24, PixelFormat.RGB48)) {
            val tracker = PlanetTracker()
            assertNull(tracker.measure(frame(1, format = format, moonX = 120)))
            assertNull(tracker.measure(frame(2, format = format, moonX = 120)))
            val found = requireNotNull(tracker.measure(frame(3, format = format, moonX = 120))) { format.name }
            assertEquals(70.0, found.x, .75)
            assertEquals(47.0, found.y, .75)
            assertTrue(found.radius in 11.0..14.0)
        }
    }

    @Test fun followsTheMovingDiskNotItsOffsetDiffuseHalo() {
        val w = 384
        val h = 256
        val diskRadius = 18
        val tracker = PlanetTracker()
        for (i in 0..48) {
            val cx = 84 + 3 * i
            val cy = 128
            val pixels = ByteArray(w * h) { index ->
                val x = index % w - cx
                val y = index / w - cy
                // The low-level glow is brighter on the right side of the planet.
                val halo = (13 - ((x - 20) * (x - 20) + (y - 10) * (y - 10)) / 240).coerceAtLeast(0)
                val signal = if (x * x + y * y <= diskRadius * diskRadius) 184 else 0
                (4 + halo + signal).toByte()
            }
            val disk = tracker.measure(FrameData(pixels, w, h, PixelFormat.BAYER_RG8, i.toLong(), i * 200L),
                sinceMeasurementMs = 200)
            if (i < 2) { assertNull(disk); continue }
            requireNotNull(disk) { "lost at frame $i" }
            assertEquals(cx.toDouble(), disk.x, .75)
            assertEquals(cy.toDouble(), disk.y, .75)
            assertEquals(diskRadius.toDouble(), disk.radius, 1.5)
        }
    }

    @Test fun weakDiskSurvivesMultipleSaturatedDefectsInTheThresholdSample() {
        val w = 120
        val h = 80
        val data = ByteArray(w * h) { i ->
            val dx = i % w - 78
            val dy = i / w - 43
            (10 + (i % 3) + if (dx * dx + dy * dy <= 7 * 7) 12 else 0).toByte()
        }
        for (i in 34..114 step 8) data[i * data.size / 1024] = 255.toByte()
        val tracker = PlanetTracker()
        val disk = (1L..3L).map { tracker.measure(FrameData(data, w, h, PixelFormat.BAYER_RG8, it, it)) }.last()
        requireNotNull(disk)
        assertEquals(78.0, disk.x, 1.0)
        assertEquals(43.0, disk.y, 1.0)
        assertEquals(7.0, disk.radius, 1.5)
    }

    @Test fun acquisitionRejectsTwoEqualDisksClippedDiskNoiseAndPointOnly() {
        val tracker = PlanetTracker()
        for (id in 1L..3L) assertNull(tracker.measure(frame(id, moonX = 115, moonRadius = 12)))
        for (id in 4L..6L) assertNull(tracker.measure(frame(id, center = 152)))
        for (id in 7L..9L) assertNull(tracker.measure(frame(id, center = -90)))
        for (id in 10L..12L) assertNull(tracker.measure(frame(id, radius = 0)))
    }

    @Test fun cloudDoesNotHandTheMountToAMoonAndTrueDiskCanReacquire() {
        val tracker = PlanetTracker()
        for (id in 1L..3L) tracker.measure(frame(id))
        assertNotNull(tracker.measure(frame(4, center = 74)))
        assertNull(tracker.measure(frame(5).copy(data = ByteArray(1))))
        for (id in 6L..10L) assertNull(tracker.measure(frame(id, center = -60, moonX = 110)))
        assertNull(tracker.measure(frame(11, center = 120)))
        assertNull(tracker.measure(frame(12, center = 119)))
        assertEquals(118.0, requireNotNull(tracker.measure(frame(13, center = 118))).x, 0.5)
    }

    @Test fun duplicatePreviewInvalidAndNewStreamDoNotConfirmLock() {
        val tracker = PlanetTracker()
        val first = frame(1)
        repeat(4) { assertNull(tracker.measure(first)) }
        assertNull(tracker.measure(frame(2)))
        assertNull(tracker.measure(frame(3).copy(previewOnly = true)))
        assertNull(tracker.measure(frame(4).copy(data = ByteArray(1))))
        assertNull(tracker.measure(frame(5)))
        assertNull(tracker.measure(frame(6)))
        assertNotNull(tracker.measure(frame(7)))
        assertNull(tracker.measure(frame(8).copy(captureGeneration = 1)))
        tracker.reset()
        assertNull(tracker.measure(frame(9)))
    }

    @Test fun unbinnedWideSensorRefinesTheCenterOfItsDetectedDisk() {
        val tracker = PlanetTracker()
        for (id in 1L..2L) assertNull(tracker.measure(frame(id, center = 390, width = 1281, height = 703)))
        val found = requireNotNull(tracker.measure(frame(3, center = 391, width = 1281, height = 703)))
        assertEquals(391.0, found.x, .75)
        assertEquals(351.0, found.y, .75)
    }

    @Test fun bigEndianLeftAlignedBayerStillMeasuresTheSameDisk() {
        val tracker = PlanetTracker()
        val traits = PixelTraits(byteOrder = ByteOrder.BIG_ENDIAN, alignment = SampleAlignment.LEFT, validBits = 12)
        val ref = frame(1, format = PixelFormat.BAYER_GB16)
        for (i in ref.data.indices step 2) {
            val x = (i / 2) % ref.width - 70
            val y = (i / 2) / ref.width - 47
            // Interpreting these samples as little-endian reverses the disk/sky contrast.
            val value = if (x * x + y * y <= 100) 0x7f10 else 0x00f0
            ref.data[i] = (value ushr 8).toByte()
            ref.data[i + 1] = value.toByte()
        }
        for (id in 1L..2L) assertNull(tracker.measure(ref.copy(frameId = id), traits))
        val target = requireNotNull(tracker.measure(ref.copy(frameId = 3), traits))
        assertEquals(70.0, target.x, .75)
    }

    @Test fun aSmallDiskOnAWideSensorIsResolvedBeforeLocking() {
        val w = 3840
        val h = 2160
        val data = ByteArray(w * h) { 12 }
        for (dy in -19..19) for (dx in -19..19) {
            if (dx * dx + dy * dy <= 19 * 19) data[(h / 2 + dy) * w + w / 2 + dx] = 150.toByte()
        }
        val tracker = PlanetTracker()
        fun sample(id: Long) = tracker.measure(FrameData(data, w, h, PixelFormat.BAYER_RG8, id, id))
        sample(1)
        sample(2)
        val target = requireNotNull(sample(3))
        assertEquals(w / 2.0, target.x, .75)
        assertTrue(target.radius in 18.0..21.0)
        tracker.reset()
        data.fill(12)
        data[w * (14 * 30) + 14 * 10] = 255.toByte()
        for (id in 4L..6L) assertNull(sample(id))
    }

    @Test fun narrowReadoutPreservesSaturnRingExtentAndRejectsAnUndersizedOutput() {
        val w = 320
        val h = 72
        val data = ByteArray(w * h) { 15 }
        for (y in 0 until h) for (x in 0 until w) {
            val dx = (x - 180).toDouble()
            val dy = (y - 36).toDouble()
            val ring = dx * dx / (34 * 34) + dy * dy / (5 * 5)
            if (ring in .45..1.0 || dx * dx + dy * dy <= 12 * 12) data[y * w + x] = 195.toByte()
        }
        val tracker = PlanetTracker()
        fun sample(id: Long) = tracker.measure(FrameData(data, w, h, PixelFormat.MONO8, id, id))
        sample(1)
        sample(2)
        val disk = requireNotNull(sample(3))
        assertEquals(180.0, disk.x, .5)
        assertTrue(disk.halfWidth in 34.0..35.0 && disk.halfHeight in 12.0..13.0)
        assertFalse(PlanetFraming.fits(positioned(w, h, 1 / 3.0, disk), disk))
        assertTrue(PlanetFraming.fits(positioned(w, h, .5, disk), disk))
    }

    @Test fun intactSaturatedDiskCanBeLocatedButTheOutputMustFitItsLimb() {
        val w = 64
        val data = ByteArray(w * w) { i ->
            val dx = i % w - 32
            val dy = i / w - 32
            if (dx * dx + dy * dy <= 26 * 26) 255.toByte() else 6
        }
        val tracker = PlanetTracker()
        fun sample(id: Long) = tracker.measure(FrameData(data, w, w, PixelFormat.MONO8, id, id))
        sample(1)
        sample(2)
        val target = requireNotNull(sample(3))
        assertEquals(32.0, target.x, .5)
        assertFalse(PlanetFraming.fits(positioned(w, w, 2 / 3.0, target), target))
    }

    @Test fun everyRecordedWindowHasConstantEvenGeometryAndBayerOrigin() {
        val width = 997
        val height = 203
        for (fraction in listOf(1 / 3.0, .5, 2 / 3.0)) {
            val size = PlanetFraming.size(width, height, fraction)
            for (x in 1..997 step 7) {
                val target = PlanetObservation(x.toDouble(), (x % height).toDouble(), 10.0)
                val crop = PlanetFraming.crop(width, height, size.width, size.height, target)
                assertEquals(size.width, crop.width)
                assertEquals(size.height, crop.height)
                assertTrue(listOf(crop.width, crop.height, crop.x, crop.y).all { it % 2 == 0 })
                assertTrue(crop.x >= 0 && crop.x + crop.width <= width)
                assertTrue(crop.y >= 0 && crop.y + crop.height <= height)
            }
        }
        val saturn = PlanetObservation(500.0, 100.0, 60.0, halfWidth = 60.0, halfHeight = 25.0)
        assertTrue(PlanetFraming.fits(PlanetFraming.crop(width, height, 128, 60, saturn), saturn))
        assertFalse(PlanetFraming.fits(PlanetFraming.crop(width, height, 120, 60, saturn), saturn))
    }

    @Test fun overlayMatchesTheBinnedWriterWindowIncludingAtTheLastWritablePixel() {
        val w = 203
        val h = 103
        for (bin in 1..4) {
            for (p in listOf(PlanetObservation(38.0, 31.0, 7.0), PlanetObservation(192.0, 90.0, 3.0))) {
                val crop = positioned(w, h, .5, p, bin)
                assertTrue(listOf(crop.x, crop.y, crop.width, crop.height).all { it % (2 * bin) == 0 })
                assertTrue(crop.x / bin + crop.width / bin <= w / bin)
                assertTrue(crop.y / bin + crop.height / bin <= h / bin)
                assertTrue(PlanetFraming.fits(crop, p))
            }
        }
        val nearEdge = PlanetObservation(196.5, 87.0, 3.0)
        assertTrue(PlanetFraming.fits(positioned(w, h, .5, nearEdge), nearEdge))
        val rounded = positioned(w, h, .5, nearEdge, bin = 4)
        assertFalse(PlanetFraming.fits(rounded, nearEdge))
        assertEquals(0, PlanetFraming.size(7, 64, .5, outputBin = 4).width)
    }

    @Test fun centeringUsesTheHardwareReadoutAndIgnoresSmallDrift() {
        val center = PlanetObservation(127.5, 63.5, 10.0)
        assertNull(PlanetFraming.correction(256, 128, center.copy(x = 132.0)))
        assertEquals(PlanetAim(center.x, center.y), PlanetFraming.correction(256, 128, center.copy(y = 80.0)))
        assertEquals(PlanetAim(center.x, center.y), PlanetFraming.correction(256, 128, center.copy(x = 50.0)))
    }
}
