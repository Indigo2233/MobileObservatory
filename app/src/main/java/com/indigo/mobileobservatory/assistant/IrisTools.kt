package com.indigo.mobileobservatory.assistant

import android.content.Context
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.catalog.AssetDeepSkyCatalog
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.catalog.DeepSkyCatalog
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SimpleExposureRow
import com.indigo.mobileobservatory.sequence.SimpleSequenceDraft
import com.indigo.mobileobservatory.sequence.catalog.SequenceHardwareSnapshot
import com.indigo.mobileobservatory.sequence.catalog.validateSequence
import com.indigo.mobileobservatory.sequence.toNinaSequence
import com.indigo.mobileobservatory.stacking.StackMode
import com.indigo.mobileobservatory.ui.screens.ObservatoryDestination
import com.indigo.mobileobservatory.ui.screens.ObservatoryWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.roundToInt

/** An offer shown in the conversation. Only a user's tap reaches the host navigator. */
internal sealed interface IrisAction {
    val label: String

    data class OpenFeature(
        val destination: ObservatoryDestination,
        override val label: String,
        val argument: String? = null
    ) : IrisAction

    data class OpenWorkspace(val workspace: ObservatoryWorkspace, override val label: String) : IrisAction
    data class PushTarget(val target: CatalogObject, override val label: String) : IrisAction
    data class Citation(val feed: IrisFeed, val utc: String) : IrisAction {
        override val label get() = "${feed.source} · $utc UTC"
    }
    data class ShowPosition(val position: IrisSkyPosition) : IrisAction {
        override val label get() = position.title
    }
}

internal data class IrisToolResult(
    val output: JSONObject,
    val actions: List<IrisAction> = emptyList(),
    val savedDraft: IrisDraft? = null
)

internal data class IrisDraft(
    val targetId: String,
    val count: Int,
    val exposureSeconds: Double,
    val raHours: Double,
    val decDeg: Double
) {
    init {
        require(targetId.isNotBlank() && targetId.length <= 128) { "Invalid catalog identifier." }
        require(count > 0) { "Frame count must be a positive whole number." }
        require(exposureSeconds > 0.0 && exposureSeconds <= 3600.0) { "Single exposure must be positive and at most 3600 seconds." }
        require(raHours >= 0 && raHours < 24 && decDeg in -90.0..90.0) { "Invalid catalog coordinates." }
    }

    val totalSeconds get() = count * exposureSeconds

    fun simpleDraft() = SimpleSequenceDraft(
        title = targetId, raHours = raHours, decDegrees = decDeg,
        rows = listOf(SimpleExposureRow(null, exposureSeconds, -1, -1, count))
    )

    fun sequence() = simpleDraft().toNinaSequence()

    fun summary(): JSONObject = JSONObject().put("target", targetId).put("count", count)
        .put("exposure_seconds", exposureSeconds).put("total_seconds", totalSeconds)
}

internal interface IrisDraftStore {
    fun migrateLegacyDraft()
    fun save(topicId: String, draft: IrisDraft)
}

internal enum class IrisStateScope { PAGE, EQUIPMENT, CAPTURE, MOUNT, GUIDING, SEQUENCE, STACKING, SOLAR_SCAN, PLATE_SOLVE }

/** Versioned skill index. Keys and destinations stay local; the model cannot supply a route argument. */
internal enum class IrisFeature(val title: Int, val guide: Int, vararg val parents: Int) {
    CAPTURE(R.string.wf_capture, R.string.iris_guide_capture),
    MEDIA(R.string.wf_media, R.string.iris_guide_media),
    EQUIPMENT(R.string.wf_equipment, R.string.iris_guide_equipment),
    SKY(R.string.star_map, R.string.iris_guide_sky),
    PUSH_TO(R.string.sse_find_with_scope, R.string.iris_guide_push_to, R.string.star_map, R.string.wf_star_map_preparation),
    CALIBRATION(R.string.wf_pointing_setup, R.string.iris_guide_calibration, R.string.star_map, R.string.wf_star_map_preparation),
    PLATE_SOLVE(R.string.solve_and_offline_database, R.string.iris_guide_plate_solve, R.string.star_map, R.string.wf_star_map_preparation),
    TARGETS(R.string.target_library_title, R.string.iris_guide_targets, R.string.star_map),
    LIVE_STACK(R.string.stack_live, R.string.iris_guide_live_stack, R.string.cockpit_tab_tools),
    POST_STACK(R.string.stack_offline_title, R.string.iris_guide_post_stack, R.string.wf_media),
    SOLAR_SCAN(R.string.solar_scan, R.string.iris_guide_solar_scan, R.string.cockpit_tab_tools),
    GUIDING(R.string.guiding, R.string.iris_guide_guiding, R.string.cockpit_tab_tools),
    POLAR_ALIGNMENT(R.string.polar_alignment, R.string.iris_guide_polar_alignment, R.string.star_map, R.string.wf_star_map_preparation),
    SEQUENCE(R.string.tab_sequence, R.string.iris_guide_sequence, R.string.cockpit_tab_tools);

