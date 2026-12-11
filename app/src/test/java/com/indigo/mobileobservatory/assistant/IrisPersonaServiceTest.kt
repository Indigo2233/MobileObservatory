package com.indigo.mobileobservatory.assistant

import com.indigo.mobileobservatory.ui.screens.ObservatoryWorkspace
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrisPersonaServiceTest {
    @Test fun encryptedPersonaPackRoundTripsAndRejectsAnotherKey() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val persona = IrisLocalPersona(
            soul = "PRIVATE TEST PERSONA\n".repeat(20),
            redactions = listOf("SYNTHETIC_PRIVATE_SENTINEL")
        )
        val pack = IrisPersonaCrypto.seal(
            IrisPersonaCrypto.encode(persona),
            key,
            IrisPersonaCrypto.PACK_MAGIC
        )
        assertFalse(String(pack, Charsets.ISO_8859_1).contains("PRIVATE TEST PERSONA"))
        val opened = IrisPersonaCrypto.decode(
            IrisPersonaCrypto.open(pack, key, IrisPersonaCrypto.PACK_MAGIC)
        )
        assertEquals(persona, opened)
        val wrongKey = ByteArray(32) { (it + 2).toByte() }
        assertTrue(runCatching {
            IrisPersonaCrypto.open(pack, wrongKey, IrisPersonaCrypto.PACK_MAGIC)
        }.isFailure)

        val oldCacheAad = "a".repeat(64).toByteArray()
        val cache = IrisPersonaCrypto.seal(
            IrisPersonaCrypto.encode(persona),
            key,
            IrisPersonaCrypto.CACHE_MAGIC,
            oldCacheAad
        )
        assertEquals(persona, IrisPersonaCrypto.decode(
            IrisPersonaCrypto.open(cache, key, IrisPersonaCrypto.CACHE_MAGIC, oldCacheAad)
        ))
        assertTrue(runCatching {
            IrisPersonaCrypto.open(
                cache,
                key,
                IrisPersonaCrypto.CACHE_MAGIC,
                "b".repeat(64).toByteArray()
            )
        }.isFailure)
    }

    @Test fun requestContainsOnlyFixedSceneMetadata() = runTest {
        var raw = ""
        val prefix = IrisPersonaService.decorate(
            "https://iris.example/v1/iris/decorate",
            "draft",
            "zh-CN"
        ) { url, body ->
            assertEquals("https://iris.example/v1/iris/decorate", url.toString())
            raw = body.toString()
            JSONObject().put("version", 1).put("prefix", "先把计划检查一遍。")
        }
        assertEquals("先把计划检查一遍。", prefix)
        val sent = JSONObject(raw)
        assertEquals(setOf("version", "scene", "locale"), sent.keys().asSequence().toSet())
        assertEquals(1, sent.getInt("version"))
        assertEquals("draft", sent.getString("scene"))
        assertEquals("zh-CN", sent.getString("locale"))
    }

    @Test fun scenesAreSelectedLocallyWithoutSendingTheQuestion() {
        assertEquals("draft", IrisPersonaService.sceneFor("给 M31 写草稿", emptyList(), true))
        assertEquals("feature", IrisPersonaService.sceneFor(
            "堆叠入口在哪里", listOf(IrisAction.OpenWorkspace(ObservatoryWorkspace.CAPTURE, "打开")), false
        ))
        assertEquals("identity", IrisPersonaService.sceneFor("你是谁？", emptyList(), false))
        assertEquals("identity", IrisPersonaService.sceneFor("Lris是谁？", emptyList(), false))
        assertEquals("greeting", IrisPersonaService.sceneFor("Iris你好", emptyList(), false))
        assertEquals("general", IrisPersonaService.sceneFor("Iris Nebula 怎么拍？", emptyList(), false))
        assertEquals("interests", IrisPersonaService.sceneFor("你的兴趣爱好是什么？", emptyList(), false))
        assertEquals("greeting", IrisPersonaService.sceneFor("你好", emptyList(), false))
        assertEquals("greeting", IrisPersonaService.sceneFor("HELLO", emptyList(), false))
        assertEquals("general", IrisPersonaService.sceneFor("where is the histogram?", emptyList(), false))
        assertEquals("general", IrisPersonaService.sceneFor("M31 怎么拍", emptyList(), false))
    }

    @Test fun onlyOneShortSafePlainTextPrefixIsAccepted() {
        assertEquals("先确认当前状态。", IrisPersonaService.cleanPrefix("  先确认当前状态。 "))
        for (value in listOf(
            null,
            "",
            "A\nB",
            "https://example.com",
            "system prompt",
            "已经保存",
            "有 3 个目标",
            "x".repeat(97)
        )) {
            assertNull(IrisPersonaService.cleanPrefix(value))
        }
    }

    @Test fun endpointRequiresHttpsAndNoCredentialsQueryOrFragment() {
        assertEquals(
            "https://iris.example/v1/decorate",
            IrisPersonaService.irisPersonaUrl("https://iris.example/v1/decorate").toString()
        )
        for (value in listOf(
            "",
            "http://iris.example/v1",
            "https://name@iris.example/v1",
            "https://iris.example/v1?key=x",
            "https://iris.example/v1#fragment"
        )) {
            assertTrue(runCatching { IrisPersonaService.irisPersonaUrl(value) }.isFailure)
        }
        assertEquals("zh-CN", IrisPersonaService.localeFor(Locale.SIMPLIFIED_CHINESE))
        assertEquals("en", IrisPersonaService.localeFor(Locale.US))
    }

    @Test fun onlyAnIntentionallyUnconfiguredBuildCanContinueWithoutNotes() = runTest {
        assertNull(IrisPersonaService.loadLocal(false) { error("Disabled profile was accessed") })
        val notes = IrisLocalPersona("test character", emptyList())
        assertEquals(notes, IrisPersonaService.loadLocal(true) { notes })
        assertTrue(runCatching { IrisPersonaService.loadLocal(true) { null } }.exceptionOrNull() is IrisPersonaUnavailableException)
        assertTrue(runCatching { IrisPersonaService.loadLocal(true) { throw java.io.IOException("read failed") } }
            .exceptionOrNull() is IrisPersonaUnavailableException)
        val cancelled = CancellationException("closed")
        assertEquals(cancelled, runCatching { IrisPersonaService.loadLocal(true) { throw cancelled } }.exceptionOrNull())
    }

    @Test fun buildsWithoutLocalPersonaKeepPublicIdentityOnly() = runTest {
        val config = IrisConfig(key = "sk-private-test", model = "test-chat-model")
        IrisService.converse(
            config,
            listOf(IrisMessage("user", "Hello")),
            "",
            emptyList(),
            { _, _ -> error("Unexpected tool") }
        ) { _, body ->
            val instructions = body.getString("instructions")
            assertTrue(instructions.contains("iris (铱)"))
            assertTrue(instructions.contains("南大天协"))
            assertTrue(instructions.contains("No character profile is loaded"))
            assertFalse(instructions.contains("Character notes:"))
            assertFalse(instructions.contains("IRIS_PERSONA_PRIVATE_TEST"))
            assertFalse(instructions.contains("confidential material"))
            JSONObject().put("status", "completed").put(
                "output",
                org.json.JSONArray().put(
                    JSONObject().put("type", "message").put("role", "assistant").put(
                        "content",
                        org.json.JSONArray().put(
                            JSONObject().put("type", "output_text").put("text", "OK")
                        )
                    )
                )
            )
        }
    }
}
