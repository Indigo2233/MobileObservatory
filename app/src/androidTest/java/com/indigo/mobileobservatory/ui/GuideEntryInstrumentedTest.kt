package com.indigo.mobileobservatory.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.screens.GuideScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import java.util.Locale

/** Real guide page and navigation owner, before any camera or mount is connected. */
@RunWith(AndroidJUnit4::class)
class GuideEntryInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private lateinit var store: ViewModelStore
    private lateinit var vm: CameraViewModel
    private var autoCheck: Boolean? = null

    @Before fun prepare() {
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        autoCheck = if (prefs.contains("update_auto_check")) prefs.getBoolean("update_auto_check", true) else null
        prefs.edit().putBoolean("update_auto_check", false).commit()
        store = ViewModelStore()
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
        }
    }

    @After fun close() {
        instrumentation.runOnMainSync { store.clear() }
        val edit = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit()
        autoCheck?.let { edit.putBoolean("update_auto_check", it) } ?: edit.remove("update_auto_check")
        edit.commit()
    }

    @Test fun disconnectedGuidePageRendersImagePlotsAndInitialStatistics() {
        compose.setContent { MobileObservatoryTheme {
            Surface(Modifier.fillMaxSize()) { GuideScreen(vm, onBack = {}) }
        } }
        compose.onNodeWithTag("guide-image").assertExists()
        compose.onNodeWithTag("guide-graph").assertExists()
        compose.onNodeWithTag("guide-scatter").assertExists()
        compose.onNodeWithText(app.getString(R.string.gw_devices)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.gw_start_exposure)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.gw_auto_select)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.gw_start_guiding)).assertIsNotEnabled()
    }

    @Test fun wideGuidePageRendersTheEmptyStarPanelBeforeConnecting() {
        compose.setContent { MobileObservatoryTheme {
            Box(Modifier.requiredSize(1100.dp, 500.dp)) { GuideScreen(vm, onBack = {}) }
        } }
        compose.onNodeWithText(app.getString(R.string.guide_star)).assertExists()
        compose.onNodeWithTag("guide-graph").assertExists()
    }

    @Test fun toolsGuideEntryOpensTheRealPageAndReturnsToTools() {
        compose.setContent { MobileObservatoryTheme {
            Surface(Modifier.fillMaxSize()) { CameraScreen(vm, redNightMode = false, onRedNightModeChange = {}) }
        } }
        compose.onNodeWithTag("workspace-TOOLS").performClick()
        compose.onNodeWithTag("tool-guide").performScrollTo().performClick()
        compose.onNodeWithTag("guide-image").assertExists()
        compose.onNodeWithTag("guide-graph").assertExists()
        compose.onNodeWithContentDescription(app.getString(R.string.back)).performClick()
        compose.onNodeWithTag("tool-guide").assertExists()
    }

    @Test fun shortLandscapeKeepsALargeCameraBesideCompactPlots() {
        compose.setContent { MobileObservatoryTheme {
            Box(Modifier.requiredSize(780.dp, 300.dp)) { GuideScreen(vm, onBack = {}) }
        } }
        val image = compose.onNodeWithTag("guide-image").getUnclippedBoundsInRoot()
        val plots = compose.onNodeWithTag("guide-plots").getUnclippedBoundsInRoot()
        val graph = compose.onNodeWithTag("guide-graph").getUnclippedBoundsInRoot()
        assertTrue("The camera should retain most of the workbench width", image.width > plots.width * 1.4f)
        assertTrue("Plots should sit beside the camera", plots.left >= image.right)
        assertTrue("The camera must stay substantially taller than the graph", image.height > graph.height * 2.5f)
        compose.onNodeWithTag("guide-star-summary").assertExists()
    }

    @Test fun portraitKeepsCompactPlotsBelowALargeCamera() {
        compose.setContent { MobileObservatoryTheme {
            Box(Modifier.requiredSize(360.dp, 720.dp)) { GuideScreen(vm, onBack = {}) }
        } }
        val image = compose.onNodeWithTag("guide-image").getUnclippedBoundsInRoot()
        val plots = compose.onNodeWithTag("guide-plots").getUnclippedBoundsInRoot()
        val graph = compose.onNodeWithTag("guide-graph").getUnclippedBoundsInRoot()
        assertTrue("Portrait diagnostics must remain below the camera", plots.top >= image.bottom)
        assertTrue("The preview should receive most of the available height", image.height > 360.dp)
        assertTrue("The graph should remain compact", image.height > graph.height * 3f)
    }

    @Test fun narrowPortraitKeepsEveryChineseToolbarLabelWholeAtNormalAndDoubleFontSize() {
        val configuration = Configuration(compose.activity.resources.configuration).apply {
            setLocale(Locale.SIMPLIFIED_CHINESE)
        }
        val context = compose.activity.createConfigurationContext(configuration)
        val fontScale = mutableFloatStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides configuration,
                LocalDensity provides Density(LocalDensity.current.density, fontScale.floatValue)
            ) {
                MobileObservatoryTheme {
                    Box(Modifier.requiredSize(320.dp, 640.dp)) { GuideScreen(vm, onBack = {}) }
                }
            }
        }
        val toolbar = hasTestTag("guide-toolbar")
        val labels = listOf(R.string.gw_devices, R.string.gw_start_exposure, R.string.gw_auto_select,
            R.string.gw_start_guiding, R.string.settings)
        for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { fontScale.floatValue = scale }
            val toolbarBounds = compose.onNode(toolbar).getUnclippedBoundsInRoot()
            for (id in labels) {
                val text = context.getString(id)
                val label = compose.onNode(hasText(text) and hasAnyAncestor(toolbar), useUnmergedTree = true)
                label.assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                assertEquals("$text at font scale $scale", 1, layout.lineCount)
                assertFalse("$text overflows at font scale $scale", layout.hasVisualOverflow)
                assertFalse("$text is ellipsized at font scale $scale", layout.isLineEllipsized(0))
                val bounds = label.getUnclippedBoundsInRoot()
                assertTrue("$text must fit inside the toolbar", bounds.left >= toolbarBounds.left &&
                    bounds.top >= toolbarBounds.top && bounds.right <= toolbarBounds.right &&
                    bounds.bottom <= toolbarBounds.bottom)
                assertButtonInkVisible(label, layout, "$text at font scale $scale")
            }
        }
    }

    // A pill-shaped parent can cut through the end glyphs even when Text reports no overflow.
    private fun assertButtonInkVisible(label: SemanticsNodeInteraction, layout: TextLayoutResult, name: String) {
        val actual = label.captureToImage().toPixelMap()
        val unclipped = ImageBitmap(layout.size.width, layout.size.height)
        compose.runOnIdle { layout.multiParagraph.paint(Canvas(unclipped), color = Color.White) }
        val reference = unclipped.toPixelMap()
        assertEquals(name, reference.width, actual.width)
        assertEquals(name, reference.height, actual.height)
        val background = actual[0, 0]
        var ink = 0
        for (y in 0 until reference.height) for (x in 0 until reference.width) {
            // Ignore antialiasing along the glyph outlines and compare only solid strokes.
            if (reference[x, y].alpha < .9f) continue
            ink++
            assertTrue("$name clipped at ($x, $y)", actual[x, y] != background)
        }
        assertTrue("$name must contain visible strokes", ink > 0)
    }

    @Test fun guideStatusFloatsInsideThePreview() {
        compose.setContent { MobileObservatoryTheme {
            Box(Modifier.requiredSize(780.dp, 300.dp)) { GuideScreen(vm, onBack = {}) }
        } }
        val image = compose.onNodeWithTag("guide-image").getUnclippedBoundsInRoot()
        val status = compose.onNodeWithTag("guide-status").getUnclippedBoundsInRoot()
        assertTrue("Status must overlay the image", status.top > image.top && status.bottom < image.bottom)
        assertTrue("Status must stay inside the preview width", status.left >= image.left && status.right <= image.right)
        assertTrue("Only the toolbar should reserve space above the image", image.top < 64.dp)
    }

    @Test fun largeFontLandscapeKeepsTheCameraAndAllDiagnostics() {
        compose.setContent { MobileObservatoryTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                Box(Modifier.requiredSize(780.dp, 320.dp)) { GuideScreen(vm, onBack = {}) }
            }
        } }
        val image = compose.onNodeWithTag("guide-image").getUnclippedBoundsInRoot()
        val graph = compose.onNodeWithTag("guide-graph").getUnclippedBoundsInRoot()
        assertTrue("Large text must leave the image usable", image.height > graph.height * 2f)
        compose.onNodeWithContentDescription(app.getString(R.string.gw_plot_settings)).assertExists()
        compose.onNodeWithContentDescription(app.getString(R.string.clear_graph)).assertExists()
        compose.onNodeWithTag("guide-scatter").assertExists()
    }

    @Test fun plotSettingsAndStarDetailsRemainReachableAndRestoreTheirState() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MobileObservatoryTheme {
            Surface(Modifier.fillMaxSize()) { GuideScreen(vm, onBack = {}) }
        } }
        compose.onNodeWithContentDescription(app.getString(R.string.gw_plot_settings)).performClick()
        compose.onNodeWithTag("guide-samples-50").performClick().assertIsSelected()
        compose.onNodeWithTag("guide-pulses").performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("±4 px").performScrollTo().performClick()
        compose.onNodeWithText("±8 px").performClick()
        compose.onNodeWithText(app.getString(R.string.close)).performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("guide-sample-count").assertTextEquals(app.getString(R.string.gw_sample_count, 0, 50))
        compose.onNodeWithContentDescription(app.getString(R.string.gw_plot_settings)).performClick()
        compose.onNodeWithTag("guide-samples-50").assertIsSelected()
        compose.onNodeWithTag("guide-pulses").performScrollTo().assertIsOff()
        compose.onNodeWithText("±8 px").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.close)).performClick()
        compose.onNodeWithTag("guide-star-summary").performClick()
        compose.onNodeWithTag("guide-star-details").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.close)).performClick()
        compose.onNodeWithTag("guide-star-summary").assertIsDisplayed()
    }
}
