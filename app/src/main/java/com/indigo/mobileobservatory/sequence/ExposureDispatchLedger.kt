package com.indigo.mobileobservatory.sequence

import com.indigo.mobileobservatory.media.MediaImageFitsCodec
import com.indigo.mobileobservatory.media.MediaImageWindow
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal data class RemainingExposures(val draft: SimpleSequenceDraft?, val unconfirmed: Boolean)

/** Only a run created by the single-target simple editor creates this file. A counter is
 * persisted before dispatch, so even a camera command interrupted before returning a FITS
 * is excluded from a proposed follow-up. Optical commands are serialized by the runtime. */
internal class ExposureDispatchLedger(private val directory: File) {
    private val counts = linkedMapOf<String, Int>()

    suspend fun create() = persist()

    suspend fun record(nodeId: String) {
        counts[nodeId] = (counts[nodeId] ?: 0) + 1
        persist()
    }

    private suspend fun persist() = withContext(Dispatchers.IO) {
        try {
            File(directory, FILENAME).writeSequenceJson(JSONObject(counts.toMap()).toString())
        } catch (failure: IOException) {
            throw SequenceStorageFailure(failure)
        }
    }

    companion object {
        private const val FILENAME = "exposure-starts.json"

        fun recover(directory: File, root: NinaNode, frames: List<SessionFrame>, manifestFrames: Int): RemainingExposures? {
            val file = File(directory, FILENAME)
            if (!file.isFile || frames.size != manifestFrames || frames.any { it.instructionId == null }) return null
            // An unindexed or unreadable FITS, or a duplicate/missing entry, makes row attribution ambiguous.
            val fits = directory.listFiles { f -> f.isFile && f.extension.equals("fits", ignoreCase = true) } ?: return null
            if (fits.size != manifestFrames || fits.map { it.name }.toSet() != frames.map { it.name }.toSet()) return null
            val started = try {
                val json = JSONObject(file.readText())
                json.keys().asSequence().associateWith { id ->
                    val count = json.get(id)
                    if (count !is Int || count < 0) return null
                    count
                }
            } catch (_: IOException) {
                return null
            } catch (_: JSONException) {
                return null
            }
            val target = root.childItems().singleOrNull { it.className == "TargetAreaContainer" }
                ?.childItems()?.singleOrNull()?.takeIf { it.className == "DeepSkyObjectContainer" } ?: return null
            val rows = linkedMapOf<String, SimpleExposureRow>()
            var previousRow: SimpleExposureRow? = null
            for (loop in target.childItems().filterNot(::sequenceNodeDisabled)) {
                val row = recoverableRow(loop) ?: return null
                // Unspecified settings retain their prior value across rows, including a fully completed row.
                val effective = row.second.copy(
                    filterName = row.second.filterName ?: previousRow?.filterName,
                    gain = row.second.gain.takeIf { it >= 0 } ?: previousRow?.gain ?: -1,
                    offset = row.second.offset.takeIf { it >= 0 } ?: previousRow?.offset ?: -1
                )
                if (rows.put(row.first, effective) != null) return null
                previousRow = effective
            }
            if (!rows.keys.containsAll(started.keys)) return null
            val saved = mutableMapOf<String, Int>()
            for (frame in frames) {
                val id = frame.instructionId ?: return null
                val row = rows[id] ?: return null
                // Validate the complete primary image extent without decoding or scanning pixels.
                val header = try {
                    MediaImageFitsCodec.open(File(directory, frame.name), MediaImageWindow(0f, 1f)).use { it.header }
                } catch (_: IOException) {
                    return null
                } catch (_: RuntimeException) {
                    return null
                }
                if (header["IMAGETYP"] != row.imageType || header["XBINNING"]?.toIntOrNull() != row.binX ||
                    header["YBINNING"]?.toIntOrNull() != row.binY ||
                    (row.filterName != null && !row.filterName.equals(header["FILTER"], ignoreCase = true))) return null
                saved[id] = (saved[id] ?: 0) + 1
            }
            var unconfirmed = 0L
            val remaining = mutableListOf<SimpleExposureRow>()
            for ((id, row) in rows) {
                val issued = started[id] ?: 0
                val recorded = saved[id] ?: 0
                if (issued !in recorded..row.count) return null
                unconfirmed += issued - recorded
                if (issued < row.count) remaining += row.copy(count = row.count - issued)
            }
            if (unconfirmed > 1) return null
            val altitude = target.collectionNodes("Conditions").firstOrNull { it.className == "AltitudeCondition" }
            val draft = if (remaining.isEmpty()) null else SimpleSequenceDraft(
                title = dsoTargetName(target) ?: return null,
                raHours = dsoRaHours(target) ?: return null,
                decDegrees = dsoDecDegrees(target) ?: return null,
                positionAngleDeg = dsoPositionAngle(target) ?: 0.0,
                rows = remaining,
                altitudeEndDeg = altitude?.let(::altitudeOffset)
            )
            return RemainingExposures(draft, unconfirmed == 1L)
        }

        // Accept just the shape emitted by SimpleSequenceDraft.toNinaSequence.
        private fun recoverableRow(loop: NinaNode): Pair<String, SimpleExposureRow>? {
            if (loop.className != "SequentialContainer") return null
            val condition = loop.collectionNodes("Conditions").singleOrNull()?.takeIf { it.className == "LoopCondition" }
                ?: return null
            val count = condition.intField("Iterations")?.takeIf { it > 0 } ?: return null
            val items = loop.childItems()
            val exposure = items.lastOrNull()?.takeIf { it.className == "TakeExposure" } ?: return null
            val filter = when {
                items.size == 1 -> null
                items.size == 2 && items.first().className == "SwitchFilter" -> items.first().textField("ComboBoxText") ?: return null
                else -> return null
            }
            val bin = (exposure.fields["Binning"] as? NinaValue.Obj)?.node ?: return null
            return (exposure.id ?: return null) to SimpleExposureRow(
                filterName = filter,
                exposureSeconds = expressionNumber(exposure, "ExposureTime") ?: return null,
                gain = exposure.intField("Gain") ?: return null,
                offset = exposure.intField("Offset") ?: return null,
                count = count,
                binX = bin.intField("X") ?: return null,
                binY = bin.intField("Y") ?: return null,
                imageType = exposure.textField("ImageType") ?: return null
            )
        }
    }
}
