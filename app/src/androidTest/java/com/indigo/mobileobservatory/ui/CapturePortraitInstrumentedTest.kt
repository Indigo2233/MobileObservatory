package com.indigo.mobileobservatory.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.camera.SimulatedCamera
import com.indigo.mobileobservatory.ui.components.RecordLimit
import com.indigo.mobileobservatory.ui.components.RecordLimitType
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real preview producer, processing pipeline and shell; no injected connected-camera state. */
@RunWith(AndroidJUnit4::class)
class CapturePortraitInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private lateinit var store: ViewModelStore
    private lateinit var vm: CameraViewModel
    private var originalPrefs: Map<String, *> = emptyMap<String, Any>()
    private val fontScale = mutableStateOf(1f)
    private val night = mutableStateOf(false)

    @Before fun startShell() {
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        originalPrefs = prefs.all
        prefs.edit().putBoolean("update_auto_check", false).commit()
        store = ViewModelStore()
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.value)) {
                MobileObservatoryTheme(redNightMode = night.value) {
                    Surface(Modifier.fillMaxSize()) {
                        CameraScreen(vm, redNightMode = night.value, onRedNightModeChange = { night.value = it })
                    }
                }
            }
        }
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
    }

    @After fun closeShell() {
        shell("settings put system font_scale 1.0")
        instrumentation.runOnMainSync { store.clear() }
        val edit = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit().clear()
        originalPrefs.forEach { (key, value) -> when (value) {
            is String -> edit.putString(key, value)
            is Boolean -> edit.putBoolean(key, value)
            is Float -> edit.putFloat(key, value)
            is Int -> edit.putInt(key, value)
            is Long -> edit.putLong(key, value)
            is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
        } }
        edit.commit()
    }

    @Test fun portraitExposureSheetSharesLongExposureModeWithTheCamera() {
        startDemo()
        compose.runOnIdle { if (vm.longExposureEnabled.value) vm.toggleLongExposure() }
        compose.onNodeWithTag("capture-exposure").performClick()
        compose.onNodeWithTag("capture-long-exposure").assertIsOff().performClick().assertIsOn()
        val exposureInput = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("capture-parameter-sheet")))
        exposureInput.assertIsDisplayed().performTextReplacement("10s")
        exposureInput.performImeAction()
        compose.waitUntil(5_000) { vm.exposureUs.value == 10_000_000f }
        assertTrue(vm.cameraManager.activeCamera!!.longExposureEnabled)
        compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        compose.onNodeWithTag("capture-exposure").performClick()
        compose.onNodeWithTag("capture-long-exposure").assertIsOn().performClick().assertIsOff()
        compose.waitUntil(5_000) { !vm.cameraManager.activeCamera!!.longExposureEnabled }
        assertFalse(vm.longExposureEnabled.value)
    }

    @Test fun portraitFillsWidthAndSettingsNeverResizeOrReplaceThePreview() {
        startDemo()
        val width = compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot().width
        assertEquals(compose.onNodeWithTag("observatory-workspace-content").getUnclippedBoundsInRoot().width.value, width.value, 1f)
        evidence("portrait")
        compose.onNodeWithTag("capture-settings-open").performClick()
        compose.onNodeWithTag("capture-settings-sheet").assertIsDisplayed()
        assertEquals(width.value, compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot().width.value, 1f)
        evidence("portrait-settings")
        compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        compose.onNodeWithTag("capture-settings-sheet").assertDoesNotExist()
        compose.onNodeWithTag("capture-exposure").performClick()
        val exposureInput = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("capture-parameter-sheet")))
        exposureInput.assertIsDisplayed().performTextReplacement("2s")
        exposureInput.performImeAction()
        compose.waitUntil(5_000) { vm.exposureUs.value == 2_000_000f }
        evidence("portrait-exposure")
        compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        compose.onNodeWithTag("capture-gain").performClick()
        compose.onNodeWithTag("capture-parameter-sheet").assertIsDisplayed()
        systemBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithTag("capture-parameter-sheet").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("capture-parameter-sheet").assertDoesNotExist()
        compose.onNodeWithTag("workspace-CAPTURE").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun bothParameterSheetsCanStopRecordingWithoutSavingOrQueuingTestFrames() {
        val filesBefore = mediaFiles()
        startDemo()
        listOf("capture-exposure", "capture-settings-open").forEach { tag ->
            compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).performClick()
            compose.waitUntil(5_000) { vm.recordingFrameCount.value >= 3 }
            compose.onNodeWithTag(tag).performClick()
            compose.onNodeWithText(app.getString(R.string.stop_recording)).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { !vm.isRecording.value }
            compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        }
        compose.onNodeWithContentDescription(app.getString(R.string.capture_desc)).performClick()
        compose.runOnIdle {
            assertEquals(0L, vm.recordingBytes.value)
            assertFalse(vm.scienceCaptureReady.value)
            assertNull(vm.cameraManager.activeCamera!!.scienceCaptureGeneration)
            val queue = vm.javaClass.getDeclaredField("recordWriteQueue").apply { isAccessible = true }.get(vm) as java.util.Queue<*>
            assertTrue("Demo frames must not enter the file-writer queue", queue.isEmpty())
        }
        assertEquals(filesBefore, mediaFiles())
    }

    @Test fun simulatedPlanetFollowsFromCameraMenuAndLocksWindowDuringRecording() {
        startDemo()
        fun openMenu() {
            compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).performClick()
            compose.onNodeWithText(app.getString(R.string.planet_track_title)).performScrollTo().performClick()
        }
        openMenu()
        val follow = compose.onNodeWithText(app.getString(R.string.planet_track_soft))
        val advanced = compose.onNodeWithText(app.getString(R.string.wfc_advanced))
        val mount = compose.onNodeWithText(app.getString(R.string.planet_track_continuous))
        val interval = compose.onNodeWithTag("planet-interval-500")
        follow.assertIsOff().performClick().assertIsOn()
        compose.waitUntil(12_000) { vm.planetTracking.ui.value.crop != null }
        val framing = vm.planetTracking.ui.value
        val crop = requireNotNull(framing.crop)
        compose.onNodeWithText(app.getString(R.string.planet_track_sizes, framing.width, framing.height,
            crop.width / framing.outputBin, crop.height / framing.outputBin)).assertIsDisplayed()
        mount.assertIsOff()
        interval.assertDoesNotExist()
        evidence("planet-default")
        advanced.performScrollTo().performClick()
        interval.performScrollTo().performClick().assertIsSelected()
        assertEquals(500, vm.planetTracking.ui.value.detectionIntervalMs)
        compose.waitUntil(12_000) { vm.planetTracking.ui.value.crop != null }
        evidence("planet-advanced")
        compose.onNodeWithText(app.getString(R.string.planet_track_readout)).performScrollTo().performClick()
        compose.onNodeWithText("480x480").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.roi_apply_current)).performScrollTo().performClick()
        compose.waitUntil(12_000) {
            val current = vm.planetTracking.ui.value
            vm.roi.value.width == 480 && current.width == 480 && current.crop != null &&
                current.detectionIntervalMs == 500
        }
        compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).performClick()
        compose.waitUntil(8_000) { vm.isRecording.value && vm.recordingFrameCount.value > 2 }
        evidence("planet-tracking")
        openMenu()
        follow.assertIsEnabled()
        mount.assertIsNotEnabled()
        advanced.performScrollTo().performClick()
        interval.performScrollTo().assertIsNotEnabled().assertIsSelected()
        assertEquals(com.indigo.mobileobservatory.planet.PlanetTrackingMode.SOFTWARE, vm.planetTracking.ui.value.mode)
        follow.performScrollTo().performClick().assertIsOff().assertIsNotEnabled()
        val fixed = vm.planetTracking.ui.value
        assertNotNull(fixed.crop)
        val count = vm.recordingFrameCount.value
        compose.waitUntil(5_000) { vm.recordingFrameCount.value > count }
        assertEquals(fixed, vm.planetTracking.ui.value)
        compose.onNodeWithText(app.getString(R.string.planet_track_done)).performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.stop_recording)).performClick()
        compose.waitUntil(5_000) { !vm.isRecording.value }
    }

    @Test fun virtualCaptureKeepsTheViewportAndRightDockAcrossRotation() = checkVirtualCaptureLayout(1f)

    @Test fun imageAndBinningLabelsFitBothOrientationsAtNormalAndDoubleFont() {
        startDemo()
        for (scale in listOf(1f, 2f)) {
            shell("settings put system font_scale $scale")
            compose.waitUntil(5_000) { compose.activity.resources.configuration.fontScale == scale }
            compose.runOnIdle { fontScale.value = scale }
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            compose.onNodeWithTag("capture-settings-open").performScrollTo().performClick()
            checkImageAndBinningOptions("capture-settings-sheet", scale, portrait = true)
            systemBack()
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            checkImageAndBinningOptions("capture-parameter-panel", scale, portrait = false)
        }
    }

    private fun checkImageAndBinningOptions(panelTag: String, scale: Float, portrait: Boolean) {
        val withinPanel = hasAnyAncestor(hasTestTag(panelTag))
        fun control(text: String) = compose.onNode(hasText(text) and withinPanel)
        fun openSection(resource: Int) {
            val tab = control(app.getString(resource))
            // Reveal the tab strip vertically before scrolling the strip itself horizontally.
            tab.onParent().performScrollTo()
            tab.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        }
        fun singleLineLabel(resource: Int): androidx.compose.ui.unit.DpRect {
            val label = control(app.getString(resource)).performScrollTo().assertIsDisplayed()
            val layout = mutableListOf<TextLayoutResult>()
            label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertEquals(1, layout.single().lineCount)
            assertFalse("Label clipped: ${app.getString(resource)}", layout.single().hasVisualOverflow)
            return label.getUnclippedBoundsInRoot()
        }
        openSection(R.string.section_image)
        val title = singleLineLabel(R.string.flip_rot)
        val rotation = vm.rotation.value
        val chips = listOf("H", "V", "${rotation}°").map { control(it).getUnclippedBoundsInRoot() }
        val panel = compose.onNodeWithTag(panelTag).getUnclippedBoundsInRoot()
        assertEquals(chips[0].top.value, chips[2].top.value, 1f)
        assertTrue(chips.zipWithNext().all { (a, b) -> a.right <= b.left })
        assertTrue(chips.first().left >= panel.left && chips.last().right <= panel.right)
        if (scale >= 2f) assertTrue("The whole group must move below the title", title.bottom <= chips.first().top)
        if (scale == 1f && portrait) assertTrue("Wide portrait sheet should fit one line",
            title.right <= chips.first().left && title.bottom > chips.first().top)
        val flip = vm.flipH.value
        control("H").performScrollTo().performClick()
        compose.waitUntil(3_000) { vm.flipH.value != flip }
        control("${rotation}°").performScrollTo().performClick()
        compose.waitUntil(3_000) { vm.rotation.value == (rotation + 90) % 360 }

        openSection(R.string.section_roi)
        val binLabel = singleLineLabel(R.string.bin_label)
        val firstBin = control("1×1").getUnclippedBoundsInRoot()
        if (scale >= 2f) assertTrue(binLabel.bottom <= firstBin.top)
        control("4×4").performScrollTo().assertIsDisplayed().assertHasClickAction()
    }

    @Test fun doubleFontVirtualCaptureKeepsTheViewportAndRightDockAcrossRotation() = checkVirtualCaptureLayout(2f)

    private fun checkVirtualCaptureLayout(scale: Float) {
        compose.runOnIdle { fontScale.value = scale; vm.startVirtualObservation() }
        compose.waitUntil(15_000) { vm.virtualObservation.value != null && vm.previewBitmap.value != null }
        val prefix = "virtual-${(scale * 100).toInt()}"
        val shutter = compose.onNodeWithContentDescription(app.getString(R.string.capture_desc))
        val record = compose.onNodeWithContentDescription(app.getString(R.string.start_recording))
        val toggle = compose.onNodeWithContentDescription(app.getString(R.string.toggle_panel))
        val target = compose.onNodeWithTag("record-target-selector")
        fun bounds(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
        fun portrait() {
            val work = bounds("observatory-workspace-content")
            val preview = bounds("capture-preview")
            assertEquals(work.left.value, preview.left.value, 1f)
            assertEquals(work.right.value, preview.right.value, 1f)
            target.assertIsDisplayed().assertHasClickAction()
            record.assertIsDisplayed().assertHasClickAction()
        }
        fun landscape(expanded: Boolean) {
            val strip = bounds("observatory-device-strip")
            val work = bounds("observatory-workspace-content")
            val preview = bounds("capture-preview")
            val dock = bounds("landscape-capture-dock")
            val badge = bounds("virtual-banner")
            assertEquals(strip.bottom.value, preview.top.value, 1f)
            assertEquals(work.bottom.value, preview.bottom.value, 1f)
            assertEquals(work.left.value, preview.left.value, 1f)
            assertEquals(preview.right.value, dock.left.value, 1f)
            assertEquals(work.right.value, dock.right.value, 1f)
            assertEquals(work.bottom.value, dock.bottom.value, 1f)
            assertTrue(badge.left >= preview.left && badge.right <= preview.right &&
                badge.top >= preview.top && badge.bottom <= preview.bottom)
            assertTrue(shutter.assertIsDisplayed().getUnclippedBoundsInRoot().left >= dock.left)
            assertTrue(record.assertIsDisplayed().getUnclippedBoundsInRoot().left >= dock.left)
            if (expanded) {
                val panel = bounds("capture-parameter-panel")
                assertEquals(dock.left.value, panel.left.value, 1f)
                assertEquals(preview.top.value, panel.top.value, 1f)
                assertEquals(dock.top.value, panel.bottom.value, 1f)
            }
            val name = "$prefix-landscape-${if (expanded) "open" else "closed"}"
            evidence(name)
            val file = File(app.getExternalFilesDir(null), "capture-ui-evidence/$name.txt")
            val tags = listOf("observatory-device-strip", "observatory-workspace-content", "capture-preview", "virtual-banner",
                "landscape-capture-dock") + if (expanded) listOf("capture-parameter-panel") else emptyList()
            file.writeText(tags.joinToString("\n") { "$it ${bounds(it)}" } +
                "\nshutter ${shutter.getUnclippedBoundsInRoot()}\nrecord ${record.getUnclippedBoundsInRoot()}")
        }
        portrait()
        if (scale >= 2f) {
            val value = compose.onNode(hasText("500ms") and hasAnyAncestor(hasTestTag("capture-exposure")),
                useUnmergedTree = true).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            value.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(1, layout.lineCount)
            assertFalse("Truncated portrait exposure", layout.hasVisualOverflow || layout.isLineEllipsized(0))
            assertTrue(value.fetchSemanticsNode().boundsInRoot.height + 1 >= layout.size.height)
        }
        evidence("$prefix-portrait")
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        compose.waitUntil(5000) { compose.onAllNodesWithTag("landscape-capture-dock").fetchSemanticsNodes().any {
            it.boundsInRoot.width > 0 && it.boundsInRoot.height > 0
        } }
        landscape(true)
        if (scale >= 2f) {
            val panel = bounds("capture-parameter-panel")
            fun assertComplete(node: SemanticsNodeInteraction, value: String) {
                node.assertIsDisplayed().assertTextContains(value)
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single { it.layoutInput.text.text == value }
                assertFalse("Clipped $value", layout.hasVisualOverflow || layout.isLineEllipsized(0))
                val visible = node.fetchSemanticsNode().boundsInRoot
                assertTrue("Partially visible $value", visible.height + 1 >= layout.size.height &&
                    visible.width + 1 >= layout.size.width)
            }
            if (panel.width >= 280.dp && app.getString(R.string.section_info).length == 2) {
                val label = app.getString(R.string.section_info)
                assertComplete(compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("capture-parameter-panel")),
                    useUnmergedTree = true), label)
            }
            val rail = bounds("observatory-nav-rail")
            if (rail.height >= 336.dp && app.getString(R.string.cockpit_tab_tools).length == 2) {
                assertTrue(bounds("workspace-TOOLS").bottom <= rail.bottom)
            }
            val exposure = compose.onNodeWithTag("exposure_input")
            assertComplete(exposure, "500ms")
            assertComplete(compose.onNodeWithText("100%", useUnmergedTree = true), "100%")
            assertTrue(exposure.getUnclippedBoundsInRoot().bottom <= panel.bottom)
            listOf("JPG", "MP4").forEach { format ->
                assertComplete(compose.onNode(hasText(format) and hasAnyAncestor(hasTestTag("landscape-capture-dock")),
                    useUnmergedTree = true), format)
            }
            assertComplete(compose.onNodeWithTag("gain_input").performScrollTo(), "100")
            val videoFormat = compose.onNode(hasContentDescription(app.getString(R.string.capture_motion_format)) and
                hasAnyAncestor(hasTestTag("landscape-capture-dock")))
            videoFormat.performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText("PSER").assertIsDisplayed()
            systemBack()
            compose.onNodeWithTag("record-limit").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText(app.getString(R.string.no_limit)).assertIsDisplayed()
            systemBack()
            shutter.assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            record.assertIsDisplayed().assertIsEnabled()
        }
        val expandedWidth = bounds("capture-preview").width
        toggle.performClick()
        landscape(false)
        assertTrue(bounds("capture-preview").width > expandedWidth)
        toggle.performClick()
        target.performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.target_library_all_deep_sky)).assertExists()
        systemBack()
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        compose.waitUntil(5000) { compose.onAllNodesWithTag("landscape-capture-dock").fetchSemanticsNodes().isEmpty() }
        portrait()
    }

    @Test fun rotationKeepsCameraAndExposureAndLargeTextKeepsCloseAndStopReachable() {
        startDemo()
        val camera = vm.cameraManager.activeCamera
        compose.runOnIdle { vm.setExposure(500_000f) }
        compose.waitUntil(5_000) { vm.exposureUs.value == 500_000f }
        rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        compose.onNodeWithTag("capture-settings-open").assertIsNotDisplayed()
        val preview = compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag("capture-viewport").getUnclippedBoundsInRoot()
        val dockNode = compose.onNodeWithTag("landscape-capture-dock")
        val dock = dockNode.getUnclippedBoundsInRoot()
        val panel = compose.onNodeWithTag("capture-parameter-panel").getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithTag("landscape-simulation-badge").assertIsDisplayed().getUnclippedBoundsInRoot()
        val work = compose.onNodeWithTag("observatory-workspace-content").getUnclippedBoundsInRoot()
        val strip = compose.onNodeWithTag("observatory-device-strip").getUnclippedBoundsInRoot()
        assertEquals(strip.bottom.value, preview.top.value, 1f)
        assertEquals(work.bottom.value, preview.bottom.value, 1f)
        assertEquals(viewport.top.value, preview.top.value, 0.5f)
        assertEquals(viewport.bottom.value, preview.bottom.value, 0.5f)
        assertEquals(preview.right.value, dock.left.value, 0.5f)
        assertEquals(panel.left.value, dock.left.value, 0.5f)
        assertEquals(panel.bottom.value, dock.top.value, 0.5f)
        assertEquals(viewport.bottom.value, dock.bottom.value, 0.5f)
        assertTrue(badge.top >= preview.top && badge.bottom <= preview.bottom)
        val shutter = compose.onNode(hasContentDescription(app.getString(R.string.capture_desc)) and
            hasAnyAncestor(hasTestTag("landscape-capture-dock")))
        val record = compose.onNodeWithContentDescription(app.getString(R.string.start_recording))
        val toggle = compose.onNodeWithContentDescription(app.getString(R.string.toggle_panel))
        listOf("record-frame-type", "record-target-selector", "record-limit").forEach {
            compose.onNode(hasTestTag(it) and hasAnyAncestor(hasTestTag("landscape-capture-dock"))).assertIsDisplayed()
        }
        assertTrue(shutter.assertIsDisplayed().getUnclippedBoundsInRoot().left >= dock.left)
        assertTrue(record.assertIsDisplayed().getUnclippedBoundsInRoot().left >= dock.left)
        evidence("landscape")
        toggle.performClick()
        val widerPreview = compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot()
        val rail = dockNode.getUnclippedBoundsInRoot()
        assertTrue(widerPreview.width > preview.width)
        assertEquals(preview.height.value, widerPreview.height.value, 0.5f)
        assertEquals(strip.bottom.value, widerPreview.top.value, 1f)
        assertEquals(work.bottom.value, widerPreview.bottom.value, 1f)
        assertEquals(widerPreview.right.value, rail.left.value, 0.5f)
        assertEquals(viewport.bottom.value, rail.bottom.value, 0.5f)
        assertTrue(shutter.assertIsDisplayed().getUnclippedBoundsInRoot().left >= rail.left)
        evidence("landscape-collapsed")
        record.assertIsDisplayed().performClick()
        compose.waitUntil(8_000) { vm.isRecording.value && vm.recordingFrameCount.value > 0 }
        compose.onNodeWithContentDescription(app.getString(R.string.stop_recording)).assertIsDisplayed().performClick()
        compose.waitUntil(8_000) { !vm.isRecording.value && !vm.recordingFinalizing.value }
        toggle.performClick()
        compose.onNodeWithTag("record-frame-type").assertIsDisplayed()
        rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        compose.onNodeWithTag("capture-settings-open").assertIsDisplayed()
        assertSame(camera, vm.cameraManager.activeCamera)
        assertEquals(500_000f, vm.exposureUs.value)
        // A dialog has its own LocalDensity: change the system scale to cover its real window too.
        shell("settings put system font_scale 2.0")
        compose.waitUntil(5_000) { compose.activity.resources.configuration.fontScale >= 1.9f }
        compose.runOnIdle { fontScale.value = 2f; night.value = true }
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).performClick()
        compose.onNodeWithTag("capture-settings-open").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.stop_recording)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.close)).assertIsDisplayed()
        evidence("portrait-large-text-night")
        compose.onNodeWithText(app.getString(R.string.stop_recording)).performClick()
        systemBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithTag("capture-settings-sheet").fetchSemanticsNodes().isEmpty() }
        assertFalse(vm.isRecording.value)
    }

    @Test fun explicitVisitCameraFromTargetsOrRecordingReturnsToItsCaller() {
        startDemo()
        fun visitPreview() {
            compose.onNodeWithContentDescription("${app.getString(R.string.camera)} status").performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.wf_device_open_capture)).performScrollTo().performClick()
            compose.onNodeWithTag("workspace-CAPTURE").assertIsSelected()
            compose.onNodeWithTag("capture-preview").assertIsDisplayed()
        }
        compose.onNodeWithTag("record-target-selector").performClick()
        val targets = compose.onNodeWithText(app.getString(R.string.target_library_all_deep_sky))
        compose.onNodeWithTag("workspace-CAPTURE").performClick()
        targets.assertIsDisplayed()
        visitPreview()
        systemBack()
        targets.assertIsDisplayed()
        systemBack()
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).performClick()
        compose.waitUntil(5_000) { vm.recordingFrameCount.value >= 3 }
        compose.onNodeWithTag("workspace-TOOLS").performClick()
        visitPreview()
        assertTrue(vm.isRecording.value)
        systemBack()
        compose.onNodeWithTag("workspace-TOOLS").assertIsSelected()
        assertTrue(vm.isRecording.value)
        compose.onNodeWithTag("workspace-CAPTURE").performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.stop_recording)).performClick()
        compose.waitUntil(5_000) { !vm.isRecording.value }
    }

    @Test fun formatAndLimitMenusReturnToCaptureWithSystemBack() {
        startDemo()
        listOf(R.string.capture_photo_label to "JPG", R.string.capture_video_label to vm.recordFormat.value.name).forEach { (label, format) ->
            compose.onNode(hasText(app.getString(label)) and hasText(format)).performClick()
            compose.onNodeWithText("FITS").assertIsDisplayed()
            systemBack()
            compose.waitUntil(3_000) { compose.onAllNodesWithText("FITS").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("workspace-CAPTURE").assertIsSelected()
        }
        compose.onNodeWithText(app.getString(R.string.limit_label)).performClick()
        compose.onNodeWithText(app.getString(R.string.no_limit)).assertIsDisplayed()
        systemBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText(app.getString(R.string.no_limit)).fetchSemanticsNodes().isEmpty() }
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun recordSettingsFitWithoutSwipingWithLongValuesAndLargeText() {
        startDemo()
        val settings = compose.onNodeWithTag("record-settings")
        val controls = listOf(
            compose.onNodeWithTag("record-frame-type"),
            compose.onNodeWithTag("record-target-selector"),
            compose.onNodeWithText(app.getString(R.string.capture_photo_label)),
            compose.onNodeWithText(app.getString(R.string.capture_video_label)),
            compose.onNodeWithTag("record-limit")
        )
        val horizontalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        fun bounds() = controls.map { control ->
            control.assertIsDisplayed().assertHasClickAction()
            control.assert(!hasAnyAncestor(horizontalScroll))
            val area = settings.getUnclippedBoundsInRoot()
            control.getUnclippedBoundsInRoot().also {
                assertTrue("Setting outside the bar: $it in $area", it.left >= area.left && it.right <= area.right)
                assertTrue("Small touch target: $it", it.width >= 47.5.dp && it.height >= 47.5.dp)
            }
        }
        val normal = bounds()
        assertEquals(1, normal.map { it.top }.distinct().size)
        normal.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left) }
        compose.runOnIdle {
            vm.setTargetName("NGC 869 · Double Cluster in Perseus")
            vm.setRecordLimit(RecordLimit(RecordLimitType.FRAMES, 2_000_000_000))
        }
        val longValues = bounds()
        longValues.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left || a.bottom <= b.top) }
        controls.last().assertTextContains("2000000000f")
        compose.runOnIdle { fontScale.value = 2f }
        val large = bounds()
        assertTrue("Large text needs a second row", large[2].top >= large[0].bottom)
        controls.last().performClick()
        compose.onNodeWithText(app.getString(R.string.no_limit)).assertIsDisplayed().performClick()
        controls.last().assertTextContains("∞")
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).assertIsDisplayed()
    }

    @Test fun simulatorLimitsAndExitCleanUpAndNoDuplicateNightToggleAppears() {
        startDemo()
        assertFalse(vm.cameraManager.openSimulatedCamera("Another demo"))
        assertFalse(vm.guideCameraManager.openSimulatedCamera("Guide demo"))
        compose.runOnIdle { vm.setRecordLimit(RecordLimit(RecordLimitType.FRAMES, 4)); vm.startRecording() }
        compose.waitUntil(5_000) { !vm.isRecording.value }
        assertTrue(vm.recordingFrameCount.value >= 4)
        compose.runOnIdle { vm.setRecordLimit(RecordLimit(RecordLimitType.TIME, 1)); vm.startRecording() }
        compose.waitUntil(5_000) { !vm.isRecording.value }
        assertTrue(vm.recordingDurationMs.value >= 1_000)
        compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).performClick()
        compose.onNodeWithText(app.getString(R.string.red_night_mode)).assertDoesNotExist()
        systemBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText(app.getString(R.string.sim_camera_stop)).fetchSemanticsNodes().size == 1 }
        compose.runOnIdle { vm.setRecordLimit(RecordLimit(RecordLimitType.NONE, 0)); vm.startRecording() }
        val camera = vm.cameraManager.activeCamera as SimulatedCamera
        compose.onNodeWithText(app.getString(R.string.sim_camera_stop)).performClick()
        compose.waitUntil(5_000) { vm.connectionState.value is ConnectionState.Disconnected && !vm.isRecording.value }
        assertFalse(camera.isOpen.value)
        assertNull(vm.previewBitmap.value)
        compose.onNodeWithText(app.getString(R.string.sim_camera_start)).assertIsDisplayed()
    }

    @Test fun irisUsesOnlyTheExistingStatusBarWithoutResizingTheCameraPreview() {
        val assistant = com.indigo.mobileobservatory.assistant.IrisConfigStore.get(app)
        org.junit.Assume.assumeTrue(!assistant.enabled.value && assistant.load() == null)
        startDemo()
        try {
            for ((orientation, configuration) in listOf(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to Configuration.ORIENTATION_LANDSCAPE
            )) {
                rotate(orientation, configuration)
                val preview = compose.onNodeWithTag("capture-preview")
                val original = preview.getUnclippedBoundsInRoot()
                compose.onNodeWithTag("iris-launcher").assertDoesNotExist()
                assistant.enable(com.indigo.mobileobservatory.assistant.IrisConfig(model = "test-chat", key = "test-only"), rememberKey = false)
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("iris-launcher").fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag("iris-launcher").assertIsDisplayed()
                assertEquals(original, preview.getUnclippedBoundsInRoot())
                compose.onNodeWithTag("iris-launcher").performClick()
                compose.onNodeWithTag("iris-panel").assertIsDisplayed()
                assertEquals(original, preview.getUnclippedBoundsInRoot())
                evidence("iris-panel-$configuration")
                compose.onNodeWithContentDescription(app.getString(R.string.iris_close)).performClick()
                assistant.disable()
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("iris-launcher").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithTag("iris-launcher").assertDoesNotExist()
                assertEquals(original, preview.getUnclippedBoundsInRoot())
            }
        } finally {
            assistant.disable()
        }
    }
    private fun startDemo() {
        compose.onNodeWithText(app.getString(R.string.sim_camera_start)).performClick()
        compose.waitUntil(10_000) { vm.previewBitmap.value != null && (vm.cameraManager.activeCamera as? SimulatedCamera)?.framesEmitted?.let { it >= 4 } == true }
        compose.onNodeWithText(app.getString(R.string.sim_camera_badge)).assertIsDisplayed()
    }

    private fun rotate(request: Int, expected: Int) {
        compose.runOnIdle { compose.activity.requestedOrientation = request }
        compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == expected }
        compose.waitForIdle()
    }

    private fun systemBack() {
        // Sheets and menus own a dialog window; exercise platform Back through that window.
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        shell("input keyevent 4")
        compose.waitForIdle()
    }

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun mediaFiles() = listOf("captures", "recordings").flatMap { dir ->
        app.getExternalFilesDir(dir)?.walkTopDown()?.filter { it.isFile }?.map { it.absolutePath to it.length() }?.toList().orEmpty()
    }.toSet()

    private fun evidence(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val file = File(app.getExternalFilesDir(null), "capture-ui-evidence/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
