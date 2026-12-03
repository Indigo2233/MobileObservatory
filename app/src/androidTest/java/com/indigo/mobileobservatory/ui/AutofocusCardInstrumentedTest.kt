package com.indigo.mobileobservatory.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.accessories.focuser.AutofocusPhase
import com.indigo.mobileobservatory.accessories.focuser.AutofocusProgress
import com.indigo.mobileobservatory.accessories.focuser.AutofocusSettings
import com.indigo.mobileobservatory.accessories.focuser.FocusMeasurement
import com.indigo.mobileobservatory.accessories.focuser.FocusSample
import com.indigo.mobileobservatory.accessories.focuser.fitFocusCurve
import com.indigo.mobileobservatory.ui.screens.AutofocusCard
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AutofocusCardInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsExpandFromCollapsedCardAndDefaultsStartCapture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun label(res: Int) = context.getString(res)
        val settings = AutofocusSettings()
        var started: AutofocusSettings? = null
        compose.setContent {
            MobileObservatoryTheme {
                Box(Modifier.width(340.dp).verticalScroll(rememberScrollState())) {
                    AutofocusCard(settings, AutofocusProgress(), null, { started = it }, {})
                }
            }
        }
        compose.onNodeWithText(label(R.string.autofocus_exposure)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.autofocus_parameters)).performClick()
        compose.onNodeWithText(label(R.string.autofocus_exposure)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.autofocus_step_size)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.autofocus_parameters)).performClick()
        compose.onNodeWithText(label(R.string.autofocus_exposure)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.autofocus_start)).performClick()
        compose.runOnIdle { assertEquals(settings, started) }
    }

    @Test fun graphAndVerificationResultRemainVisibleAfterTheSweep() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val samples = (0..6).map {
            val distance = (it - 3).toDouble()
            FocusSample(400 + 50 * it, FocusMeasurement(2.0 + distance * distance / 4.0, 0.12, 8))
        }
        val result = FocusMeasurement(2.04, 0.13, 8)
        val fit = checkNotNull(fitFocusCurve(samples))
        val progress = mutableStateOf(AutofocusProgress(AutofocusPhase.VERIFY, samples,
            baseline = FocusMeasurement(2.7, 0.10, 9), fit = fit, target = 550))
        var stopped = false
        compose.setContent {
            MobileObservatoryTheme(redNightMode = true) {
                Box(Modifier.width(340.dp).verticalScroll(rememberScrollState())) {
                    AutofocusCard(AutofocusSettings(), progress.value, null, {}, { stopped = true })
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.autofocus_stop)).performClick()
        compose.runOnIdle {
            assertEquals(true, stopped)
            progress.value = progress.value.copy(phase = AutofocusPhase.COMPLETE, validation = result)
        }
        compose.onNodeWithText(context.getString(R.string.autofocus_complete)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.autofocus_plot)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.autofocus_result, 550, result.hfr, result.stars)).assertIsDisplayed()
        compose.runOnIdle { progress.value = progress.value.copy(phase = AutofocusPhase.STOPPING) }
        compose.onNodeWithText(context.getString(R.string.autofocus_stop)).assertIsNotEnabled()
    }
}
