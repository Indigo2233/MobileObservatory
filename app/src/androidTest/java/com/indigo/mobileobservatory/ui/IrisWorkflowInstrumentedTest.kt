package com.indigo.mobileobservatory.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.speech.RecognizerIntent
import com.indigo.mobileobservatory.assistant.IrisAction
import com.indigo.mobileobservatory.assistant.IrisSkyLookup
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import com.indigo.mobileobservatory.assistant.IrisProtocol
import com.indigo.mobileobservatory.assistant.IrisService
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisConfig
import com.indigo.mobileobservatory.assistant.IrisConfigStore
import com.indigo.mobileobservatory.assistant.IrisTools
import com.indigo.mobileobservatory.assistant.IrisTopicStore
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequencePhase
import com.indigo.mobileobservatory.sequence.parseNinaSequence
import com.indigo.mobileobservatory.sequence.plannedFrames
import com.indigo.mobileobservatory.ui.components.IrisAssistantOverlay
import com.indigo.mobileobservatory.ui.components.IrisVoiceButton
import com.indigo.mobileobservatory.ui.screens.CameraScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import java.io.File
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Real shell, settings, HTTPS transport and local tools. Uses the isolated emulator APK. */
class IrisWorkflowInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun missingCancelledAndLateSpeechResultsNeverOverwriteTheNextTopic() {
        val topic = mutableStateOf(0)
        val texts = mutableListOf<String>()
        var launches = 0
        var late = 0
        fun result() = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("  M45  "))
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    when (++launches) {
                        1 -> throw android.content.ActivityNotFoundException()
                        2 -> dispatchResult(requestCode, Activity.RESULT_CANCELED, result())
                        3 -> late = requestCode
                        else -> dispatchResult(requestCode, Activity.RESULT_OK, result())
                    }
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                androidx.compose.runtime.key(topic.value) {
                    IrisVoiceButton(enabled = true, lastReply = null) { texts += it }
                }
            }
        }
        val mic = compose.onNodeWithTag("iris-mic")
        repeat(3) { mic.assertIsEnabled().performClick() }
        mic.assertIsNotEnabled()
        compose.runOnIdle { topic.value++ }
        compose.runOnIdle { owner.activityResultRegistry.dispatchResult(late, Activity.RESULT_OK, result()) }
        mic.assertIsEnabled()
        compose.runOnIdle { assertTrue(texts.isEmpty()) }
        mic.performClick()
        compose.runOnIdle { assertEquals(listOf("M45"), texts) }
    }

    @Test fun voiceOnlyFillsComposerAndLiveCoordinatesNeedTwoDistinctConsents() {
        assumeTrue(BuildConfig.EMULATOR_TEST)
        val store = IrisConfigStore.get(app)
        assertNull("Requires an emulator without personal API credentials", store.load())
        val files = File(app.cacheDir, "iris-voice-" + System.nanoTime()).apply { mkdirs() }
        val isolated = object : ContextWrapper(compose.activity) {
            override fun getNoBackupFilesDir() = files
            override fun getApplicationContext(): Context = this
        }
        val activityResults = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    val intent = input as Intent
                    assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
                    assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().putStringArrayListExtra(
                        RecognizerIntent.EXTRA_RESULTS, arrayListOf("最近发现了哪些新星？")))
                }
            }
        }
        val tools = IrisTools(isolated) { null }
        val mounted = mutableStateOf(true)
        val requests = AtomicInteger()
        var opened: IrisAction? = null
        try {
            IrisLoopbackProvider().use { provider ->
                val providerModels = runBlocking {
                    IrisService.listModels(provider.endpoint + "/messages", "loopback-only", IrisProtocol.ANTHROPIC)
                }
                assertEquals("Local Messages", providerModels.single().name)
                store.enable(IrisConfig(endpoint = provider.endpoint, key = "loopback-only", model = "orbit-chat-7",
                    protocol = IrisProtocol.ANTHROPIC),
                    rememberKey = false)
                compose.setContent {
                    if (mounted.value) CompositionLocalProvider(LocalContext provides isolated,
                        LocalActivityResultRegistryOwner provides activityResults) {
                        MobileObservatoryTheme {
                            IrisAssistantOverlay(tools, app.getString(R.string.star_map), false, true, {}, { opened = it }, onlineSession = {
                                IrisSkyLookup(Clock.systemUTC(), { error("No location needed") }) { address ->
                                    check(address.startsWith("https://asd.gsfc.nasa.gov/"))
                                    requests.incrementAndGet()
                                    "<tr><td>V1234 Sgr<br>PNV J12000000-1000000</td>" +
                                        "<td>12 00 00.00<br>-10 00 00.0</td><td>2024-06-04</td><td>untrusted</td></tr>"
                                }
                            })
                        }
                    }
                }
                fun await(tag: String) {
                    compose.waitUntil(20_000) {
                        compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun evidence(name: String, node: SemanticsNodeInteraction) {
                    if (InstrumentationRegistry.getArguments().getString("irisEvidence") != "true") return
                    compose.waitForIdle()
                    val bitmap = node.captureToImage().asAndroidBitmap()
                    try {
                        File(app.cacheDir, "iris-$name.png").outputStream().use {
                            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { bitmap.recycle() }
                }
                await("iris-mic")
                val weather = compose.onNodeWithText(app.getString(R.string.iris_prompt_weather))
                weather.performScrollTo().assertIsDisplayed()
                val keyboard = compose.onNodeWithTag("iris-input").getUnclippedBoundsInRoot()
                assertTrue(weather.getUnclippedBoundsInRoot().bottom <= keyboard.top)
                evidence("voice", compose.onNodeWithTag("iris-panel"))
                compose.onNodeWithTag("iris-mic").assertIsDisplayed().performClick()
                compose.onNodeWithTag("iris-input").assertTextContains("最近发现了哪些新星？")
                assertEquals(1, provider.calls)
                compose.onNodeWithTag("iris-send").performClick()
                await("iris-allow-lookup")
                assertEquals(0, requests.get())
                evidence("consent", compose.onNode(isDialog()))
                compose.onNodeWithTag("iris-deny-lookup").performClick()
                await("iris-mic")
                assertEquals(0, requests.get())
                compose.onNodeWithTag("iris-input").performTextReplacement("再查一次新星")
                compose.onNodeWithTag("iris-send").performClick()
                await("iris-allow-lookup")
                assertEquals(0, requests.get())
                compose.onNodeWithTag("iris-allow-lookup").performClick()
                await("iris-position")
                assertEquals(1, requests.get())
                compose.onNodeWithTag("iris-source").assertExists()
                compose.onNodeWithTag("iris-table").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("V1234 Sgr").assertIsDisplayed()
                compose.onNodeWithTag("iris-position").performScrollTo().assertIsDisplayed()
                evidence("reply", compose.onNodeWithTag("iris-panel"))
                compose.onNodeWithTag("iris-position").performClick()
                assertNull(opened)
                evidence("coordinates", compose.onNode(isDialog()))
                compose.onNodeWithTag("iris-confirm-position").performClick()
                compose.waitForIdle()
                val selected = (opened as IrisAction.ShowPosition).position
                assertEquals(12.0, selected.raHours, 0.0001)
                assertEquals(-10.0, selected.decDeg, 0.0001)
                assertEquals(5, provider.calls)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            store.disable()
            runBlocking { IrisTopicStore(isolated, tools).loadAsync() }
            files.deleteRecursively()
        }
    }

    @Test fun stackingGuidanceQuotesVisibleMenusAndOffersBothNativeActions() {
        assumeTrue(BuildConfig.EMULATOR_TEST)
        val store = IrisConfigStore.get(app)
        assertNull("Requires an emulator without personal API credentials", store.load())
        val files = File(app.cacheDir, "iris-paths-" + System.nanoTime()).apply { mkdirs() }
        val isolated = object : ContextWrapper(compose.activity) {
            override fun getNoBackupFilesDir() = files
            override fun getApplicationContext(): Context = this
        }
        val tools = IrisTools(isolated) { null }
        val mounted = mutableStateOf(true)
        try {
            IrisLoopbackProvider().use { provider ->
                store.enable(IrisConfig(endpoint = provider.endpoint, key = "loopback-only", model = "orbit-chat-7"),
                    rememberKey = false)
                compose.setContent {
                    if (mounted.value) CompositionLocalProvider(LocalContext provides isolated) {
                        MobileObservatoryTheme {
                            IrisAssistantOverlay(tools, app.getString(R.string.star_map), false, true, {}, {})
                        }
                    }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasTestTag("iris-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("iris-input").performTextReplacement("图像叠加在哪里？")
                compose.onNodeWithTag("iris-send").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("iris-action").fetchSemanticsNodes().size == 2 }
                for ((parent, leaf) in listOf(R.string.cockpit_tab_tools to R.string.stack_live,
                        R.string.wf_media to R.string.stack_offline_title)) {
                    val label = app.getString(leaf)
                    compose.onNodeWithText(app.getString(parent) + " → " + label, substring = true).performScrollTo().assertIsDisplayed()
                    compose.onNode(hasTestTag("iris-action") and hasText(label)).performScrollTo().assertIsDisplayed()
                }
                if (InstrumentationRegistry.getArguments().getString("irisEvidence") == "true") {
                    val bitmap = compose.onNodeWithTag("iris-panel").captureToImage().asAndroidBitmap()
                    try {
                        File(app.cacheDir, "iris-language.png").outputStream().use {
                            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { bitmap.recycle() }
                }
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            store.disable()
            runBlocking { IrisTopicStore(isolated, tools).loadAsync() }
            files.deleteRecursively()
        }
    }

    @Test fun editAndSwitchTopicsKeepSeparateHistoriesAndRestoreStarters() {
        assumeTrue(BuildConfig.EMULATOR_TEST)
        val store = IrisConfigStore.get(app)
        assertNull("Requires an emulator without personal API credentials", store.load())
        val files = File(app.cacheDir, "iris-topic-ui-" + System.nanoTime()).apply { mkdirs() }
        val isolated = object : ContextWrapper(compose.activity) {
            override fun getNoBackupFilesDir() = files
            override fun getApplicationContext(): Context = this
        }
        val tools = IrisTools(isolated) { null }
        val mounted = mutableStateOf(true)
        try {
            IrisLoopbackProvider().use { provider ->
                store.enable(IrisConfig(endpoint = provider.endpoint, key = "loopback-only", model = "orbit-chat-7"),
                    rememberKey = false)
                compose.setContent {
                    if (mounted.value) CompositionLocalProvider(LocalContext provides isolated) {
                        MobileObservatoryTheme {
                            IrisAssistantOverlay(tools, "Sky", false, true, {}, {})
                        }
                    }
                }
                val input = compose.onNodeWithTag("iris-input")
                fun send(text: String) {
                    val before = provider.calls
                    input.performTextReplacement(text)
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("iris-send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("iris-send").performClick()
                    compose.waitUntil(20_000) {
                        provider.calls > before && compose.onAllNodes(hasTestTag("iris-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun showStarters() {
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("iris-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    val panel = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("iris-panel")))
                    for (id in listOf(R.string.iris_prompt_feature, R.string.iris_prompt_targets, R.string.iris_prompt_draft, R.string.iris_prompt_weather)) {
                        val prompt = hasText(app.getString(id)) and hasClickAction()
                        panel.performScrollToNode(prompt)
                        compose.onNode(prompt).assertIsDisplayed()
                    }
                }
                fun editLast() {
                    compose.onNodeWithTag("iris-edit-last").assertIsDisplayed().performClick()
                }
                fun chooseTopic(title: String) {
                    compose.onNodeWithTag("iris-topics").performClick()
                    compose.onNode(hasText(title) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
                }

                showStarters()
                input.performTextReplacement("fo")
                compose.onNodeWithTag("iris-prompt-completion").performClick()
                input.assertTextContains(app.getString(R.string.iris_suggest_focus))
                assertEquals(0, provider.calls)
                val north = "topic-test north"
                val old = "topic-test **old wording**"
                val replacement = "topic-test revised"
                send(north)
                send(old)
                val literal = hasText(old) and hasAnyAncestor(hasTestTag("iris-panel"))
                compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("iris-panel"))).performScrollToNode(literal)
                compose.onNode(literal).assertIsDisplayed()
                input.performTextReplacement("North ordinary draft")
                editLast()
                input.assertTextContains(old)
                input.performTextReplacement("unsent correction")
                compose.onNodeWithTag("iris-topics").performClick()
                compose.onNodeWithTag("iris-new-topic").performClick()
                compose.onNodeWithTag("iris-cancel-edit").assertDoesNotExist()
                assertEquals("", input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                input.performTextReplacement("Another topic's draft")
                chooseTopic(north)
                input.assertTextContains("unsent correction")
                compose.onNodeWithTag("iris-cancel-edit").performClick()
                input.assertTextContains("North ordinary draft")
                assertEquals(2, provider.calls)
                editLast()
                input.assertTextContains(old)
                send(replacement)
                val revised = listOf("user" to north, "assistant" to "Reply to $north", "user" to replacement)
                assertEquals(revised, provider.lastDialogue)

                compose.onNodeWithTag("iris-topics").performClick()
                compose.onNodeWithTag("iris-new-topic").performClick()
                showStarters()
                val south = "topic-test south"
                send(south)
                assertEquals(listOf("user" to south), provider.lastDialogue)
                val renamed = "M31 tonight"
                compose.onNodeWithTag("iris-topics").performClick()
                compose.onNodeWithContentDescription(app.getString(R.string.iris_rename_named, south)).performClick()
                compose.onNodeWithTag("iris-topic-name").performTextReplacement(" ")
                compose.onNodeWithTag("iris-save-topic-name").assertIsNotEnabled()
                compose.onNodeWithTag("iris-topic-name").performTextReplacement(renamed)
                compose.onNodeWithTag("iris-save-topic-name").performClick()
                compose.onNode(hasText(renamed) and isSelected()).performClick()
                // Recreate the actual overlay to exercise loading conversations from app-private storage.
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
                compose.runOnIdle { mounted.value = true }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasTestTag("iris-topics") and hasText(renamed)).fetchSemanticsNodes().isNotEmpty()
                }
                chooseTopic(north)
                val followup = "topic-test followup"
                send(followup)
                assertEquals(revised + listOf("assistant" to "Reply to $replacement", "user" to followup),
                    provider.lastDialogue)
                val requests = provider.calls
                compose.onNodeWithTag("iris-topics").performClick()
                compose.onNodeWithContentDescription(app.getString(R.string.iris_delete_named, renamed)).performClick()
                compose.onNodeWithTag("iris-confirm-delete").performClick()
                compose.onNodeWithTag("iris-topics").assertTextContains(north).performClick()
                compose.onNode(hasText(renamed) and hasAnyAncestor(isDialog())).assertDoesNotExist()
                assertEquals(requests, provider.calls)
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            store.disable()
            runBlocking { IrisTopicStore(isolated, tools).loadAsync() }
            files.deleteRecursively()
        }
    }

    @Test fun enableFindRecommendPushAndReviseSavedSequence() {
        assumeTrue("Requires isolated emulator app storage", BuildConfig.EMULATOR_TEST)
        val store = IrisConfigStore.get(app)
        assertNull("Use an emulator without personal API credentials", store.load())
        val file = File(app.noBackupFilesDir, "iris-sequence-draft.json")
        val oldDraft = file.takeIf { it.exists() }?.readBytes()
        val sequenceDir = File(app.filesDir, "sequences")
        val originalSequences = sequenceDir.listFiles().orEmpty().map { it.name }.toSet()
        val topicsFile = File(app.noBackupFilesDir, "iris-topics.v1.json")
        val oldTopics = topicsFile.takeIf(File::exists)?.readBytes()
        val exported = File.createTempFile("iris-plan-", ".json", File(app.cacheDir, "media-share").apply { mkdirs() })
        val documentPicker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.CreateDocument)
                    dispatchResult(requestCode, FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", exported))
                }
            }
        }
        val mounted = mutableStateOf(true)
        val prefs = app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        val hadAutoCheck = prefs.contains("update_auto_check")
        val autoCheck = prefs.getBoolean("update_auto_check", true)
        prefs.edit().putBoolean("update_auto_check", false).commit()
        try {
            // Start with a separate assistant document, even if this emulator has a previous test draft.
            if (file.exists()) check(file.delete())
            if (topicsFile.exists()) check(topicsFile.delete())
            IrisLoopbackProvider().use { provider ->
                val vm = compose.runOnIdle {
                    ViewModelProvider(compose.activity, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
                }
                compose.setContent {
                    if (mounted.value) CompositionLocalProvider(LocalActivityResultRegistryOwner provides documentPicker) {
                        MobileObservatoryTheme {
                            Surface(Modifier.fillMaxSize()) { CameraScreen(vm) }
                        }
                    }
                }
                compose.onNodeWithTag("iris-launcher").assertDoesNotExist()
                val area = compose.onNodeWithTag("observatory-workspace-content")
                val originalBounds = area.fetchSemanticsNode().boundsInRoot
                fun openSettings() = compose.onNode(hasContentDescription(app.getString(R.string.cockpit_open_settings))
                    and !hasAnyAncestor(hasTestTag("observatory-workspace-content"))).performClick()
                openSettings()
                compose.onNodeWithTag("iris-switch").performScrollTo().assertIsOff().performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("iris-endpoint") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("iris-endpoint").performScrollTo().performTextReplacement(provider.endpoint)
                compose.onNodeWithTag("iris-api-key").performScrollTo().performTextInput("loopback-only")
                compose.onNodeWithTag("iris-launcher").assertDoesNotExist()
                assertEquals(0, provider.calls)
                compose.onNodeWithTag("iris-enable").assertIsNotEnabled()
                compose.onNodeWithTag("iris-list-models").performScrollTo().performClick()
                val modelRow = hasTestTag("iris-model-option-orbit-chat-7")
                compose.waitUntil(10_000) { compose.onAllNodes(modelRow).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(modelRow).assertTextContains("Orbit Chat", substring = true).performClick()
                compose.onNodeWithTag("iris-model").assertTextContains("orbit-chat-7")
                compose.onNodeWithTag("iris-switch").assertIsOff()
                assertEquals(1, provider.calls)
                compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
                compose.waitUntil(30_000) { store.enabled.value }
                compose.onNodeWithTag("iris-switch").assertIsOn()
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithTag("iris-switch").assertDoesNotExist()
                assertEquals("The avatar must not resize the camera workspace", originalBounds, area.fetchSemanticsNode().boundsInRoot)

                fun openChat() = compose.onNodeWithTag("iris-launcher").assertIsDisplayed().performClick()
                fun submit(prompt: String) {
                    compose.onNodeWithTag("iris-input").performTextReplacement(prompt)
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("iris-send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("iris-send").performClick()
                }
                fun send(prompt: String, requests: Int) {
                    val start = provider.calls
                    submit(prompt)
                    compose.waitUntil(30_000) {
                        provider.calls >= start + requests &&
                            compose.onAllNodes(hasTestTag("iris-input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun history() = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("iris-panel")))
                fun chooseTopic(title: String) {
                    compose.onNodeWithTag("iris-topics").performClick()
                    compose.onNode(hasAnyAncestor(isDialog()) and hasText(title) and hasClickAction()).performClick()
                }
                fun newTopic() {
                    compose.onNodeWithTag("iris-topics").performClick()
                    compose.onNodeWithTag("iris-new-topic").performClick()
                }
                fun cardButton(count: Int, tag: String): SemanticsMatcher {
                    val number = NumberFormat.getNumberInstance()
                    val summary = app.getString(R.string.iris_draft_exposure, count, number.format(30), number.format(count * 30))
                    return hasTestTag(tag) and hasAnyAncestor(hasTestTag("iris-draft") and hasAnyDescendant(hasText(summary)))
                }
                openChat()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasTestTag("iris-topics") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("iris-topics").performClick()
                compose.onNodeWithTag("iris-new-topic").performClick()
                send("find plate solve", 2)
                val solve = hasTestTag("iris-action") and hasText(app.getString(R.string.solve_and_offline_database))
                history().performScrollToNode(solve)
                compose.onNode(solve).assertIsDisplayed().performClick()
                compose.onNodeWithTag("plate-choose-library").assertExists()
                compose.onNodeWithTag("iris-panel").assertDoesNotExist()

                fun visibleWorkspacePixels(): IntArray {
                    val bitmap = area.captureToImage().asAndroidBitmap()
                    return try { workspaceSignature(bitmap) } finally { bitmap.recycle() }
                }
                val barePage = visibleWorkspacePixels()
                openChat()
                send("inspect equipment", 2)
                submit("inspect this image")
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("iris-share-screen").fetchSemanticsNodes().isNotEmpty()
                }
                assertNull("Nothing is sent before consent", provider.workspacePixels)
                val pageWithAssistant = visibleWorkspacePixels()
                compose.onNodeWithTag("iris-share-screen").performClick()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithText("Workspace image received").fetchSemanticsNodes().isNotEmpty()
                }
                val received = requireNotNull(provider.workspacePixels)
                fun distance(reference: IntArray) = reference.indices.sumOf {
                    kotlin.math.abs(reference[it] - received[it])
                }.toDouble() / reference.size
                val cleanError = distance(barePage)
                val coveredError = distance(pageWithAssistant)
                assertTrue("JPEG should show the native page (error $cleanError), assistant panel error $coveredError",
                    cleanError < 8.0 && cleanError + 0.8 < coveredError)
                send("recommend targets", 2)
                val prefix = app.getString(R.string.push_to_title) + " · "
                val guide = hasTestTag("iris-action") and hasText(prefix, substring = true)
                history().performScrollToNode(guide)
                val candidate = compose.onAllNodes(guide).onFirst()
                val id = candidate.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
                    .substringAfter(prefix)
                assertTrue("A guide card carries a local catalog ID", id.isNotBlank())
                candidate.performClick()
                compose.onNodeWithTag("iris-panel").assertDoesNotExist()
                compose.onNodeWithTag("push-task-target").assertTextContains("$id · ", substring = true)
                    .assertIsDisplayed()

                openChat()
                newTopic()
                provider.holdNextReply()
                submit("create m31")
                compose.waitUntil(30_000) { provider.isHoldingReply }
                val savedName = vm.sequenceRuntime.templateNames().single { "$it.json" !in originalSequences }
                val savedFile = File(sequenceDir, "$savedName.json")
                assertEquals(20, parseNinaSequence(savedFile.readText()).plannedFrames())
                history().performScrollToNode(cardButton(20, "iris-export"))
                newTopic()
                provider.releaseReply()
                compose.onNodeWithTag("iris-draft").assertDoesNotExist()
                compose.onNodeWithText(app.getString(R.string.iris_thinking)).assertDoesNotExist()
                compose.onNodeWithTag("iris-input").assertIsEnabled()
                send("recommend targets", 2)
                history().performScrollToNode(guide)
                compose.onAllNodes(guide).onFirst().assertIsDisplayed()
                compose.onNodeWithTag("iris-draft").assertDoesNotExist()
                send("read empty draft", 2)
                send("create m42", 2)
                history().performScrollToNode(hasTestTag("iris-draft"))
                compose.onNodeWithTag("iris-draft").assertIsDisplayed()
                // Reload from disk while the M42 topic is current, then edit the earlier M31.
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
                runBlocking { IrisTopicStore(app).loadAsync() }
                compose.runOnIdle { mounted.value = true }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("iris-launcher").fetchSemanticsNodes().isNotEmpty() }
                openChat()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasTestTag("iris-topics") and hasText("recommend targets"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                chooseTopic("create m31")
                history().performScrollToNode(hasText(app.getString(R.string.iris_sequence_receipt)))
                compose.onAllNodes(guide).assertCountEquals(0)
                history().performScrollToNode(cardButton(20, "iris-export"))
                send("change count", 3)
                assertEquals(40, parseNinaSequence(savedFile.readText()).plannedFrames())
                val m42 = vm.sequenceRuntime.templateNames().filter { "$it.json" !in originalSequences }.single { it != savedName }
                assertEquals(7, parseNinaSequence(File(sequenceDir, "$m42.json").readText()).plannedFrames())
                val exportOriginal = cardButton(20, "iris-export")
                history().performScrollToNode(exportOriginal)
                compose.onNode(exportOriginal).assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { exported.length() > 0 }
                assertEquals(20, parseNinaSequence(exported.readText()).plannedFrames())
                if (SequenceFeature.ENABLED) {
                    val openRevision = cardButton(40, "iris-open-sequence")
                    history().performScrollToNode(openRevision)
                    compose.onNode(openRevision).assertIsDisplayed().performClick()
                    compose.onNodeWithTag("iris-panel").assertDoesNotExist()
                    compose.onNodeWithTag("sequence_start_plan").assertExists()
                    compose.runOnIdle {
                        val plan = vm.sequenceRuntime.draft.value
                        assertEquals("M31", plan.title.replace(" ", "").uppercase())
                        assertEquals(40, plan.rows.single().count)
                        assertEquals(30.0, plan.rows.single().exposureSeconds, 0.0)
                        assertEquals(SequencePhase.Idle, vm.sequenceRuntime.state.value.phase)
                        assertTrue(vm.sequenceRuntime.frames.value.isEmpty())
                    }
                    openChat()
                } else {
                    compose.onNodeWithTag("iris-open-sequence").assertDoesNotExist()
                }
                compose.onNodeWithTag("iris-topics").performClick()
                val activeTopic = compose.onNode(isSelected() and hasAnyAncestor(isDialog()))
                    .fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("iris-topic-")
                compose.onNodeWithTag("iris-delete-topic-$activeTopic").performClick()
                compose.onNodeWithTag("iris-confirm-delete").performClick()
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                openSettings()
                val finalCalls = provider.calls
                compose.onNodeWithTag("iris-switch").performScrollTo().assertIsOn().performClick().assertIsOff()
                compose.onNodeWithTag("iris-launcher").assertDoesNotExist()
                compose.waitForIdle()
                assertEquals(finalCalls, provider.calls)
                assertEquals(40, parseNinaSequence(savedFile.readText()).plannedFrames())
            }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            runBlocking { IrisTopicStore(app).loadAsync() }
            store.disable()
            if (oldDraft != null) file.writeBytes(oldDraft) else file.delete()
            if (oldTopics != null) topicsFile.writeBytes(oldTopics) else topicsFile.delete()
            exported.delete()
            sequenceDir.listFiles().orEmpty().filter { it.isFile && it.name !in originalSequences }.forEach { it.delete() }
            if (hadAutoCheck) prefs.edit().putBoolean("update_auto_check", autoCheck).commit()
            else prefs.edit().remove("update_auto_check").commit()
        }
    }
}
