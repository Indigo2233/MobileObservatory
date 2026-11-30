package com.indigo.mobileobservatory.camera.qhyccd

import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.ReusableByteArrayPool
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class QhyFrameBufferTest {
    @Test fun copiesOnlyReturnedPixelsAndReusesOnlyReleasedFrames() {
        val sdk = ByteBuffer.allocateDirect(100)
        val pool = ReusableByteArrayPool(1)
        sdk.put(byteArrayOf(1, 2, 3, 4))
        val first = copyQhyFrame(sdk, 2, 2, PixelFormat.MONO8, pool)
        sdk.put(0, 9)
        val second = copyQhyFrame(sdk, 2, 2, PixelFormat.MONO8, pool)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), first)
        assertArrayEquals(byteArrayOf(9, 2, 3, 4), second)
        pool.release(first)
        assertSame(first, copyQhyFrame(sdk, 2, 2, PixelFormat.MONO8, pool))
        pool.release(second)
        assertEquals(8, copyQhyFrame(sdk, 2, 2, PixelFormat.MONO16, pool).size)
    }

    @Test fun rejectsIncompleteFramesAndSizesBeyondJavaArrayLimits() {
        val sdk = ByteBuffer.allocateDirect(23)
        val pool = ReusableByteArrayPool(1)
        assertThrows(IllegalArgumentException::class.java) { copyQhyFrame(sdk, 2, 2, PixelFormat.RGB48, pool) }
        assertThrows(IllegalArgumentException::class.java) { copyQhyFrame(sdk, 20000, 20000, PixelFormat.RGB48, pool) }
        assertThrows(IllegalArgumentException::class.java) { copyQhyFrame(sdk, 0, 100, PixelFormat.MONO8, pool) }
    }
}
