package com.indigo.mobileobservatory.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.sequence.SessionFrame
import com.indigo.mobileobservatory.sequence.SimpleExposureRow
import com.indigo.mobileobservatory.sequence.SimpleSequenceDraft
import com.indigo.mobileobservatory.ui.screens.SimpleEditor
import com.indigo.mobileobservatory.ui.screens.SequenceFrameHistory
import com.indigo.mobileobservatory.sequence.SequenceRuntime
import com.indigo.mobileobservatory.sequence.VirtualSequenceHardware
import com.indigo.mobileobservatory.sequence.addSequenceNode
import com.indigo.mobileobservatory.sequence.childItems
import com.indigo.mobileobservatory.sequence.emptyAdvancedSequence
import com.indigo.mobileobservatory.sequence.findSequenceNode
import com.indigo.mobileobservatory.sequence.setSequenceField
import com.indigo.mobileobservatory.sequence.toJson
import com.indigo.mobileobservatory.ui.screens.SequenceAdvancedEditor
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SequencePortraitUsabilityTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun simpleCaptureShowsExposureFirstAndKeepsSelectedActionsVisible() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val plan = mutableStateOf(SimpleSequenceDraft("M31", 0.71, 41.27,
            rows = listOf(SimpleExposureRow("Ha", 30.0, 150, -1, 10)), endGoHome = true))
        compose.setContent {
            MaterialTheme {
                Column(Modifier.size(360.dp, 560.dp).verticalScroll(rememberScrollState())) {
                    SimpleEditor(plan.value, enabled = true, rotatorConnected = false) { plan.value = it }
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.sequence_count)).assertIsDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.gain)).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.seq_exposure_options, 1)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.gain)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.seq_exposure_options, 1)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.sequence_end_home)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.seq_finish)).performClick()
        compose.onNodeWithText(app.getString(R.string.sequence_end_warm)).performScrollTo().performClick()
        compose.runOnIdle { assertTrue(plan.value.endWarm && plan.value.endGoHome) }
    }

    @Test
    fun longRunHistoryShowsLatestFrameThenPagesBackThroughEveryFrame() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = (1..30).map { SessionFrame("frame-$it.fits", null, 30.0, 2.0) }
        compose.setContent {
            MaterialTheme {
                Column(Modifier.size(360.dp, 560.dp).verticalScroll(rememberScrollState())) {
                    SequenceFrameHistory(frames, MaterialTheme.colorScheme.primary)
                }
            }
        }
        compose.onNodeWithText("frame-30.fits").assertIsDisplayed()
        compose.onAllNodesWithText("frame-1.fits", substring = true).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.sequence_history)).performClick()
        compose.onNodeWithText(app.getString(R.string.seq_earlier)).performClick()
        compose.onNodeWithText(app.getString(R.string.seq_earlier)).performClick()
        compose.onNodeWithText("frame-1.fits", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.seq_newer)).performScrollTo().performClick()
        compose.onNodeWithText("frame-18.fits", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun importAndExportDesktopSequence() {
        val name = InstrumentationRegistry.getArguments().getString("desktopSequence")
        org.junit.Assume.assumeTrue("Provide a desktop NINA JSON fixture", !name.isNullOrBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.getExternalFilesDir(null), "nina-roundtrip")
        val incoming = File(directory, File(requireNotNull(name)).name)
        val templates = File(context.cacheDir, "roundtrip-templates")
        val runtime = SequenceRuntime(templates, File(context.cacheDir, "roundtrip-sessions"), scope, VirtualSequenceHardware())
        val source = incoming.readText()
        runtime.importJson(incoming.name, source)
        val exported = runtime.exportJson()
        val root = org.json.JSONObject(exported)
        assertEquals("SequenceRootContainer", root.getString("\$type").substringBefore(',').substringAfterLast('.'))
        File(directory, "android-export.json").writeText(exported)
        val restored = com.indigo.mobileobservatory.sequence.parseNinaSequence(exported)
        val items = org.json.JSONObject(source).getJSONObject("Items").getJSONArray("\$values")
        assertEquals((0 until items.length()).map { items.getJSONObject(it).getString("\$type") },
            restored.childItems().map { it.type })
    }

    @Test
    fun deeplyNestedSequenceCanBeEditedAndReachedOnPortraitScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = emptyAdvancedSequence("Portrait nesting")
        var parent = root.childItems().first { it.className == "StartAreaContainer" }
        repeat(6) { index ->
            assertTrue(addSequenceNode(root, checkNotNull(parent.id), "SequentialContainer"))
            parent = parent.childItems().last()
            assertTrue(setSequenceField(root, checkNotNull(parent.id), "Name", "Nested level ${index + 1}"))
        }
        assertTrue(addSequenceNode(root, checkNotNull(parent.id), "Annotation"))
        val deepestId = checkNotNull(parent.id)
        val runtime = SequenceRuntime(
            templatesDir = File(context.cacheDir, "portrait-sequence-templates"),
            sessionsDir = File(context.cacheDir, "portrait-sequence-sessions"),
            scope = scope,
            hardware = VirtualSequenceHardware()
        )
        runtime.importJson("portrait.json", root.toJson())

        val configuration = Configuration(context.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = 360
            screenHeightDp = 640
            setLocale(Locale.ENGLISH)
        }
        val localizedContext = context.createConfigurationContext(configuration)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides configuration
            ) {
                MaterialTheme {
                    Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                        SequenceAdvancedEditor(
                            runtime = runtime,
                            enabled = true,
                            hardware = VirtualSequenceHardware.SNAPSHOT
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag("sequence_collapse_all").assertIsDisplayed().performClick()
        assertTrue(
            compose.onAllNodesWithTag("sequence_add_item_$deepestId")
                .fetchSemanticsNodes().isEmpty()
        )
        compose.onNodeWithTag("sequence_expand_all").assertIsDisplayed().performClick()

        compose.onNodeWithTag("sequence_add_item_$deepestId")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("sequence_catalog_MessageBox")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("sequence_catalog_MessageBox")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        compose.runOnIdle {
            val deepest = checkNotNull(findSequenceNode(checkNotNull(runtime.document.value), deepestId))
            assertEquals(listOf("Annotation", "MessageBox"), deepest.childItems().map { it.className })
        }
        compose.onNodeWithText("End").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun topLevelAreasHideLoopSectionsWhileSequentialSetShowsThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = emptyAdvancedSequence("NINA area layout")
        val start = root.childItems().first { it.className == "StartAreaContainer" }
        assertTrue(addSequenceNode(root, checkNotNull(start.id), "SequentialContainer"))
        assertTrue(addSequenceNode(root, checkNotNull(start.id), "LinkedTemplateContainer"))
        val runtime = SequenceRuntime(
            templatesDir = File(context.cacheDir, "area-layout-sequence-templates"),
            sessionsDir = File(context.cacheDir, "area-layout-sequence-sessions"),
            scope = scope,
            hardware = VirtualSequenceHardware()
        )
        runtime.importJson("area-layout.json", root.toJson())

        val configuration = Configuration(context.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = 360
            screenHeightDp = 640
            setLocale(Locale.ENGLISH)
        }
        val localizedContext = context.createConfigurationContext(configuration)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides configuration
            ) {
                MaterialTheme {
                    Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                        SequenceAdvancedEditor(
                            runtime = runtime,
                            enabled = true,
                            hardware = VirtualSequenceHardware.SNAPSHOT
                        )
                    }
                }
            }
        }

        compose.onAllNodesWithText("⚡ Triggers").assertCountEquals(1)
        compose.onAllNodesWithText("☰ Conditions").assertCountEquals(1)
    }

    @Test
    fun shortNumericFieldsShareARow() {
        val exposureId = showTakeExposureEditor("compact")
        compose.onNodeWithTag("sequence_node_$exposureId")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        compose.onNodeWithTag("sequence_field_${exposureId}_ExposureTime").performScrollTo()
        val exposureBounds = compose
            .onNodeWithTag("sequence_field_${exposureId}_ExposureTime")
            .fetchSemanticsNode().boundsInRoot
        val gainBounds = compose
            .onNodeWithTag("sequence_field_${exposureId}_Gain")
            .fetchSemanticsNode().boundsInRoot
        assertTrue("numeric fields should share a row", kotlin.math.abs(exposureBounds.top - gainBounds.top) < 1f)
    }

    @Test
    fun tappingAnOpenInstructionAgainCollapsesItsFields() {
        val exposureId = showTakeExposureEditor("toggle")
        val row = compose.onNodeWithTag("sequence_node_$exposureId")
        row.performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("sequence_field_${exposureId}_ExposureTime").fetchSemanticsNode()
        row.performClick()
        assertTrue(
            compose.onAllNodesWithTag("sequence_field_${exposureId}_ExposureTime")
                .fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun draggingToFixedRightRailDeletesWithoutVerticalScroll() {
        val exposureId = showTakeExposureEditor("right-rail-delete")
        val handle = compose.onNodeWithTag("sequence_drag_$exposureId")
            .performScrollTo()
            .assertIsDisplayed()
        val contentBounds = compose.onNodeWithTag("sequence_editor_content")
            .fetchSemanticsNode().boundsInRoot
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val scrollBefore = compose.onNodeWithTag("sequence_tree_scroll")
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

        handle.performTouchInput {
            down(center)
            advanceEventTime(100)
            moveTo(
                Offset(
                    x = contentBounds.right - handleBounds.left - 12f,
                    y = handleBounds.center.y - handleBounds.top
                )
            )
            advanceEventTime(100)
            up()
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("sequence_node_$exposureId")
                .fetchSemanticsNodes().isEmpty()
        }
        val scrollAfter = compose.onNodeWithTag("sequence_tree_scroll")
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(scrollBefore, scrollAfter, 0.5f)
    }

    private fun showTakeExposureEditor(testName: String): String {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = emptyAdvancedSequence("Compact fields")
        val start = root.childItems().first { it.className == "StartAreaContainer" }
        assertTrue(addSequenceNode(root, checkNotNull(start.id), "TakeExposure"))
        val exposureId = checkNotNull(start.childItems().single().id)
        val runtime = SequenceRuntime(
            templatesDir = File(context.cacheDir, "$testName-sequence-templates"),
            sessionsDir = File(context.cacheDir, "$testName-sequence-sessions"),
            scope = scope,
            hardware = VirtualSequenceHardware()
        )
        runtime.importJson("$testName.json", root.toJson())

        val configuration = Configuration(context.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = 360
            screenHeightDp = 640
            setLocale(Locale.ENGLISH)
        }
        val localizedContext = context.createConfigurationContext(configuration)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides configuration
            ) {
                MaterialTheme {
                    Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                        SequenceAdvancedEditor(
                            runtime = runtime,
                            enabled = true,
                            hardware = VirtualSequenceHardware.SNAPSHOT
                        )
                    }
                }
            }
        }
        return exposureId
    }
}
