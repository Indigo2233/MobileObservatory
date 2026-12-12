package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val MAX_TOPICS = 20
private const val MAX_TURNS = 24 // 12 complete question/answer pairs
private const val MAX_INPUT = 2000
private const val MAX_REPLY = 12000
private const val MAX_CARDS = 12
internal const val IRIS_TOPIC_NAME_LIMIT = 64
private val spaces = Regex("\\s+")

private fun String.singleLine() = spaces.replace(trim(), " ")

private fun String.capTitle(): String {
    if (codePointCount(0, length) <= IRIS_TOPIC_NAME_LIMIT) return this
    return substring(0, offsetByCodePoints(0, IRIS_TOPIC_NAME_LIMIT))
}

internal fun normalizedIrisTopicName(value: String): String? = value.singleLine().takeIf {
    it.isNotBlank() && it.codePointCount(0, it.length) <= IRIS_TOPIC_NAME_LIMIT
}

internal data class IrisTurn(
    val message: IrisMessage,
    val actions: List<IrisAction> = emptyList(),
    val draft: IrisDraft? = null
)

internal fun IrisAction.topicReference(): String = when (this) {
    is IrisAction.OpenFeature -> "feature:${destination.name}:${argument.orEmpty()}"
    is IrisAction.OpenWorkspace -> "workspace:${workspace.name}"
    is IrisAction.PushTarget -> "target:${target.id}"
}

internal data class IrisTopic(
    val id: String = UUID.randomUUID().toString(),
    internal val firstQuestion: String = "",
    val turns: List<IrisTurn> = emptyList(),
    val input: String = "",
    val customTitle: String? = null,
    val earlierDraft: IrisDraft? = null,
    val editingInput: String? = null,
    val endpointScope: String? = null
) {
    val title: String get() = customTitle ?: firstQuestion.singleLine().capTitle()
    val lastQuestion: String? get() = turns.getOrNull(turns.size - 2)?.message?.text

    internal fun beforeQuestion(editing: Boolean): List<IrisTurn> =
        if (editing) turns.dropLast(2) else turns

    fun draftBeforeQuestion(editing: Boolean): IrisDraft? =
        beforeQuestion(editing).asReversed().firstNotNullOfOrNull { it.draft } ?: earlierDraft

    fun historyFor(question: String, editing: Boolean): List<IrisMessage> =
        beforeQuestion(editing).takeLast(14).map { it.message } + IrisMessage("user", question)
}

