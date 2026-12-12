package com.indigo.mobileobservatory.ui

import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.screens.PushToNightBrightness
import com.indigo.mobileobservatory.ui.screens.PushToTrialActions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PushToFirstUseInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun firstRealFrameUnlocksAlignmentDuringSolveAndFailedCaptureOffersRetryFirst() {
        val attempted = mutableStateOf(false)
        val photo = mutableStateOf(false)
        val solving = mutableStateOf(false)
        val blankSky = mutableStateOf(false)
        var retries = 0
        var aligns = 0
        compose.setContent {
            MaterialTheme {
                PushToTrialActions(photo.value, attempted.value, solving.value,
                    onAlign = { aligns++ }, onTest = { retries++ }, blankSky = blankSky.value)
            }
        }
        val test = compose.onNodeWithTag("sse-test-sky")
        val align = compose.onNodeWithTag("sse-align")
        fun assertFirst(first: SemanticsNodeInteraction, second: SemanticsNodeInteraction) {
            assertTrue(first.fetchSemanticsNode().boundsInRoot.top < second.fetchSemanticsNode().boundsInRoot.top)
        }
        assertFirst(test, align)
        test.assertTextEquals(compose.activity.getString(R.string.sse_test_sky)).performClick()
        compose.runOnIdle { attempted.value = true }
        assertFirst(test, align)
        test.assertTextEquals(compose.activity.getString(R.string.sse_test_again)).performClick()
        compose.runOnIdle { photo.value = true; solving.value = true }
        test.assertDoesNotExist()
        align.assertIsEnabled().performClick()
        compose.runOnIdle { solving.value = false }
        assertFirst(align, test)
        compose.runOnIdle { assertEquals(2, retries); assertEquals(1, aligns); blankSky.value = true }
        assertFirst(test, align)
        test.assertTextEquals(compose.activity.getString(R.string.sse_test_again)).performClick()
        align.assertTextEquals(compose.activity.getString(R.string.sse_daylight_align)).performClick()
        compose.runOnIdle { assertEquals(3, retries); assertEquals(2, aligns) }
    }

    @Test fun daylightKeepsOriginalBrightnessAndRedLightOnlyDimsWhileVisible() {
        val window = compose.activity.window
        val active = mutableStateOf(false)
        val mounted = mutableStateOf(true)
        val original = window.attributes.screenBrightness
        val originallyKeptOn = window.attributes.flags and LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        try {
            compose.runOnUiThread {
                window.addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
                window.attributes = window.attributes.apply { screenBrightness = .82f }
            }
            compose.setContent { if (mounted.value) PushToNightBrightness(window, active.value) }
            compose.runOnIdle { assertEquals(.82f, window.attributes.screenBrightness, 0f); active.value = true }
            compose.runOnIdle { assertEquals(.16f, window.attributes.screenBrightness, 0f); active.value = false }
            compose.runOnIdle {
                assertEquals(.82f, window.attributes.screenBrightness, 0f)
                window.attributes = window.attributes.apply { screenBrightness = .06f }
                active.value = true
            }
            compose.runOnIdle { assertEquals(.06f, window.attributes.screenBrightness, 0f); active.value = false }
            compose.runOnIdle {
                window.attributes = window.attributes.apply { screenBrightness = LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
                active.value = true
            }
            compose.runOnIdle { assertEquals(.16f, window.attributes.screenBrightness, 0f); mounted.value = false }
            compose.runOnIdle {
                assertEquals(LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness, 0f)
                assertTrue(window.attributes.flags and LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
            }
        } finally {
            compose.runOnUiThread {
                if (!originallyKeptOn) window.clearFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
                window.attributes = window.attributes.apply { screenBrightness = original }
            }
        }
    }
}
