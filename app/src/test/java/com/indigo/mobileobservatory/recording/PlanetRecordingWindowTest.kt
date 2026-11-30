package com.indigo.mobileobservatory.recording

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class PlanetRecordingWindowTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun fullReadoutRetainsCalibrationGeometryOnlyWhenAllSensorSamplesAreWritten() {
        val roi = Roi(0, 0, 64, 48)
        assertTrue(PlanetRecordingWindow(64, 48, roi, 1).preservesReadout)
        assertFalse(PlanetRecordingWindow(65, 48, roi, 1).preservesReadout)
        assertFalse(PlanetRecordingWindow(64, 48, roi, 2).preservesReadout)
        assertFalse(PlanetRecordingWindow(64, 48, roi.copy(width = 32), 1).preservesReadout)
    }

    @Test fun croppedSerKeepsItsHeaderAndRealTimeGapAcrossAPause() {
        val file = temp.newFile("planet.ser")
        val target = Roi(0, 0, 4, 4)
        val window = PlanetRecordingWindow(12, 8, target, 1)
        val clock = PlanetRecordingClock(100L)
        val source = FrameData(ByteArray(96) { it.toByte() }, 12, 8, PixelFormat.BAYER_GR8, 8, 0)
        val writer = SERWriter(file)
        writer.open(window.width, window.height, source.pixelFormat)
        val firstUtc = Instant.parse("2026-01-01T00:00:00Z")
        val sourceBefore = source.data.clone()
        val expected = mutableListOf<ByteArray>()
        try {
            fun admit(roi: Roi?, paused: Boolean, nowMs: Long): Long {
                val pos = window.position(roi, source.width, source.height)
                val active = clock.elapsed(nowMs, paused || pos == null)
                if (!paused && pos != null) {
                    val bytes = ByteArray(window.width * window.height)
                    PlanetRecordingWindow.copyRows(source, pos, bytes)
                    expected += ByteArray(bytes.size) { i -> source.data[(pos.y + i / 4) * 12 + pos.x + i % 4] }
                    writer.writeFrame(source.copy(data = bytes, width = 4, height = 4), firstUtc.plusMillis(nowMs - 100))
                }
                return active
            }
            assertEquals(0, admit(target, false, 100))
            assertEquals(10, admit(target.copy(x = 8), true, 110))
            assertEquals(10, admit(null, false, 500))
            assertEquals(10, admit(target.copy(x = 7, y = 3), false, 700))
        } finally { writer.close() }
        assertArrayEquals(sourceBefore, source.data)
        SERReader(file).use { reader ->
            assertTrue(reader.open())
            val header = checkNotNull(reader.header)
            assertEquals(4, header.width)
            assertEquals(4, header.height)
            assertEquals(2, header.frameCount)
            assertEquals(9, header.colorId) // GRBG phase in both moving windows
            expected.forEachIndexed { i, bytes -> assertArrayEquals(bytes, reader.readFrame(i)) }
            assertEquals(600L * 10_000, reader.readTimestamp(1)!! - reader.readTimestamp(0)!!)
        }
    }

    @Test fun packedSerAndFitsSequenceKeepCaptureTimingWhenWrittenLater() {
        val frame = FrameData(ByteArray(8), 2, 2, PixelFormat.MONO12, 10, 0)
        val arrival = Instant.parse("2026-11-30T23:59:59Z")
        val packed = temp.newFile("planet.pser")
        PSERWriter(packed).let { writer ->
            writer.open(2, 2, frame.pixelFormat)
            try {
                writer.writeFrame(frame, arrival)
                writer.writeFrame(frame, arrival.plusSeconds(5))
            } finally { writer.close() }
        }
        SERReader(packed).use { reader ->
            assertTrue(reader.open())
            assertEquals(50_000_000L, reader.readTimestamp(1)!! - reader.readTimestamp(0)!!)
        }
        val directory = temp.newFolder("fits")
        FitsSequenceWriter(directory).apply {
            exposureSeconds = 0.25f
            open()
            try { writeFrame(frame, arrival) } finally { close() }
        }
        val header = directory.resolve("frame_000001.fits").readBytes().decodeToString(0, 2880)
        assertTrue(header.contains("2026-11-30T23:59:58.750Z"))
    }

    @Test fun binnedCropStaysEvenAndCannotAdmitAnotherGeometry() {
        val initial = Roi(7, 3, 30, 26)
        val window = PlanetRecordingWindow(64, 48, initial, 2)
        assertEquals(Roi(2, 0, 14, 12), window.position(initial, 32, 24))
        assertNull(window.position(initial.copy(width = 28), 32, 24))
        assertNull(window.position(initial.copy(x = 35), 32, 24))
        assertNull(window.position(initial, 64, 48))
        assertNull(window.position(null, 32, 24))
    }

    @Test fun copiesOnlyActiveRoiForEverySampleWidth() {
        for (format in listOf(PixelFormat.MONO8, PixelFormat.BAYER_BG12, PixelFormat.RGB24, PixelFormat.RGB48)) {
            val bpp = format.bytesPerPixel
            val frame = FrameData(ByteArray(9 * 7 * bpp + 64) { (it * 13).toByte() }, 9, 7, format, 11, 0)
            val roi = Roi(2, 2, 4, 4)
            val dst = ByteArray(16 * bpp)
            PlanetRecordingWindow.copyRows(frame, roi, dst)
            for (y in 0 until 4) for (x in 0 until 4 * bpp) {
                assertEquals(frame.data[((y + 2) * 9 + 2) * bpp + x], dst[y * 4 * bpp + x])
            }
        }
    }
}
