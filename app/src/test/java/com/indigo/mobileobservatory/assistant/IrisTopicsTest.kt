package com.indigo.mobileobservatory.assistant

import com.indigo.mobileobservatory.ui.screens.ObservatoryWorkspace
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IrisTopicsTest {
    private fun IrisTopics.exchange(q: String, a: String, edit: Boolean = false) =
        complete(q, a, emptyList(), editing = edit)

    @Test fun aDifferentServiceNeverInheritsHistoryInputOrDraft() {
        val a = IrisConfig("https://EXAMPLE.org:443/v1/chat/completions", "model", "key")
        val b = a.copy(endpoint = "https://example.org/other/v1")
        assertEquals(a.historyScope, a.copy(endpoint = "https://example.org/v1/", key = "rotated").historyScope)
        assertNotEquals(a.historyScope, b.historyScope)
        assertNotEquals(a.historyScope, a.copy(endpoint = "https://example.org:444/v1").historyScope)
        val m31 = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
        val old = IrisTopics().forEndpoint(a.historyScope)
            .complete("secret", "reply", emptyList(), false, m31).withInput("not sent")
        val next = decodeTopics(encodeTopics(old, "")) { null }.forEndpoint(b.historyScope)
        assertTrue(next.active.turns.isEmpty())
        assertTrue(next.active.input.isEmpty())
        assertNull(next.active.draftBeforeQuestion(false))
        assertEquals(old.active, next.forEndpoint(a.historyScope).active)
        assertEquals(a.historyScope, next.select(old.activeId).active.endpointScope)
        assertTrue(IrisTopics().exchange("unknown", "old").forEndpoint(a.historyScope).active.turns.isEmpty())
    }

    @Test fun sequenceCardsStayWithTheReplyThatWroteThemAcrossTopicsAndReload() {
        val m31 = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
        val longer = m31.copy(count = 40)
        val first = IrisTopics().complete("write M31", "saved", emptyList(), false, m31)
            .complete("double it", "updated", emptyList(), false, longer)
        val second = first.newTopic().exchange("what is visible?", "M45")
        assertNull(second.active.draftBeforeQuestion(false))
        val restored = decodeTopics(JSONObject(encodeTopics(second, "").toString())) { null }
        assertTrue(restored.active.turns.all { it.draft == null })
        val reopened = restored.select(first.activeId)
        assertEquals(listOf(null, m31, null, longer), reopened.active.turns.map { it.draft })
        assertEquals(longer, reopened.active.draftBeforeQuestion(false))
        assertEquals(m31, reopened.active.draftBeforeQuestion(true))
        val edited = reopened.exchange("describe M42", "an emission nebula", true)
        assertNull(edited.active.turns.last().draft)
        assertEquals(m31, edited.active.draftBeforeQuestion(false))
    }

    @Test fun trimmedCardIsKeptAsLocalEditingContextWithoutBeingDisplayedAgain() {
        val draft = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
        var state = IrisTopics().complete("plan", "saved", emptyList(), false, draft)
        repeat(12) { state = state.exchange("q$it", "a$it") }
        val restored = decodeTopics(encodeTopics(state, "")) { null }
        assertTrue(restored.active.turns.all { it.draft == null })
        assertEquals(draft, restored.active.draftBeforeQuestion(false))
        assertNull(restored.newTopic().active.draftBeforeQuestion(false))
    }

    @Test fun lateReceiptsRespectTheSubmittedTopicItsHistoryAndNewerComposerText() {
        val draft = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
        val origin = IrisTopics().exchange("earlier", "answer").withInput("write a plan")
        val id = origin.activeId
        val expected = origin.active.turns
        val switched = origin.rename(id, "M31 session").withInput("next question").newTopic().withInput("other")
        fun IrisTopics.receive(editing: Boolean = false) =
            completeInTopic(id, "write a plan", "saved", emptyList(), editing, draft, expected)
        val received = switched.receive()
        assertEquals(switched.active, received.active)
        val updated = received.select(id).active
        assertEquals("M31 session", updated.title)
        assertEquals("next question", updated.input)
        assertEquals(draft, updated.turns.last().draft)
        assertSame(received, received.receive())
        val deleted = switched.delete(id)
        assertSame(deleted, deleted.receive())
        val editing = switched.select(id).withEditingInput("my revised edit").select(switched.activeId)
        assertSame(editing, editing.receive()) // Appending would silently change the question being edited.
        val edited = editing.receive(editing = true).select(id).active
        assertEquals("my revised edit", edited.editingInput)
        assertEquals("next question", edited.input)
        assertEquals("write a plan", edited.lastQuestion)
    }

    @Test fun oldOrInvalidCardDataDoesNotAssignASequenceToAConversation() {
        val draft = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
        val state = IrisTopics().complete("M31", "saved M31", emptyList(), false, draft)
        val data = encodeTopics(state, "")
        val exchange = data.getJSONArray("topics").getJSONObject(0).getJSONArray("exchanges").getJSONObject(0)
        val attachment = exchange.getJSONObject("draft")
        exchange.remove("draft") // v1 conversations recorded only text and navigation cards.
        assertNull(decodeTopics(data) { null }.active.draftBeforeQuestion(false))
        exchange.put("draft", attachment.put("count", 1.5))
        val damaged = decodeTopics(data) { null }.active
        assertEquals("saved M31", damaged.turns.last().message.text)
        assertNull(damaged.draftBeforeQuestion(false))
        exchange.put("draft", attachment.put("count", 20).put("dec_degrees", 91))
        assertNull(decodeTopics(data) { null }.active.draftBeforeQuestion(false))
        assertFalse(encodeTopics(state, "M 31").toString().contains("M 31"))
    }

    @Test fun eachTopicKeepsItsOwnHistoryInputAndTitle() {
        val first = IrisTopics().exchange("  Find\n  M31 ", "look east").withInput("later")
        val second = first.newTopic().exchange("exposure", "try 10s").withInput("why?")
        assertEquals("Find M31", first.active.title)
        val restored = second.select(first.activeId)
        assertEquals("later", restored.active.input)
        assertEquals(listOf("  Find\n  M31 ", "look east", "when?"),
            restored.active.historyFor("when?", false).map { it.text })
        assertEquals("why?", restored.select(second.activeId).active.input)
        val deleted = restored.delete(first.activeId)
        assertEquals(second.activeId, deleted.activeId)
        assertEquals(1, deleted.items.size)
        val blank = deleted.delete(second.activeId).active
        assertNull(blank.lastQuestion)
        assertTrue(blank.title.isEmpty())
        assertTrue(blank.turns.isEmpty())
    }

    @Test fun unsentEditsFollowTheirOriginalTopicAcrossSwitchingReopeningAndCancellation() {
        val first = IrisTopics().exchange("M31 tonight?", "answer")
            .withInput("a separate follow-up").withEditingInput("M31 tomorrow?")
        val second = first.newTopic().withEditingInput("no question to change")
        assertNull(second.active.editingInput)
        val restored = decodeTopics(encodeTopics(second, "")) { null }.select(first.activeId)
        assertEquals("M31 tomorrow?", restored.active.editingInput)
        assertEquals("a separate follow-up", restored.active.input)
        assertEquals("M31 tonight?", restored.active.lastQuestion)
        val cancelled = restored.withEditingInput(null)
        assertNull(cancelled.active.editingInput)
        assertEquals("a separate follow-up", cancelled.active.input)
        assertEquals("M31 tonight?", cancelled.active.lastQuestion)
        val committed = restored.exchange("M31 tomorrow?", "new answer", edit = true)
        assertNull(committed.active.editingInput)
        assertEquals("M31 tomorrow?", committed.active.lastQuestion)
        assertEquals("a separate follow-up", committed.active.input)
        val cleared = decodeTopics(encodeTopics(restored.withEditingInput(""), "")) { null }
        assertEquals("", cleared.active.editingInput)
        val secret = "secret-key"
        val masked = encodeTopics(restored.withEditingInput("draft $secret"), secret)
        assertFalse(masked.toString().contains(secret))
        assertEquals("draft [redacted]", decodeTopics(masked) { null }.active.editingInput)
        val bad = encodeTopics(IrisTopics(), "")
        bad.getJSONArray("topics").getJSONObject(0).put("editingInput", "orphan")
        assertNull(decodeTopics(bad) { null }.active.editingInput)
    }

    @Test fun retriesAndCancelledEditsLeaveCommittedAnswerAndCardsIntact() {
        val action = IrisAction.OpenWorkspace(ObservatoryWorkspace.MEDIA, "Media")
        val original = IrisTopics().complete("open media", "tap here", listOf(action), false)
        val request = original.active.historyFor("open camera", true)
        assertEquals(listOf(IrisMessage("user", "open camera")), request)
        assertEquals(listOf(action), original.active.turns.last().actions)
        val corrected = original.exchange("open camera", "new reply", true)
        assertEquals("open camera", corrected.active.title)
        assertTrue(corrected.active.turns.last().actions.isEmpty())
        val next = corrected.exchange("why?", "details").exchange("how?", "steps", true)
        assertEquals("open camera", next.active.title)
        assertEquals(listOf("open camera", "new reply", "how?", "steps"), next.active.turns.map { it.message.text })
    }

    @Test fun renamingAnotherTopicPreservesTheActiveChatAndOverridesEditedFirstQuestions() {
        val empty = IrisTopics()
        val second = empty.newTopic().withInput("unsent")
        val renamed = second.rename(empty.activeId, "  今晚\n  M31 ")
        assertEquals(second.active, renamed.active)
        assertEquals("今晚 M31", renamed.select(empty.activeId).active.title)
        assertEquals(renamed, renamed.rename(empty.activeId, " "))
        assertEquals(renamed, renamed.rename(empty.activeId, "🪐".repeat(IRIS_TOPIC_NAME_LIMIT + 1)))
        val emojiTitle = "🪐".repeat(IRIS_TOPIC_NAME_LIMIT)
        assertEquals(emojiTitle, renamed.rename(second.activeId, emojiTitle).active.title)
        val edited = renamed.select(empty.activeId).exchange("first", "answer").exchange("revised", "new", true)
        assertEquals("今晚 M31", edited.active.title)
        assertEquals(listOf("revised", "new"), edited.active.turns.map { it.message.text })
        val data = encodeTopics(edited, "")
        assertEquals(edited, decodeTopics(data) { null })
        // Previously installed builds do not store customTitle.
        data.getJSONArray("topics").getJSONObject(1).remove("customTitle")
        assertEquals("revised", decodeTopics(data) { null }.active.title)
        val secret = "private-key-for-test"
        val sensitive = edited.rename(empty.activeId, "name $secret")
        val disk = encodeTopics(sensitive, secret)
        assertFalse(disk.toString().contains(secret))
        assertEquals("name [redacted]", decodeTopics(disk) { null }.active.title)
    }

    @Test fun boundedHistoryKeepsPairsTheOriginalTitleAndAnExplicitTopicLimit() {
        var value = IrisTopics()
        repeat(22) { value = value.exchange("q$it", "a$it") }
        assertEquals("q0", value.active.title)
        assertEquals(24, value.active.turns.size)
        assertEquals("q10", value.active.turns.first().message.text)
        val edited = value.active.historyFor("new", true)
        assertEquals("user", edited.first().role)
        assertFalse(edited.any { it.text in listOf("q21", "a21") })
        val oldest = value.activeId
        repeat(19) { value = value.newTopic() }
        assertFalse(value.canCreate)
        assertEquals(value, value.newTopic())
        assertEquals("q0", value.select(oldest).active.title)
    }

    @Test fun persistentHistoryRedactsSecretsBeforeShorteningTitlesAndRetainsOnlyValidatedActions() {
        val secret = "test-credential-" + "1234567890".repeat(12)
        var state = IrisTopics().exchange("my key $secret", secret)
        repeat(12) { state = state.exchange("q$it", "a$it") }
        state = state.withInput("using $secret")
        val originalId = state.activeId
        val action = IrisAction.OpenWorkspace(ObservatoryWorkspace.MEDIA, "private translated label")
        state = state.newTopic().complete("new", "answer $secret", listOf(action), false)
        val data = encodeTopics(state, secret).toString()
        assertFalse(data.contains(secret.take(32)))
        assertFalse(data.contains(action.label))
        val restored = decodeTopics(JSONObject(data)) { if (it == action.topicReference()) action else null }
        assertEquals(listOf(action), restored.active.turns.last().actions)
        assertEquals("answer [redacted]", restored.active.turns.last().message.text)
        assertEquals("my key [redacted]", restored.select(originalId).active.title)
        assertEquals("using [redacted]", restored.select(originalId).active.input)
        assertTrue(decodeTopics(JSONObject(data)) { null }.active.turns.last().actions.isEmpty())
    }
}