internal data class IrisTopics(
    val items: List<IrisTopic> = listOf(IrisTopic()),
    val activeId: String = items.first().id
) {
    val active: IrisTopic get() = items.first { it.id == activeId }
    val canCreate: Boolean get() = items.size < MAX_TOPICS

    /** An old unscoped conversation can be read locally, but never sent without consent. */
    fun forEndpoint(scope: String): IrisTopics {
        if (active.endpointScope == scope) return this
        items.firstOrNull { it.endpointScope == scope }?.let { return select(it.id) }
        if (active == IrisTopic(id = active.id)) return bindActive(scope)
        return newTopic(scope)
    }

    fun bindActive(scope: String) = replaceTopic(active.copy(endpointScope = scope))

    fun newTopic(scope: String? = active.endpointScope): IrisTopics {
        if (!canCreate) return this
        val topic = IrisTopic(endpointScope = scope)
        return IrisTopics(listOf(topic) + items, topic.id)
    }

    fun select(id: String) = if (items.any { it.id == id }) copy(activeId = id) else this

    fun rename(id: String, name: String): IrisTopics {
        val title = normalizedIrisTopicName(name) ?: return this
        return copy(items = items.map { if (it.id == id) it.copy(customTitle = title) else it })
    }

    fun delete(id: String): IrisTopics {
        val remaining = items.filterNot { it.id == id }
        if (remaining.isEmpty()) return IrisTopics()
        return IrisTopics(remaining, if (activeId == id) remaining.first().id else activeId)
    }

    private fun replaceTopic(topic: IrisTopic) = copy(items = items.map { if (it.id == topic.id) topic else it })

    fun withInput(text: String) = replaceTopic(active.copy(input = text.take(MAX_INPUT)))

    fun withEditingInput(text: String?) = replaceTopic(active.copy(
        editingInput = if (active.lastQuestion != null) text?.take(MAX_INPUT) else null
    ))

    /** The caller invokes this only after a successful reply. Nothing mutates the old exchange during editing. */
    fun complete(
        question: String, answer: String, actions: List<IrisAction>, editing: Boolean, draft: IrisDraft? = null
    ): IrisTopics = completeInTopic(activeId, question, answer, actions, editing, draft)

    fun completeInTopic(
        id: String, question: String, answer: String, actions: List<IrisAction>, editing: Boolean,
        draft: IrisDraft?, expectedTurns: List<IrisTurn>? = null
    ): IrisTopics {
        val topic = items.firstOrNull { it.id == id } ?: return this
        if (expectedTurns != null && topic.turns != expectedTurns) return this
        // A late append would make an ongoing pencil edit point at a different question.
        if (expectedTurns != null && !editing && topic.editingInput != null) return this
        val previous = topic.beforeQuestion(editing)
        val user = IrisTurn(IrisMessage("user", question.take(MAX_INPUT)))
        val reply = IrisTurn(IrisMessage("assistant", answer.take(MAX_REPLY)), actions.distinct().take(MAX_CARDS), draft)
        val first = if (previous.isEmpty()) user.message.text else topic.firstQuestion
        val evicted = previous.take((previous.size - (MAX_TURNS - 2)).coerceAtLeast(0))
        val earlierDraft = evicted.asReversed().firstNotNullOfOrNull { it.draft } ?: topic.earlierDraft
        val input = if (editing || (expectedTurns != null && topic.input.trim() != question)) topic.input else ""
        val pendingEdit = if (expectedTurns != null) topic.editingInput?.takeUnless { it.trim() == question } else null
        return replaceTopic(topic.copy(firstQuestion = first, input = input, editingInput = pendingEdit, earlierDraft = earlierDraft,
            turns = previous.takeLast(MAX_TURNS - 2) + user + reply))
    }
}

private typealias ReceiptUpdate = (IrisTopics) -> IrisTopics

