package com.indigo.mobileobservatory.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.camera.nativePreviewCrop
import com.indigo.mobileobservatory.ui.components.NativePreviewViewport
import com.indigo.mobileobservatory.ui.components.nativePreviewSampleStep
import org.junit.Assert.assertEquals
import org.junit.Test

class NativePreviewViewportTest {
    @Test fun viewportUsesScreenPixelsAndAlignsOddImageEdges() {
        val viewport = NativePreviewViewport(IntSize(1080, 720), IntSize(3536, 3537), 0, false, false, Offset.Zero)
        assertEquals(Roi(1228, 1408, 1080, 720), viewport.visibleRegion())
    }

    @Test fun rotatedFlippedPanKeepsRegionAlignedWithSource() {
        val viewport = NativePreviewViewport(IntSize(6, 8), IntSize(16, 10), 90, true, false, Offset(1f, 2f))
        assertEquals(Roi(2, 1, 8, 6), viewport.visibleRegion())
        assertEquals(Offset(5f, 8f), viewport.clampPan(Offset(30f, 30f)))
    }

    @Test fun anyImageCornerCanReachTheViewportCenterAtActualPixels() {
        val screen = IntSize(800, 600)
        val frame = IntSize(3840, 2160)
        for (horizontal in listOf(-1, 1)) {
            for (vertical in listOf(-1, 1)) {
                val drag = Offset(5000f * horizontal, 5000f * vertical)
                val viewport = NativePreviewViewport(screen, frame, 0, false, false, drag)
                assertEquals(Offset(1920f * horizontal, 1080f * vertical), viewport.pan)
                assertEquals(
                    Roi(if (horizontal > 0) 0 else 3440, if (vertical > 0) 0 else 1860, 400, 300),
                    viewport.visibleRegion()
                )
            }
        }
    }

    @Test fun aNarrowFitCanPanItsEdgeToTheViewportCenter() {
        val viewport = NativePreviewViewport(
            IntSize(800, 600), IntSize(3840, 160), 0, false, false, Offset(0f, 500f), scale = 0.25f
        )
        assertEquals(Offset(0f, 20f), viewport.pan)
        assertEquals(Roi(320, 0, 3200, 160), viewport.visibleRegion())
    }

    @Test fun bayerCropIncludesNeighborsAndKeepsTheMosaicPhase() {
        assertEquals(Roi(2, 4, 14, 14), nativePreviewCrop(Roi(5, 7, 9, 9), 40, 30, bayer = true))
        assertEquals(Roi(0, 0, 20, 20), nativePreviewCrop(Roi(5, 7, 9, 9), 40, 30, bayer = true, step = 2))
        assertEquals(Roi(16, 12, 4, 3), nativePreviewCrop(Roi(16, 12, 8, 8), 20, 15, bayer = false))
    }

    @Test fun magnificationRequestsOnlyTheVisibleSourceRegionAtTheRequiredDensity() {
        val screen = IntSize(800, 600)
        val frame = IntSize(9600, 6400)
        val zoomedOut = NativePreviewViewport(screen, frame, 0, false, false, Offset.Zero, 0.25f)
        val quarterScale = checkNotNull(zoomedOut.visibleRegion())
        assertEquals(Roi(3200, 2000, 3200, 2400), quarterScale)
        assertEquals(4, nativePreviewSampleStep(0.25f, quarterScale))
        val zoomedIn = NativePreviewViewport(screen, frame, 0, false, false, Offset(100f, 0f), 2f)
        val doubleScale = checkNotNull(zoomedIn.visibleRegion())
        assertEquals(Roi(4550, 3050, 400, 300), doubleScale)
        assertEquals(1, nativePreviewSampleStep(2f, doubleScale))
    }
}
