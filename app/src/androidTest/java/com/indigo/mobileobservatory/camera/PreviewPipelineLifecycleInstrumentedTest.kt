package com.indigo.mobileobservatory.camera

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewPipelineLifecycleInstrumentedTest {
    @Test fun appliedFocusReadsTheUnbinnedSensorRegionAndPublishesItsNativeDetail() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val pipeline = PreviewPipeline(scope, FrameProcessor().apply { autoStretchEnabled = false }, 30, nativePixels = true)
        val raw = ByteArray(128 * 96) { index ->
            val dx = index % 128 - 91
            val dy = index / 128 - 66
            (8 + 200 * kotlin.math.exp(-(dx * dx + dy * dy) / 15.0)).toInt().toByte()
        }
        val source = FrameData(raw, 128, 96, PixelFormat.MONO8, 3, 4)
        val overview = source.copy(data = ByteArray(64 * 48), width = 64, height = 48)
        val region = Roi(71, 46, 40, 40)
        try {
            pipeline.start()
            assertFalse(pipeline.needsNativeSource)
            pipeline.focusAssist.apply(128, 96, region, FocusTarget.STAR)
            assertTrue(pipeline.needsNativeSource)
            pipeline.submit(overview, sourceWidth = 128, sourceHeight = 96, nativeSource = source)
            val rendered = withTimeout(5_000) { pipeline.frame.first { it?.nativeTile != null } }!!
            assertEquals(64, rendered.bitmap.width)
            val detail = checkNotNull(rendered.nativeTile)
            assertEquals(region, detail.region)
            assertTrue(android.graphics.Color.red(detail.bitmap.getPixel(20, 20)) > 150)
            val reading = pipeline.focusAssist.state.value.samples.single()
            assertNull(reading.issue)
            assertTrue(checkNotNull(reading.detail) > 0f)
            assertTrue(checkNotNull(reading.brightnessPercent) > 50f)
            pipeline.stop()
            assertFalse(pipeline.needsNativeSource)
            assertEquals(FocusTrace(), pipeline.focusAssist.state.value)
        } finally {
            pipeline.close()
            scope.cancel()
            job.children.toList().joinAll()
        }
    }

    @Test fun movingViewportRendersTheRetainedFullFrameWithoutRestartingTheStream() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val source = FrameData(ByteArray(128 * 128) { (it % 128).toByte() }, 128, 128, PixelFormat.MONO8, 13, 17)
        val processed = FrameData(ByteArray(64 * 64), 64, 64, PixelFormat.MONO8, source.frameId, source.timestamp)
        val overview = FrameProcessor().apply { autoStretchEnabled = false }
        val pipeline = PreviewPipeline(scope, overview, targetFps = 60, nativePixels = true)
        val received = CountDownLatch(1)
        try {
            pipeline.start(paused = { false }, recycleBuffer = { received.countDown() },
                readRetainedRegion = { request, renderer, id, timestamp ->
                    if (id == source.frameId && timestamp == source.timestamp) renderer.copyRegion(source, null, request)
                    else null
                })
            pipeline.submit(processed, sourceWidth = source.width, sourceHeight = source.height)
            assertTrue(received.await(5, TimeUnit.SECONDS))
            val before = checkNotNull(pipeline.frame.value)

            val region = Roi(40, 30, 48, 20)
            pipeline.nativeRequest = NativePreviewRequest(128, 128, region, sampleStep = 2)
            val zoomed = checkNotNull(withTimeout(5_000) { pipeline.frame.first { it?.nativeTile != null } })
            assertEquals(128, zoomed.sourceWidth)
            assertEquals(128, zoomed.sourceHeight)
            assertEquals(64, zoomed.bitmap.width)
            assertEquals(before.sequence + 1, zoomed.sequence)
            val tile = checkNotNull(zoomed.nativeTile)
            assertEquals(region, tile.region)
            assertEquals(24, tile.bitmap.width)
            assertEquals(2, tile.sampleStep)
            assertEquals(42, android.graphics.Color.red(tile.bitmap.getPixel(1, 0)))
        } finally {
            pipeline.close()
            scope.cancel()
            job.children.toList().joinAll()
        }
    }

    private fun frame(id: Long) = FrameData(ByteArray(4), 2, 2, PixelFormat.MONO8, id, id)

    @Test fun nativeTileUsesCameraPixelsBeforeSoftwareBinningAndReleasesBothBuffers() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val sourceData = ByteArray(128 * 128) { index -> if ((index % 128) % 2 == 0) 16 else 220.toByte() }
        val source = FrameData(sourceData, 128, 128, PixelFormat.MONO8, 1, 1)
        val binned = FrameData(ByteArray(64 * 64) { 118 }, 64, 64, PixelFormat.MONO8, 1, 1)
        val recycled = CopyOnWriteArrayList<ByteArray>()
        val released = CountDownLatch(2)
        val overview = FrameProcessor().apply { autoStretchEnabled = false }
        val pipeline = PreviewPipeline(scope, overview, targetFps = 60, nativePixels = true)
        try {
            val region = Roi(51, 30, 40, 20)
            pipeline.nativeRequest = NativePreviewRequest(128, 128, region)
            pipeline.start(recycleBuffer = { recycled += it; released.countDown() })
            pipeline.submit(binned, sourceWidth = 128, sourceHeight = 128, nativeSource = source)
            assertTrue(released.await(5, TimeUnit.SECONDS))
            val result = checkNotNull(pipeline.frame.value)
            val tile = checkNotNull(result.nativeTile)
            assertEquals(64, result.bitmap.width)
            assertEquals(128, result.sourceWidth)
            assertEquals(region, tile.region)
            assertEquals(40, tile.bitmap.width)
            assertEquals(220, android.graphics.Color.red(tile.bitmap.getPixel(0, 0)))
            assertEquals(16, android.graphics.Color.red(tile.bitmap.getPixel(1, 0)))
            assertEquals(1, recycled.count { it === source.data })
            assertEquals(1, recycled.count { it === binned.data })
        } finally {
            pipeline.close()
            scope.cancel()
            job.children.toList().joinAll()
        }
    }

    @Test fun rapidRestartsWaitForBlockedConversionAndPublishOnlyCurrentGeneration() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val oldEntered = CountDownLatch(1)
        val oldMayReturn = CountDownLatch(1)
        val latestEntered = CountDownLatch(1)
        val latestPublished = CountDownLatch(1)
        val released = CountDownLatch(3)
        val active = AtomicInteger()
        val maximumActive = AtomicInteger()
        val calls = CopyOnWriteArrayList<Long>()
        val published = CopyOnWriteArrayList<Long>()
        val oldReturned = CopyOnWriteArrayList<ByteArray>()
        val middleReturned = CopyOnWriteArrayList<ByteArray>()
        val latestReturned = CopyOnWriteArrayList<ByteArray>()
        val oldBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val latestBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val old = frame(1)
        val middle = frame(2)
        val latest = frame(3)
        val pipeline = PreviewPipeline(scope, renderFrame = { source ->
            val count = active.incrementAndGet()
            maximumActive.updateAndGet { maxOf(it, count) }
            calls += source.frameId
            try {
                if (source === old) {
                    oldEntered.countDown()
                    check(oldMayReturn.await(5, TimeUnit.SECONDS))
                    oldBitmap
                } else {
                    latestEntered.countDown()
                    latestBitmap
                }
            } finally { active.decrementAndGet() }
        }, targetFps = 60)
        try {
            pipeline.start(onProcessed = { published += it.frameId }, recycleBuffer = {
                oldReturned += it; released.countDown()
            })
            pipeline.submit(old)
            assertTrue(oldEntered.await(5, TimeUnit.SECONDS))

            // The intermediate worker may be cancelled before it starts, or while it
            // joins the first worker. Neither case may let the third reuse its buffers.
            pipeline.start(onProcessed = { published += it.frameId }, recycleBuffer = {
                middleReturned += it; released.countDown()
            })
            pipeline.submit(middle)
            pipeline.start(onProcessed = {
                published += it.frameId; latestPublished.countDown()
            }, recycleBuffer = { latestReturned += it; released.countDown() })
            pipeline.submit(latest)
            assertFalse("A restarted worker entered a still-running converter", latestEntered.await(200, TimeUnit.MILLISECONDS))
            assertNull(pipeline.frame.value)
            oldMayReturn.countDown()
            assertTrue(latestPublished.await(5, TimeUnit.SECONDS))
            assertTrue(released.await(5, TimeUnit.SECONDS))
            assertEquals(1, maximumActive.get())
            assertEquals(listOf(1L, 3L), calls)
            assertEquals(listOf(3L), published)
            assertSame(latestBitmap, pipeline.frame.value?.bitmap)
            assertEquals(1L, pipeline.frame.value?.sequence)
            assertEquals(listOf(old.data), oldReturned)
            assertEquals(listOf(middle.data), middleReturned)
            assertEquals(listOf(latest.data), latestReturned)
        } finally {
            oldMayReturn.countDown()
            pipeline.close()
            scope.cancel()
            job.children.toList().joinAll()
            oldBitmap.recycle()
            latestBitmap.recycle()
        }
    }

    @Test fun stopClearsPublishedFrameAndCancelledConversionCannotResurrectIt() = runBlocking {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val entered = CountDownLatch(1)
        val mayReturn = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val callbacks = AtomicInteger()
        val releases = AtomicInteger()
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val pipeline = PreviewPipeline(scope, renderFrame = {
            entered.countDown()
            check(mayReturn.await(5, TimeUnit.SECONDS))
            bitmap
        }, targetFps = 60)
        try {
            pipeline.start(onProcessed = { callbacks.incrementAndGet() }, recycleBuffer = {
                releases.incrementAndGet(); returned.countDown()
            })
            pipeline.submit(frame(1))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            pipeline.stop(clearFrame = true)
            assertNull(pipeline.frame.value)
            mayReturn.countDown()
            assertTrue(returned.await(5, TimeUnit.SECONDS))
            job.children.toList().joinAll()
            assertNull(pipeline.frame.value)
            assertEquals(0, callbacks.get())
            assertEquals(1, releases.get())
        } finally {
            mayReturn.countDown()
            pipeline.close()
            scope.cancel()
            job.children.toList().joinAll()
            bitmap.recycle()
        }
    }
}
