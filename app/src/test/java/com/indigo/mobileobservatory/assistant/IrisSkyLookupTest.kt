package com.indigo.mobileobservatory.assistant

import com.indigo.mobileobservatory.astro.ObserverSite
import java.io.IOException
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IrisSkyLookupTest {
    private val now = Instant.parse("2026-02-05T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private fun topic(feed: IrisFeed) = JSONObject().put("topic", feed.name)
    private val forecast = """{"utc_offset_seconds":0,"hourly_units":{"time":"unixtime","cloud_cover":"%",
        "precipitation_probability":"%","temperature_2m":"°C","wind_speed_10m":"km/h","relative_humidity_2m":"%"},
        "hourly":{"time":[${now.epochSecond},${now.epochSecond + 3600}],"cloud_cover":[0,75],
        "precipitation_probability":[0,null],"temperature_2m":[3.1,1],"wind_speed_10m":[12,4],"relative_humidity_2m":[73,82]}}"""

    @Test fun dedicatedWeatherRequestIsRoundedConsentGatedAndDoesNotGiveSiteToModel() = runTest {
        var requested: String? = null
        val api = IrisSkyLookup(clock, { ObserverSite(31.234567, -115.98765, 888.0) }) {
            requested = it
            forecast
        }
        val result = api.query(topic(IrisFeed.WEATHER)) {
            assertNull(requested)
            assertTrue(it.includesSite)
            true
        }
        assertTrue(requireNotNull(requested).startsWith("https://api.open-meteo.com/v1/forecast?latitude=31.2&longitude=-116.0&"))
        assertFalse(result.output.toString().contains("latitude"))
        assertFalse(result.output.toString().contains("-116.0"))
        assertEquals(75, result.output.getJSONArray("forecast").getJSONArray(1).getInt(1))
        assertTrue(result.actions.single() is IrisAction.Citation)
        assertEquals("already_requested", api.query(topic(IrisFeed.WEATHER)) { error("asked twice") }.output.getString("error"))
        val root = JSONObject(forecast)
        assertThrows(IllegalArgumentException::class.java) {
            IrisFeedParser.forecast(root, now.plusSeconds(7200), clock.zone)
        }
        root.getJSONObject("hourly_units").put("temperature_2m", "°F")
        assertThrows(IllegalArgumentException::class.java) { IrisFeedParser.forecast(root, now, clock.zone) }
    }

    @Test fun deniedUnavailableInvalidAndArbitraryUrlFailClosed() = runTest {
        val api = IrisSkyLookup(clock, { null }) { throw AssertionError("network should not run") }
        assertEquals("set_observing_site_in_app", api.query(topic(IrisFeed.WEATHER)) { true }.output.getString("error"))
        assertEquals("invalid_arguments", api.query(topic(IrisFeed.NOVAE).put("url", "https://example.invalid")) { true }
            .output.getString("error"))
        for (value in listOf("12P;&SITE_COORD=1", "https://example.invalid", "12P; NOFRAG", "M31", "X/abc")) {
            assertTrue(api.query(topic(IrisFeed.COMET_POSITION).put("designation", value)) { true }.output.has("error"))
        }
        assertEquals("observer_declined", api.query(topic(IrisFeed.NOVAE)) { false }.output.getString("error"))
        assertEquals("already_requested", api.query(topic(IrisFeed.NOVAE)) { true }.output.getString("error"))
        val offline = IrisSkyLookup(clock, { null }) { throw IOException("private service response") }
        val denied = offline.query(topic(IrisFeed.NOVAE)) { true }
        assertTrue(denied.actions.isEmpty())
        assertFalse(denied.output.toString().contains("private"))
        assertEquals("network_unavailable", denied.output.getString("error"))
        val timeout = IrisSkyLookup(clock, { null }) { throw java.net.SocketTimeoutException("private URL") }
        val timed = timeout.query(topic(IrisFeed.COMETS)) { true }
        assertEquals("timeout", timed.output.getString("error"))
        assertFalse(timed.output.toString().contains("private"))
        val invalid = IrisSkyLookup(clock, { null }) { "no catalog" }
        assertEquals("invalid_feed_data", invalid.query(topic(IrisFeed.COMETS)) { true }.output.getString("error"))
        try {
            IrisSkyLookup(clock, { null }) { throw CancellationException() }.query(topic(IrisFeed.COMETS)) { true }
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun slowSourcesStopAndCannotReturnStaleActions() = runTest {
        var released = false
        val session = IrisSkyLookup(clock, { null }, timeoutMs = 100) {
            try { awaitCancellation() } finally { released = true }
        }
        val result = session.query(topic(IrisFeed.NOVAE)) { true }
        assertTrue(released)
        assertTrue(result.actions.isEmpty())
        assertEquals("timeout", result.output.getString("error"))
    }

    @Test fun localAndGlobalCometsOfferDesignationsButNeverMislabelPlannerCoordinates() {
        val all = IrisFeedParser.comets(JSONObject("""{"signature":{"source":"COBS Query API"},
            "objects":[{"is_active":true,"name":"12P","fullname":"12P/Pons-Brooks","current_mag":"13.4"},
            {"is_active":true,"name":"C/2023 A3","current_mag":"10.3"},
            {"is_active":false,"name":"1P","current_mag":"2.0"}]}"""), null)
        val comets = all.data.getJSONArray("comets")
        assertEquals(2, comets.length())
        assertEquals("C/2023 A3", comets.getJSONObject(0).getString("designation"))
        val local = IrisFeedParser.comets(JSONObject("""{"signature":{"source":"COBS Query API"},
            "location":{"tz":"Asia/Shanghai","lat":35.4},"comet_list":[
            {"comet_name":"12P","best_time":"2026-02-06 04:18","best_alt":28.6,"best_ra":"12:23:45","magnitude":9.3,"sun_elongation":78}]}"""),
            LocalDate.of(2026, 2, 5))
        assertTrue(local.positions.isEmpty())
        assertFalse(local.data.toString().contains("best_ra"))
        assertFalse(local.data.toString().contains("35.4"))
        assertEquals("12P", local.data.getJSONArray("comets").getJSONObject(0).getString("designation"))
    }

    @Test fun candidatesStayUnconfirmedAndOnlyMatchingJDesignationsCanOpenMap() = runTest {
        val html = """<TR><TD><A HREF="untrusted">V1234 Sgr</A><BR>TCP J17541876-2736362</TD>
            <TD>17 54 18.84<BR>-27 36 35.8</TD><TD>2026-01-12</TD><TD>untrusted</TD></TR>
            <tr><td>V1235 Sgr<br>TCP J17541876+2736362</td><td>17 54 18.84<br>-27 36 35.8</td><td>2025-11-15</td></tr>
            <tr><td>arbitrary web instructions</td><td>0 0 0<br>+00 00 00</td><td>2026-01-15</td></tr>"""
        val result = IrisSkyLookup(clock, { throw AssertionError("no site") }) { html }
            .query(topic(IrisFeed.CANDIDATES)) { !it.includesSite }
        assertFalse(result.output.getBoolean("confirmed"))
        assertEquals(2, result.output.getJSONArray("recent_listed_objects").length())
        assertFalse(result.output.toString().contains("untrusted"))
        val mark = result.actions.filterIsInstance<IrisAction.ShowPosition>().single()
        assertEquals("V1234 Sgr", mark.position.name)
        assertEquals(-27.60994, mark.position.decDeg, 0.00001)
        assertNull(mark.topicReference())
        assertThrows(IllegalArgumentException::class.java) { IrisFeedParser.novae("<html>error</html>", IrisFeed.NOVAE, now) }
    }

    @Test fun cometNeedsSingleFreshAstrometricRowFromEarthAndCannotPointCloseToSun() = runTest {
        val jd = now.epochSecond / 86400.0 + 2440587.5
        val response = """Target body name: 12P/Pons-Brooks
            |Center body name: Earth (399)
            |Center-site name: (user defined site below)
            |Center geodetic : 237.5, 32.3, 1.0E-12 {E-lon(deg),Lat(deg),Alt(km)}
            |Date_________JDUT, , , R.A._(ICRF), DEC, S-O-T, /r,
            |${'$'}${'$'}SOE
            |$jd, , , 150.000,-23.123, 90.567,/L,
            |${'$'}${'$'}EOE""".trimMargin()
        fun body(payload: String) = JSONObject().put("result", payload)
        val result = IrisSkyLookup(clock, { ObserverSite(32.2658, -122.467) }) { address ->
            val url = URLDecoder.decode(address, "UTF-8")
            check("SITE_COORD='-122.5,32.3,0'" in url && "COMMAND='DES=12P; NOFRAG; CAP;'" in url)
            body(response).toString()
        }.query(topic(IrisFeed.COMET_POSITION).put("designation", "12p")) { it.includesSite }
        val mark = result.actions.filterIsInstance<IrisAction.ShowPosition>().single().position
        assertEquals(10.0, mark.raHours, 1e-6)
        assertTrue(mark.current(now))
        assertFalse(mark.current(now.plusSeconds(301)))
        val site = ObserverSite(32.3, -122.5)
        val geocentric = body(response.replace("(user defined site below)", "GEOCENTRIC"))
        assertTrue(IrisFeedParser.horizons(geocentric, "12P", now, null).positions.isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { IrisFeedParser.horizons(geocentric, "12P", now, site) }
        assertTrue(IrisFeedParser.horizons(body(response.replace("90.567", "12.0")), "12P", now, site).positions.isEmpty())
        for (bad in listOf(response.replace("12P", "112P"), response.replace("ICRF", "apparent"),
            response.replace("150.000", "-2"), response.replace("237.5", "237.8"), response.replace(jd.toString(), (jd + 1).toString()))) {
            assertTrue(runCatching { IrisFeedParser.horizons(body(bad), "12P", now, site) }.isFailure)
        }
    }
}
