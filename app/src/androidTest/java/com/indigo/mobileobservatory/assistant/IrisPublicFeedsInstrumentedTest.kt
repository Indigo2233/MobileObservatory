package com.indigo.mobileobservatory.assistant

import android.os.Build
import android.security.NetworkSecurityPolicy
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.time.Clock
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

/** Opt-in network smoke test. Only a fixed reference location, never the observer's site or API key. */
class IrisPublicFeedsInstrumentedTest {
    @Test fun supplementalPublicRootIsScopedOnlyToLegacyHorizonsConnections() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val legacy = Build.VERSION.SDK_INT < 35
        val hosts = mutableListOf<String>()
        val roots = mutableListOf<Int>()
        resources.getXml(R.xml.observatory_network_security).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                when (xml.name) {
                    "domain" -> {
                        assertFalse(xml.getAttributeBooleanValue(null, "includeSubdomains", true))
                        hosts += xml.nextText()
                    }
                    "certificates" -> if (xml.getAttributeValue(null, "src") != "system") {
                        roots += xml.getAttributeResourceValue(null, "src", 0)
                    }
                    "network-security-config", "domain-config", "trust-anchors" -> Unit
                    else -> error("Unexpected network security rule")
                }
            }
        }
        assertEquals(if (legacy) listOf("ssd.jpl.nasa.gov") else emptyList<String>(), hosts)
        assertEquals(if (legacy) listOf(R.raw.sectigo_public_server_r46) else emptyList<Int>(), roots)
        val cert = resources.openRawResource(R.raw.sectigo_public_server_r46).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        assertEquals("7bb647a62aeeac88bf257aa522d01ffea395e0ab45c73f93f65654ec38f25a06",
            digest.joinToString("") { "%02x".format(it) })
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("ssd.jpl.nasa.gov"))
    }

    @Test fun fixedPublicSourcesReturnStructuredResults() {
        val requested = InstrumentationRegistry.getArguments().getString("irisPublicFeeds")
        val feeds = IrisFeed.entries.filter { requested == "true" || requested == it.name }
        assumeTrue(feeds.isNotEmpty())
        val clock = Clock.systemUTC()
        val session = IrisSkyLookup(clock, { ObserverSite(32.0, 119.0) })
        val failures = mutableListOf<String>()
        runBlocking {
            for (feed in feeds) {
                val args = JSONObject().put("topic", feed.name)
                if (feed == IrisFeed.COMET_POSITION) args.put("designation", "29P")
                val started = android.os.SystemClock.elapsedRealtime()
                val result = session.query(args) {
                    assertEquals(feed, it.feed)
                    assertEquals(feed.usesSite, it.includesSite)
                    true
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                val status = result.output.optString("error", "ok")
                android.util.Log.i("IrisPublicFeedTest", "$feed $status ${elapsed}ms")
                if (result.output.has("error")) {
                    failures += "${feed.source}/$feed $status"
                    continue
                }
                assertEquals(feed.source, result.output.getString("source"))
                assertTrue(result.actions.first() is IrisAction.Citation)
                when (feed) {
                    IrisFeed.WEATHER -> assertTrue(result.output.getJSONArray("forecast").length() > 0)
                    IrisFeed.COMETS -> assertTrue(result.output.has("comets"))
                    IrisFeed.COMET_POSITION -> {
                        assertTrue(result.output.has("warning") || result.actions.any { it is IrisAction.ShowPosition })
                    }
                    IrisFeed.NOVAE, IrisFeed.CANDIDATES ->
                        assertTrue(result.output.getJSONArray("recent_listed_objects").length() > 0)
                }
            }
        }
        assertTrue("Unavailable or invalid feeds: $failures", failures.isEmpty())
    }
}