    fun labels(string: (Int) -> String): List<String> = parents.map(string) + string(title)
    fun path(string: (Int) -> String): String = labels(string).joinToString(" → ")
}

internal class IrisTools internal constructor(
    private val catalog: DeepSkyCatalog,
    private val store: IrisDraftStore,
    private val site: () -> ObserverSite?,
    private val string: (Int) -> String,
    private val clock: Clock,
    private val sequencerEnabled: Boolean,
    private val readState: (suspend (IrisStateScope) -> String)? = null
) {
    constructor(context: Context, readState: (suspend (IrisStateScope) -> String)? = null,
                site: () -> ObserverSite? = { PhoneSiteProvider.savedSite(context)?.site }) : this(
        AssetDeepSkyCatalog(context.applicationContext), IrisDraftLibrary(context.applicationContext), site,
        context::getString, Clock.systemDefaultZone(), SequenceFeature.ENABLED, readState
    )

    private companion object { val draftMutex = Mutex() }
    private val features get() = IrisFeature.entries.filter { sequencerEnabled || it != IrisFeature.SEQUENCE }

    // Text-only endpoints also need accurate labels. Group siblings to keep this context small.
    fun navigationContext(screen: String): String = buildString {
        append("UI ").append(string(R.string.iris_ui_language)).append(", workspace: ").append(screen).append(". Menus: ")
        val paths = features.map { it.labels(string) }.groupBy({ it.dropLast(1) }, { it.last() })
        paths.entries.joinTo(this, "; ") { (parents, entries) ->
            (parents + entries.joinToString(" / ")).joinToString(" → ")
        }
        if (sequencerEnabled) append(". Draft: ").append(string(R.string.iris_open_saved_sequence))
    }

    fun onlineSession() = IrisSkyLookup(clock, site)

    fun definitions(): List<IrisTool> {
        fun schema(vararg fields: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
            val properties = JSONObject()
            fields.forEach { (key, value) -> properties.put(key, value) }
            return JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required)).put("additionalProperties", false)
        }
        fun field(type: String, description: String) = JSONObject().put("type", type).put("description", description)
        val stateTool = readState?.let {
            IrisTool("read_state", "Read the visible PAGE or one live app subsystem, even from another page. Use for equipment, settings or task progress.", schema(
                "scope" to field("string", "Subsystem").put("enum", JSONArray(IrisStateScope.entries.map { it.name })),
                required = listOf("scope")
            ))
        }
        return listOfNotNull(stateTool,
            IrisTool("find_feature", "Read current app instructions and offer the real page for this feature. Choose MEDIA for saved recordings, CAPTURE for focus/ROI.", schema(
                "feature" to field("string", "App feature").put("enum", JSONArray(features.map { it.name })),
                required = listOf("feature")
            )),
            IrisTool("recommend_targets", "Suggest three visual deep-sky/stellar targets for manual push-to. Local catalog computes visibility using the saved site when available; never guess weather or visibility.", schema(
                "local_time" to field("string", "Optional phone local time: HH:mm today, or YYYY-MM-DDTHH:mm. Omit for now.")
            )),
            IrisTool("read_draft", "Read this conversation's latest sequence draft. An empty conversation has no draft.", schema()),
            IrisTool("write_draft", "Save or update this conversation's single-target light-frame sequence in the app's library. First supply target, count and exposure_seconds. On edits omit unchanged fields. Does not start capture.", schema(
                "target" to field("string", "Exact deep-sky catalog ID or recognized alias, e.g. M31."),
                "count" to field("integer", "Number of light frames.").put("minimum", 1),
                "exposure_seconds" to field("number", "Seconds per light frame.").put("exclusiveMinimum", 0.0).put("maximum", 3600)
            ))
        )
    }

    fun migrateLegacyDraft() = store.migrateLegacyDraft()

    suspend fun call(
        name: String, args: JSONObject, topicId: String, previousDraft: IrisDraft? = null,
        onDraftSaved: (suspend (IrisDraft) -> Unit)? = null
    ): IrisToolResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        try {
            when (name) {
                "read_state" -> {
                    args.allowOnly("scope")
                    val scope = IrisStateScope.entries.firstOrNull { it.name == args.opt("scope") }
                    if (readState == null || scope == null) errorResult("State scope unavailable.")
                    else IrisToolResult(JSONObject().put("state", readState.invoke(scope).take(1200)))
                }
                "find_feature" -> {
                    args.allowOnly("feature")
                    feature(args.opt("feature") as? String)
                }
                "recommend_targets" -> {
                    args.allowOnly("local_time")
                    recommend(args.optionalString("local_time"))
                }
                "read_draft" -> {
                    args.allowOnly()
                    IrisToolResult(JSONObject().put("draft", previousDraft?.summary() ?: JSONObject.NULL)
                        .withEditorInfo())
                }
                "write_draft" -> {
                    args.allowOnly("target", "count", "exposure_seconds")
                    draftMutex.withLock { writeDraft(args, topicId, previousDraft, onDraftSaved) }
                }
                else -> errorResult("Unknown tool.")
            }
        } catch (e: IllegalArgumentException) {
            errorResult(e.message ?: "Invalid arguments.")
        } catch (_: IOException) {
            errorResult("Could not read or save the assistant draft.")
        }
    }

    private fun JSONObject.withEditorInfo(): JSONObject = put("editor_available", sequencerEnabled).apply {
        if (sequencerEnabled) put("open_button", string(R.string.iris_open_saved_sequence))
    }

    private fun feature(id: String?): IrisToolResult {
        val item = features.firstOrNull { it.name == id } ?: return errorResult("Feature unavailable in this build.")
        val action = featureAction(item)
        return IrisToolResult(JSONObject().put("entry", action.label)
            .put("path", item.path(string)).put("guide", string(item.guide)), listOf(action))
    }

    private fun featureAction(item: IrisFeature): IrisAction {
        val title = string(item.title)
        return when (item) {
            IrisFeature.CAPTURE -> IrisAction.OpenWorkspace(ObservatoryWorkspace.CAPTURE, title)
            IrisFeature.MEDIA -> IrisAction.OpenWorkspace(ObservatoryWorkspace.MEDIA, title)
            IrisFeature.EQUIPMENT -> IrisAction.OpenWorkspace(ObservatoryWorkspace.EQUIPMENT, title)
            IrisFeature.SKY -> IrisAction.OpenWorkspace(ObservatoryWorkspace.STAR_MAP, title)
            IrisFeature.LIVE_STACK -> IrisAction.OpenFeature(ObservatoryDestination.STACK, title, StackMode.LIVE.name)
            IrisFeature.POST_STACK -> IrisAction.OpenFeature(ObservatoryDestination.STACK, title, StackMode.PLANETARY.name)
            IrisFeature.CALIBRATION -> IrisAction.OpenFeature(ObservatoryDestination.POINTING_SETUP, title)
            IrisFeature.PUSH_TO -> IrisAction.OpenFeature(ObservatoryDestination.PUSH_TO, title)
            IrisFeature.PLATE_SOLVE -> IrisAction.OpenFeature(ObservatoryDestination.PLATE_SOLVE, title)
            IrisFeature.TARGETS -> IrisAction.OpenFeature(ObservatoryDestination.TARGETS, title)
            IrisFeature.SOLAR_SCAN -> IrisAction.OpenFeature(ObservatoryDestination.SOLAR_SCAN, title)
            IrisFeature.GUIDING -> IrisAction.OpenFeature(ObservatoryDestination.GUIDE, title)
            IrisFeature.POLAR_ALIGNMENT -> IrisAction.OpenFeature(ObservatoryDestination.POLAR_ALIGNMENT, title)
            IrisFeature.SEQUENCE -> IrisAction.OpenFeature(ObservatoryDestination.SEQUENCE, title)
        }
    }

    /** Rebuild a historical card only if this build still offers its native destination or target. */
    fun restoreAction(reference: String): IrisAction? = if (reference.startsWith("target:")) {
        catalog.findById(reference.removePrefix("target:"))?.let(::pushAction)
    } else if (reference.startsWith("source:")) {
        val feed = IrisFeed.entries.find { it.name == reference.substringAfter(':').substringBefore(':') }
        val utc = reference.substringAfter(':').substringAfter(':')
        if (feed != null && Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""").matches(utc)) {
            IrisAction.Citation(feed, utc)
        } else null
    } else {
        features.asSequence().map(::featureAction).firstOrNull { it.topicReference() == reference }
    }

    private fun pushAction(target: CatalogObject) = IrisAction.PushTarget(target, string(R.string.push_to_title) + " · " + target.id)

    private fun recommend(localTime: String?): IrisToolResult {
        val instant = try {
            when {
                localTime == null -> clock.instant()
                localTime.length == 5 -> LocalDate.now(clock).atTime(LocalTime.parse(localTime)).atZone(clock.zone).toInstant()
                else -> LocalDateTime.parse(localTime).atZone(clock.zone).toInstant()
            }
        } catch (_: DateTimeException) {
            return errorResult("Expected local HH:mm or YYYY-MM-DDTHH:mm.")
        }
        val location = site()
        val targets = catalog.suggest(location, instant, 3)
        val rows = JSONArray()
        val actions = targets.map { target ->
            val row = JSONObject().put("id", target.id).put("name", target.name).put("type", target.type)
            target.magnitude?.let { row.put("magnitude", it) }
            if (location != null) {
                val horizontal = CoordinateTransform.j2000ToTopocentric(
                    EquatorialCoordinates(target.raHours * 15.0, target.decDeg), instant, location, null
                )
                row.put("altitude_degrees", horizontal.altitudeDeg.roundToInt())
            }
            rows.put(row)
            pushAction(target)
        }
        val output = JSONObject().put("basis", if (location == null) "general_picks_no_location" else "above_15_degrees_at_requested_time")
            .put("local_time", instant.atZone(clock.zone).toLocalDateTime().withNano(0).toString()).put("targets", rows)
        return IrisToolResult(output, actions)
    }

    private suspend fun writeDraft(
        args: JSONObject, topicId: String, previous: IrisDraft?, onDraftSaved: (suspend (IrisDraft) -> Unit)?
    ): IrisToolResult {
        val requested = args.optionalString("target")
        val number = args.optionalNumber("count")
        val seconds = args.optionalNumber("exposure_seconds")
        require(requested != null || number != null || seconds != null) { "Specify a field to change." }
        val target = requested?.let { catalog.findById(it) ?: return errorResult("Unknown catalog target. Ask for a catalog ID.") }
        val id = target?.id ?: previous?.targetId ?: return errorResult("Specify a target.")
        if (number != null) require(number >= 1 && number <= Int.MAX_VALUE && number == number.toInt().toDouble()) {
            "Frame count must be a positive whole number."
        }
        val count = number?.toInt() ?: previous?.count ?: return errorResult("Specify the frame count.")
        val exposure = seconds ?: previous?.exposureSeconds ?: return errorResult("Specify the exposure time.")
        val updated = IrisDraft(id, count, exposure, target?.raHours ?: checkNotNull(previous).raHours,
            target?.decDeg ?: checkNotNull(previous).decDeg)
        // This is an offline structure check. Actual equipment readiness belongs to the native sequencer.
        val issues = validateSequence(updated.sequence(), SequenceHardwareSnapshot(cameraConnected = true))
        if (issues.isNotEmpty()) return errorResult(issues.first().messageEn)
        currentCoroutineContext().ensureActive()
        store.save(topicId, updated)
        // Once the file is committed, a topic switch may cancel the API call but must not lose its receipt.
        if (onDraftSaved != null) withContext(NonCancellable + Dispatchers.Main.immediate) { onDraftSaved(updated) }
        return IrisToolResult(JSONObject().put("saved_draft", updated.summary()).put("started", false)
            .put("saved_to", "sequence_library").withEditorInfo(), savedDraft = updated)
    }

    private fun JSONObject.allowOnly(vararg keys: String) {
        require(this.keys().asSequence().all { it in keys }) { "Unexpected argument." }
    }

    private fun JSONObject.optionalString(key: String): String? {
        if (isNull(key)) return null
        val value = opt(key) as? String
        require(value != null && value.isNotBlank() && value.length <= 128) { "Expected a short text value for $key." }
        return value.trim()
    }

    private fun JSONObject.optionalNumber(key: String): Double? {
        if (isNull(key)) return null
        val value = (opt(key) as? Number)?.toDouble()
        require(value != null && value.isFinite()) { "Expected a finite number for $key." }
        return value
    }

    private fun errorResult(message: String) = IrisToolResult(JSONObject().put("error", message))
}
