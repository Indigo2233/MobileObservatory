package com.indigo.mobileobservatory.recording

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import com.indigo.mobileobservatory.ui.viewmodel.PlanetCaptureCoordinator
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class PlanetCutoutContinuityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun oneBayerSerKeepsEveryArrivalWhenMeasurementsSkipOrLoseTheDisk() = runTest {
        val w = 128
        val h = 96
        var now = 0L
        val tracker = PlanetCaptureCoordinator(backgroundScope, { false }, { _, _ -> error("unexpected mount use") },
            { now }, StandardTestDispatcher(testScheduler))
        tracker.configure(PlanetTrackingMode.SOFTWARE, .5, 200)

        fun frame(x: Int?): FrameData {
            val number = now / 20
            // Give each frame a different sky level so a repeated source frame cannot pass.
            val data = ByteArray(w * h) { (number % 32).toByte() }
            if (x != null) for (dy in -7..7) for (dx in -7..7) {
                if (dx * dx + dy * dy <= 49) data[(48 + dy) * w + x + dx] = 180.toByte()
            }
            return FrameData(data, w, h, PixelFormat.BAYER_GR8, number, now)
        }

        repeat(50) {
            tracker.onFrame(frame(45), null, recording = false, exposureUs = 20_000)
            now += 20
        }
        val locked = tracker.recordingFrame(1)
        assertFalse(locked.pause)
        val initial = checkNotNull(locked.crop)
        val window = PlanetRecordingWindow(w, h, initial, 1)
        val expected = mutableListOf<ByteArray>()
        val positions = mutableListOf<Int>()
        val file = temp.newFile("steady-cutout.ser")
        val utc = Instant.parse("2026-12-01T01:00:00Z")
        val writer = SERWriter(file)
        writer.open(window.width, window.height, PixelFormat.BAYER_GR8)
        try {
            repeat(90) { i ->
                // Begin with a slow drift, lose the disk behind cloud, then reacquire farther east.
                val x = when (i) {
                    in 0..29 -> 45 + i / 5
                    in 30..49 -> null
                    else -> 57
                }
                val source = frame(x)
                val decision = tracker.onFrame(source, null, recording = true, exposureUs = 20_000)
                assertFalse("frame $i", decision.pause)
                val crop = checkNotNull(window.position(decision.crop, w, h))
                assertEquals(0, (crop.x or crop.y) and 1)
                positions += crop.x
                expected += ByteArray(crop.width * crop.height) { index ->
                    source.data[(crop.y + index / crop.width) * w + crop.x + index % crop.width]
                }
                val out = ByteArray(window.width * window.height)
                PlanetRecordingWindow.copyRows(source, crop, out)
                writer.writeFrame(source.copy(data = out, width = window.width, height = window.height),
                    utc.plusMillis(i * 20L))
                now += 20
            }
        } finally {
            writer.close()
        }
        assertEquals(1, positions.subList(29, 50).distinct().size)
        assertTrue(positions.last() > positions.first())
        SERReader(file).use { reader ->
            assertTrue(reader.open())
            val header = checkNotNull(reader.header)
            assertEquals(64, header.width)
            assertEquals(48, header.height)
            assertEquals(9, header.colorId)
            assertEquals(expected.size, header.frameCount)
            val firstTime = checkNotNull(reader.readTimestamp(0))
            expected.forEachIndexed { i, bytes ->
                assertArrayEquals("frame $i", bytes, reader.readFrame(i))
                assertEquals(i * 200_000L, checkNotNull(reader.readTimestamp(i)) - firstTime)
            }
        }
    }
}