internal class IrisTopicStore(context: Context, tools: IrisTools = IrisTools(context)) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "iris-topics.v1.json"))
    private val readsInProgress = mutableSetOf<(ReceiptUpdate) -> Unit>()
    private val restoreAction = tools::restoreAction
    private val saveRevision = AtomicLong()

    // Serial ordering is shared across activity recreation. A newly opened panel reads its predecessor's last save.
    private companion object {
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "iris-topic-storage") }
        val dispatcher = executor.asCoroutineDispatcher()
        // Accessed on the main thread, only while an Iris overlay is installed.
        val listeners = mutableMapOf<File, MutableSet<(ReceiptUpdate) -> Unit>>()
        const val MAX_FILE_BYTES = 24 * 1024 * 1024
    }

    suspend fun loadAsync(): IrisTopics = withContext(Dispatchers.Main.immediate) {
        val received = mutableListOf<ReceiptUpdate>()
        val collect: (ReceiptUpdate) -> Unit = { received.add(it) }
        readsInProgress.add(collect)
        try {
            val loaded = withContext(dispatcher) { load() }
            received.fold(loaded) { state, apply -> apply(state) }
        } finally {
            readsInProgress.remove(collect)
        }
    }

    fun observeReceipts(read: () -> IrisTopics?, update: (IrisTopics) -> Unit): () -> Unit {
        val observers = listeners.getOrPut(file.baseFile) { mutableSetOf() }
        val observer: (ReceiptUpdate) -> Unit = { apply ->
            val state = read()
            if (state != null) {
                val merged = apply(state)
                if (merged !== state) update(merged)
            }
            readsInProgress.forEach { it(apply) }
        }
        observers.add(observer)
        return {
            observers.remove(observer)
            if (observers.isEmpty()) listeners.remove(file.baseFile)
        }
    }

    fun enqueueSave(value: IrisTopics, apiKey: String, onFailure: () -> Unit = {}) =
        enqueueWrite(onFailure) { save(value, apiKey) }

    /** A panel can close before the plan library acknowledges a write. Update only the submitted exchange. */
    fun enqueueReceipt(
        id: String, expectedTurns: List<IrisTurn>, question: String, answer: String, actions: List<IrisAction>,
        editing: Boolean, draft: IrisDraft, apiKey: String, onFailure: () -> Unit = {}
    ) {
        fun merge(state: IrisTopics): IrisTopics {
            val origin = state.items.firstOrNull { it.id == id } ?: return state
            // Reopening can translate labels and resolve a catalog alias (e.g. M31 -> M 31).
            if (origin.turns != expectedTurns) {
                val restored = expectedTurns.map { turn ->
                    turn.copy(actions = turn.actions.mapNotNull { action ->
                        val ref = action.topicReference()
                        if (apiKey.isNotEmpty() && ref.contains(apiKey)) null else restoreAction(ref)
                    })
                }
                if (encodeExchanges(origin.turns, apiKey).toString() != encodeExchanges(restored, apiKey).toString()) {
                    return state
                }
            }
            val submitted = question.forDisk(MAX_INPUT, apiKey)
            val composer = if (editing) origin.editingInput else origin.input
            val storedQuestion = if (composer?.trim() == submitted) submitted else question
            return state.completeInTopic(id, storedQuestion, answer, actions, editing, draft, expectedTurns = origin.turns)
        }
        enqueueWrite(onFailure) {
            val current = load()
            val updated = merge(current)
            if (updated !== current) save(updated, apiKey)
        }
        // Enqueue persistence first. Later saves by an already open successor include the receipt too.
        val deliver = Runnable { listeners[file.baseFile]?.toList()?.forEach { it(::merge) } }
        if (Looper.myLooper() == Looper.getMainLooper()) deliver.run() else Handler(Looper.getMainLooper()).post(deliver)
    }

    private fun enqueueWrite(onFailure: () -> Unit, write: () -> Unit) {
        val revision = saveRevision.incrementAndGet()
        executor.execute {
            try {
                write()
            } catch (_: Exception) {
                Handler(Looper.getMainLooper()).post {
                    if (saveRevision.get() == revision) onFailure()
                }
            }
        }
    }

    private fun load(): IrisTopics {
        try {
            return file.openRead().use { stream ->
                if (stream.channel.size() > MAX_FILE_BYTES) throw IOException("Iris history is too large")
                val data = JSONObject(stream.bufferedReader(Charsets.UTF_8).readText())
                decodeTopics(data, restoreAction)
            }
        } catch (_: FileNotFoundException) {
            return IrisTopics()
        } catch (e: JSONException) {
            throw IOException("Iris history could not be read", e)
        }
    }

    private fun save(topics: IrisTopics, apiKey: String) {
        val bytes = encodeTopics(topics, apiKey).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) throw IOException("Iris history is too large")
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
    }
}

private fun String.forDisk(limit: Int, apiKey: String) =
    (if (apiKey.isEmpty()) this else replace(apiKey, "[redacted]")).take(limit)

private fun IrisDraft.forDisk(apiKey: String): JSONObject? = takeUnless { apiKey.isNotEmpty() && apiKey in targetId }
    ?.let { it.summary().put("ra_hours", it.raHours).put("dec_degrees", it.decDeg) }

private fun encodeExchanges(turns: List<IrisTurn>, apiKey: String): JSONArray {
    val exchanges = JSONArray()
    for ((user, reply) in turns.chunked(2)) {
        val cards = JSONArray()
        reply.actions.map { it.topicReference() }.filter { apiKey.isEmpty() || !it.contains(apiKey) }
            .forEach { cards.put(it) }
        exchanges.put(JSONObject().put("question", user.message.text.forDisk(MAX_INPUT, apiKey))
            .put("reply", reply.message.text.forDisk(MAX_REPLY, apiKey)).put("cards", cards)
            .put("draft", reply.draft?.forDisk(apiKey)))
    }
    return exchanges
}

