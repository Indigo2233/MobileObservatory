package com.indigo.mobileobservatory.recording

import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant

/** SER and PSER share the same live header count and little-endian timestamp trailer. */
internal class SerFrameIndex {
    private val chunks = ArrayList<ByteBuffer>()
    private val countBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)

    fun clear() = chunks.clear()

    fun add(readoutUtc: Instant?) {
        val chunk = chunks.lastOrNull()?.takeIf { it.hasRemaining() }
            ?: ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN).also { chunks.add(it) }
        chunk.putLong(fileTime(readoutUtc))
    }

    fun writeCount(file: RandomAccessFile, count: Int) {
        countBuffer.clear()
        countBuffer.putInt(count)
        countBuffer.flip()
        while (countBuffer.hasRemaining()) {
            // A positional write leaves the next frame's payload offset untouched.
            val written = file.channel.write(countBuffer, 38L + countBuffer.position())
            if (written <= 0) throw IOException("Could not update SER frame count")
        }
    }

    fun writeTrailer(file: RandomAccessFile, offset: Long) {
        file.seek(offset)
        for (chunk in chunks) file.write(chunk.array(), 0, chunk.position())
        clear()
    }

    companion object {
        fun fileTime(instant: Instant?): Long =
            (instant?.toEpochMilli() ?: System.currentTimeMillis()) * 10_000L + 621355968000000000L
    }
}
