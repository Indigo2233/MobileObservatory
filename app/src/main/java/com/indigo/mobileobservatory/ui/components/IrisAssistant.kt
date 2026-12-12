package com.indigo.mobileobservatory.ui.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.*
import com.indigo.mobileobservatory.sequence.toJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.text.NumberFormat
import kotlin.math.roundToInt

@Composable
fun IrisLauncher(redNightMode: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("iris-launcher")) {
        IrisPortrait(redNightMode, Modifier.size(32.dp), stringResource(R.string.iris_open))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IrisAssistantOverlay(
    tools: IrisTools, screen: String, redNightMode: Boolean, expanded: Boolean,
    onDismiss: () -> Unit, onAction: (IrisAction) -> Unit,
    onOpenDraft: ((IrisDraft) -> Unit)? = null,
    stateContext: () -> String = { screen },
    captureScreen: (suspend () -> String?)? = null,
    onlineSession: () -> IrisSkyLookup = tools::onlineSession
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val menuPaths = remember(context, tools) { IrisMenuPaths(context) }
    val store = remember(context) { IrisConfigStore.get(context) }
    val library = remember(context, tools) { IrisTopicStore(context, tools) }
    var topics by remember(library) { mutableStateOf<IrisTopics?>(null) }
    DisposableEffect(library) {
        val detach = library.observeReceipts({ topics }, { topics = it })
        onDispose { detach() }
    }
    val topic = topics?.active
    val editing = topic?.editingInput
    var pendingQuestion by remember(library) { mutableStateOf<String?>(null) }
    var showTopics by remember(library) { mutableStateOf(false) }
    var dirtyInput by remember(library) { mutableStateOf(false) }
    val inputFocus = remember { FocusRequester() }
    var request by remember(tools) { mutableStateOf<Job?>(null) }
    val latestCapture by rememberUpdatedState(captureScreen)
    var shareDecision by remember(tools) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var lookup by remember(tools) { mutableStateOf<IrisLookupApproval?>(null) }
    var position by remember(library, topic?.id, expanded) { mutableStateOf<IrisAction.ShowPosition?>(null) }
    var hiddenForCapture by remember(tools) { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var generation by remember(tools) { mutableIntStateOf(0) }
    var errorRes by remember(tools) { mutableIntStateOf(0) }
    var config by remember(tools) { mutableStateOf<IrisConfig?>(null) }
    var legacyChecked by remember(tools) { mutableStateOf(false) }
    var legacyRetry by remember(tools) { mutableIntStateOf(0) }
    var legacyReadFailed by remember(tools) { mutableStateOf(false) }
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportTopic by rememberSaveable { mutableStateOf<String?>(null) }
    var preparingExport by remember { mutableStateOf(false) }
    var exportRes by remember { mutableIntStateOf(0) }
    val playback = remember(tools) { IrisPlayback() }

    fun saveTopics(apiKey: String? = config?.key) {
        val state = topics ?: return
        val key = apiKey ?: return
        dirtyInput = false
        library.enqueueSave(state, key) {
            if (topics === state) {
                dirtyInput = true
                errorRes = R.string.iris_topics_save_failed
            }
        }
    }
    fun changeInput(value: String) {
        if (topics?.activeId != topic?.id) return
        topics = if (editing != null) topics?.withEditingInput(value) else topics?.withInput(value)
        dirtyInput = true
    }
    fun editLast(value: String?) {
        if (topics?.activeId != topic?.id) return
        topics = topics?.withEditingInput(value)
        errorRes = 0
        saveTopics()
    }
    fun cancelRequest() {
        playback.play(IrisMotion.IDLE)
        generation++
        request?.cancel()
        shareDecision = null
        lookup = null
        position = null
        hiddenForCapture = null
        request = null
        pendingQuestion = null
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(expanded, tools, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                cancelRequest()
                if (dirtyInput) saveTopics()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            cancelRequest()
            if (dirtyInput) saveTopics()
            showTopics = false
        }
    }
    LaunchedEffect(expanded, tools) {
        config = null
        if (expanded && store.enabled.value) {
            try {
                val connection = withContext(Dispatchers.IO) { store.load() }
                if (connection != null && topics == null) topics = library.loadAsync()
                config = connection
                if (config == null) errorRes = R.string.iris_store_failed
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { errorRes = R.string.iris_store_failed }
        }
    }
    LaunchedEffect(expanded, tools, config != null, legacyRetry) {
        if (expanded && config != null && !legacyChecked) {
            try {
                withContext(Dispatchers.IO) { tools.migrateLegacyDraft() }
                legacyChecked = true
                legacyReadFailed = false
            } catch (c: CancellationException) { throw c }
            catch (_: IOException) {
                legacyReadFailed = true
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pendingExport
        val sourceTopic = pendingExportTopic
        pendingExport = null
        pendingExportTopic = null
        if (uri != null) {
            scope.launch {
                val status = try {
                    if (json == null) throw IOException()
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                            stream.write(json.toByteArray(Charsets.UTF_8))
                        } ?: throw IOException()
                    }
                    R.string.iris_exported
                } catch (c: CancellationException) { throw c }
                catch (_: Exception) { R.string.iris_export_failed }
                if (sourceTopic == topics?.activeId) exportRes = status
            }
        }
    }
    fun exportSnapshot(source: String, snapshot: IrisDraft) {
        if (preparingExport || pendingExportTopic != null || source != topics?.activeId) return
        val current = generation
        preparingExport = true
        scope.launch {
            try {
                val json = withContext(Dispatchers.Default) { snapshot.sequence().toJson() }
                if (generation != current || topics?.activeId != source) return@launch
                pendingExport = json
                pendingExportTopic = source
                val target = snapshot.targetId.replace(Regex("[^A-Za-z0-9_-]"), "_")
                export.launch("Iris-$target.json")
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) {
                pendingExport = null
                pendingExportTopic = null
                if (topics?.activeId == source) exportRes = R.string.iris_export_failed
            } finally {
                preparingExport = false
            }
        }
    }
    if (!expanded) return
    IrisPlaybackClock(playback, requestInFlight = { request?.isActive == true })
    fun close() {
        cancelRequest()
        if (dirtyInput) saveTopics()
        onDismiss()
    }
    BackHandler {
        if (editing != null && request == null) editLast(null) else close()
    }
    fun switchTopic(next: IrisTopics) {
        if (next.activeId != topics?.activeId) {
            cancelRequest()
            errorRes = 0
            exportRes = 0
            focus.clearFocus()
        }
        topics = next
        saveTopics()
        showTopics = false
    }
    fun send(raw: String) {
        val question = raw.trim().take(2000)
        val settings = config ?: return
        if (topic == null || topics?.activeId != topic.id) return
        if (question.isBlank() || request != null || !store.enabled.value) return
        val current = ++generation
        val replacing = editing != null
        if (!replacing) {
            topics = topics?.withInput(question)
            dirtyInput = true
        }
        pendingQuestion = question
        playback.play(IrisMotion.THINK)
        val history = topic.historyFor(question, replacing).map(menuPaths::forDisplay)
        val localTools = tools.definitions() + IrisSkyLookup.tool
        val pageState = tools.navigationContext(screen) + "\n" + stateContext()
        focus.clearFocus()
        errorRes = 0
        exportRes = 0
        request = scope.launch {
            val cards = mutableListOf<IrisAction>()
            var previousDraft = topic.draftBeforeQuestion(replacing)
            var savedDraft: IrisDraft? = null
            var hasReceipt = false
            var expectedTurns = topic.turns
            fun stillHere() = store.enabled.value && generation == current && topics?.activeId == topic.id
            suspend fun shareCurrentWorkspace(): String? {
                if (!stillHere() || latestCapture == null) return null
                val decision = CompletableDeferred<Boolean>()
                shareDecision = decision
                val approved = try {
                    decision.await()
                } finally {
                    if (shareDecision === decision) shareDecision = null
                }
                if (!approved || !stillHere()) return null
                val hidden = CompletableDeferred<Unit>()
                hiddenForCapture = hidden
                return try {
                    withTimeoutOrNull(4_000) {
                        hidden.await()
                        if (stillHere()) latestCapture?.invoke()?.takeIf { stillHere() } else null
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                finally {
                    if (hiddenForCapture === hidden) hiddenForCapture = null
                }
            }
            val online = onlineSession()
            suspend fun approve(query: IrisLookup): Boolean {
                if (!stillHere()) return false
                val approval = IrisLookupApproval(query)
                lookup = approval
                return try {
                    approval.decision.await() && stillHere()
                } finally {
                    if (lookup === approval) lookup = null
                }
            }
            fun saveReply(text: String, receipt: IrisDraft? = null) {
                val actions = cards.distinct().take(12)
                val replaceLast = replacing || hasReceipt
                if (!scope.isActive) {
                    if (receipt != null) library.enqueueReceipt(topic.id, expectedTurns, question, text, actions,
                        replaceLast, receipt, settings.key)
                    return
                }
                val state = topics ?: return
                val next = state.completeInTopic(topic.id, question, text, actions, replaceLast, savedDraft, expectedTurns)
                if (next === state) return
                topics = next
                expectedTurns = next.items.first { it.id == topic.id }.turns
                if (generation == current && next.activeId == topic.id) pendingQuestion = null
                saveTopics(settings.key)
            }
            try {
                val share: (suspend () -> String?)? = if (captureScreen != null) ::shareCurrentWorkspace else null
                val answer = IrisService.reply(context, settings, history, pageState, localTools, share) { name, args ->
                    if (name == IrisSkyLookup.NAME) {
                        val fetched = online.query(args, ::approve)
                        if (!stillHere()) throw CancellationException()
                        cards += fetched.actions
                        return@reply fetched.output
                    }
                    ensureActive()
                    if (!store.enabled.value || generation != current) throw CancellationException()
                    val result = tools.call(name, args, topicId = topic.id, previousDraft = previousDraft) { committed ->
                        // A completed native write belongs to its sender even if they just changed topics.
                        previousDraft = committed
                        savedDraft = committed
                        saveReply(context.getString(R.string.iris_sequence_receipt), committed)
                        hasReceipt = true
                    }
                    ensureActive()
                    if (!store.enabled.value || generation != current) throw CancellationException()
                    cards += result.actions
                    result.output
                }
                ensureActive()
                if (stillHere()) {
                    saveReply(answer)
                    playback.play(IrisMotion.REPLY)
                }
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                if (generation == current) {
                    playback.play(IrisMotion.ERROR)
                    errorRes = irisErrorLabel(e)
                }
            } finally {
                if (generation == current) {
                    request = null
                    pendingQuestion = null
                }
            }
        }
    }
    val pending = request != null
    val turns = remember(topic?.turns, menuPaths) {
        topic?.turns.orEmpty().map { turn ->
            val visible = menuPaths.forDisplay(turn.message)
            if (visible === turn.message) turn else turn.copy(message = visible)
        }
    }
    val input = if (pending) "" else editing ?: topic?.input.orEmpty()
    val title = topic?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.iris_empty_topic)
    lookup?.let { IrisOnlineConsent(it) }
    position?.let { selected ->
        IrisPositionDialog(selected.position, onDismiss = { position = null }) {
            position = null
            if (topics?.activeId == topic?.id && !pending && store.enabled.value) {
                close()
                onAction(selected)
            }
        }
    }
    hiddenForCapture?.let { hidden ->
        // Start after the panel has left composition and the underlying workspace has drawn.
        LaunchedEffect(hidden) {
            withFrameNanos { }
            withFrameNanos { }
            hidden.complete(Unit)
        }
        return
    }
    if (showTopics) topics?.let { state ->
        IrisTopicChooser(state, onSelect = { id -> topics?.select(id)?.let(::switchTopic) },
            onNew = { topics?.newTopic()?.let(::switchTopic) },
            onRename = { id, name ->
                topics = topics?.rename(id, name)
                saveTopics()
            },
            onDelete = { id -> topics?.delete(id)?.let(::switchTopic) }, onDismiss = { showTopics = false })
    }
    val window = LocalView.current.rootView
    var spaceBelowWorkspace by remember(window) { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { host ->
        // IME insets start at the window bottom, but this host ends above the phone's bottom bar.
        val hostBottom = host.positionInWindow().y.roundToInt() + host.size.height
        spaceBelowWorkspace = (window.height - hostBottom).coerceAtLeast(0)
    }.consumeWindowInsets(WindowInsets(bottom = spaceBelowWorkspace)).imePadding()) {
        val wide = maxWidth > maxHeight && maxWidth >= 480.dp
        val compact = turns.isEmpty() && !pending
        val portraitHeight = if (compact) (maxHeight * 0.62f).coerceAtMost(320.dp) else maxHeight.coerceAtMost(560.dp)
        val bounds = if (wide) Modifier.align(Alignment.CenterEnd)
            .width(maxWidth.coerceAtMost(440.dp)).fillMaxHeight() else
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = portraitHeight)
        Surface(modifier = bounds.testTag("iris-panel"),
            shape = if (wide) RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
                else RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
            tonalElevation = 3.dp, shadowElevation = 8.dp) {
            key(topic?.id) {
                Column(Modifier.padding(horizontal = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IrisPuppetButton(playback, redNightMode)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f).heightIn(min = 48.dp).testTag("iris-topics")
                            .clickable(enabled = topics != null && config != null,
                                onClickLabel = stringResource(R.string.iris_topics)) {
                                focus.clearFocus()
                                showTopics = true
                            }, verticalArrangement = Arrangement.Center) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title, modifier = Modifier.weight(1f, fill = false), maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                Icon(Icons.Default.ExpandMore, stringResource(R.string.iris_topics), Modifier.size(20.dp))
                            }
                            val subtitle = listOfNotNull(
                                if (BuildConfig.IRIS_PERSONA_LOCAL_ENABLED) null else stringResource(R.string.iris_basic_mode),
                                screen.takeIf(String::isNotBlank)
                            ).joinToString(" · ")
                            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        IrisPlaybackControl(playback)
                        IconButton(onClick = ::close) { Icon(Icons.Default.Close, stringResource(R.string.iris_close)) }
                    }
                    Divider()
                    shareDecision?.let { decision ->
                        Text(stringResource(R.string.iris_share_workspace_prompt, config?.model.orEmpty()),
                            style = MaterialTheme.typography.bodyMedium)
                        Row {
                            TextButton(onClick = { decision.complete(true) }, modifier = Modifier.testTag("iris-share-screen")) {
                                Text(stringResource(R.string.iris_share_workspace_once))
                            }
                            TextButton(onClick = { decision.complete(false) }, modifier = Modifier.testTag("iris-share-text")) {
                                Text(stringResource(R.string.iris_share_workspace_skip))
                            }
                        }
                    }
                    if (legacyReadFailed) {
                        TextButton(onClick = { legacyRetry++ }) { Text(stringResource(R.string.iris_retry_sequence)) }
                    }
                    val showHistory = turns.isNotEmpty() || pendingQuestion != null
                    if (config?.toolsEnabled == false) {
                        Text(stringResource(R.string.iris_chat_only), style = MaterialTheme.typography.bodySmall)
                    }
                    // The newest item is anchored beside the composer without forcing a second measurement.
                    val scroll = rememberLazyListState()
                    LazyColumn(state = scroll, reverseLayout = showHistory, modifier = Modifier.weight(1f, fill = wide || showHistory).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp, if (showHistory) Alignment.Bottom else Alignment.Top),
                        contentPadding = PaddingValues(vertical = 8.dp)) {
                        if (!showHistory && config != null) {
                            val starters = if (config?.toolsEnabled == false)
                                listOf(R.string.iris_prompt_eyepiece, R.string.iris_prompt_calibration, R.string.iris_prompt_focus)
                            else listOf(R.string.iris_prompt_feature, R.string.iris_prompt_targets, R.string.iris_prompt_draft,
                                R.string.iris_prompt_weather)
                            item {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (id in starters) {
                                        val prompt = stringResource(id)
                                        OutlinedButton(onClick = { send(prompt) },
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                            Text(prompt)
                                        }
                                    }
                                }
                            }
                        }
                        if (exportRes != 0) item { Text(stringResource(exportRes), style = MaterialTheme.typography.bodySmall) }
                        if (pending) item {
                            Text(stringResource(R.string.iris_thinking), style = MaterialTheme.typography.bodySmall)
                        }
                        if (errorRes != 0) item {
                            Text(stringResource(errorRes), color = MaterialTheme.colorScheme.error)
                        }
                        pendingQuestion?.let { question ->
                            item { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                                Text(question, Modifier.background(MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(10.dp)).padding(8.dp), style = MaterialTheme.typography.bodyMedium)
                            } }
                        }
                        items(turns.asReversed()) { turn ->
                            val user = turn.message.role == "user"
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                                if (user) Text(turn.message.text, Modifier.background(MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(10.dp)).padding(8.dp), style = MaterialTheme.typography.bodyMedium)
                                else IrisMarkdownText(turn.message.text)
                                for (action in turn.actions) {
                                    when (action) {
                                        is IrisAction.Citation -> IrisCitation(action)
                                        is IrisAction.ShowPosition -> TextButton(
                                            onClick = { position = action }, enabled = !pending,
                                            modifier = Modifier.testTag("iris-position")
                                        ) { Text(stringResource(R.string.iris_map_target, action.label)) }
                                        else -> TextButton(onClick = { close(); onAction(action) },
                                            enabled = !pending, modifier = Modifier.testTag("iris-action")) { Text(action.label) }
                                    }
                                }
                                turn.draft?.let { snapshot ->
                                    IrisDraftCard(snapshot, enabled = !pending && !preparingExport && pendingExportTopic == null, onOpen = onOpenDraft?.let { open ->
                                        { close(); open(snapshot) }
                                    }) {
                                        topic?.let { exportSnapshot(it.id, snapshot) }
                                    }
                                }
                            }
                        }
                    }
                    if (editing != null && !pending) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.iris_editing_last), Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { editLast(null) }, modifier = Modifier.testTag("iris-cancel-edit")) {
                                Text(stringResource(android.R.string.cancel))
                            }
                        }
                    }
                    if (input.isNotBlank() && !pending)
                        IrisPromptSuggestions(input = input, toolsEnabled = config?.toolsEnabled != false, onPick = ::changeInput)
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = input, onValueChange = ::changeInput, enabled = !pending && config != null,
                            placeholder = { Text(stringResource(R.string.iris_ask), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = if (!pending && editing == null && topic?.lastQuestion != null) {{
                                IconButton(onClick = {
                                    editLast(topics?.active?.lastQuestion)
                                    inputFocus.requestFocus()
                                }, modifier = Modifier.testTag("iris-edit-last")) {
                                    Icon(Icons.Default.Edit, stringResource(R.string.iris_edit_last))
                                }
                            }} else null,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { send(input) }), singleLine = true,
                            modifier = Modifier.weight(1f).focusRequester(inputFocus).testTag("iris-input"))
                        if (pending) TextButton(onClick = ::cancelRequest) {
                            Text(stringResource(android.R.string.cancel))
                        } else if (input.isBlank()) key(library, topic?.id, editing != null) {
                            IrisVoiceButton(config != null && topic != null,
                                turns.lastOrNull { it.message.role == "assistant" }?.message?.text) { speech ->
                                if (request == null && topics?.activeId == topic?.id && store.enabled.value &&
                                    (topics?.active?.editingInput ?: topics?.active?.input).isNullOrBlank()) {
                                    changeInput(speech)
                                }
                            }
                        } else IconButton(enabled = config != null, onClick = { send(input) },
                            modifier = Modifier.testTag("iris-send")) {
                            Icon(Icons.Default.ArrowUpward, stringResource(R.string.iris_send))
                        }
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun IrisDraftCard(
    draft: IrisDraft, enabled: Boolean, onOpen: (() -> Unit)? = null, onExport: () -> Unit
) {
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }
    OutlinedCard(Modifier.fillMaxWidth().testTag("iris-draft")) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(stringResource(R.string.iris_draft_title, draft.targetId), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.iris_draft_exposure, draft.count, number.format(draft.exposureSeconds),
                number.format(draft.totalSeconds)), style = MaterialTheme.typography.bodyMedium)
            if (onOpen == null) Text(stringResource(R.string.iris_sequence_editor_hidden),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onOpen != null) {
                    Button(onClick = onOpen, enabled = enabled, modifier = Modifier.testTag("iris-open-sequence")) {
                        Text(stringResource(R.string.iris_open_saved_sequence))
                    }
                }
                TextButton(onClick = onExport, enabled = enabled, modifier = Modifier.testTag("iris-export")) {
                    Text(stringResource(R.string.iris_export))
                }
            }
        }
    }
}