internal fun encodeTopics(topics: IrisTopics, apiKey: String): JSONObject {
    val entries = JSONArray()
    for (topic in topics.items) {
        val customTitle = topic.customTitle?.forDisk(MAX_INPUT, apiKey)?.capTitle()
        entries.put(JSONObject().put("id", topic.id).put("firstQuestion", topic.firstQuestion.forDisk(MAX_INPUT, apiKey))
            .put("customTitle", customTitle)
            .put("endpointScope", topic.endpointScope)
            .put("earlierDraft", topic.earlierDraft?.forDisk(apiKey))
            .put("editingInput", topic.editingInput?.forDisk(MAX_INPUT, apiKey))
            .put("input", topic.input.forDisk(MAX_INPUT, apiKey)).put("exchanges", encodeExchanges(topic.turns, apiKey)))
    }
    return JSONObject().put("version", 1).put("active", topics.activeId).put("topics", entries)
}

internal fun decodeTopics(data: JSONObject, restoreAction: (String) -> IrisAction?): IrisTopics {
    if (data.getInt("version") != 1) throw IOException("Unknown Iris history version")
    val entries = data.getJSONArray("topics")
    if (entries.length() !in 1..MAX_TOPICS) throw IOException("Invalid topic count")
    val topics = (0 until entries.length()).map { index ->
        val row = entries.getJSONObject(index)
        val id = row.getString("id")
        if (id.isBlank() || id.length > 64) throw IOException("Invalid topic ID")
        val exchanges = row.getJSONArray("exchanges")
        if (exchanges.length() > MAX_TURNS / 2) throw IOException("Invalid exchange count")
        val turns = buildList {
            for (pair in 0 until exchanges.length()) {
                val exchange = exchanges.getJSONObject(pair)
                val refs = exchange.optJSONArray("cards")
                val actions = if (refs == null) emptyList() else (0 until minOf(refs.length(), MAX_CARDS)).mapNotNull {
                    val ref = refs.opt(it) as? String
                    ref?.takeIf { key -> key.length <= 256 }?.let(restoreAction)
                }
                add(IrisTurn(IrisMessage("user", exchange.getString("question").take(MAX_INPUT))))
                add(IrisTurn(IrisMessage("assistant", exchange.getString("reply").take(MAX_REPLY)), actions,
                    exchange.optJSONObject("draft")?.let(::decodeDraftCard)))
            }
        }
        val customTitle = (row.opt("customTitle") as? String)?.let(::normalizedIrisTopicName)
        val editingInput = if (turns.isEmpty()) null else (row.opt("editingInput") as? String)?.take(MAX_INPUT)
        IrisTopic(id, row.getString("firstQuestion").take(MAX_INPUT), turns, row.optString("input").take(MAX_INPUT),
            customTitle, row.optJSONObject("earlierDraft")?.let(::decodeDraftCard), editingInput,
            (row.opt("endpointScope") as? String)?.takeIf { it.length == 64 })
    }
    val active = data.getString("active")
    if (topics.distinctBy { it.id }.size != topics.size || topics.none { it.id == active }) throw IOException("Invalid topic index")
    return IrisTopics(topics, active)
}

/** An absent or damaged attachment leaves the conversation readable. Older versions kept no card ownership. */
private fun decodeDraftCard(data: JSONObject): IrisDraft? {
    val target = data.opt("target") as? String ?: return null
    val count = (data.opt("count") as? Number)?.toDouble() ?: return null
    if (count != count.toInt().toDouble()) return null
    val exposure = (data.opt("exposure_seconds") as? Number)?.toDouble() ?: return null
    val ra = (data.opt("ra_hours") as? Number)?.toDouble() ?: return null
    val dec = (data.opt("dec_degrees") as? Number)?.toDouble() ?: return null
    return try {
        IrisDraft(target, count.toInt(), exposure, ra, dec)
    } catch (_: IllegalArgumentException) {
        null
    }
}
