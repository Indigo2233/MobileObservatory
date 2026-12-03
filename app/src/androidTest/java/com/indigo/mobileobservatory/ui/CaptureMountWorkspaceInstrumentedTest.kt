package com.indigo.mobileobservatory.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountAccessMode
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.MountMotionType
import com.indigo.mobileobservatory.mount.MountSlewRate
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import com.indigo.mobileobservatory.ui.viewmodel.PlanetPhase
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Real capture workspace and VM, using only the in-process virtual devices. */
class CaptureMountWorkspaceInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private lateinit var store: ViewModelStore
    private lateinit var vm: CameraViewModel
    private var originalPrefs: Map<String, *> = emptyMap<String, Any>()
    private val fontScale = mutableStateOf(1f)
    private val night = mutableStateOf(false)

    @Before fun showCaptureWorkspace() {
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        originalPrefs = prefs.all
        prefs.edit().putBoolean("update_auto_check", false).putString("mount_access_mode", "READ_WRITE").commit()
        store = ViewModelStore()
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.value)) {
                MobileObservatoryTheme(redNightMode = night.value) {
                    Surface(Modifier.fillMaxSize()) { CameraScreen(vm) }
                }
            }
        }
        compose.runOnIdle { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(5000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
    }

    @After fun close() {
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

    private fun connect() {
        compose.runOnIdle { vm.startVirtualObservation() }
        compose.waitUntil(20_000) { vm.virtualObservation.value != null || vm.virtualObservationMessage.value.isNotEmpty() }
        assertNotNull(vm.virtualObservationMessage.value, vm.virtualObservation.value)
        compose.waitUntil(15_000) { vm.previewBitmap.value != null }
        compose.onNodeWithTag("capture-mount-pad").assertIsDisplayed()
    }

    private fun togglePad() {
        compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).performClick()
        compose.onNodeWithTag("capture-mount-pad-toggle").performClick()
    }

    @Test fun guideKeepsOrionWhenUsbIsPluggedSwitchedAndUnplugged() {
        app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit()
            .remove("pointing_camera_source").commit()
        compose.onNodeWithTag("capture-open-sky-guide").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.push_to_pick_target)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("M42")
        compose.onNode(hasSetTextAction()).performImeAction()
        val orion = hasText("M 42 ·", substring = true)
        val pick = hasText(app.getString(R.string.target_library_guide)) and hasAnyAncestor(orion)
        compose.waitUntil(15_000) { compose.onAllNodes(pick).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(pick).performScrollTo().performClick()
        val title = compose.onNodeWithTag("push-task-target")
        title.assertTextContains("M 42", substring = true)
        compose.runOnIdle { vm.startVirtualObservation() }
        compose.waitUntil(20_000) { vm.virtualObservation.value != null }
        compose.onNodeWithTag("push-settings").performClick()
        compose.onNodeWithTag("field-guide-sources").assertTextContains(app.getString(R.string.wfc_phone), substring = true)
            .performScrollTo().performClick()
        compose.onNodeWithTag("field-guide-select-PHONE").performScrollTo().performClick()
        assertEquals("PHONE", app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
            .getString("pointing_camera_source", null))
        compose.onNodeWithTag("field-guide-sources").performScrollTo().performClick()
        compose.onNodeWithTag("field-guide-select-MAIN").performScrollTo().assertIsEnabled().performClick()
        title.assertTextContains("M 42", substring = true)
        compose.onNodeWithTag("field-mount-center").assertDoesNotExist()
        compose.onNodeWithTag("push-settings").performClick()
        compose.onNodeWithTag("field-guide-sources").assertTextContains(app.getString(R.string.wfp_main_camera), substring = true)
        compose.runOnIdle { vm.stopVirtualObservation() }
        compose.waitUntil(15_000) {
            vm.virtualObservation.value == null && compose.onAllNodesWithTag("push-settings").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(app.getString(R.string.sse_source_lost,
                    app.getString(R.string.wfp_main_camera))).fetchSemanticsNodes().isNotEmpty()
        }
        title.assertTextContains("M 42", substring = true)
        compose.onNodeWithText(app.getString(R.string.wf_push_verified)).assertDoesNotExist()
        compose.onNodeWithTag("push-settings").performClick()
        compose.onNodeWithTag("field-guide-sources").assertTextContains(app.getString(R.string.wfc_phone), substring = true)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("capture-open-sky-guide").performScrollTo().assertIsDisplayed()
    }

    @Test fun captureMenusShareTargetsAndFrameTypeSurvivesAChangeOfSubject() {
        app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
            .edit().remove("pointing_camera_source").commit()
        val tools = compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools))
        val choose = app.getString(R.string.wf_choose_target)
        val jupiter = app.getString(R.string.capture_target_jupiter)
        val light = app.getString(R.string.capture_frame_light)
        val dark = app.getString(R.string.capture_target_dark)
        val frameType = compose.onNodeWithTag("record-frame-type")
        val subject = compose.onNodeWithTag("record-target-selector")
        assertNull(vm.captureSelection.value.targetName)

        // The chooser also works before the camera is connected.
        tools.performClick()
        compose.onNodeWithText(choose).performClick()
        val results = compose.onNodeWithTag("target-results")
        val solarChip = compose.onNodeWithText(app.getString(R.string.target_library_solar_system))
        val deepSkyChip = compose.onNodeWithText(app.getString(R.string.target_library_all_deep_sky))
        val guide = app.getString(R.string.target_library_guide)
        val jupiterRow = compose.onNode(hasText(jupiter) and hasAnyAncestor(hasTestTag("target-results")))
        deepSkyChip.assertIsSelected()
        assertTrue(solarChip.getUnclippedBoundsInRoot().right <= deepSkyChip.getUnclippedBoundsInRoot().left)
        jupiterRow.assertDoesNotExist()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(guide).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(guide).onFirst().assertIsDisplayed()
        solarChip.performClick().assertIsSelected()
        jupiterRow.assertIsDisplayed().assertHasClickAction()
        val rowWidth = jupiterRow.getUnclippedBoundsInRoot().width.value
        assertEquals(results.getUnclippedBoundsInRoot().width.value, rowWidth, 1f)
        val saturnRow = compose.onNodeWithText(app.getString(R.string.capture_target_saturn)).assertIsDisplayed()
        val afterJupiter = jupiterRow.getUnclippedBoundsInRoot().bottom.value
        assertEquals("Solar filter should show adjacent planet cards", 8f,
            saturnRow.getUnclippedBoundsInRoot().top.value - afterJupiter, 1f)
        val moon = app.getString(R.string.capture_target_moon)
        results.performScrollToNode(hasText(moon))
        compose.onNodeWithText(moon).assertTextContains(app.getString(R.string.target_library_satellite))
        compose.onNode(hasSetTextAction()).performTextInput("jUpItEr")
        compose.onNode(hasSetTextAction()).performImeAction()
        deepSkyChip.performClick().assertIsSelected()
        assertEquals("", compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        solarChip.performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("jUpItEr")
        results.performScrollToNode(hasText(jupiter))
        jupiterRow.assertIsDisplayed().performClick()
        connect()
        frameType.assertTextContains(light)
        subject.assertTextContains(jupiter)
        frameType.performClick()
        compose.onNodeWithText(dark).performClick()
        assertEquals("DARK", vm.captureSelection.value.fileLabel)

        subject.performClick()
        deepSkyChip.assertIsSelected()
        solarChip.performClick()
        jupiterRow.assertContentDescriptionContains(app.getString(R.string.selected_target))
        deepSkyChip.performClick()
        compose.onNode(hasSetTextAction()).performTextInput("M42")
        compose.onNode(hasSetTextAction()).performImeAction()
        val orion = hasText("M 42 ·", substring = true)
        compose.waitUntil(15_000) { compose.onAllNodes(orion).fetchSemanticsNodes().isNotEmpty() }
        results.performScrollToNode(orion)
        val guideButton = compose.onNode(hasText(guide) and hasAnyAncestor(orion))
        val guideBounds = guideButton.performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val info = compose.onAllNodesWithTag("target-result-details", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val actions = compose.onAllNodesWithTag("target-result-actions", useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("Actions must stay to the right of the catalog information", actions.left >= info.right)
        assertEquals(info.top.value + info.height.value / 2, actions.top.value + actions.height.value / 2, 1f)
        val title = compose.onNode(orion, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val type = compose.onNodeWithText(app.getString(R.string.catalog_type_cluster_nebula), useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        if (info.width.value >= title.width.value + type.width.value + 7f) {
            assertTrue("A short catalog type belongs beside the name", type.left >= title.right && type.top < title.bottom)
        }
        val sequence = compose.onAllNodes(hasText(app.getString(R.string.sequence_add_from_star_map)) and hasAnyAncestor(orion))
        if (sequence.fetchSemanticsNodes().isNotEmpty()) {
            val add = sequence.onFirst().getUnclippedBoundsInRoot()
            assertTrue(guideBounds.height.value >= 47.5f && add.height.value >= 47.5f)
            if (rowWidth < 520f) {
                assertTrue("The phone layout puts Guide above Add to sequence", guideBounds.bottom <= add.top)
                assertEquals(guideBounds.left.value + guideBounds.width.value / 2,
                    add.left.value + add.width.value / 2, 1f)
            } else {
                assertTrue(add.left >= guideBounds.right)
            }
            sequence.onFirst().performTouchInput { click() }
            compose.waitUntil(5_000) { vm.sequenceSkyPick.value?.name?.startsWith("M 42 ·") == true }
            results.assertIsDisplayed()
            assertEquals("Jupiter", vm.captureSelection.value.targetName)
        }
        compose.onNode(orion, useUnmergedTree = true).performScrollTo().performTouchInput { click() }
        compose.waitUntil(5_000) { vm.captureSelection.value.targetName?.startsWith("M 42 ·") == true }
        frameType.assertTextContains(dark)
        subject.assertTextContains("M 42 ·", substring = true)

        compose.runOnIdle { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        frameType.performClick()
        compose.onNodeWithText(light).performClick()
        assertTrue(vm.captureSelection.value.fileLabel.startsWith("M 42 ·"))
        tools.performClick()
        compose.onNode(hasText(choose) and orion).performClick()
        deepSkyChip.assertIsSelected()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        subject.assertTextContains("M 42 ·", substring = true)
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).assertIsDisplayed()
        subject.performClick()
        compose.onNode(hasSetTextAction()).performTextInput("M42")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(15_000) { compose.onAllNodes(orion).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(guide) and hasAnyAncestor(orion)).performScrollTo().performClick()
        val phoneSource = hasText(app.getString(R.string.wfp_source_phone)) and hasClickAction()
        compose.waitUntil(5_000) {
            compose.onAllNodes(phoneSource or hasTestTag("push-task-target")).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodes(phoneSource).fetchSemanticsNodes().isNotEmpty()) compose.onNode(phoneSource).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("push-task-target").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("push-task-target").assertIsDisplayed().assertTextContains("M 42 ·", substring = true)
    }

    @Test fun virtualPlanetCorrectionUsesTheMainCameraAndKeepsRecording() {
        connect()
        compose.runOnIdle { vm.setExposure(100_000f) }
        compose.waitUntil(10_000) { vm.exposureUs.value == 100_000f && vm.planetTracking.mountAvailable }
        compose.runOnIdle { vm.configurePlanetTracking(PlanetTrackingMode.CONTINUOUS, .5, 200) }
        compose.waitUntil(10_000) { vm.planetTracking.ui.value.phase == PlanetPhase.ARM }
        compose.runOnIdle { vm.armPlanetTracking() }
        compose.waitUntil(180_000) { vm.planetTracking.ui.value.phase in setOf(PlanetPhase.READY, PlanetPhase.FAILED) }
        assertEquals(vm.planetTracking.ui.value.detail, PlanetPhase.READY, vm.planetTracking.ui.value.phase)
        compose.onNodeWithContentDescription(app.getString(R.string.start_recording)).performClick()
        compose.waitUntil(10_000) { vm.isRecording.value && vm.recordingFrameCount.value > 0 }
        val frames = vm.recordingFrameCount.value
        val corrections = vm.planetTracking.ui.value.diagnostics.corrections
        compose.waitUntil(95_000) {
            val current = vm.planetTracking.ui.value
            current.phase == PlanetPhase.FAILED ||
                (current.diagnostics.corrections > corrections && vm.recordingFrameCount.value > frames)
        }
        val tracked = vm.planetTracking.ui.value
        assertEquals(tracked.detail, PlanetPhase.READY, tracked.phase)
        assertTrue(vm.isRecording.value && tracked.crop != null)
        compose.onNode(hasText("STOP") and hasAnyAncestor(hasTestTag("planet-global-stop"))).performClick()
        val atStop = vm.recordingFrameCount.value
        compose.waitUntil(10_000) {
            !vm.mountMotionState.value.isActive && vm.planetTracking.ui.value.mode == PlanetTrackingMode.SOFTWARE &&
                vm.recordingFrameCount.value > atStop
        }
        assertTrue(vm.isRecording.value)
        assertEquals(.5, vm.planetTracking.ui.value.fraction, 0.0)
        compose.onNodeWithContentDescription(app.getString(R.string.stop_recording)).performClick()
        compose.waitUntil(10_000) { !vm.isRecording.value }
    }

    @Test fun connectedMountShowsThePadAndOverflowSwitchPreservesPreviewSize() {
        compose.onNodeWithTag("capture-mount-pad").assertDoesNotExist()
        connect()
        val preview = compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot()
        togglePad()
        compose.onNodeWithTag("capture-mount-pad").assertDoesNotExist()
        assertEquals(preview, compose.onNodeWithTag("capture-preview").getUnclippedBoundsInRoot())
        compose.onNodeWithTag("workspace-EQUIPMENT").performClick()
        compose.onNodeWithTag("workspace-CAPTURE").performClick()
        compose.onNodeWithTag("capture-mount-pad").assertDoesNotExist()
        togglePad()
        compose.onNodeWithTag("capture-mount-pad").assertIsDisplayed()
        compose.runOnIdle { vm.stopVirtualObservation() }
        compose.waitUntil(10_000) { vm.virtualObservation.value == null && !vm.mountBusy.value }
        compose.onNodeWithTag("capture-mount-pad").assertDoesNotExist()
        connect()
        compose.onNodeWithTag("capture-mount-pad").assertIsDisplayed()
    }

    @Test fun heldMoveAndSpeedSelectionUseTheExistingMountStateAndReadOnlyDisablesControls() {
        connect()
        compose.onNodeWithTag("capture-mount-west").performTouchInput { down(center) }
        compose.waitUntil(5000) { vm.mountMotionState.value.type == MountMotionType.MANUAL }
        compose.onAllNodesWithText("STOP").assertCountEquals(0)
        compose.onNodeWithTag("capture-mount-west").performTouchInput { up() }
        compose.waitUntil(5000) { !vm.mountMotionState.value.isActive }
        compose.onNodeWithTag("capture-mount-speed").performClick()
        compose.onNodeWithTag("capture-mount-rate-RATE_2X").performClick()
        compose.waitUntil(5000) { vm.mountSlewRate.value == MountSlewRate.RATE_2X }
        compose.runOnIdle { vm.setMountAccessMode(MountAccessMode.READ_ONLY) }
        compose.onNodeWithTag("capture-mount-north").assertIsNotEnabled()
        compose.onNodeWithTag("capture-mount-speed").assertIsNotEnabled()
    }

    @Test fun navigationWhileHoldingStopsTheMoveAndLandscapeLargeFontKeepsThePadCompact() {
        connect()
        compose.onNodeWithTag("capture-mount-north").performTouchInput { down(center) }
        compose.waitUntil(5000) { vm.mountMotionState.value.type == MountMotionType.MANUAL }
        compose.onNodeWithTag("workspace-EQUIPMENT").performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitUntil(5000) { !vm.mountMotionState.value.isActive }
        compose.onNodeWithTag("workspace-CAPTURE").performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNodeWithTag("capture-mount-north").performTouchInput { cancel() }
        compose.runOnIdle {
            fontScale.value = 2f
            night.value = true
            compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitUntil(5000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        compose.onNodeWithTag("capture-mount-pad").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("capture-mount-pad").getUnclippedBoundsInRoot()
        assertTrue("Pad is wider than its compact layout", bounds.width.value <= 184f)
        assertTrue("Pad is taller than its compact layout", bounds.height.value <= 160f)
        MountDirection.entries.forEach { direction ->
            val button = compose.onNodeWithTag("capture-mount-${direction.name.lowercase()}")
            button.performTouchInput { down(center) }
            compose.waitUntil(5000) { vm.mountMotionState.value.manualDirection == direction }
            button.performTouchInput { up() }
            compose.waitUntil(5000) { !vm.mountMotionState.value.isActive }
        }
        compose.onNodeWithTag("capture-mount-speed").performClick()
        compose.onNodeWithTag("capture-mount-rate-RATE_MAX").performScrollTo().performClick()
        compose.waitUntil(5000) { vm.mountSlewRate.value == MountSlewRate.RATE_MAX }
    }

    @Test fun chooseFocusTargetApplyResetAndReselectFromCapture() {
        connect()
        togglePad()
        compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).performClick()
        compose.onNodeWithText(app.getString(R.string.focus_assist)).performClick()
        compose.onNodeWithTag("focus-apply").assertIsDisplayed()
        assertNull(vm.focusTrace.value.selection)
        compose.onNodeWithTag("focus-apply").performClick()
        compose.waitUntil(15_000) { vm.focusTrace.value.samples.size >= 3 }
        if (compose.onAllNodesWithTag("focus-show-curves").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithTag("focus-show-curves").performClick()
        }
        compose.onNodeWithTag("focus-detail-curve").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { vm.focusTrace.value.samples.size <= 2 }
        compose.onNodeWithTag("focus-reselect").performClick()
        assertNull(vm.focusTrace.value.selection)
        compose.onNodeWithTag("focus-target").performClick()
        compose.onNodeWithText(app.getString(R.string.focus_planet)).performClick()
        compose.onNodeWithTag("focus-apply").performClick()
        compose.waitUntil(10_000) { vm.focusTrace.value.selection?.target == com.indigo.mobileobservatory.camera.FocusTarget.PLANET }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("focus-apply").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertFalse(vm.focusAssistEnabled.value)
    }

    @Test fun automaticGotoDisablesDirectionsAndFocusAssistLeavesRoomForThePad() {
        connect()
        compose.runOnIdle {
            val position = requireNotNull(vm.mountCoordinates.value)
            assertTrue(vm.startPrecisionGoto("pad gating", position.raHours, position.decDeg, "JNOW"))
        }
        compose.onNodeWithTag("capture-mount-north").assertIsNotEnabled()
        compose.onNodeWithTag("capture-mount-speed").assertIsNotEnabled()
        compose.runOnIdle { vm.stopMountMotion() }
        compose.waitUntil(10_000) { !vm.mountBusy.value && !vm.mountMotionState.value.isActive }
        compose.onNodeWithTag("capture-mount-north").assertIsEnabled()
        compose.runOnIdle { vm.toggleFocusAssist() }
        compose.onNodeWithTag("capture-focus-assist").assertIsDisplayed()
        val pad = compose.onNodeWithTag("capture-mount-pad").getUnclippedBoundsInRoot()
        val focus = compose.onNodeWithTag("capture-focus-assist").getUnclippedBoundsInRoot()
        assertTrue("Direction pad overlaps focus controls", pad.right <= focus.left)
    }
}
