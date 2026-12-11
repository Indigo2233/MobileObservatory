package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.util.AtomicFile
import com.indigo.mobileobservatory.sequence.SavedSequences
import com.indigo.mobileobservatory.sequence.sequenceFileStem
import com.indigo.mobileobservatory.sequence.toJson
import com.indigo.mobileobservatory.sequence.writeSequenceJson
import org.json.JSONObject
import org.json.JSONException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** Native NINA files are visible to the sequencer, even when written with the editor closed. */
internal class IrisDraftLibrary(context: Context) : IrisDraftStore {
    private val directory = SavedSequences.directory(context.filesDir)
    private val index = AtomicFile(File(context.noBackupFilesDir, "iris-sequence-draft.json"))
    private var migrationChecked = false

    private fun readIndex(): JSONObject? = try {
        index.openRead().bufferedReader().use { JSONObject(it.readText()) }
    } catch (_: FileNotFoundException) {
        null
    } catch (bad: JSONException) {
        throw IOException("Unreadable sequence draft", bad)
    }

    override fun migrateLegacyDraft() = synchronized(SavedSequences) {
        if (!migrationChecked) {
            readIndex()?.let(::recover)
            migrationChecked = true
        }
    }

    // Old versions did not store a topic. Preserve those sequences in the library without assigning
    // them to a conversation. An unfinished native write is replayed using its recorded owner.
    private fun recover(record: JSONObject) {
        if (record.optInt("version") == 2 && !record.optBoolean("pending")) return
        val draft = try {
            IrisDraft(record.getString("target"), record.getInt("count"), record.getDouble("exposure_seconds"),
                record.getDouble("ra_hours"), record.getDouble("dec_degrees"))
        } catch (bad: JSONException) {
            throw IOException("Incomplete sequence draft", bad)
        } catch (bad: IllegalArgumentException) {
            throw IOException("Invalid sequence draft", bad)
        }
        saveNative(draft, record, record.opt("topicId") as? String)
    }

    override fun save(topicId: String, draft: IrisDraft): Unit = synchronized(SavedSequences) {
        require(topicId.isNotBlank() && topicId.length <= 64) { "Invalid conversation." }
        migrationChecked = false
        val record = readIndex()?.also(::recover) ?: JSONObject()
        saveNative(draft, record, topicId)
        migrationChecked = true
    }

    private fun saveNative(draft: IrisDraft, record: JSONObject, topicId: String?) {
        val content = draft.sequence().toJson()
        val bytes = content.toByteArray(Charsets.UTF_8)
        val signature = digest(bytes)
        val entries = if (topicId == null) record.childObject("library")
            else record.childObject("topics").childObject(topicId)
        val previous = entries.optJSONObject(draft.targetId)
        val name = previous?.optString("name")?.takeIf { it.isNotBlank() && it == sequenceFileStem(it) }
        val existing = name?.let { File(directory, "$it.json") }
        // All generated single-target plans are small. Never load an unrelated imported file whole.
        val actual = existing?.takeIf { it.isFile && it.length() <= 256 * 1024 }?.let { digest(it.readBytes()) }
        val alreadySaved = actual == signature
        val updateOwned = actual != null && actual == previous?.optString("signature")
        Files.createDirectories(directory.toPath())
        val destination = if (existing != null && (alreadySaved || updateOwned || !existing.exists())) existing
            else availableFile(draft.targetId)

        // Keep the old signature until the native file is committed. After interruption, a read can
        // finish either half, and an intervening manual template save always gets a separate file.
        val sameRecord = record.optInt("version") == 2 && !record.optBoolean("pending") &&
            (record.opt("topicId") as? String) == topicId && record.optString("target") == draft.targetId &&
            record.optInt("count") == draft.count && record.optDouble("exposure_seconds") == draft.exposureSeconds &&
            record.optDouble("ra_hours") == draft.raHours && record.optDouble("dec_degrees") == draft.decDeg
        if (alreadySaved && sameRecord && previous?.optString("signature") == signature) return
        val entry = JSONObject().put("name", destination.nameWithoutExtension)
        if (updateOwned) entry.put("signature", actual)
        entries.put(draft.targetId, entry)
        record.put("version", 2).put("topicId", topicId).put("target", draft.targetId)
            .put("count", draft.count).put("exposure_seconds", draft.exposureSeconds)
            .put("ra_hours", draft.raHours).put("dec_degrees", draft.decDeg)
        if (!alreadySaved) {
            record.put("pending", true)
            writeIndex(record)
            destination.writeSequenceJson(content)
        }
        entry.put("signature", signature)
        record.remove("pending")
        writeIndex(record)
    }

    private fun JSONObject.childObject(key: String): JSONObject =
        optJSONObject(key) ?: JSONObject().also { put(key, it) }

    private fun availableFile(target: String): File {
        val stem = sequenceFileStem("Iris - $target").take(64)
        var candidate = File(directory, "$stem.json")
        var suffix = 2
        while (candidate.exists()) candidate = File(directory, "$stem (${suffix++}).json")
        return candidate
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun writeIndex(record: JSONObject) {
        val stream = index.startWrite()
        try {
            stream.write(record.toString().toByteArray(Charsets.UTF_8))
            index.finishWrite(stream)
        } catch (failure: Throwable) {
            index.failWrite(stream)
            throw failure
        }
    }
}
