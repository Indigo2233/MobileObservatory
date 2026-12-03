package com.indigo.mobileobservatory.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.AndroidOpticsPrefs
import com.indigo.mobileobservatory.astro.FovInstrumentMode
import com.indigo.mobileobservatory.astro.OpticsTrainConfig
import com.indigo.mobileobservatory.astro.OpticsTrainId
import com.indigo.mobileobservatory.astro.PointingOpticsConfiguration
import com.indigo.mobileobservatory.astro.PointingOpticsEndpoint
import com.indigo.mobileobservatory.astro.PointingOpticsSelection
import com.indigo.mobileobservatory.astro.StarMapOpticsPrefs
import com.indigo.mobileobservatory.astro.UserOpticsCatalog
import com.indigo.mobileobservatory.camera.CameraInfo
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.camera.GainCapability
import kotlinx.coroutines.flow.MutableStateFlow
import com.indigo.mobileobservatory.sequence.toJson
import com.indigo.mobileobservatory.stacking.StackMode
import com.indigo.mobileobservatory.stacking.StackTarget
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real shell and VM, no camera or mount connection, no simulated calibration. */
@RunWith(AndroidJUnit4::class)
class ObservatoryWorkflowInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private lateinit var store: ViewModelStore
    private lateinit var vm: CameraViewModel
    private lateinit var restoration: StateRestorationTester
    private var originalAutoCheck: Boolean? = null
    private var savedPointingPreferences: Map<String, *>? = null
    private val fontScale = mutableStateOf(1f)
    private val redNight = mutableStateOf(false)

    @Before fun startRealShell() {
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        originalAutoCheck = if (prefs.contains("update_auto_check")) prefs.getBoolean("update_auto_check", true) else null
        // A release notification would be unrelated to the workflow under test.
        prefs.edit().putBoolean("update_auto_check", false).commit()
        store = ViewModelStore()
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
        }
        restoration = StateRestorationTester(compose)
        restoration.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = fontScale.value)) {
                MobileObservatoryTheme(redNightMode = redNight.value) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    CameraScreen(vm, redNightMode = redNight.value, onRedNightModeChange = { redNight.value = it })
                    }
                }
            }
        }
        workspace("CAPTURE").assertIsDisplayed().assertIsSelected()
    }

    @After fun closeShell() {
        instrumentation.runOnMainSync { store.clear() }
        val edit = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit()
        originalAutoCheck?.let { edit.putBoolean("update_auto_check", it) } ?: edit.remove("update_auto_check")
        savedPointingPreferences?.let { saved ->
            val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
            prefs.all.keys.filter(::isPointingPreference).forEach(edit::remove)
            saved.forEach { (key, value) -> when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Float -> edit.putFloat(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                else -> Unit
            } }
        }
        edit.commit()
    }

    @Test fun taskWorkspacesAndRestoredToolsHubKeepCaptureAsRootWithoutUp() {
        listOf("STAR_MAP", "CAPTURE", "MEDIA", "EQUIPMENT", "TOOLS").forEach { workspace(it).assertIsDisplayed() }
        compose.onNodeWithContentDescription(app.getString(R.string.tab_mount)).assertDoesNotExist()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertDoesNotExist()

        selectWorkspace("MEDIA")
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun liveAndPostStackingShareSubjectTabsButKeepSeparateSelectionsAndReturnPaths() {
        selectWorkspace("MEDIA")
        compose.onNodeWithTag("media-import").assertIsDisplayed()
        captureWorkflowEvidence("media-actions")
        compose.onNodeWithTag("media-post-stack").assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.stack_offline_title)).assertIsDisplayed()
        compose.onNodeWithTag("stack-target-PLANETARY").assertIsSelected()
        compose.onNodeWithTag("stack-target-DEEP_SKY").performClick().assertIsSelected()
        captureWorkflowEvidence("post-deep-sky")
        compose.runOnIdle {
            org.junit.Assert.assertEquals(StackMode.PLANETARY, vm.stacking.destination.value)
            org.junit.Assert.assertEquals(StackTarget.DEEP_SKY, vm.stacking.offlineTarget.value)
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("stack-target-DEEP_SKY").assertIsSelected()
        systemBack()
        workspace("MEDIA").assertIsSelected()
        // Live stacking is owned by the tools section. The capture workspace offers
        // no live-stack entry any more.
        selectWorkspace("TOOLS")
        compose.onNodeWithTag("tool-live_stack").performScrollTo().performClick()
        compose.onNodeWithTag("stack-target-DEEP_SKY").assertIsSelected()
        compose.onNodeWithTag("stack-target-PLANETARY").performClick().assertIsSelected()
        captureWorkflowEvidence("live-planetary")
        compose.runOnIdle {
            org.junit.Assert.assertEquals(StackMode.LIVE, vm.stacking.destination.value)
            org.junit.Assert.assertEquals(StackTarget.PLANETARY, vm.stacking.liveTarget.value)
            org.junit.Assert.assertEquals(StackTarget.DEEP_SKY, vm.stacking.offlineTarget.value)
        }
        systemBack()
        workspace("TOOLS").assertIsSelected()
        selectWorkspace("MEDIA")
        compose.onNodeWithTag("media-post-stack").performClick()
        compose.onNodeWithTag("stack-target-DEEP_SKY").assertIsSelected()
    }

    @Test fun browsingAndCaptureWorkspacesAllowBothOrientations() {
        listOf("MEDIA", "EQUIPMENT", "STAR_MAP").forEach { key ->
            selectWorkspace(key)
            compose.runOnIdle {
                org.junit.Assert.assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, compose.activity.requestedOrientation)
            }
        }
        selectWorkspace("CAPTURE")
        compose.runOnIdle {
            org.junit.Assert.assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, compose.activity.requestedOrientation)
        }
    }

    @Test fun skyWorkspaceSurvivesRotationAndReturnsFromDeviceAndSettings() =
        verifyWorkspaceRotation("STAR_MAP", if (BuildConfig.STELLARIUM_ENABLED) "star-map-canvas" else "sky-open-push-to")

    @Test fun mediaWorkspaceSurvivesRotationAndReturnsFromDeviceAndSettings() =
        verifyWorkspaceRotation("MEDIA", "media-post-stack")

    @Test fun equipmentWorkspaceSurvivesRotationAndReturnsFromDeviceAndSettings() =
        verifyWorkspaceRotation("EQUIPMENT", "equipment-camera", scrollToAction = true)

    @Test fun toolsWorkspaceSurvivesRotationAndReturnsFromDeviceAndSettings() =
        verifyWorkspaceRotation("TOOLS", "tool-post_stack", scrollToAction = true)

    @Test fun deviceSheetSystemBackProtectsDraftAndReturnsThroughDeviceToMedia() {
        compose.runOnIdle {
            setFlow(vm.cameraManager, "_connectionState", ConnectionState.Connected(CameraInfo("WF draft camera", "ui-fixture", 1280, 960, 16)))
            setFlow(vm, "_gainCapability", GainCapability(min = 0f, max = 100f, defaultValue = 0f))
        }
        selectWorkspace("MEDIA")
        rotateWorkspaceWindow(landscape = false)
        compose.onNodeWithContentDescription("${app.getString(R.string.camera)} status").performScrollTo().performClick()
        val settings = compose.onNodeWithText(app.getString(R.string.wf_device_settings))
        settings.performScrollTo().performClick()
        val gain = compose.onNodeWithTag("device-setting-gain")
        gain.performScrollTo().performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("42")) }
        rotateWorkspaceWindow(landscape = true)
        checkDeviceScrimCoversWorkspace()
        gain.assertTextContains("42")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val confirmation = app.getString(R.string.wf_edit_unsaved_title)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(confirmation).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(app.getString(R.string.wf_edit_keep)).performClick()
        gain.assertTextContains("42")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(confirmation).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(app.getString(R.string.wf_edit_discard)).performClick()
        gain.assertDoesNotExist()
        settings.performScrollTo().assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(app.getString(R.string.close)).fetchSemanticsNodes().isEmpty() }
        workspace("MEDIA").assertIsSelected()
        compose.onNodeWithTag("media-import").assertIsDisplayed()
    }

    private fun rotateWorkspaceWindow(landscape: Boolean) {
        compose.runOnUiThread {
            compose.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(10_000) {
            val activity = compose.activity
            val window = activity.window.decorView
            val orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            activity.resources.configuration.orientation == orientation && window.width > 0 && window.height > 0 &&
                if (landscape) window.width > window.height else window.width < window.height
        }
        compose.waitForIdle()
    }

    private fun checkDeviceScrimCoversWorkspace() {
        val shell = compose.onNodeWithTag("observatory-shell").fetchSemanticsNode().boundsInRoot
        val close = hasContentDescription(app.getString(R.string.close))
        val popup = compose.onNode(isRoot() and hasAnyDescendant(close)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Device popup window $popup must cover shell $shell", popup.width >= shell.width - 1f)
    }

    private fun verifyWorkspaceRotation(key: String, actionTag: String, scrollToAction: Boolean = false) {
        selectWorkspace(key)
        fun checkWorkspace() {
            workspace(key).assertIsSelected().assertIsDisplayed()
            val strip = compose.onNodeWithTag("observatory-device-strip").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val content = compose.onNodeWithTag("observatory-workspace-content").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$key device strip $strip overlaps workspace $content", strip.height > 0 && strip.bottom <= content.top + 1f)
            val action = compose.onNodeWithTag(actionTag)
            if (scrollToAction) action.performScrollTo()
            val bounds = action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$actionTag bounds $bounds outside $content", bounds.width > 0 && bounds.height > 0 && content.contains(bounds.center))
            compose.onNodeWithContentDescription("${app.getString(R.string.tab_mount)} status").performScrollTo().assertIsDisplayed().assertHasClickAction()
        }
        val closeDevice = compose.onNodeWithContentDescription(app.getString(R.string.close))
        fun openDevice() {
            compose.onNodeWithContentDescription("${app.getString(R.string.camera)} status").performScrollTo().performClick()
            closeDevice.assertIsDisplayed()
        }
        fun closeDeviceWithSystemBack() {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(app.getString(R.string.close)).fetchSemanticsNodes().isEmpty()
            }
            closeDevice.assertDoesNotExist()
            checkWorkspace()
        }
        rotateWorkspaceWindow(landscape = false)
        checkWorkspace()
        openDevice()
        checkDeviceScrimCoversWorkspace()
        closeDeviceWithSystemBack()
        openDevice()
        rotateWorkspaceWindow(landscape = true)
        closeDevice.assertIsDisplayed()
        checkDeviceScrimCoversWorkspace()
        closeDeviceWithSystemBack()
        compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.settings)).assertIsDisplayed()
        rotateWorkspaceWindow(landscape = false)
        compose.onNodeWithText(app.getString(R.string.settings)).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.settings)).fetchSemanticsNodes().isEmpty()
        }
        checkWorkspace()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun starPreparationAndPolarReturnOneLevelAtATime() {
        openPolarFromSky()
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertDoesNotExist()
        systemBack()
        workspace("STAR_MAP").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
        systemBack()
        workspace("CAPTURE").assertIsSelected()
    }

    @Test fun nativeMapCanConfigureTheSameOpticalSetupWithoutStellarium() {
        org.junit.Assume.assumeFalse(BuildConfig.STELLARIUM_ENABLED)
        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(R.string.wf_optics_title)).assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertDoesNotExist()
        workspace("STAR_MAP").assertIsSelected()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
    }

    @Test fun pointingWizardConfiguresItsPrimaryTerminalInPlaceAndBackKeepsWizardContext() {
        prepareUnconfirmedPhoneEyepiece()
        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(if (BuildConfig.STELLARIUM_ENABLED)
            R.string.wf_star_map_preparation else R.string.wf_preparation)).performClick()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).performClick()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).assertIsDisplayed()
        val setup = compose.onNodeWithTag("pointing-blocker-MAIN_OPTICS")
        setup.performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertIsDisplayed()
        compose.onNode(hasText(app.getString(R.string.star_map_train_secondary)) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).assertIsDisplayed()
        compose.onNodeWithTag("pointing-source").performScrollTo().assertIsDisplayed()
        captureWorkflowEvidence("pointing-camera-setup")
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
    }

    @Test fun phoneEyepieceOpticsConfirmationClearsItsBlockerThroughTheActualShellAndViewModel() {
        prepareUnconfirmedPhoneEyepiece()
        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(if (BuildConfig.STELLARIUM_ENABLED)
            R.string.wf_star_map_preparation else R.string.wf_preparation)).performClick()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).performClick()
        compose.onNodeWithText(app.getString(R.string.wfp_eyepiece)).assertIsSelected()
        compose.onNodeWithTag("pointing-locked").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithTag("pointing-blocker-MAIN_OPTICS").performScrollTo().assertIsDisplayed()
        // This selected path does not need an external reference camera or ASTAP database.
        compose.onNodeWithTag("pointing-blocker-MAIN_CAMERA").assertDoesNotExist()
        compose.onNodeWithTag("pointing-blocker-DATABASE").assertDoesNotExist()
        captureWorkflowEvidence("pointing-blockers")
        compose.onNodeWithTag("pointing-options").performScrollTo().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.wfc_collapsed)))
        compose.onNodeWithTag("pointing-options-arrow", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("pointing-options").performClick().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.wfc_expanded)))
        compose.onNodeWithTag("pointing-options-arrow", useUnmergedTree = true).assertIsDisplayed()
        captureWorkflowEvidence("pointing-advanced-expanded")
        compose.onNodeWithTag("pointing-options").performClick()
        compose.onNodeWithTag("pointing-blocker-MAIN_OPTICS").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.wf_optics_use_setup)).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(app.getString(R.string.fov_simulator_title)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).assertIsDisplayed()
        compose.onNodeWithTag("pointing-blocker-MAIN_OPTICS").assertDoesNotExist()
        compose.onNodeWithTag("pointing-blocker-MAIN_CAMERA").assertDoesNotExist()
        compose.onNodeWithTag("pointing-blocker-DATABASE").assertDoesNotExist()
        compose.runOnIdle {
            val optics = vm.pointingOpticsConfiguration()
            assertTrue(OpticsTrainId.PRIMARY in optics.confirmedTrains)
            assertNotNull(optics.verificationField(PointingOpticsSelection(OpticsTrainId.PRIMARY, PointingOpticsEndpoint.EYEPIECE)))
            assertFalse(vm.connectionState.value is ConnectionState.Connected)
            assertFalse(vm.mountPointingCapabilities.value.goto)
        }
        // The emulator has no guaranteed manual phone lens; do not invent camera capabilities
        // or claim that clearing this optical blocker satisfies every acquisition prerequisite.
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
    }

    @Test fun settingsCoverPolarAndBackPreservesUnsavedFieldWithoutHiddenBackHandlerWinning() {
        openPolarFromSky()
        val latitude = hasSetTextAction() and hasText(app.getString(R.string.latitude_deg))
        compose.onNode(latitude).performScrollTo().performTextReplacement("31.234")
        // Latitude changes above do not write the persistent setting until the workflow acts.
        hideKeyboard()
        compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.settings)).assertIsDisplayed()
        systemBack()
        compose.onNode(latitude).assertTextContains("31.234")
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
    }

    @Test fun polarDraftSurvivesWorkspaceSwitchAndSavedShellRestoration() {
        openPolarFromSky()
        val latitude = hasSetTextAction() and hasText(app.getString(R.string.latitude_deg))
        compose.onNode(latitude).performScrollTo().performTextReplacement("31.234")
        hideKeyboard()
        selectWorkspace("CAPTURE")
        selectWorkspace("STAR_MAP")
        compose.onNode(latitude).performScrollTo().assertTextContains("31.234")
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        hideKeyboard()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(latitude).performScrollTo().assertTextContains("31.234")
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
    }

    @Test fun deviceDraftGuardsWorkspaceRailKeepsPendingExitOnRestoreAndRemainsUsableAfterDiscard() {
        compose.runOnIdle {
            setFlow(vm.cameraManager, "_connectionState", ConnectionState.Connected(CameraInfo("WF draft camera", "ui-fixture", 1280, 960, 16)))
            setFlow(vm, "_gainCapability", GainCapability(min = 0f, max = 100f, defaultValue = 0f))
        }
        selectWorkspace("EQUIPMENT")
        compose.onNodeWithTag("equipment-camera").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.wf_device_settings)).performScrollTo().performClick()
        val originalGain = compose.onNodeWithTag("device-setting-gain").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        compose.onNodeWithTag("device-setting-gain").performScrollTo().performTextReplacement("42")
        hideKeyboard()
        workspace("CAPTURE").performClick()
        compose.onNodeWithText(app.getString(R.string.wf_edit_unsaved_title)).assertIsDisplayed()
        workspace("EQUIPMENT").assertIsSelected()
        compose.onNodeWithText(app.getString(R.string.wf_edit_keep)).performClick()
        compose.onNodeWithTag("device-setting-gain").assertTextContains("42")
        workspace("CAPTURE").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(app.getString(R.string.wf_edit_unsaved_title)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.wf_edit_discard)).performClick()
        workspace("CAPTURE").assertIsSelected()
        selectWorkspace("EQUIPMENT")
        compose.onNodeWithTag("device-setting-gain").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("device-setting-gain").assertTextContains(originalGain)
    }

    @Test fun settingsBackReturnsToEachOriginatingWorkspace() {
        listOf("CAPTURE", "MEDIA", "EQUIPMENT", "STAR_MAP").forEach { key ->
            selectWorkspace(key)
            compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()
            compose.onNodeWithText(app.getString(R.string.settings)).assertIsDisplayed()
            systemBack()
            workspace(key).assertIsDisplayed().assertIsSelected()
            assertFalse(compose.activity.isFinishing)
        }
    }

    @Test fun savedStateRestoresPolarInputDraftUnderSettingsAndKeepsItsParentStack() {
        openPolarFromSky()
        val latitude = hasSetTextAction() and hasText(app.getString(R.string.latitude_deg))
        val longitude = hasSetTextAction() and hasText(app.getString(R.string.longitude_deg))
        compose.onNode(latitude).performScrollTo().performTextReplacement("31.234")
        compose.onNode(longitude).performTextReplacement("121.765")
        hideKeyboard()
        compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText(app.getString(R.string.settings)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        compose.onNode(latitude).assertTextContains("31.234")
        compose.onNode(longitude).assertTextContains("121.765")
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
        systemBack()
        workspace("STAR_MAP").assertIsSelected()
        // Saved input and navigation do not restore a motor task or a scientific solve result.
        assertFalse(vm.mountMotionState.value.showsGlobalStop)
    }

    @Test fun polarDraftAndParentSurviveARealPortraitToLandscapeConfigurationChange() {
        openPolarFromSky()
        val latitude = hasSetTextAction() and hasText(app.getString(R.string.latitude_deg))
        compose.onNode(latitude).performScrollTo().performTextReplacement("32.456")
        hideKeyboard()
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        compose.onNode(latitude).assertTextContains("32.456")
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.wf_preparation)).assertIsDisplayed()
        systemBack()
        workspace("STAR_MAP").assertIsSelected()
    }

    @Test fun filterAndFocuserStatusOpenTargetedSheetAndKeepImagesWorkspace() {
        selectWorkspace("MEDIA")
        listOf(R.string.filter_wheel, R.string.focuser).forEach { resource ->
            compose.onNodeWithContentDescription("${app.getString(resource)} status")
                .performScrollTo().performClick()
            compose.onNodeWithContentDescription(app.getString(R.string.close)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.wf_device_connect_hint)).assertIsDisplayed()
            // A disconnected device shows only its own connection action and no all-device tabs.
            workspace("EQUIPMENT").assertIsNotSelected()
            compose.onNodeWithText(app.getString(R.string.device_connections)).assertDoesNotExist()
            compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription(app.getString(R.string.close)).fetchSemanticsNodes().isEmpty()
            }
            workspace("MEDIA").assertIsSelected()
            compose.onNodeWithText(app.getString(R.string.media_library_title)).assertIsDisplayed()
        }
    }

    @Test fun mediaRootHasNoUpAndTrashSystemBackReturnsToListBeforeCapture() {
        selectWorkspace("MEDIA")
        compose.onNodeWithText(app.getString(R.string.media_library_title)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertDoesNotExist()
        compose.onNodeWithTag("media-library-more").performClick()
        compose.onNodeWithText(app.getString(R.string.trash)).performClick()
        compose.onNodeWithText(app.getString(R.string.trash)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.media_library_title)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertDoesNotExist()
        workspace("MEDIA").assertIsSelected()
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun coveredEaaRetainsExpandedDetailsGroupAndReturnsToCapture() {
        compose.runOnIdle { vm.stacking.open(StackMode.LIVE) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(app.getString(R.string.stack_show_details)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(app.getString(R.string.stack_show_details)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.stack_hide_details)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.settings)).performClick()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.stack_hide_details)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.stack_show_details)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.stack_live)).assertIsDisplayed()
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        compose.runOnIdle { assertNull(vm.stacking.destination.value) }
    }

    @Test fun noMountTargetCatalogCanEnterCalibrationAndReturnToTheSameTargetInBothMapBuilds() {
        selectWorkspace("STAR_MAP")
        if (BuildConfig.STELLARIUM_ENABLED) {
            compose.onNodeWithText(app.getString(R.string.target_library_title)).performClick()
        }
        compose.onNode(hasSetTextAction() and hasText(app.getString(R.string.target_library_search)))
            .performTextReplacement("M42")
        hideKeyboard()
        val orion = hasText("M 42 ·", substring = true)
        val guideToOrion = hasText(app.getString(R.string.target_library_guide)) and hasAnyAncestor(orion)
        compose.waitUntil(15_000) {
            compose.onAllNodes(guideToOrion).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(guideToOrion).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("push-settings").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("push-settings").assertIsDisplayed().performClick()
        compose.onNode(hasText(app.getString(R.string.wf_push_calibrate)) and hasClickAction())
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("pointing-source").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("pointing-source").performScrollTo().assertIsDisplayed()
        systemBack()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("push-task-target").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("push-task-target").assertTextContains("M 42", substring = true).assertIsDisplayed()
        systemBack()
        if (BuildConfig.STELLARIUM_ENABLED) {
            compose.onNode(hasSetTextAction() and hasText(app.getString(R.string.target_library_search))).assertTextContains("M42")
            systemBack()
        }
        workspace("STAR_MAP").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun disconnectedCameraOpensSkyGuideAndKeepsTheChosenStarUntilChanged() {
        prepareUnconfirmedPhoneEyepiece()
        fun openFromCapture() {
            compose.onNodeWithTag("capture-open-sky-guide").performScrollTo().assertIsDisplayed().performClick()
            workspace("STAR_MAP").assertIsSelected()
        }
        fun pick(query: String, catalogName: String, action: Int) {
            compose.onNodeWithText(app.getString(action)).performClick()
            compose.onNode(hasSetTextAction() and hasText(app.getString(R.string.target_library_search)))
                .performTextReplacement(query)
            hideKeyboard()
            val result = hasText(catalogName, substring = true)
            val guide = hasText(app.getString(R.string.target_library_guide)) and hasAnyAncestor(result)
            compose.waitUntil(15_000) { compose.onAllNodes(guide).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(guide).performScrollTo().performClick()
            compose.onNodeWithTag("push-task-target").assertTextContains(catalogName, substring = true)
        }
        openFromCapture()
        compose.onNodeWithTag("push-task-target").assertTextContains(app.getString(R.string.sse_instrument_title))
        pick("Sirius", "Sirius ·", R.string.push_to_pick_target)
        selectWorkspace("CAPTURE")
        openFromCapture()
        compose.onNodeWithTag("push-task-target").assertTextContains("Sirius ·", substring = true)
        pick("M42", "M 42 ·", R.string.push_to_change_target)
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        openFromCapture()
        compose.onNodeWithTag("push-task-target").assertTextContains("M 42 ·", substring = true)
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        workspace("CAPTURE").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
    }

    @Test fun returningFromBorrowedSkyGuideKeepsTheOriginalSkyTask() {
        prepareUnconfirmedPhoneEyepiece()
        selectWorkspace("STAR_MAP")
        compose.onNodeWithTag("sky-open-push-to").performClick()
        compose.onNodeWithTag("push-settings").performClick()
        selectWorkspace("CAPTURE")
        compose.onNodeWithTag("capture-open-sky-guide").performScrollTo().performClick()
        workspace("STAR_MAP").assertIsSelected()
        compose.onNode(hasText(app.getString(R.string.wf_push_calibrate)) and hasClickAction())
            .performScrollTo().assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag("push-settings").assertIsDisplayed()
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        selectWorkspace("STAR_MAP")
        compose.onNodeWithTag("push-settings").assertIsDisplayed()
        systemBack()
        workspace("STAR_MAP").assertIsSelected()
        compose.onNodeWithTag("push-settings").assertDoesNotExist()
    }

    @Test fun emptyStarMapCanOpenPushToAndCancelTargetChoiceWithoutChangingWorkspace() {
        selectWorkspace("STAR_MAP")
        compose.onNodeWithTag("sky-open-push-to").performClick()
        compose.onNodeWithTag("push-task-target").assertTextContains(app.getString(R.string.sse_instrument_title))
        compose.onNodeWithText(app.getString(R.string.push_to_pick_target)).performClick()
        compose.onNode(hasSetTextAction() and hasText(app.getString(R.string.target_library_search))).assertExists()
        systemBack()
        compose.onNodeWithTag("push-settings").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        workspace("STAR_MAP").assertIsSelected()
    }

    @Test fun preparationAndDeviceSheetRemainOperableInRedModeAtTwoHundredPercentFonts() {
        compose.runOnIdle { fontScale.value = 2f; redNight.value = true }
        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(if (BuildConfig.STELLARIUM_ENABLED)
            R.string.wf_star_map_preparation else R.string.wf_preparation)).assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.wf_pointing_setup)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertIsDisplayed().performClick()
        workspace("STAR_MAP").assertIsSelected()

        compose.onNodeWithContentDescription("${app.getString(R.string.focuser)} status")
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription(app.getString(R.string.close)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.scan)).performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.wf_device_connect_hint)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.close)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(app.getString(R.string.close)).fetchSemanticsNodes().isEmpty()
        }
        workspace("STAR_MAP").assertIsSelected()
    }

    private fun workspace(key: String) = compose.onNodeWithTag("workspace-$key")

    @Test fun offlineSolveAndDatabaseRemainReachableFromMediaAndSkyWithTheirOwnBackPath() {
        selectWorkspace("MEDIA")
        compose.onNodeWithTag("media-library-more").performClick()
        compose.onNodeWithTag("media-plate-solve").performClick()
        assertGradedDatabaseChoices()
        compose.onNodeWithTag("solve-database-D50").performClick().assertIsSelected()
        // Selecting a tier is local; these navigation tests do not download or delete data.
        systemBack()
        workspace("MEDIA").assertIsSelected()
        compose.onNodeWithTag("media-import").assertIsDisplayed()

        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(if (BuildConfig.STELLARIUM_ENABLED)
            R.string.wf_star_map_preparation else R.string.wf_preparation)).performClick()
        compose.onNodeWithText(app.getString(R.string.solve_and_offline_database)).performClick()
        assertGradedDatabaseChoices()
        systemBack()
        compose.onNodeWithText(app.getString(R.string.solve_and_offline_database)).assertIsDisplayed()
        systemBack()
        workspace("STAR_MAP").assertIsSelected()
    }

    @Test fun captureOverflowKeepsOfflineSolvingAvailableWithoutCamera() {
        compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).performClick()
        compose.onNodeWithText(app.getString(R.string.plate_solve)).performClick()
        assertGradedDatabaseChoices()
        systemBack()
        workspace("CAPTURE").assertIsSelected()
        compose.onNodeWithContentDescription(app.getString(R.string.camera_preview_tools)).assertIsDisplayed()
    }

    private fun assertGradedDatabaseChoices() {
        compose.onNodeWithText(app.getString(R.string.astap_database)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("solve-database-D20").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("solve-database-D50").performScrollTo().assertIsDisplayed()
    }

    @Test fun restoredToolsHubOpensSharedTasksAndReturnsToTools() {
        selectWorkspace("TOOLS")
        compose.onNodeWithContentDescription(app.getString(R.string.back)).assertDoesNotExist()
        captureWorkflowEvidence("tools-hub")
        compose.onNodeWithTag("tool-plate_solve").performScrollTo().performClick()
        assertGradedDatabaseChoices()
        systemBack()
        workspace("TOOLS").assertIsSelected()
        compose.onNodeWithTag("tool-post_stack").performScrollTo().performClick()
        compose.onNodeWithTag("stack-target-DEEP_SKY").performClick().assertIsSelected()
        compose.runOnIdle { org.junit.Assert.assertEquals(StackTarget.DEEP_SKY, vm.stacking.offlineTarget.value) }
        systemBack()
        compose.onNodeWithTag("tool-live_stack").performScrollTo().performClick()
        compose.onNodeWithTag("stack-target-PLANETARY").performClick().assertIsSelected()
        systemBack()
        compose.onNodeWithTag("tool-polar").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.three_point_polar_alignment)).assertIsDisplayed()
        systemBack()
        compose.onNodeWithTag("tool-player").performScrollTo().performClick()
        systemBack()
        workspace("TOOLS").assertIsSelected()
        compose.onNodeWithTag("tool-guide").performScrollTo().assertIsDisplayed()
        if (!com.indigo.mobileobservatory.sequence.SequenceFeature.ENABLED) {
            compose.onNodeWithTag("tool-sequence").assertDoesNotExist()
        }
        restoration.emulateSavedInstanceStateRestore()
        workspace("TOOLS").assertIsSelected()
        systemBack()
        workspace("CAPTURE").assertIsSelected()
    }

    @Test fun sequenceRunsFromToolsAndSavesEveryRequestedFrame() {
        org.junit.Assume.assumeTrue(BuildConfig.EMULATOR_TEST && BuildConfig.SEQUENCE_ENABLED)
        val runtime = vm.sequenceRuntime
        val title = "SequenceAcceptance-${System.currentTimeMillis()}"
        compose.runOnIdle {
            runtime.updateDraft(runtime.draft.value.copy(title = title, guideBefore = true,
                ditherEvery = 1, endStopGuide = true, rows = listOf(
                    com.indigo.mobileobservatory.sequence.SimpleExposureRow("Ha", 0.5, 180, 10, 2, 2, 2))))
        }
        selectWorkspace("TOOLS")
        compose.onNodeWithTag("tool-sequence").performScrollTo().performClick()
        val start = hasText(app.getString(R.string.sequence_start)) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(start).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(start).assertIsDisplayed().performClick()
        compose.waitUntil(30_000) { runtime.state.value.phase == com.indigo.mobileobservatory.sequence.SequencePhase.Completed }
        org.junit.Assert.assertEquals(2, runtime.state.value.framesDone)
        assertNull(runtime.state.value.message)
        assertFalse(vm.virtualSequenceStatus.value!!.guiding)
        val session = File(app.getExternalFilesDir("captures"), "Sequences").listFiles()!!.single { it.name.startsWith(title) }
        val json = org.json.JSONObject(File(session, "session.json").readText())
        org.junit.Assert.assertEquals("Completed", json.getString("phase"))
        val names = runtime.frames.value.map { it.name }
        org.junit.Assert.assertEquals(2, names.toSet().size)
        org.junit.Assert.assertEquals(names, (0..1).map { json.getJSONArray("frames").getJSONObject(it).getString("name") })
        names.forEach { name ->
            val file = File(session, name)
            val header = file.inputStream().use { input ->
                val bytes = ByteArray(2880)
                java.io.DataInputStream(input).readFully(bytes)
                bytes.toString(Charsets.US_ASCII)
            }
            assertTrue(header.contains("FILTER  = 'Ha'"))
            assertTrue(header.contains("XBINNING=                    2"))
            assertTrue(header.contains("IMAGETYP= 'LIGHT'"))
            org.junit.Assert.assertEquals(0L, file.length() % 2880)
        }
        systemBack()
        workspace("TOOLS").assertIsSelected()
    }

    @Test fun restoredSequenceRequiresConfirmationBeforeRepeatingEquipmentActions() {
        org.junit.Assume.assumeTrue(BuildConfig.EMULATOR_TEST && BuildConfig.SEQUENCE_ENABLED)
        val runtime = vm.sequenceRuntime
        val sessions = File(app.getExternalFilesDir("captures"), "Sequences").apply { mkdirs() }
        val checkpoint = java.nio.file.Files.createTempDirectory(sessions.toPath(), "ui-interrupted-").toFile()
        try {
            val root = com.indigo.mobileobservatory.sequence.emptyAdvancedSequence("Interrupted UI run")
            val manifest = org.json.JSONObject().put("phase", "Running")
                .put("sequence", org.json.JSONObject(root.toJson()))
                .put("frames", org.json.JSONArray()).put("autofocus", org.json.JSONArray())
            File(checkpoint, "session.json").writeText(manifest.toString())
            selectWorkspace("TOOLS")
            compose.onNodeWithTag("tool-sequence").performScrollTo().performClick()
            compose.waitUntil(10_000) { runtime.state.value.phase == com.indigo.mobileobservatory.sequence.SequencePhase.Interrupted }
            compose.onNodeWithText(app.getString(R.string.sequence_interrupted)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.sequence_edit)).performClick()
            compose.onNodeWithTag("sequence_start_plan").assertIsDisplayed().performClick()
            compose.onNodeWithText(app.getString(R.string.seq_restart_title)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
            compose.runOnIdle {
                assertFalse(runtime.running())
                org.junit.Assert.assertEquals(com.indigo.mobileobservatory.sequence.SequencePhase.Interrupted, runtime.state.value.phase)
            }
        } finally {
            checkpoint.deleteRecursively()
        }
    }

    @Test fun sequenceAdapterRejectsPreviewOnlyCameraAndAwaitsVirtualMount() {
        org.junit.Assume.assumeTrue(BuildConfig.EMULATOR_TEST)
        compose.runOnIdle { vm.startVirtualObservation() }
        compose.waitUntil(20_000) { vm.connectionState.value is ConnectionState.Connected }
        val directory = File(app.cacheDir, "sequence-camera-${System.nanoTime()}")
        val adapter = com.indigo.mobileobservatory.ui.viewmodel.CameraSequenceHardware(vm)
        try {
            kotlinx.coroutines.runBlocking {
                val failure = runCatching { adapter.takeExposure(0.5, 100, -1, directory, 1, "LIGHT") }.exceptionOrNull()
                assertTrue(failure is com.indigo.mobileobservatory.sequence.DeviceUnavailable)
                assertTrue(directory.listFiles().isNullOrEmpty())
                compose.waitUntil(20_000) { vm.mountCoordinates.value != null &&
                    vm.mountConnectionState.value is com.indigo.mobileobservatory.mount.MountConnectionState.Connected }
                val target = requireNotNull(vm.mountCoordinates.value)
                val (ra, dec) = com.indigo.mobileobservatory.astro.EquatorialEpoch.toJnowHours(
                    target.raHours, target.decDeg, "J2000")
                adapter.slew(target.raHours, target.decDeg)
                val actual = requireNotNull(vm.mountCoordinates.value)
                val separation = com.indigo.mobileobservatory.mount.PrecisionGotoMath.angularSeparationDeg(
                    actual, com.indigo.mobileobservatory.mount.MountCoordinates(ra, dec))
                assertTrue("GOTO error $separation deg", separation < 0.2)

            }
        } finally {
            compose.runOnIdle { vm.stopVirtualObservation() }
            directory.deleteRecursively()
        }
    }

    private fun captureWorkflowEvidence(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val file = File(app.getExternalFilesDir(null), "workflow-ui-evidence/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun isPointingPreference(key: String) = key.startsWith("star_map_") ||
        key.startsWith("pointing_") || key == StarMapOpticsPrefs.PLATE_FOCAL_LENGTH_MM

    /** Only optical choices are seeded; hardware state remains that of the real emulator. */
    private fun prepareUnconfirmedPhoneEyepiece() {
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        savedPointingPreferences = prefs.all.filterKeys(::isPointingPreference)
        val current = PointingOpticsConfiguration.load(AndroidOpticsPrefs(prefs))
        val snapshot = StarMapOpticsPrefs.snapshot(OpticsTrainConfig(OpticsTrainId.PRIMARY, FovInstrumentMode.EYEPIECE),
            current.secondary, StarMapOpticsPrefs.loadActive(AndroidOpticsPrefs(prefs)),
            prefs.getBoolean(StarMapOpticsPrefs.SHOW_OVERLAY, true))
        val edit = prefs.edit()
        snapshot.strings.forEach { (key, value) -> edit.putString(key, value) }
        snapshot.bools.forEach { (key, value) -> edit.putBoolean(key, value) }
        edit.remove(UserOpticsCatalog.TELESCOPES_KEY).remove(UserOpticsCatalog.EYEPIECES_KEY)
            .putBoolean(PointingOpticsConfiguration.confirmationKey(OpticsTrainId.PRIMARY), false)
            .putString("pointing_camera_source", "PHONE").commit()
        compose.waitForIdle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setFlow(owner: Any, name: String, value: T) {
        (owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as MutableStateFlow<T>).value = value
    }

    private fun selectWorkspace(key: String) {
        workspace(key).performClick()
        workspace(key).assertIsSelected()
    }

    private fun openPolarFromSky() {
        selectWorkspace("STAR_MAP")
        compose.onNodeWithText(app.getString(if (BuildConfig.STELLARIUM_ENABLED)
            R.string.wf_star_map_preparation else R.string.wf_preparation)).performClick()
        compose.onNodeWithText(app.getString(R.string.polar_alignment)).performClick()
    }

    private fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun hideKeyboard() {
        compose.runOnUiThread {
            (compose.activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(compose.activity.window.decorView.windowToken, 0)
            compose.activity.currentFocus?.clearFocus()
        }
        compose.waitForIdle()
    }
}
