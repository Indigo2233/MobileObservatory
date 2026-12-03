package com.indigo.mobileobservatory.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.core.graphics.ColorUtils
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.PhoneCameraCapability
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.pointing.QuickPushAlignmentStore
import com.indigo.mobileobservatory.ui.screens.PushToScreen
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in because this test opens actual Camera2. Use a test AVD with a configured rear
 * virtual scene, CAMERA granted, and location denied. A virtual scene contains no real stars. */
class QuickAlignmentCamera2InstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val contrastFailures = mutableListOf<String>()

    @Test fun noSiteSkyTestToFrozenEyepieceCenterReturnsToTarget() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("p0Camera2") == "true")
        val theme = args.getString("p0Theme", "dark")
        val compact = args.getString("p0Compact") == "true"
        val visual = args.getString("p0Visual") == "true"
        val shellWalk = !visual && args.getString("p0M45Sky") == "true"
        val prefix = if (visual) "$theme-${if (compact) "compact" else "normal"}-" else ""
        require(theme in setOf("dark", "red", "light"))
        val base = compose.activity
        val stores = mutableSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val isolated = "camera_walk_" + name
                synchronized(stores) { stores.add(isolated) }
                return super.getSharedPreferences(isolated, mode)
            }
        }
        // Only the namespaced preferences owned by this test are reset.
        for (name in listOf("mobile_observatory", "quick_push_alignment")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.CAMERA))
        assertFalse("Run with location denied", PhoneSiteProvider.canResolveSite(context))
        val cameras = PhoneCameraCapability.enumerateBackCameras(context)
        assertTrue("A rear Camera2 device must be configured", cameras.isNotEmpty())
        val alignments = QuickPushAlignmentStore(context)
        assertTrue(cameras.none { alignments.load(it.cameraId) != null })
        val updates = base.application.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        val originalUpdates = updates.all["update_auto_check"] as? Boolean
        try {
            if (shellWalk) updates.edit().putBoolean("update_auto_check", false).commit()
            val vm = if (shellWalk) compose.runOnUiThread { ViewModelProvider(base)[CameraViewModel::class.java] } else null
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalContext provides context, LocalDensity provides
                    if (compact) Density(density.density, 1.5f) else density) {
                    val viewport = if (compact) Modifier.sizeIn(maxWidth = 320.dp, maxHeight = 560.dp) else Modifier
                    Box(Modifier.fillMaxSize()) {
                        Box(viewport.fillMaxSize().testTag("p0-visual-viewport")) {
                            val screen: @Composable () -> Unit = {
                                if (vm != null) CameraScreen(vm)
                                else PushToScreen(onBack = {}, initialTargetName = "M45", targetRaHours = 3.79, targetDecDeg = 24.1)
                            }
                            // Light is a stress fixture. The application ships dark and red modes.
                            if (theme == "light") MaterialTheme(colorScheme = lightColorScheme(), content = screen)
                            else MobileObservatoryTheme(redNightMode = theme == "red", content = screen)
                        }
                    }
                }
            }
            if (shellWalk) {
                compose.onNodeWithTag("workspace-STAR_MAP").performClick()
                if (BuildConfig.STELLARIUM_ENABLED) compose.onNodeWithText(context.getString(R.string.target_library_title)).performClick()
                val search = hasSetTextAction()
                compose.waitUntil(10_000) { compose.onAllNodes(search).fetchSemanticsNodes().size == 1 }
                compose.onNode(search).performTextReplacement("M45")
                compose.runOnUiThread {
                    base.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(base.window.decorView.windowToken, 0)
                }
                val select = hasText(context.getString(R.string.target_library_guide)) and hasAnyAncestor(hasText("M 45 ·", substring = true))
                compose.waitUntil(20_000) { compose.onAllNodes(select).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(select).performScrollTo().performClick()
            }
            val initialTitle = if (shellWalk) "M 45 ·" else "M45"
            compose.onNodeWithTag("push-task-target").assertTextContains(initialTitle, substring = true)
            if (compact) {
                val viewport = compose.onNodeWithTag("p0-visual-viewport").fetchSemanticsNode().size
                val px = context.resources.displayMetrics.density
                assertTrue("Compact viewport was $viewport", viewport.width <= 320 * px + 1 && viewport.height <= 560 * px + 1)
            }
            if (visual) checkCatalogField(compact)
            saveScreen(prefix + "uncalibrated")
            if (visual) checkTextContrast(compose.onNodeWithTag("push-task-status"), "first-use instructions", compact)
            compose.onNodeWithTag("sse-test-sky").checkVisible(compact)
            compose.onNodeWithTag("sse-align").checkVisible(compact)
            if (!visual) {
                compose.onNodeWithTag("sse-test-sky").performClick()
                val preview = hasContentDescription(context.getString(R.string.push_to_preview_image))
                compose.waitUntil(60_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(preview).assertIsDisplayed()
                compose.waitUntil(60_000) {
                    compose.onAllNodes(hasTestTag("sse-align") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                saveScreen("trial-photo")
            }
            compose.onNodeWithTag("sse-align").performClick()
            compose.waitUntil(40_000) {
                compose.onAllNodes(hasTestTag("quick-next") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            saveScreen(prefix + "center-in-eyepiece")
            if (visual) {
                checkTextContrast(compose.onNodeWithText(context.getString(R.string.sse_quick_step_one)), "step one", compact)
                checkTextContrast(compose.onNodeWithText(context.getString(R.string.sse_quick_center_hint)), "eyepiece instructions", compact)
            }
            compose.onNodeWithTag("quick-next").checkVisible(compact)
            compose.onNodeWithTag("quick-next").performClick()
            compose.onNodeWithTag("quick-next").assertIsNotEnabled()
            compose.onNodeWithTag("quick-actual-image").performTouchInput { click(center) }
            saveScreen(prefix + "marked-eyepiece-center")
            if (visual) {
                checkTextContrast(compose.onNodeWithText(context.getString(R.string.sse_quick_step_two)), "step two", compact)
                checkTextContrast(compose.onNodeWithText(context.getString(R.string.sse_quick_pick_hint)), "crosshair instructions", compact)
            }
            compose.onNodeWithTag("quick-next").checkVisible(compact)
            compose.onNodeWithTag("quick-next").assertIsEnabled().performClick()
            compose.onNodeWithTag("push-task-target").assertTextContains(initialTitle, substring = true)
            val quickMode = hasText(context.getString(R.string.sse_mode_quick))
            val siteButton = hasText(context.getString(R.string.wf_observer_site)) and hasClickAction()
            compose.waitUntil(10_000) {
                compose.onAllNodes(quickMode).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(siteButton).fetchSemanticsNodes().isNotEmpty()
            }
            if (visual) checkCatalogField(compact)
            saveScreen(prefix + "returned-target")
            compose.onNode(quickMode).checkVisible(compact)
            compose.onNode(siteButton).assertIsEnabled().checkVisible(compact)
            if (visual) checkTextContrast(compose.onNodeWithTag("push-task-status"), "site instructions", compact)
            compose.runOnIdle {
                assertTrue("Quick alignment was persisted for the capture lens", cameras.any { alignments.load(it.cameraId) != null })
                assertFalse("Trial and visual alignment required no site", PhoneSiteProvider.canResolveSite(context))
            }
            if (shellWalk) {
                walkFromAlignedCameraToEyepiece(context, compact)
            }
            assertTrue(contrastFailures.joinToString(), contrastFailures.isEmpty())
        } finally {
            if (shellWalk) {
                val restore = updates.edit()
                if (originalUpdates == null) restore.remove("update_auto_check") else restore.putBoolean("update_auto_check", originalUpdates)
                restore.commit()
            }
            synchronized(stores) {
                for (name in stores) base.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    /** Opt-in Camera2 input centred on M45. Only the incoming photons are simulated.
     * Use the installed catalog, normal optics store, solver and navigation actions. */
    private fun walkFromAlignedCameraToEyepiece(context: Context, compact: Boolean) {
        fun button(id: Int) = hasText(context.getString(id)) and hasClickAction()
        fun waitForMeasurement(expected: SemanticsMatcher) {
            val refresh = hasTestTag("push-primary-action") and isEnabled()
            compose.waitUntil(60_000) {
                compose.onAllNodes(expected).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(refresh).fetchSemanticsNodes().isNotEmpty()
            }
            // Auto when motion samples are available, manual otherwise.
            if (compose.onAllNodes(expected).fetchSemanticsNodes().isEmpty()) {
                compose.onAllNodes(refresh).fetchSemanticsNodes().firstOrNull()?.let {
                    compose.onNode(refresh).performClick()
                }
            }
            compose.waitUntil(60_000) { compose.onAllNodes(expected).fetchSemanticsNodes().isNotEmpty() }
        }
        fun selectFromPicker(query: String, catalogId: String) {
            compose.onNode(hasSetTextAction() and hasText(context.getString(R.string.target_library_search))).performTextReplacement(query)
            val guide = button(R.string.target_library_guide) and hasAnyAncestor(hasText("$catalogId ·", substring = true))
            compose.waitUntil(15_000) { compose.onAllNodes(guide).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(guide).performScrollTo().performClick()
            compose.onNodeWithTag("push-task-target").assertTextContains("$catalogId ·", substring = true)
        }
        compose.onNode(button(R.string.wf_observer_site)).performClick()
        compose.onNode(button(R.string.wf_observer_manual)).performClick()
        // Keep both M45 and M42 above the horizon regardless of the host's time zone.
        val gmst = Math.toDegrees(com.indigo.mobileobservatory.astro.AstroTime.greenwichMeanSiderealTime(java.time.Instant.now()))
        val longitude = (65.0 - gmst + 540.0) % 360.0 - 180.0
        compose.onNodeWithTag("observer-latitude").performTextReplacement("35")
        compose.onNodeWithTag("observer-longitude").performTextReplacement(longitude.toString())
        compose.onNode(button(R.string.wf_observer_use)).performClick()
        val found = button(R.string.sse_found_next)
        waitForMeasurement(found)
        compose.onNodeWithTag("push-task-target").assertTextContains("M 45 ·", substring = true)
        compose.onNodeWithText(context.getString(R.string.wf_push_verified)).assertDoesNotExist()
        saveScreen("m45-try-eyepiece")
        checkBackgroundNeedsNewPhoto(context, found) { waitForMeasurement(found) }
        compose.onNode(button(R.string.sse_missed)).performClick()
        compose.onNode(button(R.string.sse_refresh_fix)).performClick()
        waitForMeasurement(found)
        compose.onNode(button(R.string.sse_missed)).performClick()
        compose.onNode(button(R.string.sse_recovery_field)).performClick()
        compose.onNodeWithText("1.5°").performClick()
        compose.onNode(button(R.string.wf_push_field_confirm)).performClick()
        waitForMeasurement(found)
        // The Merope nebula is genuinely faint and lies inside the 1.5° eyepiece in the M45 fixture.
        compose.onNode(found).performClick()
        selectFromPicker("NGC1435", "NGC 1435")
        waitForMeasurement(found)
        compose.onNode(button(R.string.sse_missed)).performClick()
        val checkPrefix = context.getString(R.string.sse_recovery_bright, "__star__").substringBefore("__star__")
        val checkStar = hasText(checkPrefix, substring = true) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(checkStar).fetchSemanticsNodes().isNotEmpty() }
        val recoveryHint = hasText(context.getString(R.string.sse_recovery_low_power)) or
            hasText(context.getString(R.string.sse_recovery_expired))
        checkTextContrast(compose.onNode(recoveryHint), "eyepiece recovery instructions", compact)
        saveScreen("merope-recovery")
        compose.onNode(checkStar).performScrollTo().performClick()
        compose.onNodeWithTag("push-task-target").assert(!hasText("NGC 1435 ·", substring = true))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("push-task-target").assertTextContains("NGC 1435 ·", substring = true)
        waitForMeasurement(found)
        compose.onNode(found).performClick()
        selectFromPicker("M42", "M 42")
        waitForMeasurement(hasTestTag("push-live-reticle"))
        compose.onNode(found).assertDoesNotExist()
        saveScreen("m42-push-direction")
        compose.onNodeWithTag("push-expand-chart").performClick()
        compose.onNodeWithTag("push-expanded-guide").assertIsDisplayed()
        compose.onNodeWithTag("push-task-target").assertTextContains("M 42 ·", substring = true)
        saveScreen("m42-fullscreen")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("push-expanded-guide").assertDoesNotExist()
        compose.onNodeWithTag("push-task-target").assertTextContains("M 42 ·", substring = true)
    }

    private fun checkBackgroundNeedsNewPhoto(context: Context, found: SemanticsMatcher, waitForFix: () -> Unit) {
        val camera = PhoneCameraCapability.enumerateBackCameras(context).first {
            QuickPushAlignmentStore(context).load(it.cameraId) != null
        }.openableCameraId
        val manager = requireNotNull(context.getSystemService(CameraManager::class.java))
        val available = CountDownLatch(1)
        val captures = AtomicInteger()
        val monitor = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) { if (cameraId == camera) available.countDown() }
            override fun onCameraUnavailable(cameraId: String) { if (cameraId == camera) captures.incrementAndGet() }
        }
        manager.registerAvailabilityCallback(monitor, Handler(Looper.getMainLooper()))
        try {
            assertTrue("The scope must have finished its last photo", available.await(5, TimeUnit.SECONDS))
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            val stoppedCaptures = captures.get()
            SystemClock.sleep(2_500) // Longer than the first automatic retry delay.
            assertEquals("Camera opened in background", stoppedCaptures, captures.get())
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("push-task-target").assertTextContains("M 45 ·", substring = true)
            val shownOnReturn = compose.onAllNodes(found).fetchSemanticsNodes().isNotEmpty()
            assertFalse("The previous eyepiece invitation survived without another capture", shownOnReturn && captures.get() == stoppedCaptures)
            waitForFix()
            assertTrue("Returning to the eyepiece requires a new optical capture", captures.get() > stoppedCaptures)
            android.util.Log.i("SseFieldWalk", "M45 foreground recovery: background opens=0, new Camera2 capture confirmed")
        } finally {
            manager.unregisterAvailabilityCallback(monitor)
        }
    }

    private fun checkCatalogField(compact: Boolean) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("push-catalog-field").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("push-catalog-field").checkVisible(compact)
    }

    private fun SemanticsNodeInteraction.checkVisible(compact: Boolean) {
        if (compact) {
            try { assertIsDisplayed(); return } catch (_: AssertionError) { performScrollTo() }
        }
        assertIsDisplayed()
    }

    /** Read the actual rendered ink and its background. A semantic label alone can be black on black. */
    private fun checkTextContrast(node: SemanticsNodeInteraction, label: String, compact: Boolean) {
        node.checkVisible(compact)
        val image = node.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val counts = mutableMapOf<Int, Int>()
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        for (pixel in pixels) counts[pixel] = 1 + (counts[pixel] ?: 0)
        val background = requireNotNull(counts.maxByOrNull { it.value }).key
        val contrast = counts.filterValues { it >= 3 }.keys.maxOf { ColorUtils.calculateContrast(it, background) }
        android.util.Log.i("PushToVisual", "$label contrast $contrast")
        if (contrast < 4.5) contrastFailures += "$label contrast $contrast"
    }

    private fun saveScreen(name: String) {
        val image = compose.onNodeWithTag("p0-visual-viewport").captureToImage().asAndroidBitmap()
        java.io.File(compose.activity.cacheDir, "sse-p0-$name.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
