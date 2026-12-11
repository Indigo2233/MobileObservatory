package com.indigo.mobileobservatory.ui

import android.app.LocaleManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Exercises the production guide entry and app-scoped Chinese resources across rotations. */
@RunWith(AndroidJUnit4::class)
class GuideMainActivityInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private var autoCheck: Boolean? = null
    private var locales: LocaleList? = null

    @get:Rule(order = 0) val environment = object : ExternalResource() {
        override fun before() {
            val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
            autoCheck = if (prefs.contains("update_auto_check")) prefs.getBoolean("update_auto_check", true) else null
            prefs.edit().putBoolean("update_auto_check", false).commit()
            if (Build.VERSION.SDK_INT >= 33) {
                val manager = app.getSystemService(LocaleManager::class.java)
                locales = manager.applicationLocales
                manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
            }
        }
        override fun after() {
            val edit = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit()
            autoCheck?.let { edit.putBoolean("update_auto_check", it) } ?: edit.remove("update_auto_check")
            edit.commit()
            if (Build.VERSION.SDK_INT >= 33) locales?.let { app.getSystemService(LocaleManager::class.java).applicationLocales = it }
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    private fun rotate(request: Int, orientation: Int) {
        compose.runOnUiThread { compose.activity.requestedOrientation = request }
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == orientation }
        compose.waitForIdle()
    }

    @Test fun chineseMainActivityCanOpenGuideAndRotateToLandscape() {
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithTag("workspace-TOOLS").performClick()
        compose.onNodeWithTag("tool-guide").performScrollTo().performClick()
        compose.onNodeWithTag("guide-image").assertIsDisplayed()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, compose.activity.requestedOrientation)
        assertEquals(Configuration.ORIENTATION_PORTRAIT, compose.activity.resources.configuration.orientation)
        val portraitImage = compose.onNodeWithTag("guide-image").getUnclippedBoundsInRoot()
        val portraitPlots = compose.onNodeWithTag("guide-plots").getUnclippedBoundsInRoot()
        assertTrue(portraitPlots.top >= portraitImage.bottom)
        saveGuideScreenshot("chinese-main-portrait")

        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        compose.onNodeWithTag("guide-image").assertExists()
        compose.onNodeWithTag("guide-graph").assertExists()
        compose.onNodeWithTag("guide-scatter").assertExists()
        compose.onNodeWithText("设备连接").assertIsDisplayed()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
                compose.activity.window.attributes.layoutInDisplayCutoutMode)
        }
        val image = compose.onNodeWithTag("guide-image").fetchSemanticsNode().boundsInRoot
        val plots = compose.onNodeWithTag("guide-plots").fetchSemanticsNode().boundsInRoot
        assertTrue(plots.left >= image.right)
        val status = compose.onNodeWithTag("guide-status").fetchSemanticsNode().boundsInRoot
        assertTrue(status.top >= image.top && status.bottom <= image.bottom)
        compose.onNodeWithTag("observatory-nav-rail").assertIsDisplayed()
        saveGuideScreenshot("chinese-main-landscape")
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("校准").performScrollTo().performClick()
        compose.onNodeWithTag("guide-steps-input").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("guide-steps-increase").assertIsDisplayed()
        compose.onNodeWithTag("guide-settings-close").assertIsDisplayed()
        saveGuideScreenshot("settings-chinese-landscape")
        compose.onNodeWithTag("guide-settings-close").performClick()
        compose.onNodeWithTag("guide-image").assertIsDisplayed()
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithTag("guide-image").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("tool-guide").performScrollTo().assertIsDisplayed()
    }
}
