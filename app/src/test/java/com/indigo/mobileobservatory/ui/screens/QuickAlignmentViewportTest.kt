package com.indigo.mobileobservatory.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.*
import org.junit.Test

class QuickAlignmentViewportTest {
    @Test fun offAxisPixelRoundTripsThroughEachOrientationMirrorAndZoom() {
        val pixel = Offset(203.25f, 416.75f)
        for (degrees in listOf(0, 90, 180, 270)) {
            for (mirror in listOf(false, true)) {
                val view = QuickAlignmentViewport(800, 600, degrees, mirror, Size(500f, 700f),
                    2.4f, Offset(75f, -131f))
                val stored = requireNotNull(view.sensorPoint(view.screenPoint(pixel)))
                assertEquals(pixel.x, stored.x, .001f)
                assertEquals(pixel.y, stored.y, .001f)
            }
        }
    }

    @Test fun rotationAndLetterboxUseTheDisplayedImageNotTheContainer() {
        val direct = QuickAlignmentViewport(400, 200, 90, false, Size(200f, 600f), 1f, Offset.Zero)
        assertNull(direct.sensorPoint(Offset(50f, 50f)))
        assertEquals(Offset(199.5f, 100.5f), direct.screenPoint(Offset.Zero))
        val mirror = QuickAlignmentViewport(400, 200, 90, true, Size(200f, 600f), 1f, Offset.Zero)
        assertEquals(Offset(199.5f, 499.5f), mirror.screenPoint(Offset.Zero))
    }
}
