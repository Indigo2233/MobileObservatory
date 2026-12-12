package com.indigo.mobileobservatory.assistant

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Only these structured public feeds are reachable. No URL, HTTP header or site comes from the model. */
internal enum class IrisFeed(
    val title: Int, val source: String, val link: String, val usesSite: Boolean = false,
    val license: String? = null, val licenseUrl: String? = null
) {
    WEATHER(R.string.iris_weather, "Open-Meteo", "https://open-meteo.com/", true,
        "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
    COMETS(R.string.iris_comets, "COBS Comet Observation Database", "https://cobs.si/", true,
        "CC BY-NC-SA 4.0", "https://creativecommons.org/licenses/by-nc-sa/4.0/"),
    COMET_POSITION(R.string.iris_comet_position, "JPL Horizons", "https://ssd.jpl.nasa.gov/horizons/", true),
    NOVAE(R.string.iris_novae, "NASA GSFC · K. Mukai", "https://asd.gsfc.nasa.gov/Koji.Mukai/novae/novae.html"),
    CANDIDATES(R.string.iris_candidates, "NASA GSFC · K. Mukai", "https://asd.gsfc.nasa.gov/Koji.Mukai/novae/unconfirmed.html")
}

internal data class IrisLookup(val feed: IrisFeed, val designation: String?, val includesSite: Boolean)

internal data class IrisSkyPosition(
    val name: String, val raHours: Double, val decDeg: Double, val measuredAt: Instant? = null
) {
    init {
        require(name.isNotBlank() && name.length <= 80 && name.none { it.isISOControl() })
        require(raHours >= 0 && raHours < 24 && decDeg in -90.0..90.0)
    }

    fun current(now: Instant) = measuredAt == null ||
        (now >= measuredAt.minusSeconds(30) && now <= measuredAt.plusSeconds(300))

    val title: String get() = if (measuredAt == null) name else "$name · ${utcMinute.format(measuredAt)} UTC"
}

private val utcMinute = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withZone(ZoneOffset.UTC)
internal data class IrisFeedResult(val data: JSONObject, val positions: List<IrisSkyPosition> = emptyList())

/** One instance per user question. No location cache, background requests, or retries after refusal. */
internal class IrisSkyLookup(
    private val clock: Clock,
    private val site: () -> ObserverSite?,
    private val timeoutMs: Long = 20_000,
    private val get: suspend (String) -> String = ::publicGet
) {
    private val attempted = mutableSetOf<IrisFeed>()

    // Start the deadline after consent, so the observer has time to read the prompt.
    private suspend fun fetch(address: String): String =
        withTimeoutOrNull(timeoutMs) { get(address) } ?: throw java.net.SocketTimeoutException()

    suspend fun query(args: JSONObject, approve: suspend (IrisLookup) -> Boolean): IrisToolResult {
        currentCoroutineContext().ensureActive()
        fun error(reason: String) = IrisToolResult(JSONObject().put("error", reason))
        val feed = IrisFeed.entries.firstOrNull { it.name == args.opt("topic") } ?: return error("invalid_topic")
        val comet = if (feed == IrisFeed.COMET_POSITION) {
            val value = args.opt("designation") as? String ?: return error("designation_required")
            IrisFeedParser.designation(value) ?: return error("use_official_comet_designation")
        } else null
        if (args.length() != if (comet == null) 1 else 2) return error("invalid_arguments")
        if (!attempted.add(feed)) return error("already_requested")
        val location = if (feed.usesSite) site()?.takeIf {
            it.latitudeDeg in -90.0..90.0 && it.longitudeDeg in -180.0..180.0
        }?.let { ObserverSite(round(it.latitudeDeg * 10) / 10, round(it.longitudeDeg * 10) / 10) } else null
        if (location == null && feed == IrisFeed.WEATHER) return error("set_observing_site_in_app")
        if (!approve(IrisLookup(feed, comet, location != null))) return error("observer_declined")
        currentCoroutineContext().ensureActive()
        val now = clock.instant()
        return try {
            val parsed = withContext(Dispatchers.IO) {
                when (feed) {
                    IrisFeed.WEATHER -> {
                        requireNotNull(location)
                        val url = "https://api.open-meteo.com/v1/forecast?latitude=${location.latitudeDeg}&longitude=${location.longitudeDeg}" +
                            "&hourly=cloud_cover,precipitation_probability,temperature_2m,wind_speed_10m,relative_humidity_2m" +
                            "&forecast_hours=24&timeformat=unixtime&timezone=UTC"
                        IrisFeedParser.forecast(JSONObject(fetch(url)), now, clock.zone)
                    }
                    IrisFeed.COMETS -> if (location == null) {
                        val list = fetch("https://cobs.si/api/comet_list.api?is-observed=true&cur-mag=16&page=1")
                        IrisFeedParser.comets(JSONObject(list), null)
                    } else {
                        // Group post-midnight observations with the same night until 06:00 local solar time.
                        val night = now.plusSeconds((location.longitudeDeg * 240).toLong() - 21_600)
                            .atZone(ZoneOffset.UTC).toLocalDate()
                        val url = "https://cobs.si/api/planner.api?date=$night&lat=${location.latitudeDeg}" +
                            "&long=${location.longitudeDeg}&alt=0&lim_mag=16&min_sol=25"
                        IrisFeedParser.comets(JSONObject(fetch(url)), night)
                    }
                    IrisFeed.COMET_POSITION -> {
                        val id = requireNotNull(comet)
                        val url = IrisFeedParser.horizonsUrl(id, now, location)
                        IrisFeedParser.horizons(JSONObject(fetch(url)), id, now, location)
                    }
                    IrisFeed.NOVAE, IrisFeed.CANDIDATES -> IrisFeedParser.novae(fetch(feed.link), feed, now)
                }
            }
            currentCoroutineContext().ensureActive()
            val output = parsed.data.put("source", feed.source).put("retrieved_utc", now.toString())
                .put("map_buttons", JSONArray().apply { parsed.positions.forEach { put(it.name) } })
            IrisToolResult(output, listOf(IrisAction.Citation(feed, utcMinute.format(now))) +
                parsed.positions.map { IrisAction.ShowPosition(it) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            // URLs may include the approximate location. Never pass exception text or a raw response to the model.
            val category = when (failure) {
                is FeedHttpError -> "http_${failure.status}"
                is java.net.SocketTimeoutException -> "timeout"
                is java.net.UnknownHostException -> "dns_unavailable"
                is javax.net.ssl.SSLException -> "tls_unavailable"
                is IOException -> "network_unavailable"
                else -> "invalid_feed_data"
            }
            error(category).also { it.output.put("source", feed.source) }
        }
    }

    companion object {
        const val NAME = "lookup_sky"
        val tool get() = IrisTool(NAME,
            "Ask permission to read a current public feed. WEATHER: next 24 hours at the saved site. " +
                "COMETS: tonight's local planner, or a worldwide list if no site. COMET_POSITION: get a current JPL snapshot for one official designation. " +
                "NOVAE: recent confirmed Galactic novae. CANDIDATES: unconfirmed reports. Each topic once per question.",
            JSONObject().put("type", "object").put("additionalProperties", false)
                .put("required", JSONArray().put("topic")).put("properties", JSONObject()
                    .put("topic", JSONObject().put("type", "string").put("enum", JSONArray().apply {
                        IrisFeed.entries.forEach { put(it.name) }
                    }))
                    .put("designation", JSONObject().put("type", "string")
                        .put("description", "COMET_POSITION only. Use e.g. 12P or C/2023 A3."))))
    }
}

private class FeedHttpError(val status: Int) : IOException()

/** Public service transport is deliberately separate from the authenticated model connection. */
private suspend fun publicGet(address: String): String = suspendCancellableCoroutine { result ->
    val connection = URL(address).openConnection() as HttpsURLConnection
    result.invokeOnCancellation {
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { connection.disconnect() })
    }
    // The platform may try several IPs in sequence. Let cancellation release the
    // caller promptly even if a blocking DNS or socket operation has not unwound.
    Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
        try {
            if (!result.isActive) return@Runnable
            connection.apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 9_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "IndigoObservatory/1.0 (astronomy field assistant)")
            }
            val status = connection.responseCode
            if (status != 200) throw FeedHttpError(status)
            val data = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(8192)
                while (result.isActive) {
                    val count = stream.read(buffer)
                    if (count == -1) break
                    if (data.size() + count > 512 * 1024) throw IOException("Feed too large")
                    data.write(buffer, 0, count)
                }
            }
            if (result.isActive) result.resume(data.toString("UTF-8"))
        } catch (failure: Exception) {
            if (result.isActive) result.resumeWithException(failure)
        } finally {
            connection.disconnect()
        }
    })
}
