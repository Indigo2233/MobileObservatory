package com.indigo.mobileobservatory.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.MountSlewRate
import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarSlitModeRecord
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import com.indigo.mobileobservatory.ui.screens.SolarSlitControls
import com.indigo.mobileobservatory.ui.screens.SolarManualTrialControls
import com.indigo.mobileobservatory.ui.screens.SolarSlitRunMode
import com.indigo.mobileobservatory.ui.screens.SolarTrialActions
import com.indigo.mobileobservatory.ui.components.CaptureMountPad
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import java.io.File
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SolarSlitControlsTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun manualTrialIsAvailableBeforeAnyTimedTrialAndAfterARateMismatch() {
        val directions = mutableListOf<MountDirection>()
        var blocker by mutableStateOf<Int?>(R.string.solar_trial_camera_required)
        var failure by mutableStateOf<String?>(null)
        var timedExpanded by mutableStateOf(false)
        var manualPrepares = 0
        compose.setContent {
            Column {
                SolarTrialActions(manualBlocker = blocker, timedBlocker = blocker, failure = failure,
                    timedExpanded = timedExpanded, onToggleTimed = { timedExpanded = !timedExpanded },
                    onTrial = { directions += it; failure = "Rate mismatch" }, onPrepareManual = { manualPrepares++ })
            }
        }
        val west = compose.onNodeWithText(context.getString(R.string.solar_hardware_west))
        val east = compose.onNodeWithText(context.getString(R.string.solar_hardware_east))
        val manual = compose.onNodeWithText(context.getString(R.string.solar_trial_prepare))
        val timed = compose.onNodeWithTag("solar-timed-trial-options")
        west.assertDoesNotExist()
        east.assertDoesNotExist()
        manual.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.solar_trial_camera_required)).assertIsDisplayed()
        compose.runOnIdle { blocker = null }
        timed.performClick()
        compose.onNodeWithText(context.getString(R.string.solar_trial_timed_hint)).assertIsDisplayed()
        west.performClick()
        compose.onNodeWithText("Rate mismatch").assertIsDisplayed()
        east.performClick()
        manual.performClick()
        compose.runOnIdle {
            assertEquals(listOf(MountDirection.WEST, MountDirection.EAST), directions)
            assertEquals(1, manualPrepares)
        }
    }

    @Test fun manualTrialPositionsBeforeRecordingAndBlocksStartWhileAnArrowIsHeld() {
        var preparing by mutableStateOf(false)
        var recording by mutableStateOf(false)
        var moving by mutableStateOf(false)
        var starts = 0
        var finishes = 0
        val moves = mutableListOf<MountDirection>()
        compose.setContent {
            Column {
                if (preparing) {
                    SolarManualTrialControls(
                        recording = recording,
                        canUseArrows = true,
                        startBlocker = R.string.solar_trial_wait_for_stop.takeIf { moving },
                        onStart = { starts++; recording = true },
                        onFinish = { finishes++; recording = false; preparing = false }
                    ) { raOnly ->
                        CaptureMountPad(MountSlewRate.RATE_16X, true,
                            onMoveStart = { moves += it; moving = true },
                            onMoveStop = { moving = false }, onRateChange = null, raOnly = raOnly)
                    }
                } else {
                    SolarTrialActions(null, null, null, timedExpanded = false, onToggleTimed = {},
                        onTrial = { error("Unexpected timed trial") }, onPrepareManual = { preparing = true })
                }
            }
        }
        val prepare = compose.onNodeWithText(context.getString(R.string.solar_trial_prepare))
        val start = compose.onNodeWithText(context.getString(R.string.solar_trial_record_ser))
        val finish = compose.onNodeWithText(context.getString(R.string.solar_trial_finish_recording))
        val north = compose.onNodeWithTag("capture-mount-north")
        val south = compose.onNodeWithTag("capture-mount-south")
        start.assertDoesNotExist()
        prepare.performClick()
        finish.assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, starts) }
        north.performTouchInput { down(center) }
        start.assertIsNotEnabled()
        north.performTouchInput { up() }
        south.performTouchInput { down(center); up() }
        compose.runOnIdle { assertEquals(0, starts) }
        start.assertIsEnabled().performClick()
        start.assertDoesNotExist()
        north.assertDoesNotExist()
        south.assertDoesNotExist()
        compose.onNodeWithTag("capture-mount-west").assertIsDisplayed()
        compose.onNodeWithTag("capture-mount-east").assertIsDisplayed()
        finish.performClick()
        prepare.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(MountDirection.NORTH, MountDirection.SOUTH), moves)
            assertEquals(1, starts)
            assertEquals(1, finishes)
        }
    }

    @Test fun downgradeShowsActualModeAndKeepsItsReasonAfterLaterMeasurements() {
        val record = SolarSlitModeRecord(SolarSlitMode.AUTO, SolarSlitMode.MONITOR, 2,
            SolarSlitStatus.NO_IMPROVEMENT)
        compose.setContent {
            SolarSlitControls(SolarSlitMode.AUTO,
                listOf(SolarSlitReport(3, SolarScanDirection.A_TO_B, SolarSlitStatus.MONITORING)),
                busy = true, scanning = true, tracking = record) {}
        }
        val heading = context.getString(R.string.solar_slit_selector, context.getString(R.string.solar_slit_monitor))
        compose.onNodeWithText(heading).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.solar_slit_monitor_after_leg, 2)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.solar_slit_no_improvement)).assertIsDisplayed()
    }

    @Test fun oldResultShowsTheSelectionWhenActualModeIsUnknown() {
        compose.setContent { SolarSlitRunMode(SolarSlitModeRecord(SolarSlitMode.AUTO, null), null) }
        val requested = context.getString(R.string.solar_slit_auto)
        compose.onNodeWithText(context.getString(R.string.solar_slit_mode_unrecorded, requested)).assertIsDisplayed()
    }

    @Test fun diagnosticsRemainAvailableDuringScanningAndExplainMissingMeasurements() {
        var mode by mutableStateOf(SolarSlitMode.OFF)
        var scanning by mutableStateOf(false)
        val first = SolarSlitReport(1, SolarScanDirection.A_TO_B, SolarSlitStatus.MONITORING,
            offsetPx = 2.4, samples = 6,
            referencePx = listOf(126.0, 127.3, 128.1, 128.5, 129.1, 129.8, 131.0),
            measuredPx = listOf(128.5, 129.8, 130.4, null, 131.4, 132.1, 133.6))
        val history = listOf(first, SolarSlitReport(2, SolarScanDirection.B_TO_A, SolarSlitStatus.CLIPPED))
        compose.setContent {
            MobileObservatoryTheme {
                Surface {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Column(Modifier.testTag("slit-inspector").padding(12.dp)) {
                            SolarSlitControls(mode, history, busy = scanning, scanning = scanning) { mode = it }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("solar-slit-details").assertDoesNotExist()
        compose.onNodeWithTag("solar-slit-mode").performClick()
        compose.onNodeWithText(context.getString(R.string.solar_slit_monitor)).performClick()
        compose.runOnIdle { scanning = true }
        compose.onNodeWithTag("solar-slit-mode").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.solar_slit_clipped)).assertIsDisplayed()
        compose.onNodeWithTag("solar-slit-details").performClick()
        compose.onNodeWithTag("solar-slit-profile").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.calibration_prev)).performScrollTo().performClick()
        compose.onNodeWithTag("solar-slit-profile").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.solar_slit_points, 6)).assertExists()
        compose.onNodeWithText(context.getString(R.string.solar_slit_clipped)).assertExists()
        if (InstrumentationRegistry.getArguments().getString("captureSlitChart") == "true") {
            val image = compose.onNodeWithTag("slit-inspector").captureToImage().asAndroidBitmap()
            val file = File(context.getExternalFilesDir("test-artifacts"), "solar-slit-synthetic.png")
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
