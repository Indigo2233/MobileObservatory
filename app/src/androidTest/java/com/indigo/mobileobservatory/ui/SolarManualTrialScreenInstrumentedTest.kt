package com.indigo.mobileobservatory.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.ui.screens.SolarScanScreen
import com.indigo.mobileobservatory.ui.screens.SolarTab
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SolarManualTrialScreenInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()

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
                prepare.performScrollTo().assertIsEnabled().performClick()
                record.assertIsDisplayed().assertIsEnabled()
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
}
