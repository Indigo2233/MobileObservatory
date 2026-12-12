package com.indigo.mobileobservatory.assistant

import com.indigo.mobileobservatory.astro.ObserverSite
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** Narrow projections of third-party data. Never forward raw HTML, links or service errors to the model. */
internal object IrisFeedParser {
    private val comet = Regex("""(?:[1-9]\d{0,3}[PI]|[CP]/[12]\d{3} [A-Z]{1,2}\d{1,4})""")
    private val cometName = Regex("""[\p{L}\d .()+/'-]{1,68}""")
    private val civilTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
    private val forecastUnits = mapOf(
        "cloud_cover" to "%", "precipitation_probability" to "%", "temperature_2m" to "°C",
        "wind_speed_10m" to "km/h", "relative_humidity_2m" to "%"
    )

    fun designation(value: String) = value.trim().uppercase(Locale.ROOT).takeIf(comet::matches)

    fun forecast(root: JSONObject, now: Instant, zone: ZoneId): IrisFeedResult {
        val units = root.getJSONObject("hourly_units")
        require(units.getString("time") == "unixtime" && root.getInt("utc_offset_seconds") == 0)
        val hourly = root.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        require(times.length() in 1..24)
        val metrics = forecastUnits.map { (key, unit) ->
            require(units.getString(key) == unit)
            hourly.getJSONArray(key).also { require(it.length() == times.length()) }
        }
        val rows = JSONArray()
        val start = times.getLong(0)
        require(start in (now.epochSecond - 3600)..(now.epochSecond + 3600))
        for (i in 0 until times.length()) {
            val timestamp = times.getLong(i)
            require(timestamp == start + i * 3600)
            val row = JSONArray().put(civilTime.format(Instant.ofEpochSecond(timestamp).atZone(zone)))
            metrics.forEachIndexed { index, values ->
                val v = (values.opt(i) as? Number)?.toDouble()
                require(v == null || v.isFinite() && when (index) {
                    2 -> v in -100.0..80.0
                    3 -> v in 0.0..500.0
                    else -> v in 0.0..100.0
                })
                row.put(v ?: JSONObject.NULL)
            }
            if (row.opt(1) != JSONObject.NULL) rows.put(row)
        }
        require(rows.length() > 0)
        return IrisFeedResult(JSONObject().put("time_zone", zone.id)
            .put("columns", "time,cloud_pct,precipitation_chance_pct,temp_C,wind_kmh,humidity_pct")
            .put("forecast", rows))
    }

    fun comets(root: JSONObject, night: LocalDate?): IrisFeedResult {
        val local = night != null
        require(root.getJSONObject("signature").getString("source") == "COBS Query API")
        val input = root.getJSONArray(if (local) "comet_list" else "objects")
        val result = JSONObject().put("scope", if (local) "site planner" else "worldwide, visibility unknown")
        if (local) {
            result.put("night", night.toString())
            result.put("time_zone", ZoneId.of(root.getJSONObject("location").getString("tz")).id)
        }
        val items = (0 until input.length()).mapNotNull { index ->
            val record = input.optJSONObject(index) ?: return@mapNotNull null
            if (!local && !record.optBoolean("is_active")) return@mapNotNull null
            val id = designation(record.optString(if (local) "comet_name" else "name")) ?: return@mapNotNull null
            val name = record.optString(if (local) "comet_fullname" else "fullname")
            val mag = record.optDouble(if (local) "magnitude" else "current_mag")
            if (mag !in -25.0..40.0) return@mapNotNull null
            val row = JSONObject().put("designation", id).put("estimated_mag", mag)
            if (name.startsWith(id) && cometName.matches(name)) row.put("name", name)
            if (night != null) {
                val time = runCatching { LocalDateTime.parse(record.getString("best_time"), civilTime) }
                    .getOrNull() ?: return@mapNotNull null
                val alt = record.optDouble("best_alt")
                val elongation = record.optDouble("sun_elongation")
                if (time.toLocalDate() !in night..night.plusDays(1) || alt !in 0.0..90.0 ||
                    elongation !in 25.0..180.0) return@mapNotNull null
                row.put("best_time", civilTime.format(time)).put("alt_deg", alt)
                    .put("solar_elongation_deg", elongation)
            }
            row
        }.sortedBy { it.getDouble("estimated_mag") }.distinctBy { it.getString("designation") }.take(6)
        require(input.length() == 0 || items.isNotEmpty())
        return IrisFeedResult(result.put("comets", JSONArray(items)))
    }

