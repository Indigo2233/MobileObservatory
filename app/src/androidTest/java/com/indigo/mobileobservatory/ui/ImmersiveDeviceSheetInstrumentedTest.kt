package com.indigo.mobileobservatory.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.MainActivity
import com.indigo.mobileobservatory.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ImmersiveDeviceSheetInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun rotatingTheOpenDeviceSheetCoversTheActualEdgeToEdgeMediaWindow() {
        fun rotate(landscape: Boolean) {
            compose.runOnUiThread {
                compose.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            compose.waitUntil(10_000) {
                val window = compose.activity.window.decorView
                compose.activity.resources.configuration.orientation == (if (landscape) Configuration.ORIENTATION_LANDSCAPE
                    else Configuration.ORIENTATION_PORTRAIT) && window.width > 0 && window.height > 0 &&
                    if (landscape) window.width > window.height else window.width < window.height
            }
            compose.waitForIdle()
        }
        rotate(landscape = false)
        compose.onNodeWithTag("workspace-MEDIA").performClick().assertIsSelected()
        compose.onNodeWithContentDescription("${compose.activity.getString(R.string.camera)} status").performScrollTo().performClick()
        val close = hasContentDescription(compose.activity.getString(R.string.close))
        compose.onNode(close).assertIsDisplayed()
        rotate(landscape = true)
        val windowWidth = compose.activity.window.decorView.width.toFloat()
        val shell = compose.onNodeWithTag("observatory-shell").fetchSemanticsNode().boundsInRoot
        assertEquals("The test must measure the actual immersive activity", windowWidth, shell.width, 1f)
        val popup = compose.onNode(isRoot() and hasAnyDescendant(close)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Window $windowWidth, shell $shell, device scrim $popup", popup.width >= windowWidth - 1f && popup.height >= shell.height - 1f)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodes(close).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("workspace-MEDIA").assertIsSelected()
        compose.onNodeWithTag("media-post-stack").assertIsDisplayed()
    }
}
