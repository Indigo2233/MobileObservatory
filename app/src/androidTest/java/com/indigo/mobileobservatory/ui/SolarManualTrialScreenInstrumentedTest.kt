package com.indigo.mobileobservatory.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.solar.SolarLineSeed
import com.indigo.mobileobservatory.solar.SolarRoi
import com.indigo.mobileobservatory.solar.SolarScanConfiguration
import com.indigo.mobileobservatory.solar.SolarScanEndpoint
import com.indigo.mobileobservatory.solar.SolarScanTaskRecord
import com.indigo.mobileobservatory.solar.SolarSourcePolicy
import com.indigo.mobileobservatory.solar.SolarReconstructionSettings
import com.indigo.mobileobservatory.ui.screens.SolarHistoryTab
import com.indigo.mobileobservatory.ui.screens.SolarScanScreen
import com.indigo.mobileobservatory.ui.screens.SolarTab
import com.indigo.mobileobservatory.ui.screens.SpectrumPreview
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanUiState
import com.indigo.mobileobservatory.ui.viewmodel.SolarHistoryAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SolarManualTrialScreenInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()

    @Test fun offlineDemoUsesTheScanControlsWithoutStartingHardware() {
        val app = compose.activity.application as Application
        val store = ViewModelStore()
        val provider = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
        try {
            compose.setContent {
                MobileObservatoryTheme {
                    SolarScanScreen(
                        provider[SolarScanViewModel::class.java], provider[CameraViewModel::class.java],
                        onBack = {}, onOpenResult = {}, selectedTab = SolarTab.HARDWARE, onTabSelected = {}
                    )
                }
            }
            compose.onNodeWithText(app.getString(R.string.solar_demo_open)).performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.solar_trial_prepare)).performScrollTo().performClick()
            val north = compose.onNodeWithContentDescription(app.getString(R.string.move_north))
            val south = compose.onNodeWithContentDescription(app.getString(R.string.move_south))
            val record = compose.onNodeWithText(app.getString(R.string.solar_trial_record_ser))
            north.assertIsDisplayed()
            south.assertIsDisplayed()
            val bounds = record.getUnclippedBoundsInRoot()
            compose.onNodeWithContentDescription(app.getString(R.string.solar_hide_direction_pad)).performClick()
            north.assertDoesNotExist()
            org.junit.Assert.assertEquals(bounds, record.getUnclippedBoundsInRoot())
            compose.onNodeWithContentDescription(app.getString(R.string.solar_show_direction_pad)).performClick()
            record.assertIsEnabled().performClick()
            north.assertDoesNotExist()
            south.assertDoesNotExist()
            compose.onNodeWithContentDescription(app.getString(R.string.move_east)).assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.move_west)).assertIsDisplayed()
            compose.runOnIdle {
                check(!provider[CameraViewModel::class.java].isRecording.value)
                check(!provider[SolarScanViewModel::class.java].state.value.hardwareActive)
            }
            compose.onNodeWithText(app.getString(R.string.solar_trial_finish_recording)).performClick()
            record.assertDoesNotExist()
            compose.onNodeWithTag("solar-timed-trial-options").performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.solar_hardware_west)).performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.solar_hardware_finish)).performScrollTo().performClick()
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    @Test fun openingAndLeavingManualPreparationKeepsTheLivePreviewWithoutRecording() {
        val app = compose.activity.application as Application
        val store = ViewModelStore()
        val provider = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
        lateinit var camera: CameraViewModel
        lateinit var solar: SolarScanViewModel
        compose.runOnUiThread {
            camera = provider[CameraViewModel::class.java]
            solar = provider[SolarScanViewModel::class.java]
            camera.startSimulatedCamera()
        }
        try {
            compose.setContent {
                MobileObservatoryTheme {
                    SolarScanScreen(
                        viewModel = solar, camera = camera, selectedTab = SolarTab.HARDWARE,
                        onBack = { error("Preparation should return to the trial choices") },
                        onOpenResult = {}, onTabSelected = {}
                    )
                }
            }
            compose.waitUntil(20_000) {
                camera.connectionState.value is ConnectionState.Connected && camera.previewBitmap.value != null
            }
            val prepare = compose.onNodeWithText(app.getString(R.string.solar_trial_prepare))
            val record = compose.onNodeWithText(app.getString(R.string.solar_trial_record_ser))
            repeat(3) {
                val preview = compose.onNodeWithTag("solar-live-preview")
                prepare.performScrollTo().assertIsEnabled().performClick()
                record.assertIsDisplayed().assertIsEnabled()
                preview.assertIsDisplayed()
                compose.onNodeWithContentDescription(app.getString(R.string.fit_to_view)).performClick()
                compose.runOnIdle {
                    check(solar.state.value.manualTrialPreparing)
                    check(camera.previewBitmap.value != null)
                    check(!camera.isRecording.value)
                }
                compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
                record.assertDoesNotExist()
            }
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    @Test fun reconstructionDialogsLeaveThePrimaryActionInPlace() {
        val app = compose.activity.application as Application
        val store = ViewModelStore()
        val provider = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
        try {
            compose.setContent {
                MobileObservatoryTheme {
                    SolarScanScreen(
                        provider[SolarScanViewModel::class.java], provider[CameraViewModel::class.java],
                        onBack = {}, onOpenResult = {}, selectedTab = SolarTab.RECONSTRUCT, onTabSelected = {}
                    )
                }
            }
            val action = compose.onNodeWithTag("solar-reconstruct-action")
            val position = action.getUnclippedBoundsInRoot()
            for (label in listOf(R.string.solar_choose_ser, R.string.solar_reconstruction_options)) {
                compose.onNodeWithText(app.getString(label)).performScrollTo().performClick()
                compose.onNodeWithText(app.getString(R.string.close)).performClick()
                org.junit.Assert.assertEquals(position, action.getUnclippedBoundsInRoot())
            }
            compose.onNodeWithText(app.getString(R.string.solar_history)).performClick()
            compose.onNodeWithTag("solar-history-list").assertIsDisplayed()
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    @Test fun spectrumZoomResetKeepsTheViewportAndSelectedLine() {
        val app = compose.activity.application
        val sample = Bitmap.createBitmap(80, 30, Bitmap.Config.ARGB_8888)
        var selected: SolarLineSeed? = null
        val state = SolarScanUiState(
            configuration = SolarScanConfiguration(SolarScanEndpoint(10.0, 0.0), SolarScanEndpoint(11.0, 0.0),
                roi = SolarRoi(0, 0, 80, 30)),
            preview = sample
        )
        compose.setContent { MobileObservatoryTheme { SpectrumPreview(state, true) { selected = it } } }
        val view = compose.onNodeWithTag("solar-spectrum-preview")
        val bounds = view.getUnclippedBoundsInRoot()
        view.performTouchInput { click(center) }
        compose.runOnIdle { org.junit.Assert.assertEquals(SolarLineSeed(40, 15), selected) }
        val atFit = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100%")
        view.performTouchInput {
            pinch(center - Offset(24f, 0f), center + Offset(24f, 0f),
                center - Offset(85f, 0f), center + Offset(85f, 0f))
        }
        view.assert(!atFit)
        compose.onNodeWithContentDescription(app.getString(R.string.fit_to_view)).performClick()
        view.assert(atFit)
        org.junit.Assert.assertEquals(bounds, view.getUnclippedBoundsInRoot())
        compose.runOnIdle { org.junit.Assert.assertEquals(SolarLineSeed(40, 15), selected) }
    }

    @Test fun clearingHistoryRequiresConfirmationAndCanBeUndoneFromTrash() {
        val app = compose.activity.application
        val configuration = SolarScanConfiguration(
            SolarScanEndpoint(10.0, 0.0), SolarScanEndpoint(11.0, 0.0), roi = SolarRoi(0, 0, 80, 30)
        )
        val entry = SolarScanTaskRecord(
            id = "solar-history-ui", createdAtUtc = "2026-12-02T03:22:00Z", completedAtUtc = null,
            title = "Sun spectrum", configuration = configuration, analysis = null,
            reconstructionSettings = SolarReconstructionSettings(), legs = emptyList(),
            sourcePolicy = SolarSourcePolicy.KEEP, warnings = emptyList(), resultDirectory = app.cacheDir
        )
        val state = mutableStateOf(SolarScanUiState(configuration = configuration, runs = listOf(entry)))
        compose.setContent {
            MobileObservatoryTheme {
                SolarHistoryTab(state.value, onOpenResult = {}) { ids, action ->
                    check(ids == listOf(entry.id))
                    state.value = when (action) {
                        SolarHistoryAction.TRASH -> state.value.copy(runs = emptyList(), trashedRuns = listOf(entry))
                        SolarHistoryAction.RESTORE -> state.value.copy(runs = listOf(entry), trashedRuns = emptyList())
                        SolarHistoryAction.DELETE -> state.value.copy(trashedRuns = emptyList())
                    }
                }
            }
        }
        val trash = app.getString(R.string.media_move_to_trash)
        val title = compose.onNodeWithText(entry.title)
        title.assertIsDisplayed()
        val menu = compose.onNodeWithTag("solar-history-menu-${entry.id}")
        menu.performClick()
        compose.onNodeWithText(trash).performClick()
        compose.runOnIdle { check(state.value.runs == listOf(entry)) }
        compose.onNodeWithTag("solar-history-confirm-trash").assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { check(state.value.runs.isEmpty()) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(entry.title).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(app.getString(R.string.trash)).performClick()
        title.assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.restore)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(entry.title).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        title.assertIsDisplayed()
        menu.performClick()
        compose.onNodeWithText(trash).performClick()
        compose.onNodeWithTag("solar-history-confirm-trash").performClick()
        compose.onNodeWithText(app.getString(R.string.trash)).performClick()
        title.assertIsDisplayed()
        menu.performClick()
        compose.onNodeWithText(app.getString(R.string.solar_history_delete)).performClick()
        compose.runOnIdle { check(state.value.trashedRuns == listOf(entry)) }
        compose.onNodeWithTag("solar-history-confirm-delete").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(entry.title).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { check(state.value.trashedRuns.isEmpty()) }
    }
}
