package com.indigo.mobileobservatory.ui

import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisApiException
import com.indigo.mobileobservatory.assistant.IrisCatalogModel
import com.indigo.mobileobservatory.assistant.IrisConfigStore
import com.indigo.mobileobservatory.assistant.IrisDraft
import com.indigo.mobileobservatory.assistant.IrisProtocol
import com.indigo.mobileobservatory.ui.components.IrisDraftCard
import com.indigo.mobileobservatory.ui.components.IrisLauncher
import com.indigo.mobileobservatory.ui.components.IrisMarkdownText
import com.indigo.mobileobservatory.ui.components.IrisSettings
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class IrisUiInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val isolated by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "iris-models-test-" + System.nanoTime())
        object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = directory
        }
    }

    private fun openSetup(
        listModels: suspend (String, String) -> List<IrisCatalogModel> = { _, _ -> error("Unexpected catalog request") }
    ): IrisConfigStore {
        val store = IrisConfigStore(isolated)
        compose.setContent {
            MobileObservatoryTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    IrisSettings(store, listModels = { base, token, _ -> listModels(base, token) }, verify = { true })
                }
            }
        }
        compose.onNodeWithTag("iris-switch").assertIsOff().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("iris-api-key") and isEnabled())
            .fetchSemanticsNodes().isNotEmpty() }
        return store
    }

    @Test fun enteringSettingsDoesNotEnableIrisOrCarryAKeyToAnotherEndpoint() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = openSetup()
        compose.onNodeWithTag("iris-list-models").assertIsNotEnabled()
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("isolated-test")
        compose.onNodeWithTag("iris-list-models").assertIsEnabled()
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("custom-model")
        compose.onNodeWithTag("iris-enable").assertIsEnabled()
        compose.onNodeWithTag("iris-endpoint").performScrollTo().performTextReplacement("https://example.invalid/v1")
        compose.onNodeWithTag("iris-list-models").assertIsNotEnabled()
        compose.onNode(hasTestTag("iris-model") and hasText("custom-model")).assertDoesNotExist()
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("another-model")
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithText(context.getString(android.R.string.cancel)).performScrollTo().performClick()
        compose.onNodeWithTag("iris-api-key").assertDoesNotExist()
        compose.onNodeWithTag("iris-switch").assertIsOff()
        assertFalse(store.enabled.value)
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun switchingBuiltInProvidersDoesNotSendTheOtherProvidersKey() {
        val store = openSetup()
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("isolated-test")
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("custom-model")
        compose.onNodeWithTag("iris-advanced").performScrollTo().performClick()
        compose.onNodeWithTag("iris-protocol-ANTHROPIC").performScrollTo().performClick()
        compose.onNodeWithTag("iris-endpoint").assertTextContains("https://api.anthropic.com/v1")
        compose.onNodeWithTag("iris-list-models").assertIsNotEnabled()
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextReplacement("another-test")
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithTag("iris-protocol-RESPONSES").performScrollTo().performClick()
        compose.onNodeWithTag("iris-endpoint").assertTextContains("https://api.openai.com/v1")
        compose.onNodeWithTag("iris-list-models").assertIsNotEnabled()
        assertFalse(store.enabled.value)
    }

    @Test fun nativeMessagesEndpointSelectsTheRightProtocolAndKeepsTheGateway() {
        val store = openSetup()
        val gateway = "https://gateway.example/tenant/v1/messages"
        compose.onNodeWithTag("iris-endpoint").performScrollTo().performTextReplacement(gateway)
        compose.onNodeWithTag("iris-advanced").performScrollTo().performClick()
        compose.onNodeWithTag("iris-protocol-ANTHROPIC").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("isolated-test")
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("test-model")
        compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
        compose.waitUntil { store.enabled.value }
        assertEquals(IrisProtocol.ANTHROPIC, store.load()!!.protocol)
        assertEquals(gateway, store.load()!!.requestUrl().toString())
    }

    @Test fun familiarModelsAreEasyToFindAndUseTheProvidersActualId() {
        val store = openSetup { _, _ -> listOf(IrisCatalogModel("other"),
            IrisCatalogModel("provider/gpt-6.2-soli"), IrisCatalogModel("deepseek-flash", "DeepSeek-V4.1-Flash")) }
        compose.onNodeWithTag("iris-endpoint").performScrollTo().performTextReplacement("https://api.deepseek.com/v1")
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("catalog-only")
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-option-other")
        fun row(id: String) = compose.onNodeWithTag("iris-model-option-$id")
        val otherTop = row("other").fetchSemanticsNode().boundsInRoot.top
        assertTrue(row("provider/gpt-6.2-soli").fetchSemanticsNode().boundsInRoot.top < otherTop)
        assertTrue(row("deepseek-flash").fetchSemanticsNode().boundsInRoot.top < otherTop)
        row("deepseek-flash").performClick()
        compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
        compose.waitUntil { store.enabled.value }
        assertEquals("deepseek-flash", store.load()!!.model)
        assertEquals(IrisProtocol.CHAT, store.load()!!.protocol)
    }

    @Test fun searchableCatalogAndRefreshPreserveTheSelectedIdUntilTheUserChoosesAgain() {
        val catalog = AtomicReference((0..9).map { IrisCatalogModel("model-$it") } +
            IrisCatalogModel("private-deployment", "Observatory Chat"))
        val calls = AtomicInteger()
        val store = openSetup { _, _ -> calls.incrementAndGet(); catalog.get() }
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("list-only")
        assertEquals(0, calls.get())
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-search")
        compose.onNodeWithTag("iris-model-search").performTextInput("observatory")
        compose.onNodeWithTag("iris-model-option-private-deployment").performClick()
        compose.onNodeWithTag("iris-model").assertTextContains("private-deployment")
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-refresh")
        val callsBeforeRefresh = calls.get()
        catalog.set(listOf(IrisCatalogModel("new-deployment")))
        compose.onNodeWithTag("iris-model-refresh").performClick()
        waitForTag("iris-model-option-new-deployment")
        compose.onNodeWithTag("iris-model-close").performClick()
        compose.onNodeWithTag("iris-model").assertTextContains("private-deployment")
        assertEquals(callsBeforeRefresh + 1, calls.get())
        compose.onNodeWithTag("iris-switch").assertIsOff()
        assertFalse(store.enabled.value)
    }

    @Test fun endpointWithoutModelListingAcceptsAManualId() {
        val store = openSetup { _, _ -> throw IrisApiException(404) }
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("list-not-supported")
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-error")
        compose.onNodeWithTag("iris-model-close").performClick()
        compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("private/manual-1")
        assertFalse(store.enabled.value)
        compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
        compose.waitUntil { store.enabled.value }
        assertEquals("private/manual-1", store.load()!!.model)
    }

    @Test fun lateCatalogFromPreviousCredentialsCannotReplaceTheNewCatalog() {
        val first = AtomicReference<Continuation<List<IrisCatalogModel>>>()
        val store = openSetup { _, key ->
            if (key == "first-key") suspendCoroutine { first.set(it) }
            else listOf(IrisCatalogModel("second-only"))
        }
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("first-key")
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        compose.waitUntil(5_000) { first.get() != null }
        compose.onNodeWithTag("iris-model-close").performClick()
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextReplacement("second-key")
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-option-second-only")
        compose.runOnIdle { first.get().resume(listOf(IrisCatalogModel("first-only"))) }
        compose.onNodeWithTag("iris-model-option-first-only").assertDoesNotExist()
        compose.onNodeWithTag("iris-model-option-second-only").performClick()
        compose.onNodeWithTag("iris-model").assertTextContains("second-only")
        assertFalse(store.enabled.value)
    }

    @Test fun editingSessionOnlyConnectionKeepsItsModelAndCredentialOnlyWhileEditing() {
        val endpoint = "https://example.invalid/v1"
        val usedCredentials = AtomicReference<Pair<String, String>>()
        val store = openSetup { address, key ->
            usedCredentials.set(address to key)
            listOf(IrisCatalogModel("replacement"))
        }
        compose.onNodeWithTag("iris-endpoint").performScrollTo().performTextReplacement(endpoint)
        compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("session-key")
        compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("session-model")
        compose.onNodeWithTag("iris-remember").assertIsOff()
        compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
        compose.waitUntil { store.enabled.value }
        compose.onNodeWithText(isolated.getString(R.string.iris_edit_connection)).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("iris-model") and isEnabled() and hasText("session-model"))
            .fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("iris-endpoint").assertTextContains(endpoint)
        compose.onNodeWithTag("iris-model").assertTextContains("session-model")
        compose.onNodeWithTag("iris-remember").assertIsOff()
        compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
        waitForTag("iris-model-option-replacement")
        assertEquals(endpoint to "session-key", usedCredentials.get())
        compose.onNodeWithTag("iris-model-close").performClick()
        compose.onNodeWithText(isolated.getString(android.R.string.cancel)).performScrollTo().performClick()
        compose.onNodeWithTag("iris-switch").assertIsOff().performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("iris-model") and isEnabled())
            .fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("iris-list-models").assertIsNotEnabled()
        compose.onNode(hasTestTag("iris-model") and hasText("session-model")).assertDoesNotExist()
        assertNull(store.load())
        assertNull(IrisConfigStore(isolated).load())
    }

    @Test fun observingTableFitsAPhoneAndKeepsLabelsWithValuesInLargeNightType() {
        val reply = """
            现在是 20:51，按保存的观测地点算，这三个都在地平线 15° 以上，适合手动推镜去找：
            | 目标 | 类型 | 亮度 | 当前高度 |
            |---|---|---|---|
            | M 45 昴星团 | 疏散星团 | 1.2 等 | 70° |
            | 五车二 Capella | 恒星 | 0.08 等 | 53° |
            | 参宿七 Rigel | 恒星 | 0.18 等 | 33° |
            昴星团最高，几乎在头顶附近。
        """.trimIndent()
        val large = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val night = large.value
            val width = if (night) 240.dp else 320.dp
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (night) 2f else 1f)) {
                MobileObservatoryTheme(redNightMode = night) {
                    androidx.compose.material3.Surface(Modifier.width(width)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { IrisMarkdownText(reply) }
                    }
                }
            }
        }
        val grid = compose.onNodeWithTag("iris-table-grid").performScrollTo().assertIsDisplayed()
        val name = compose.onNodeWithText("五车二 Capella").assertIsDisplayed().getUnclippedBoundsInRoot()
        val altitude = compose.onNodeWithText("53°").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(name.right <= altitude.left && name.top < altitude.bottom && altitude.top < name.bottom)
        val bounds = grid.getUnclippedBoundsInRoot()
        assertTrue(altitude.right <= bounds.right && name.left >= bounds.left)
        compose.onNodeWithText("|", substring = true).assertDoesNotExist()
        fun capture(tag: String, filename: String) {
            if (InstrumentationRegistry.getArguments().getString("irisEvidence") != "true") return
            val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
            try {
                File(root, filename).outputStream().use {
                    assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { image.recycle() }
        }
        capture("iris-markdown", "iris-table.png")
        compose.runOnIdle { large.value = true }
        compose.onNodeWithTag("iris-table-records").performScrollTo().assertIsDisplayed()
        capture("iris-table-records", "iris-records.png")
        compose.onNodeWithText("目标  五车二 Capella").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("当前高度  33°").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("昴星团最高，几乎在头顶附近。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("|", substring = true).assertDoesNotExist()
    }

    @Test fun markdownReplyRendersHeadingsListsAndCodeInLargeNightModeText() {
        val reply = "## Capture plan\n\n- **Expose** for 30 s using `RAW16`.\n\n```text\nM31.fit\n```"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MobileObservatoryTheme(redNightMode = true) {
                    Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) { IrisMarkdownText(reply) }
                }
            }
        }
        compose.onNodeWithText("Capture plan").performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val line = compose.onNodeWithText("Expose for 30 s using RAW16.").performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertTrue(line.spanStyles.any { it.item.fontWeight == FontWeight.Bold && line.text.substring(it.start, it.end) == "Expose" })
        assertTrue(line.spanStyles.any { it.item.fontFamily == FontFamily.Monospace && line.text.substring(it.start, it.end) == "RAW16" })
        compose.onNodeWithText("M31.fit", substring = true).performScrollTo().assertIsDisplayed()
        for (marker in listOf("##", "- ", "**", "`")) {
            compose.onNodeWithText(marker, substring = true).assertDoesNotExist()
        }
    }

    @Test fun draftAndAvatarRemainActionableInRedLightWithLargeText() {
        var opened = 0
        var reviewed = 0
        var exported = 0
        val editorEnabled = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val density = Density(LocalDensity.current.density, fontScale = 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                MobileObservatoryTheme(redNightMode = true) {
                    Column(Modifier.width(220.dp).verticalScroll(rememberScrollState())) {
                        IrisLauncher(true) { opened++ }
                        IrisDraftCard(IrisDraft("M 31", 40, 30.0, .71, 41.27), true,
                            onOpen = if (editorEnabled.value) ({ reviewed++ }) else null) { exported++ }
                    }
                }
            }
        }
        compose.onNodeWithTag("iris-launcher").assertIsDisplayed().performClick()
        compose.onNodeWithText("M 31", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("iris-open-sequence").assertDoesNotExist()
        compose.runOnIdle { editorEnabled.value = true }
        compose.onNodeWithTag("iris-open-sequence").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("iris-export").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, reviewed)
            assertEquals(1, exported)
        }
    }
}
