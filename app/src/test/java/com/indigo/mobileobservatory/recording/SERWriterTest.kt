package com.indigo.mobileobservatory.recording

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.io.RandomAccessFile
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SERWriterTest {

    @Test fun serAndPserPublishLiveCountWithoutDisplacingPixelsAndWriteWholeTimestampTrailer() {
        for (packed in listOf(false, true)) {
            val file = Files.createTempFile("frame-index", if (packed) ".pser" else ".ser").toFile()
            try {
                val ser = if (packed) null else SERWriter(file).also { it.open(1, 1, PixelFormat.MONO8) }
                val pser = if (packed) PSERWriter(file).also { it.open(1, 1, PixelFormat.MONO8) } else null
                val count = 1033
                val baseMs = 1_730_000_000_321L
                for (i in 0 until count) {
                    val frame = FrameData(byteArrayOf(i.toByte()), 1, 1, PixelFormat.MONO8, i.toLong(), 0)
                    val utc = Instant.ofEpochMilli(baseMs + i)
                    ser?.writeFrame(frame, utc)
                    pser?.writeFrame(frame, utc)
                }
                RandomAccessFile(file, "r").use {
                    it.seek(38)
                    assertEquals(count, Integer.reverseBytes(it.readInt()))
                    assertEquals(178L + count, it.length())
                }
                ser?.close()
                pser?.close()
                val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                bytes.position(178)
                repeat(count) { assertEquals(it.toByte(), bytes.get()) }
                repeat(count) { assertEquals(621355968000000000L + (baseMs + it) * 10_000L, bytes.long) }
                assertEquals(0, bytes.remaining())
            } finally { file.delete() }
        }
    }

    @Test
    fun `updates frame count in the header after each frame`() {
        val file = Files.createTempFile("indigo-ser", ".ser").toFile()
        try {
            val writer = SERWriter(file)
            writer.open(2, 2, PixelFormat.MONO8, "Cam", null)
            writer.writeFrame(FrameData(ByteArray(4) { 1 }, 2, 2, PixelFormat.MONO8, 1L, 0L))
            writer.writeFrame(FrameData(ByteArray(4) { 2 }, 2, 2, PixelFormat.MONO8, 2L, 0L))
            writer.close()

            val bytes = file.readBytes()
            val count = ByteBuffer.wrap(bytes, 38, 4).order(ByteOrder.LITTLE_ENDIAN).int
            assertEquals(2, count)
            assertTrue(bytes.size >= 178 + 8)
        } finally {
            file.delete()
        }
    }
}
