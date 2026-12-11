package com.indigo.mobileobservatory.assistant

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.catalog.DemoCatalog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class IrisTopicsInstrumentedTest {
    @Test fun reopenedStoreSeesLastQueuedWriteAndRevalidatesTargetCard() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "topics-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
        }
        try {
            val store = IrisTopicStore(context)
            val topics = store.loadAsync()
            assertTrue(directory.listFiles().isNullOrEmpty())
            val target = checkNotNull(DemoCatalog.findById("M31"))
            val first = topics.complete("M31?", "Use this card", listOf(IrisAction.PushTarget(target, "old")), false)
            val second = first.newTopic().withInput("next")
            val failure = AtomicBoolean(false)
            store.enqueueSave(first, "test-key") { failure.set(true) }
            store.enqueueSave(second, "test-key") { failure.set(true) }
            val reopened = IrisTopicStore(context)
            val restored = reopened.loadAsync()
            assertFalse(failure.get())
            assertEquals(second.activeId, restored.activeId)
            assertEquals("next", restored.active.input)
            val action = restored.select(first.activeId).active.turns.last().actions.single() as IrisAction.PushTarget
            assertEquals("M31", action.target.id.replace(" ", ""))
            assertNotEquals("old", action.label)
            val draft = IrisDraft("M 31", 20, 30.0, 0.71, 41.27)
            val live = withContext(Dispatchers.Main.immediate) {
                var visible = restored
                val detach = reopened.observeReceipts({ visible }, { visible = it })
                try {
                    // An old panel finishes its write after the new panel has already read disk.
                    store.enqueueReceipt(first.activeId, first.active.turns, "M31 plan", "saved", emptyList(),
                        false, draft, "test-key")
                    assertEquals(second.activeId, visible.activeId)
                    assertEquals(draft, visible.select(first.activeId).active.turns.last().draft)
                    visible = visible.withInput("typed after rotation")
                    reopened.enqueueSave(visible, "test-key")
                } finally {
                    detach()
                }
                visible
            }
            val persisted = reopened.loadAsync()
            assertEquals(live, persisted)
            store.enqueueReceipt(first.activeId, first.active.turns, "stale", "stale", emptyList(),
                false, draft.copy(count = 40), "test-key")
            assertEquals(persisted, reopened.loadAsync())
            reopened.enqueueSave(persisted.delete(first.activeId), "test-key")
            store.enqueueReceipt(first.activeId, first.active.turns, "deleted", "deleted", emptyList(),
                false, draft, "test-key")
            assertEquals(listOf(second.activeId), IrisTopicStore(context).loadAsync().items.map { it.id })
        } finally {
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
}