    private val tableRow = Regex("""(?i)<tr\b[^>]*>""")
    private val cell = Regex("""(?is)<td\b[^>]*>(.*?)</td>""")
    private val newLine = Regex("""(?i)</?br\s*/?>""")
    private val tags = Regex("""<[^>]{1,1024}>""")
    private val novaName = Regex("""(?:V\d{1,6} [A-Za-z]{3}|[A-Z]{1,2} [A-Za-z]{3}|(?:TCP|PNV) J\d{8}[+-]\d{7}|AT ?\d{4}[a-z]{1,7}|ASASSN-\d{2}[a-z]{1,6}|Nova [A-Za-z ]{1,24}\d{4}(?: No\. \d)?)""")
    private val encodedPosition = Regex("""(?:TCP|PNV) J(\d{2})(\d{2})(\d{4})([+-])(\d{2})(\d{2})(\d{3})""")
    private val coordinates = Regex("""(\d{1,2})\s+(\d{1,2})\s+([\d.]+)\s*([+-])(\d{1,2})\s+(\d{1,2})\s+([\d.]+)""")

    private fun parsePosition(parts: List<String>, encoded: Boolean): Pair<Double, Double>? {
        val h = parts[1].toInt()
        val m = parts[2].toInt()
        val s = (parts[3].toDoubleOrNull() ?: return null) / if (encoded) 100 else 1
        val d = parts[5].toInt()
        val arcMin = parts[6].toInt()
        val arcSec = (parts[7].toDoubleOrNull() ?: return null) / if (encoded) 10 else 1
        if (h >= 24 || m >= 60 || s >= 60 || arcMin >= 60 || arcSec >= 60) return null
        val dec = d + arcMin / 60.0 + arcSec / 3600.0
        if (dec > 90.0) return null
        return (h + m / 60.0 + s / 3600.0) to (if (parts[4] == "-") -dec else dec)
    }

    fun novae(html: String, feed: IrisFeed, now: Instant): IrisFeedResult {
        require(feed == IrisFeed.NOVAE || feed == IrisFeed.CANDIDATES)
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val rows = tableRow.splitToSequence(html).drop(1).mapNotNull { row ->
            val columns = cell.findAll(row.take(4096)).take(3).map {
                tags.replace(newLine.replace(it.groupValues[1], "\n"), "").trim()
            }.toList()
            if (columns.size != 3) return@mapNotNull null
            val date = runCatching { LocalDate.parse(columns[2]) }.getOrNull() ?: return@mapNotNull null
            if (date > today || date.year < 1900) return@mapNotNull null
            val names = columns.first().lines().map(String::trim)
            val name = names.firstOrNull(novaName::matches) ?: return@mapNotNull null
            val item = JSONObject().put("name", name).put("discovery_date", date.toString())
            // Only hand off a J2000 position if a coordinate-bearing designation corroborates the table.
            val id = names.firstNotNullOfOrNull { encodedPosition.matchEntire(it) }
            val j = id?.let { parsePosition(it.groupValues, true) }
            val coord = coordinates.matchEntire(columns[1])?.let { parsePosition(it.groupValues, false) }
            val mark = if (j != null && coord != null &&
                abs(j.first - coord.first) * 15 <= 1.0 / 60 && abs(j.second - coord.second) <= 1.0 / 60) {
                item.put("ra_hours_J2000", coord.first).put("dec_deg_J2000", coord.second)
                IrisSkyPosition(name, coord.first, coord.second)
            } else null
            item to mark
        }.sortedByDescending { it.first.getString("discovery_date") }
            .distinctBy { it.first.getString("name") }.take(4).toList()
        require(rows.isNotEmpty())
        return IrisFeedResult(JSONObject().put("confirmed", feed == IrisFeed.NOVAE)
            .put("recent_listed_objects", JSONArray(rows.map { it.first })), rows.mapNotNull { it.second })
    }

