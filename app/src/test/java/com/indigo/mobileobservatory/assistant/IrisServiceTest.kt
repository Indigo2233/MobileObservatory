package com.indigo.mobileobservatory.assistant

import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.net.URLStreamHandler
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IrisServiceTest {
    private val config = IrisConfig(key = "sk-private-test", model = "test-chat-model")
    private val question = listOf(IrisMessage("user", "Where is push-to?"))
    private val tools = listOf(IrisTool("find_feature", "Find a page", JSONObject().put("type", "object")))

    private fun response(vararg items: JSONObject) = JSONObject().put("status", "completed")
        .put("output", JSONArray().apply { items.forEach { put(it) } })

    private fun finalText(text: String) = JSONObject().put("type", "message").put("role", "assistant")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))

    private fun call(id: String = "call-1", name: String = "find_feature", args: String = "{}") =
        JSONObject().put("type", "function_call").put("call_id", id).put("name", name).put("arguments", args)

    private fun chat(message: JSONObject) = JSONObject().put("choices", JSONArray().put(
        JSONObject().put("message", message.put("role", "assistant"))))

    private val testPersona by lazy {
        val pack = checkNotNull(javaClass.getResourceAsStream("/iris/powershell-v1.pack")).use { it.readBytes() }
        val key = ByteArray(32) { (it + 1).toByte() }
        IrisPersonaCrypto.decode(IrisPersonaCrypto.open(pack, key, IrisPersonaCrypto.PACK_MAGIC))
    }

    private fun nativeReply(vararg calls: JSONObject) = JSONObject()
        .put("stop_reason", if (calls.isEmpty()) "end_turn" else "tool_use")
        .put("content", JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", "OK"))
            calls.forEach { put(it) }
        })

    private fun nativeCall(id: String, name: String = "find_feature") =
        JSONObject().put("type", "tool_use").put("id", id).put("name", name).put("input", JSONObject())

    private fun success(protocol: IrisProtocol) = when (protocol) {
        IrisProtocol.RESPONSES -> response(finalText("OK"))
        IrisProtocol.CHAT -> chat(JSONObject().put("content", "OK"))
        IrisProtocol.ANTHROPIC -> nativeReply()
    }

    @Test fun missingProfileGivesNoCharacterInstructionsInAnyProtocol() = runTest {
        for (protocol in IrisProtocol.entries) {
            IrisService.converse(config.copy(protocol = protocol), question, "", emptyList(),
                { _, _ -> error("Unexpected tool") }) { _, body ->
                val responses = protocol == IrisProtocol.RESPONSES
                val prompt = if (responses) body.getString("instructions")
                    else if (protocol == IrisProtocol.ANTHROPIC) body.getString("system")
                    else body.getJSONArray("messages").getJSONObject(0).getString("content")
                assertTrue("No character profile is loaded" in prompt)
                assertFalse("Character notes:" in prompt)
                assertNoEmbeddedIdentity(prompt)
                success(protocol)
            }
        }
    }

    private fun assertNoEmbeddedIdentity(instructions: String) {
        for (token in listOf("iris", "铱", "lris", "mascot", "社娘", "astronomy club", "correct the spelling", "NGC 7023")) {
            assertFalse("Unexpected fixed character cue in system instructions", instructions.contains(token, ignoreCase = true))
        }
    }

    @Test fun conversationUsesPersonaAndUnmodifiedQuestionInEveryProtocol() = runTest {
        for (protocol in IrisProtocol.entries) {
            for (text in listOf("你是谁？", "Lris是谁？", "Iris你好", "鸢尾花星云怎么拍？")) {
                var requests = 0
                val reply = IrisService.converse(config.copy(protocol = protocol), listOf(IrisMessage("user", text)),
                    "page=sky", emptyList(), { _, _ -> error("Unexpected tool") }, persona = testPersona) { _, body ->
                    requests++
                    val responses = protocol == IrisProtocol.RESPONSES
                    val messages = body.getJSONArray(if (responses) "input" else "messages")
                    val system = if (responses) body.getString("instructions")
                        else if (protocol == IrisProtocol.ANTHROPIC) body.getString("system")
                        else messages.getJSONObject(0).getString("content")
                    assertTrue(system.contains(testPersona.soul))
                    assertNoEmbeddedIdentity(system.replace(testPersona.soul, ""))
                    assertFalse(system.contains("No character profile is loaded"))
                    assertTrue(system.contains("page=sky"))
                    assertFalse(body.toString().contains(testPersona.redactions.single()))
                    assertEquals(text, messages.getJSONObject(messages.length() - 1).getString("content"))
                    success(protocol)
                }
                assertEquals("OK", reply)
                assertEquals(1, requests)
            }
        }
    }

    @Test fun privateOutputIsStoppedBeforeDisplayOrToolExecution() = runTest {
        for (item in listOf(finalText(testPersona.redactions.single()), call(args = """{"query":"private-fixture-\u006darker"}"""))) {
            var executions = 0
            val failure = runCatching {
                IrisService.converse(config, question, "sky", tools, { _, _ -> executions++; JSONObject() },
                    persona = testPersona) { _, _ -> response(item) }
            }.exceptionOrNull()
            assertTrue(failure is IrisPrivateOutputException)
            assertEquals(0, executions)
        }
    }

    @Test fun longTopicKeepsCompleteExchangesBeforeTheNewQuestion() = runTest {
        val history = (1..12).flatMap { listOf(IrisMessage("user", "Q$it"), IrisMessage("assistant", "A$it")) }
        IrisService.converse(config, history + IrisMessage("user", "Q13"), "sky", emptyList(),
            { _, _ -> error("Unexpected tool") }) { _, body ->
            val sent = body.getJSONArray("input")
            assertEquals("Q6", sent.getJSONObject(0).getString("content"))
            assertEquals("Q13", sent.getJSONObject(sent.length() - 1).getString("content"))
            response(finalText("OK"))
        }
        Unit
    }

    @Test fun responsesReplaysReasoningAndToolOutputWithoutTransmittingCredential() = runTest {
        var sends = 0
        val reply = IrisService.converse(config, question, "capture", tools, { name, _ ->
            assertEquals("find_feature", name)
            JSONObject().put("route", "sky")
        }, persona = testPersona) { _, body ->
            assertFalse(body.toString().contains(config.key))
            assertTrue(body.getString("instructions").contains(testPersona.soul))
            assertFalse(body.getBoolean("store"))
            assertEquals("find_feature", body.getJSONArray("tools").getJSONObject(0).getString("name"))
            if (++sends == 1) {
                response(JSONObject().put("type", "reasoning").put("encrypted_content", "opaque")
                    .put("created_by", "provider"), call())
            } else {
                val input = body.getJSONArray("input")
                assertEquals("opaque", input.getJSONObject(1).getString("encrypted_content"))
                assertFalse(input.getJSONObject(1).has("created_by"))
                assertEquals("call-1", input.getJSONObject(3).getString("call_id"))
                assertEquals("sky", JSONObject(input.getJSONObject(3).getString("output")).getString("route"))
                response(finalText("Open the route card."))
            }
        }
        assertEquals("Open the route card.", reply)
        assertEquals(2, sends)
    }

    @Test fun chatUsesItsOwnFunctionEnvelopeAndPreservesToolCallId() = runTest {
        var sends = 0
        val chatConfig = config.copy(protocol = IrisProtocol.CHAT)
        val reply = IrisService.converse(chatConfig, question, "capture", tools, { _, _ -> JSONObject() }, persona = testPersona) { _, body ->
            val messages = body.getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertTrue(messages.getJSONObject(0).getString("content").contains(testPersona.soul))
            val definition = body.getJSONArray("tools").getJSONObject(0).getJSONObject("function")
            assertEquals("find_feature", definition.getString("name"))
            if (++sends == 1) {
                val function = JSONObject().put("name", "find_feature").put("arguments", "{}")
                val call = JSONObject().put("id", "abc").put("type", "function").put("function", function)
                chat(JSONObject().put("content", JSONObject.NULL).put("tool_calls", JSONArray().put(call)))
            } else {
                assertEquals("abc", messages.getJSONObject(3).getString("tool_call_id"))
                chat(JSONObject().put("content", "Ready."))
            }
        }
        assertEquals("Ready.", reply)
    }

    @Test fun unknownAndInvalidToolsCannotInvokeHostAndDuplicatesCannotReplayWrites() = runTest {
        var sends = 0
        var executions = 0
        val failure = runCatching {
            IrisService.converse(config, question, "", tools, { _, _ -> executions++; JSONObject() }) { _, _ ->
                if (++sends == 1) response(call("unknown", "exec"), call("bad", args = "!"), call())
                else response(call())
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(1, executions)
        assertEquals(2, sends)
    }

    @Test fun cancellationIsNeverConvertedIntoToolOutput() = runTest {
        var sends = 0
        val failure = runCatching {
            IrisService.converse(config, question, "", tools, { _, _ -> throw CancellationException() }) { _, _ ->
                sends++
                response(call())
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, sends)
    }

    @Test fun workspacePixelsTravelOnceInTheProvidersImageEnvelope() = runTest {
        for (protocol in IrisProtocol.entries) {
            val data = "data:image/jpeg;base64,abcd"
            var shares = 0
            var sends = 0
            fun ask(name: String, id: String): JSONObject =
                if (protocol == IrisProtocol.RESPONSES) response(call(id, name))
                else if (protocol == IrisProtocol.ANTHROPIC) nativeReply(nativeCall(id, name))
                else chat(JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("id", id)
                    .put("type", "function").put("function", JSONObject().put("name", name).put("arguments", "{}")))))
            val answer = IrisService.converse(config.copy(protocol = protocol), question, "state=waiting", tools,
                { _, _ -> JSONObject() }, { shares++; data }) { _, body ->
                val messages = body.getJSONArray(if (protocol == IrisProtocol.RESPONSES) "input" else "messages")
                when (++sends) {
                    1 -> {
                        assertFalse(body.toString().contains("base64"))
                        assertTrue(body.getJSONArray("tools").toString().contains("view_workspace"))
                        ask("view_workspace", "s1")
                    }
                    2 -> {
                        val last = messages.getJSONObject(messages.length() - 1)
                        assertEquals("user", last.getString("role"))
                        val part = last.getJSONArray("content").getJSONObject(0)
                        if (protocol == IrisProtocol.RESPONSES) {
                            assertEquals("input_image", part.getString("type"))
                            assertEquals(data, part.getString("image_url"))
                        } else if (protocol == IrisProtocol.ANTHROPIC) {
                            assertEquals("tool_result", part.getString("type"))
                            val image = last.getJSONArray("content").getJSONObject(1)
                            assertEquals("image", image.getString("type"))
                            val source = image.getJSONObject("source")
                            assertEquals("image/jpeg", source.getString("media_type"))
                            assertEquals("abcd", source.getString("data"))
                        } else {
                            assertEquals("image_url", part.getString("type"))
                            assertEquals(data, part.getJSONObject("image_url").getString("url"))
                        }
                        assertFalse(body.getJSONArray("tools").toString().contains("view_workspace"))
                        ask("view_workspace", "s2")
                    }
                    else -> {
                        assertFalse(body.toString().contains("base64"))
                        assertTrue(body.toString().contains("already_requested"))
                        success(protocol)
                    }
                }
            }
            assertEquals("OK", answer)
            assertEquals(1, shares)
        }
    }

    @Test fun skippedOrUnsupportedWorkspaceImageContinuesWithStateWithoutReplayingWrites() = runTest {
        for (rejectImage in listOf(false, true)) {
            var sends = 0
            var writes = 0
            var shares = 0
            val reply = IrisService.converse(config, question, "step=align", tools, { _, _ -> writes++; JSONObject() }, {
                shares++
                if (rejectImage) "data:image/jpeg;base64,abcd" else null
            }) { _, body ->
                val messages = body.getJSONArray("input")
                when {
                    ++sends == 1 -> response(call("local"), call("screen", "view_workspace"))
                    rejectImage && sends == 2 -> throw IrisApiException(415)
                    else -> {
                        assertFalse(body.toString().contains("base64"))
                        assertTrue(body.getString("instructions").contains("step=align"))
                        assertTrue(messages.toString().contains(if (rejectImage) "could not accept" else "not_shared"))
                        response(finalText("Next step"))
                    }
                }
            }
            assertEquals("Next step", reply)
            assertEquals(1, shares)
            assertEquals(1, writes)
        }
    }

    @Test fun activationDistinguishesTextOnlyFromCallableModelAndNeverRetriesBadCredentials() = runTest {
        assertTrue(IrisService.probe(config) { _, _ -> response(call(name = "connection_check")) })
        var sends = 0
        assertFalse(IrisService.probe(config) { _, body ->
            sends++
            if (body.has("tools")) throw IrisApiException(400)
            response(finalText("OK"))
        })
        assertEquals(2, sends)
        sends = 0
        val failure = runCatching {
            IrisService.probe(config) { _, _ -> sends++; throw IrisApiException(401) }
        }.exceptionOrNull()
        assertTrue(failure is IrisApiException)
        assertEquals(1, sends)
    }

    @Test fun endpointAndKeyStayOutOfUntrustedLocations() {
        val cases = listOf("http://self.example/api", "https://name@host.example/api", "https://host.example/?k=x",
            "https://host.example/#fragment", "file:///unused", "https://host.example:65536")
        for (value in cases) assertThrows(IllegalArgumentException::class.java) { config.copy(endpoint = value).requestUrl() }
        assertEquals("https://api.openai.com/v1/responses", config.requestUrl().toString())
        assertEquals("https://private.example/api/chat/completions",
            config.copy(endpoint = "https://private.example/api/", protocol = IrisProtocol.CHAT).requestUrl().toString())
        assertFalse(config.toString().contains(config.key))
    }

    @Test fun catalogAndInferenceShareBaseForPastedProviderUrls() {
        val base = "https://gateway.example:8443/proxy/api/v1"
        for (suffix in listOf("", "/", "/responses", "/chat/completions", "/models/")) {
            assertEquals("$base/models", irisApiUrl(base + suffix, config.key, "/models").toString())
            assertEquals("$base/responses", config.copy(endpoint = base + suffix).requestUrl().toString())
            assertEquals("$base/chat/completions",
                config.copy(endpoint = base + suffix, protocol = IrisProtocol.CHAT).requestUrl().toString())
        }
        assertEquals("https://models/models", irisApiUrl("https://models", config.key, "/models").toString())
        for (url in listOf("http://gateway.example/v1", "https://gateway.example?query", "https://name@gateway.example")) {
            assertThrows(IllegalArgumentException::class.java) { irisApiUrl(url, config.key, "/models") }
        }
        for (badKey in listOf("", "  ", "key\r\nX-Injected: true")) {
            assertThrows(IllegalArgumentException::class.java) { irisApiUrl(base, badKey, "/models") }
        }
    }

    @Test fun catalogPreservesProviderIdsAndOrderAndToleratesMissingMetadata() {
        val entries = JSONArray()
            .put(JSONObject().put("id", "deepseek-flash").put("name", "DeepSeek-V4.1-Flash"))
            .put(JSONObject().put("id", "org/Chat-1:free"))
            .put(JSONObject().put("id", "deepseek-flash"))
            .put(JSONObject().put("id", "alias").put("name", "alias"))
            .put(JSONObject().put("id", "gateway-model").put("name", "broken\nlabel"))
            .put(JSONObject().put("id", 12)).put(JSONObject().put("id", "\t"))
            .put(JSONObject().put("id", " invalid ")).put(JSONObject().put("id", "x".repeat(257)))
            .put(JSONObject.NULL)
        assertEquals(listOf(
            IrisCatalogModel("deepseek-flash", "DeepSeek-V4.1-Flash"), IrisCatalogModel("org/Chat-1:free"),
            IrisCatalogModel("alias"), IrisCatalogModel("gateway-model")
        ), IrisService.parseCatalog(JSONObject().put("data", entries)))
    }

    @Test fun validEmptyCatalogIsDistinctFromMalformedOrExcessiveReplies() {
        assertTrue(IrisService.parseCatalog(JSONObject().put("data", JSONArray())).isEmpty())
        assertThrows(IOException::class.java) { IrisService.parseCatalog(JSONObject().put("error", "denied")) }
        assertThrows(IOException::class.java) { IrisService.parseCatalog(JSONObject().put("data", "invalid")) }
        val large = JSONArray().apply { repeat(4097) { put(JSONObject().put("id", "model-$it")) } }
        assertThrows(IOException::class.java) { IrisService.parseCatalog(JSONObject().put("data", large)) }
    }

    @Test fun nativeMessagesProbeAndParallelToolsUseOneResultTurn() = runTest {
        val native = config.copy(protocol = IrisProtocol.ANTHROPIC, endpoint = "https://api.anthropic.com")
        assertEquals("https://api.anthropic.com/v1/messages", native.requestUrl().toString())
        assertEquals("https://gw.example/api/v1/models", irisApiUrl("https://gw.example/api/v1/messages/", native.key, "/models").toString())
        assertTrue(IrisService.probe(native) { _, _ -> nativeReply(nativeCall("c", "connection_check")) })
        var calls = 0
        var rounds = 0
        val answer = IrisService.converse(native, question, "mode=readonly", tools, { name, args ->
            assertEquals("find_feature", name)
            assertEquals(0, args.length())
            calls++
            JSONObject().put("page", "sky")
        }, persona = testPersona) { _, body ->
            assertFalse(body.toString().contains(native.key))
            assertTrue(testPersona.soul in body.getString("system"))
            assertTrue(body.getInt("max_tokens") > 0)
            assertTrue(body.getJSONArray("tools").getJSONObject(0).has("input_schema"))
            val turns = body.getJSONArray("messages")
            if (++rounds == 1) {
                assertEquals(1, turns.length())
                nativeReply(nativeCall("a"), nativeCall("b", "unknown"))
            } else {
                assertEquals(3, turns.length())
                assertEquals("assistant", turns.getJSONObject(1).getString("role"))
                assertEquals(3, turns.getJSONObject(1).getJSONArray("content").length())
                assertEquals("user", turns.getJSONObject(2).getString("role"))
                val results = turns.getJSONObject(2).getJSONArray("content")
                assertEquals(2, results.length())
                assertEquals("a", results.getJSONObject(0).getString("tool_use_id"))
                assertTrue("sky" in results.getJSONObject(0).getString("content"))
                assertEquals("b", results.getJSONObject(1).getString("tool_use_id"))
                assertTrue(results.getJSONObject(1).getBoolean("is_error"))
                nativeReply()
            }
        }
        assertEquals("OK", answer)
        assertEquals(2, rounds)
        assertEquals(1, calls)
    }

    @Test fun nativePartialTurnNeverRunsTools() = runTest {
        val native = config.copy(protocol = IrisProtocol.ANTHROPIC)
        val failure = runCatching {
            IrisService.converse(native, question, "", tools, { _, _ -> fail("Incomplete call ran"); JSONObject() }) { _, _ ->
                nativeReply(nativeCall("a")).put("stop_reason", "max_tokens")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun nativeCatalogUsesKeyHeaderAndProviderDisplayName() = runTest {
        val api = catalogPeer(native = true) {
            """{"data":[{"id":"available-id","display_name":"Provider model"}]}""".byteInputStream()
        }
        val result = IrisService.exchange(api, config.key, null, 512, IrisProtocol.ANTHROPIC)
        assertEquals(listOf(IrisCatalogModel("available-id", "Provider model")), IrisService.parseCatalog(result))
    }

    private fun catalogPeer(
        status: Int = 200, disconnected: () -> Unit = {}, native: Boolean = false, body: () -> InputStream
    ) = URL(null, "https://gateway.example/v1/models", object : URLStreamHandler() {
        override fun openConnection(u: URL) = object : HttpsURLConnection(u) {
            override fun connect() {}
            override fun usingProxy() = false
            override fun getCipherSuite() = "TEST"
            override fun getLocalCertificates(): Array<Certificate>? = null
            override fun getServerCertificates() = emptyArray<Certificate>()
            override fun getResponseCode(): Int {
                check(requestMethod == "GET" && !doOutput && !instanceFollowRedirects)
                if (native) {
                    check(getRequestProperty("Authorization") == null)
                    check(getRequestProperty("x-api-key") == config.key)
                    check(getRequestProperty("anthropic-version") == "2023-06-01")
                } else check(getRequestProperty("Authorization") == "Bearer ${config.key}")
                return status
            }
            override fun getInputStream() = body()
            override fun disconnect() = disconnected()
        }
    })

    @Test fun catalogHttpFailureKeepsStatusAndDiscardsProviderBody() = runTest {
        for (status in listOf(302, 401, 403, 404, 429, 500)) {
            var readBody = false
            val peer = catalogPeer(status) { readBody = true; "untrusted".byteInputStream() }
            val failure = runCatching { IrisService.exchange(peer, config.key, null, 1024) }.exceptionOrNull()
            assertEquals(status, (failure as IrisApiException).status)
            assertFalse(readBody)
        }
    }

    @Test fun catalogTransportEnforcesByteLimitOnTheStream() = runTest {
        val bytes = """{"data":[]}"""
        val peer = catalogPeer { bytes.byteInputStream() }
        assertTrue(IrisService.exchange(peer, config.key, null, bytes.length).has("data"))
        val failure = runCatching { IrisService.exchange(peer, config.key, null, bytes.length - 1) }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun cancellingCatalogReadDisconnectsTheWaitingConnection() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val disconnected = CountDownLatch(1)
        val peer = catalogPeer(disconnected = { disconnected.countDown() }) {
            object : InputStream() {
                override fun read(): Int {
                    reading.complete(Unit)
                    check(disconnected.await(5, TimeUnit.SECONDS))
                    return -1
                }
            }
        }
        val pending = launch { IrisService.exchange(peer, config.key, null, 1024) }
        withTimeout(3000) {
            reading.await()
            pending.cancelAndJoin()
        }
        assertEquals(0L, disconnected.count)
    }
}
