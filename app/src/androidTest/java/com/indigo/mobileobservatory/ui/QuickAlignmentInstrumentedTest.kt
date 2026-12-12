package com.indigo.mobileobservatory.ui

import android.graphics.Bitmap
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ViewSize
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.*
import com.indigo.mobileobservatory.pointing.LensCalibrationCoordinateDomain
import com.indigo.mobileobservatory.pointing.QuickPushAlignment
import com.indigo.mobileobservatory.ui.screens.QuickAlignmentImage
import com.indigo.mobileobservatory.ui.screens.QuickAlignmentSteps
import com.indigo.mobileobservatory.ui.screens.QuickAlignmentViewport
import com.indigo.mobileobservatory.ui.screens.IrisPageContext
import com.indigo.mobileobservatory.ui.screens.LocalIrisPageContext
import com.indigo.mobileobservatory.ui.screens.phonePreviewRotation
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class QuickAlignmentInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aLogicalCameraMustIdentifyItsActivePhysicalLens() {
        val single = exampleImage().capture
        assertNotNull(QuickPushAlignment.fromCapture(single, 40.0, 32.0, false))
        val logical = single.copy(capability = single.capability.copy(isLogicalMultiCamera = true))
        assertNull(QuickPushAlignment.fromCapture(logical, 40.0, 32.0, false))
        val identified = logical.copy(metadata = logical.metadata.copy(physicalCameraId = "wide"))
        assertNotNull(QuickPushAlignment.fromCapture(identified, 40.0, 32.0, false))
    }

    @Test fun unidentifiedLensOffersSwitchAsSoonAsTheFirstFrameArrives() {
        val image = exampleImage()
        val ambiguous = image.copy(capture = image.capture.copy(
            capability = image.capture.capability.copy(isLogicalMultiCamera = true)))
        var requested = false
        val frames = flow { emit(ambiguous); awaitCancellation() }
        compose.setContent {
            MaterialTheme { QuickAlignmentSteps(frames, false, {}, {}, { fail("unexpected save") },
                onSwitchLens = { requested = true }) }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("quick-switch-lens").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("quick-next").assertDoesNotExist()
        compose.onNodeWithTag("quick-switch-lens").performClick()
        compose.runOnIdle { assertTrue(requested) }
    }

    @Test fun pickingFreezesActualImageAndRetakeRequiresANewSelection() {
        val active = AtomicInteger()
        val image = exampleImage()
        val frames = flow {
            active.incrementAndGet()
            try { emit(image); awaitCancellation() } finally { active.decrementAndGet() }
        }
        val aligned = AtomicReference<QuickPushAlignment>()
        val iris = IrisPageContext()
        var cancelled = false
        compose.setContent {
            CompositionLocalProvider(LocalIrisPageContext provides iris) {
                MaterialTheme { QuickAlignmentSteps(frames, false, { cancelled = true }, {}, aligned::set) }
            }
        }
        compose.runOnIdle { assertTrue(iris.snapshot(), iris.snapshot().contains("step=1/2")) }
        compose.onNodeWithTag("quick-next").assertIsEnabled().performClick()
        compose.onNodeWithTag("quick-next").assertIsNotEnabled()
        compose.runOnIdle {
            val state = iris.snapshot()
            assertTrue(state, state.contains("step=2/2") && state.contains("advanceEnabled=false"))
        }
        val canvas = compose.onNodeWithTag("quick-actual-image")
        canvas.performTouchInput { click(center) }
        compose.waitUntil { active.get() == 0 }
        compose.onNodeWithTag("quick-next").assertIsEnabled()
        compose.runOnIdle { assertTrue(iris.snapshot(), iris.snapshot().contains("pointSelected=true; advanceEnabled=true")) }
        compose.onNodeWithTag("quick-freeze").performClick()
        compose.waitUntil { active.get() == 1 }
        compose.onNodeWithTag("quick-next").assertIsNotEnabled()
        compose.onNodeWithTag("quick-freeze").performClick()
        compose.waitUntil { active.get() == 0 }
        var expected = Offset.Unspecified
        val canvasSize = canvas.fetchSemanticsNode().size
        @Suppress("DEPRECATION")
        val rotation = phonePreviewRotation(image.capture.metadata.sensorOrientation,
            compose.activity.windowManager.defaultDisplay.rotation)
        canvas.performTouchInput {
            val viewport = QuickAlignmentViewport(80, 64, rotation, false,
                ViewSize(canvasSize.width.toFloat(), canvasSize.height.toFloat()), 1f, Offset.Zero)
            val end = center + Offset(5f, 5f)
            expected = requireNotNull(viewport.sensorPoint(end))
            swipe(center, end, 240)
        }
        compose.onNodeWithTag("quick-next").performClick()
        compose.runOnIdle {
            assertEquals("rear-test", aligned.get().cameraId)
            assertFalse(aligned.get().mirrored)
            val saved = org.json.JSONObject(aligned.get().encode())
            assertEquals(expected.x.toDouble(), saved.getDouble("x"), .1)
            assertEquals(expected.y.toDouble(), saved.getDouble("y"), .1)
        }
        val backDescription = compose.activity.getString(R.string.back)
        compose.onNodeWithContentDescription(backDescription).performClick()
        compose.runOnIdle { assertFalse(cancelled) }
        compose.onNodeWithContentDescription(backDescription).performClick()
        compose.runOnIdle { assertTrue(cancelled) }
    }

    private fun exampleImage(): QuickAlignmentImage {
        val width = 80
        val height = 64
        val camera = PhoneCameraCapability("rear-test", 1, PhoneLensRole.MAIN, 24f, false, false,
            null, null, 4f, 6f, 4.8f, null, null, emptyList(), emptyList(), 1f, intArrayOf(),
            intArrayOf(), false)
        val metadata = PhoneCaptureMetadata("rear-test", null, 4.0, 6.0, 4.8,
            0, 0, width, height, 0, 0, width, height, 0, 0, width, height,
            90, null, LensCalibrationCoordinateDomain.UNKNOWN, null, null, null)
        val frame = FrameData(ByteArray(width * height), width, height, PixelFormat.MONO8, 1, 1)
        val capture = PhoneSkyCaptureResult(frame, camera, false, 3_000_000, 400, Size(width, height),
            55.0, 45.0, 0, 0, metadata)
        return QuickAlignmentImage(capture, Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
    }
}