    private fun julian(time: Instant) = 2440587.5 + time.epochSecond / 86400.0

    fun horizonsUrl(id: String, now: Instant, site: ObserverSite?): String {
        require(designation(id) == id)
        val query = linkedMapOf(
            "COMMAND" to "DES=$id; NOFRAG; CAP;", "OBJ_DATA" to "NO", "MAKE_EPHEM" to "YES",
            "EPHEM_TYPE" to "OBSERVER", "CENTER" to if (site == null) "500@399" else "coord@399",
            "TLIST" to julian(now).toString(), "QUANTITIES" to "1,23", "REF_SYSTEM" to "ICRF",
            "TIME_TYPE" to "UT", "CAL_FORMAT" to "JD", "ANG_FORMAT" to "DEG", "CSV_FORMAT" to "YES"
        )
        if (site != null) {
            query["COORD_TYPE"] = "GEODETIC"
            query["SITE_COORD"] = "${site.longitudeDeg},${site.latitudeDeg},0"
        }
        return "https://ssd.jpl.nasa.gov/api/horizons.api?format=json&" +
            query.entries.joinToString("&") { (key, value) ->
                "$key=" + URLEncoder.encode("'$value'", "UTF-8").replace("+", "%20")
            }
    }

    fun horizons(root: JSONObject, id: String, now: Instant, site: ObserverSite?): IrisFeedResult {
        require(!root.has("error") && designation(id) == id)
        val lines = root.getString("result").lineSequence().map { it.trim() }.toList()
        val start = lines.indexOf("\$\$SOE")
        require(start > 0 && lines.indexOf("\$\$EOE") == start + 2)
        val metadata = lines.take(start)
        val target = metadata.single { it.startsWith("Target body name:") }.uppercase(Locale.ROOT)
        require(Regex("(?<![A-Z0-9])" + Regex.escape(id) + "(?![A-Z0-9-])").containsMatchIn(target))
        require(metadata.any { it.startsWith("Center body name:") && it.contains("Earth (399)") })
        val origin = metadata.single { it.startsWith("Center-site name:") }.substringAfter(':').trim()
        if (site == null) {
            require(origin == "GEOCENTRIC")
        } else {
            require("user defined site" in origin)
            val geodetic = metadata.single { it.startsWith("Center geodetic") }
                .substringAfter(':').substringBefore('{').split(',').map { it.trim().toDouble() }
            require(geodetic.size == 3 && geodetic[0] in -360.0..360.0)
            val offset = abs(geodetic[0] - site.longitudeDeg)
            require((offset < 0.001 || abs(offset - 360.0) < 0.001) &&
                abs(geodetic[1] - site.latitudeDeg) < 0.001 && abs(geodetic[2]) < 0.001)
        }
        val header = metadata.single { "JDUT" in it && "ICRF" in it && "S-O-T" in it }
            .split(',').map(String::trim)
        val fields = lines[start + 1].split(',').map(String::trim)
        require(header[0].endsWith("JDUT") && "ICRF" in header[3] &&
            header[4].contains("DEC", ignoreCase = true) && header[5] == "S-O-T")
        require(abs(fields[0].toDouble() - julian(now)) * 86400 <= 2)
        val ra = fields[3].toDouble()
        val dec = fields[4].toDouble()
        val elongation = fields[5].toDouble()
        require(ra >= 0 && ra < 360 && dec in -90.0..90.0 && elongation in 0.0..180.0)
        val data = JSONObject().put("designation", id).put("utc", now.toString())
            .put("origin", if (site != null) "approximate site" else "geocentric")
            .put("solar_elongation_deg", elongation)
        if (elongation < 25) return IrisFeedResult(data.put("warning", "too_close_to_sun_do_not_point"))
        val position = IrisSkyPosition(id, ra / 15, dec, now)
        return IrisFeedResult(data.put("ra_hours_ICRF", position.raHours).put("dec_deg_ICRF", dec)
            .put("snapshot_only", true), listOf(position))
    }
}
