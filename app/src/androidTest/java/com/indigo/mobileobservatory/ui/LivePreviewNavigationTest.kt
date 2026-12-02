package com.indigo.mobileobservatory.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.indigo.mobileobservatory.ui.components.LivePreview
import com.indigo.mobileobservatory.ui.components.CameraPreviewTools
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.NativePreviewTile
import com.indigo.mobileobservatory.camera.Roi
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LivePreviewNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun focusBoxMapsTapsAndDragsThroughRotationFlipAndLetterbox() {
        val bitmap = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val moved = AtomicReference<Offset?>()
        compose.setContent {
            Box(Modifier.size(200.dp)) {
                LivePreview(bitmap, rotationDeg = 90, flipH = true, nativeSourceSize = IntSize(240, 120),
                    focusWindow = Roi(96, 36, 48, 48),
                    onFocusPosition = { x, y -> moved.set(Offset(x, y)) }, modifier = Modifier.testTag("preview"))
            }
        }
        val preview = compose.onNodeWithTag("preview")
        preview.performTouchInput { click(Offset(width * .05f, height * .25f)) }
        assertEquals(null, moved.get())
        preview.performTouchInput { click(Offset(width * .6f, height * .75f)) }
        assertEquals(.75f, requireNotNull(moved.get()).x, .01f)
        assertEquals(.70f, requireNotNull(moved.get()).y, .01f)
        preview.performTouchInput { swipe(center, Offset(width * .90f, height * .2f), 300) }
        assertEquals(.2f, requireNotNull(moved.get()).x, .01f)
        assertEquals(.8f, requireNotNull(moved.get()).y, .01f)
    }

    @Test
    fun appliedFocusMagnifiesSelectedNativePixelsInTheMainPreview() {
        val overview = Bitmap.createBitmap(60, 30, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.BLUE)
        }
        val region = Roi(78, 16, 16, 16)
        val detail = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
            for (y in 0 until 16) for (x in 0 until 8) setPixel(x, y, android.graphics.Color.RED)
        }
        compose.setContent {
            Box(Modifier.size(160.dp)) {
                LivePreview(overview, flipH = true, nativeSourceSize = IntSize(120, 60),
                    focusWindow = region, nativeTile = NativePreviewTile(detail, region),
                    modifier = Modifier.testTag("preview"))
            }
        }
        val pixels = compose.onNodeWithTag("preview").captureToImage().toPixelMap()
        assertEquals(1f, pixels[pixels.width / 4, pixels.height / 2].green, .02f)
        assertEquals(1f, pixels[pixels.width * 3 / 4, pixels.height / 2].red, .02f)
    }

    @Test
    fun backFromZoomReturnsToNormalBeforeLeavingTheWorkspace() {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        var rootBackCount = 0
        compose.setContent {
            MaterialTheme {
                BackHandler { rootBackCount++ }
                LivePreview(bitmap, modifier = Modifier.testTag("preview"))
            }
        }
        val normal = zoomDescription()
        zoomIn()
        assertNotEquals(normal, zoomDescription())
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(normal, zoomDescription())
        assertEquals(0, rootBackCount)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, rootBackCount)
    }

    @Test
    fun zoomSurvivesChildNavigationAndSavedStateRestoration() {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        var showPreview by mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme {
                val screens = rememberSaveableStateHolder()
                if (showPreview) screens.SaveableStateProvider("capture") {
                    LivePreview(bitmap, modifier = Modifier.testTag("preview"))
                }
            }
        }
        zoomIn()
        val zoomed = zoomDescription()
        compose.runOnIdle { showPreview = false }
        compose.waitForIdle()
        compose.runOnIdle { showPreview = true }
        assertEquals(zoomed, zoomDescription())
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(zoomed, zoomDescription())
    }

    @Test
    fun changedImageGeometryResetsTheViewport() {
        var bitmap by mutableStateOf(Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888))
        compose.setContent { MaterialTheme { LivePreview(bitmap, modifier = Modifier.testTag("preview")) } }
        val normal = zoomDescription()
        zoomIn()
        assertNotEquals(normal, zoomDescription())
        compose.runOnIdle { bitmap = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888) }
        assertEquals(normal, zoomDescription())
    }

    @Test fun actualPixelsButtonIsNextToFitAndRequestsOneSourcePixelPerScreenPixel() {
        val overview = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val pattern = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, android.graphics.Color.RED)
            setPixel(1, 0, android.graphics.Color.GREEN)
            setPixel(2, 0, android.graphics.Color.BLUE)
        }
        val referenceImage = pattern.asImageBitmap()
        val region = AtomicReference<Roi?>()
        val sampling = AtomicReference<Int>()
        var tile by mutableStateOf<NativePreviewTile?>(null)
        var actual by mutableStateOf(0)
        var fit by mutableStateOf(0)
        compose.setContent {
            MaterialTheme {
                Column {
                    Box(Modifier.size(100.dp)) {
                        LivePreview(overview, resetTrigger = fit, nativeTrigger = actual,
                            nativeSourceSize = IntSize(2048, 2048), nativeTile = tile,
                            onNativeRegionChanged = { _, _, visible, step ->
                                sampling.set(step)
                                region.set(visible)
                            }, modifier = Modifier.testTag("preview"))
                    }
                    // PixelCopy includes the device's output color transform. Capture the same
                    // three pixels with no preview transform to compare like-for-like colors.
                    Canvas(Modifier.size(100.dp, 8.dp).testTag("pixel-reference")) {
                        drawImage(referenceImage, dstOffset = IntOffset(5, 2),
                            dstSize = IntSize(3, 1), filterQuality = FilterQuality.None)
                    }
                    CameraPreviewTools(connected = true, showPanel = false, showOverlayPanel = false,
                        focusAssistEnabled = false, showCenterMarker = false, lp750Enabled = false,
                        lp750Available = false, selectedTarget = null, currentFrameSolveBusy = false,
                        onFitToView = { fit++ }, onTogglePanel = {}, onToggleOverlay = {},
                        onToggleFocusAssist = {}, onToggleCenterMarker = {}, onToggleLp750 = {},
                        onSolveCurrentFrame = {}, onChooseTarget = {}, onActualPixels = { actual++ },
                        actualPixelsAvailable = true)
                }
            }
        }
        val preview = compose.onNodeWithTag("preview")
        val bounds = preview.fetchSemanticsNode().size
        val actualDescription = compose.activity.getString(R.string.preview_actual_pixels)
        val actualButton = compose.onNodeWithContentDescription(actualDescription)
        val fitButton = compose.onNodeWithContentDescription(compose.activity.getString(R.string.fit_to_view))
        org.junit.Assert.assertTrue(actualButton.getUnclippedBoundsInRoot().left > fitButton.getUnclippedBoundsInRoot().left)
        zoomIn(yFraction = .75f)
        compose.waitUntil(5_000) { region.get()?.width?.let { it in (bounds.width + 1)..2047 } == true }
        assertNotEquals(actualDescription, zoomDescription())
        org.junit.Assert.assertTrue(sampling.get() in 2..8)
        actualButton.performClick()
        compose.waitUntil(5_000) { region.get()?.width == bounds.width }
        assertEquals(bounds.height, region.get()?.height)
        assertEquals(1, sampling.get())
        assertEquals(actualDescription, zoomDescription())
        val x = bounds.width / 2
        val y = bounds.height * 3 / 4
        compose.runOnIdle {
            val visible = checkNotNull(region.get())
            tile = NativePreviewTile(pattern, Roi(visible.x + x, visible.y + y, 3, 1))
        }
        val pixels = preview.captureToImage().toPixelMap()
        val reference = compose.onNodeWithTag("pixel-reference").captureToImage().toPixelMap()
        listOf(Color.Red, Color.Green, Color.Blue).forEachIndexed { index, source ->
            val expected = reference[5 + index, 2]
            val actualColor = pixels[x + index, y]
            val message = "pixel $index source=$source reference=$expected native=$actualColor"
            // The independent control must resolve three distinct adjacent primaries.
            org.junit.Assert.assertTrue(message, (expected.red > .5f) == (source == Color.Red) &&
                (expected.green > .5f) == (source == Color.Green) && (expected.blue > .5f) == (source == Color.Blue))
            val tolerance = 4f / 255f
            assertEquals(message, expected.red, actualColor.red, tolerance)
            assertEquals(message, expected.green, actualColor.green, tolerance)
            assertEquals(message, expected.blue, actualColor.blue, tolerance)
        }
        fitButton.performClick()
        compose.waitUntil(5_000) { region.get() == null }
        assertNotEquals(actualDescription, zoomDescription())
    }

    private fun zoomDescription(): String = compose.onNodeWithTag("preview").fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription]

    private fun zoomIn(yFraction: Float = .5f) {
        compose.onNodeWithTag("preview").performTouchInput {
            val y = height * yFraction
            down(0, Offset(width * .4f, y))
            down(1, Offset(width * .6f, y))
            repeat(5) { step ->
                advanceEventTime(20)
                moveTo(0, Offset(width * (.4f - (step + 1) * .04f), y))
                moveTo(1, Offset(width * (.6f + (step + 1) * .04f), y))
            }
            up(0)
            up(1)
        }
    }
}
