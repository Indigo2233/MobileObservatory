package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.catalog.DemoCatalog
import com.indigo.mobileobservatory.sequence.SequenceDraftOpen
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequencePhase
import com.indigo.mobileobservatory.sequence.SequenceRuntime
import com.indigo.mobileobservatory.sequence.VirtualSequenceHardware
import com.indigo.mobileobservatory.sequence.parseNinaSequence
import com.indigo.mobileobservatory.sequence.plannedFrames
import com.indigo.mobileobservatory.sequence.toJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class IrisDraftInstrumentedTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(app.cacheDir)

    private fun isolatedContext() = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = folder.root
        override fun getFilesDir(): File = File(folder.root, "files")
    }

    @Test fun cancellingDuringCommittedWriteStillDeliversOneReceiptOnMain() = runBlocking {
        val committed = CompletableDeferred<IrisDraft>()
        val releaseWriter = CountDownLatch(1)
        val fakeStore = object : IrisDraftStore {
            override fun migrateLegacyDraft() = Unit
            override fun save(topicId: String, draft: IrisDraft) {
                committed.complete(draft)
                check(releaseWriter.await(10, TimeUnit.SECONDS))
            }
        }
        val tools = IrisTools(DemoCatalog, fakeStore, { null }, { "test" }, Clock.systemUTC(), true)
        val receipts = mutableListOf<IrisDraft>()
        val request = launch {
            tools.call("write_draft", JSONObject().put("target", "M31").put("count", 20)
                .put("exposure_seconds", 30), "original") {
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                receipts += it
            }
        }
        val saved = try {
            withTimeout(10_000) { committed.await() }.also { request.cancel() }
        } finally {
            releaseWriter.countDown()
        }
        request.join()
        val failed = tools.call("write_draft", JSONObject().put("count", 5), "empty") { receipts += it }
        assertTrue(failed.output.has("error"))
        assertEquals(listOf(saved), receipts)
    }

    @Test fun assistantCreatesAndRevisesTheNativeSequenceWithNoHardware() = runBlocking {
        val context = isolatedContext()
        val library = File(context.filesDir, "sequences")
        val sessions = File(folder.root, "sessions")
        val runtime = SequenceRuntime(library, sessions, this, VirtualSequenceHardware())
        val first = IrisTools(context) { null }
        assertTrue(runtime.templateNames().isEmpty())
        val original = first.call("write_draft", JSONObject()
            .put("target", "M31").put("count", 20).put("exposure_seconds", 30), "andromeda")
        assertFalse(original.output.toString(), original.output.has("error"))
        assertEquals("sequence_library", original.output.getString("saved_to"))
        assertEquals(SequenceFeature.ENABLED, original.output.getBoolean("editor_available"))
        assertFalse(original.output.getBoolean("started"))
        val name = runtime.templateNames().single()
        runtime.load(name)
        assertEquals(20, runtime.plannedFrameCount())
        val reopened = IrisTools(context) { null }
        val saved = original.savedDraft
        assertNotNull(saved)
        assertEquals(600.0, saved!!.totalSeconds, 0.0)
        val updated = reopened.call("write_draft", JSONObject().put("count", 40), "andromeda", saved)
        assertFalse(updated.output.toString(), updated.output.has("error"))
        assertEquals(listOf(name), runtime.templateNames())
        assertEquals(20, runtime.plannedFrameCount()) // Saving from chat leaves the open editor alone.
        runtime.load(name)
        assertEquals(40, runtime.plannedFrameCount())
        assertEquals(40, parseNinaSequence(updated.savedDraft!!.sequence().toJson()).plannedFrames())
        val another = reopened.call("write_draft", JSONObject().put("target", "M42"), "andromeda", updated.savedDraft)
        assertFalse(another.output.toString(), another.output.has("error"))
        assertEquals(2, runtime.templateNames().size)
        assertTrue(name in runtime.templateNames())
        assertEquals(SequencePhase.Idle, runtime.state.value.phase)
        assertTrue(sessions.listFiles().isNullOrEmpty())
    }

    @Test fun oldPrivateDraftEntersTheLibraryOnceWithoutAttachingToANewChat() = runBlocking {
        val context = isolatedContext()
        val legacy = JSONObject().put("target", "M 31").put("count", 20).put("exposure_seconds", 30.0)
            .put("ra_hours", 0.71).put("dec_degrees", 41.27)
        File(context.noBackupFilesDir, "iris-sequence-draft.json").writeText(legacy.toString())
        val library = File(context.filesDir, "sequences")
        repeat(2) {
            val tools = IrisTools(context) { null }
            tools.migrateLegacyDraft()
            assertTrue(tools.call("read_draft", JSONObject(), "new chat").output.isNull("draft"))
            val file = library.listFiles().orEmpty().single { it.isFile && it.extension == "json" }
            assertEquals(20, parseNinaSequence(file.readText()).plannedFrames())
        }
    }

    @Test fun editingTheSavedPlanInTheNativeEditorPreservesThatCopyOnTheNextAssistantWrite() = runBlocking {
        val context = isolatedContext()
        val library = File(context.filesDir, "sequences")
        val runtime = SequenceRuntime(library, folder.newFolder("sessions"), this, VirtualSequenceHardware())
        val tools = IrisTools(context) { null }
        val original = tools.call("write_draft", JSONObject().put("target", "M31").put("count", 20)
            .put("exposure_seconds", 30), "andromeda").savedDraft
        val name = runtime.templateNames().single()
        runtime.updateDraft(runtime.draft.value.copy(title = "Manual calibration plan"))
        runtime.save(name)
        val manualFile = File(library, "$name.json")
        val manual = manualFile.readText()

        val edited = tools.call("write_draft", JSONObject().put("count", 40), "andromeda", original)
        assertFalse(edited.output.toString(), edited.output.has("error"))
        assertEquals(manual, manualFile.readText())
        val otherName = runtime.templateNames().single { it != name }
        runtime.load(otherName)
        assertEquals(40, runtime.plannedFrameCount())
        assertEquals(SequencePhase.Idle, runtime.state.value.phase)
    }

    @Test fun sameTargetInTwoTopicsRetainsIndependentLibraryEntriesEvenAfterRestart() = runBlocking {
        val context = isolatedContext()
        val library = File(context.filesDir, "sequences")
        val runtime = SequenceRuntime(library, folder.newFolder("sessions"), this, VirtualSequenceHardware())
        val tools = IrisTools(context) { null }
        val input = JSONObject().put("target", "M31").put("count", 20).put("exposure_seconds", 30)
        val first = checkNotNull(tools.call("write_draft", input, "first").savedDraft)
        val firstName = runtime.templateNames().single()
        val second = checkNotNull(tools.call("write_draft", input, "second").savedDraft)
        val secondName = runtime.templateNames().single { it != firstName }
        val reopened = IrisTools(context) { null }
        val changed = reopened.call("write_draft", JSONObject().put("count", 40), "first", first)
        assertEquals(40, changed.savedDraft!!.count)
        assertEquals(setOf(firstName, secondName), runtime.templateNames().toSet())
        runtime.load(firstName)
        assertEquals(40, runtime.plannedFrameCount())
        runtime.load(secondName)
        assertEquals(20, runtime.plannedFrameCount())
        assertEquals(20, second.count)
        assertTrue(reopened.call("read_draft", JSONObject(), "other").output.isNull("draft"))
    }

    @Test fun openingAnAssistantPlanProtectsManualEditsAndNeverStartsCapture() = runBlocking {
        val runtime = SequenceRuntime(folder.newFolder("library"), folder.newFolder("sessions"), this, VirtualSequenceHardware())
        val incoming = IrisDraft("M 31", 20, 30.0, .71, 41.27).simpleDraft()
        val manual = runtime.draft.value.copy(title = "My observing plan")
        runtime.updateDraft(manual)
        assertEquals(SequenceDraftOpen.NeedsConfirmation, runtime.openSavedDraft(incoming))
        assertEquals(manual, runtime.draft.value)
        runtime.setLocked(true)
        assertEquals(SequenceDraftOpen.Busy, runtime.openSavedDraft(incoming, replace = true))
        assertEquals(manual, runtime.draft.value)
        runtime.setLocked(false)
        assertEquals(SequenceDraftOpen.Opened, runtime.openSavedDraft(incoming, replace = true))
        assertEquals(incoming, runtime.draft.value)
        assertEquals(SequenceDraftOpen.Opened, runtime.openSavedDraft(incoming))
        assertEquals(SequencePhase.Idle, runtime.state.value.phase)
        assertTrue(runtime.frames.value.isEmpty())
    }

    @Test fun anActiveOrPausedPlanCannotBeReplacedByTheAssistant() = runBlocking {
        val runtime = SequenceRuntime(folder.newFolder("library"), folder.newFolder("sessions"), this, VirtualSequenceHardware())
        val active = runtime.draft.value.copy(title = "Active target")
        val incoming = IrisDraft("M31", 20, 30.0, .71, 41.27).simpleDraft()
        runtime.updateDraft(active)
        runtime.start()
        try {
            assertEquals(SequencePhase.Running, runtime.state.value.phase)
            assertEquals(SequenceDraftOpen.Busy, runtime.openSavedDraft(incoming, replace = true))
            runtime.pause()
            assertEquals(SequencePhase.Paused, runtime.state.value.phase)
            assertEquals(SequenceDraftOpen.Busy, runtime.openSavedDraft(incoming, replace = true))
            assertEquals(active, runtime.draft.value)
        } finally {
            runtime.stop()
        }
    }
}
