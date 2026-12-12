package com.indigo.mobileobservatory.ui

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.MainActivity
import com.indigo.mobileobservatory.assistant.IrisConfig
import com.indigo.mobileobservatory.assistant.IrisConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/** Exercises the docked system keyboard in the same immersive window as the released app. */
class IrisKeyboardInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun portraitComposerMeetsKeyboardAndReturnsAboveNavigation() = checkKeyboard(landscape = false)

    @Test fun landscapeComposerMeetsKeyboardBesideNavigationRail() = checkKeyboard(landscape = true)

    private fun checkKeyboard(landscape: Boolean) {
        assumeTrue(BuildConfig.EMULATOR_TEST)
        val store = IrisConfigStore.get(compose.activity)
        assertNull("Requires an emulator without personal API credentials", store.load())
        val window = compose.activity.window.decorView
        val ime = WindowInsetsCompat.Type.ime()
        fun imeHeight() = ViewCompat.getRootWindowInsets(window)?.getInsets(ime)?.bottom ?: 0
        fun bottom(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow.bottom
        compose.runOnUiThread {
            compose.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(10_000) { window.width > 0 && (window.width > window.height) == landscape }
        if (landscape) compose.onNodeWithTag("observatory-nav-rail").assertIsDisplayed()
        else compose.onNodeWithTag("observatory-nav-rail").assertDoesNotExist()
        try {
            store.enable(IrisConfig(endpoint = "https://example.invalid/v1", model = "test", key = "test"), rememberKey = false)
            compose.onNodeWithTag("workspace-MEDIA").performClick()
            compose.onNodeWithTag("iris-launcher").performClick()
            val input = compose.onNodeWithTag("iris-input")
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("iris-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            val workspaceBottom = bottom("observatory-workspace-content")
            assertEquals(workspaceBottom, bottom("iris-panel"), 1f)

            input.performClick()
            compose.waitUntil(10_000) { imeHeight() > 0 }
            input.performTextReplacement("pinyin")
            val composerPadding = 4f * compose.activity.resources.displayMetrics.density
            try {
                compose.waitUntil(5_000) { abs(window.height - imeHeight() - bottom("iris-panel")) <= 1f }
            } finally {
                assertEquals("Panel bottom must meet the docked IME", (window.height - imeHeight()).toFloat(), bottom("iris-panel"), 1f)
            }
            assertEquals("Only the composer's own padding may separate input and IME",
                composerPadding, bottom("iris-panel") - bottom("iris-input"), 1f)
            input.assertIsDisplayed().assertTextContains("pinyin")
            compose.onNodeWithTag("iris-send").assertIsDisplayed().assertIsEnabled()

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) { imeHeight() == 0 && abs(workspaceBottom - bottom("iris-panel")) <= 1f }
            input.assertTextContains("pinyin")
        } finally {
            store.disable()
        }
    }
}
