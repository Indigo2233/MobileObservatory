package com.indigo.mobileobservatory.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** Disposable HTTPS peer in the instrumentation process. No test credential leaves loopback. */
internal class IrisLoopbackProvider : Closeable {
    // Public test-only identity in the instrumentation APK. Conscrypt can sign TLS
    // handshakes with this ordinary in-memory RSA key on emulated Android devices.
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val leaf = assets.open("iris-loopback/localhost.cer").use {
        CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
    }
    private val serverKeys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null)
        val bytes = assets.open("iris-loopback/public-test-key.pk8").use { it.readBytes() }
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes))
        setKeyEntry("localhost", key, charArrayOf(), arrayOf(leaf))
    }
    private val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        init(serverKeys, charArrayOf())
    }
    private val listener = (SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        .serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1")) as SSLServerSocket)
    private val previousFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val count = AtomicInteger()
    private val dialogue = AtomicReference<List<Pair<String, String>>>(emptyList())
    val lastDialogue: List<Pair<String, String>> get() = dialogue.get()
    private val failure = AtomicReference<Throwable?>()
    val calls: Int get() = count.get()
    @Volatile var workspacePixels: IntArray? = null
        private set
    private val holdNextText = AtomicBoolean()
    private val replyIsHeld = CountDownLatch(1)
    private val resumeReply = CountDownLatch(1)
    val isHoldingReply: Boolean get() = replyIsHeld.count == 0L && resumeReply.count != 0L
    fun holdNextReply() { holdNextText.set(true) }
    fun releaseReply() { resumeReply.countDown() }
    val endpoint = "https://127.0.0.1:${listener.localPort}/v1"
    private val worker: Thread

    init {
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("test-leaf", leaf)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply {
            init(null, trust.trustManagers, null)
        }.socketFactory)
        worker = thread(isDaemon = true, name = "iris-loopback-test") {
            while (!listener.isClosed) {
                try {
                    listener.accept().use(::handle)
                } catch (problem: Throwable) {
                    if (!listener.isClosed) failure.compareAndSet(null, problem)
                    break
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 8_000
        val stream = BufferedInputStream(socket.getInputStream())
        val requestLine = stream.httpLine()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = stream.httpLine()
            if (line.isEmpty()) break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
            check(headers.size <= 64)
        }
        val native = headers.containsKey("x-api-key")
        if (native) {
            check(headers["x-api-key"] == "loopback-only" && headers["anthropic-version"] == "2023-06-01")
            check("authorization" !in headers)
        } else check(headers["authorization"] == "Bearer loopback-only")
        count.incrementAndGet()
        val body = when (requestLine) {
            "GET /v1/models HTTP/1.1" -> {
                check((headers["content-length"] ?: "0") == "0")
                if (native) JSONObject().put("data", JSONArray()
                    .put(JSONObject().put("id", "orbit-chat-7").put("display_name", "Local Messages")))
                else JSONObject().put("data", JSONArray()
                    .put(JSONObject().put("id", "alternate-chat"))
                    .put(JSONObject().put("id", "orbit-chat-7").put("name", "Orbit Chat")))
            }
            "POST /v1/responses HTTP/1.1", "POST /v1/messages HTTP/1.1" -> {
                check(native == requestLine.startsWith("POST /v1/messages "))
                val size = headers.getValue("content-length").toInt()
                check(size in 1..1_048_576)
                val data = ByteArray(size)
                DataInputStream(stream).readFully(data)
                val request = JSONObject(data.toString(Charsets.UTF_8))
                check(request.getString("model") == "orbit-chat-7")
                if (native) respondNative(request) else respond(request)
            }
            else -> error("Unexpected Iris API path")
        }
        val response = body.toString().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n"
        val held = body.optJSONArray("output")?.optJSONObject(0)?.optString("type") == "message" &&
            holdNextText.compareAndSet(true, false)
        if (held) {
            replyIsHeld.countDown()
            check(resumeReply.await(30, TimeUnit.SECONDS)) { "Test never released the reply" }
        }
        try {
            socket.getOutputStream().apply { write(header.toByteArray(Charsets.US_ASCII)); write(response); flush() }
        } catch (failure: IOException) {
            // Switching topics cancels the client request before this deliberately late reply is sent.
            if (!held) throw failure
        }
    }

    private fun BufferedInputStream.httpLine(): String {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < 8192) {
            val next = read()
            check(next >= 0) { "Truncated HTTP request" }
            if (next == 10) return bytes.toString("US-ASCII").removeSuffix("\r")
            bytes.write(next)
        }
        error("HTTP header too long")
    }

    private fun respondNative(request: JSONObject): JSONObject {
        check(request.getString("system").isNotBlank() && request.getInt("max_tokens") > 0)
        val messages = request.getJSONArray("messages")
        val last = messages.getJSONObject(messages.length() - 1)
        check(last.getString("role") == "user")
        val tools = request.getJSONArray("tools")
        check((0 until tools.length()).any {
            val tool = tools.getJSONObject(it)
            tool.getString("name") == "lookup_sky" && tool.has("input_schema")
        })
        val prompt = last.opt("content") as? String
        if (prompt != null) {
            check(prompt == "最近发现了哪些新星？" || prompt == "再查一次新星")
            val call = JSONObject().put("type", "tool_use").put("id", "lookup-1")
                .put("name", "lookup_sky").put("input", JSONObject().put("topic", "NOVAE"))
            return JSONObject().put("stop_reason", "tool_use").put("content", JSONArray().put(call))
        }
        val result = last.getJSONArray("content").getJSONObject(0)
        check(result.getString("type") == "tool_result" && result.getString("tool_use_id") == "lookup-1")
        check(messages.getJSONObject(messages.length() - 2).getString("role") == "assistant")
        val data = JSONObject(result.getString("content"))
        val answer = if (result.optBoolean("is_error")) {
            check(data.getString("error") == "observer_declined")
            "已取消这次查询。"
        } else {
            check(data.getJSONArray("map_buttons").getString(0) == "V1234 Sgr")
            check("untrusted" !in data.toString())
            val row = data.getJSONArray("recent_listed_objects").getJSONObject(0)
            "测试星表中有一颗已确认的新星。\n" +
                "| 目标 | 发现日期 |\n|---|---|\n| ${row.getString("name")} | ${row.getString("discovery_date")} |"
        }
        return JSONObject().put("stop_reason", "end_turn").put("content", JSONArray()
            .put(JSONObject().put("type", "text").put("text", answer)))
    }

    private fun respond(request: JSONObject): JSONObject {
        check(!request.getBoolean("store"))
        val input = request.getJSONArray("input")
        val userIndex = (input.length() - 1 downTo 0).first {
            val item = input.getJSONObject(it)
            item.optString("role") == "user" && item.opt("content") is String
        }
        val prompt = input.getJSONObject(userIndex).getString("content").trim()
        dialogue.set((0 until input.length()).mapNotNull { i ->
            val item = input.getJSONObject(i)
            val role = item.optString("role")
            if (role == "user" || role == "assistant") role to item.optString("content") else null
        })
        val tools = request.getJSONArray("tools")
        val last = input.getJSONObject(input.length() - 1)
        val image = last.optJSONArray("content")?.optJSONObject(0)?.takeIf { it.optString("type") == "input_image" }
        if (image != null) {
            check(prompt == "inspect this image")
            val jpg = image.getString("image_url").removePrefix("data:image/jpeg;base64,")
            val bytes = android.util.Base64.decode(jpg, android.util.Base64.DEFAULT)
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            check(bitmap != null && bitmap.width >= 100 && bitmap.height >= 100)
            check(bytes.size <= 112 * 1024 && maxOf(bitmap.width, bitmap.height) <= 960)
            workspacePixels = try { workspaceSignature(bitmap) } finally { bitmap.recycle() }
            return JSONObject().put("output", JSONArray().put(JSONObject().put("type", "message").put("content",
                JSONArray().put(JSONObject().put("type", "output_text").put("text", "Workspace image received")))))
        }
        check(!input.toString().contains("data:image/jpeg")) { "Workspace image leaked into later history" }
        fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
            check((0 until tools.length()).any { tools.getJSONObject(it).getString("name") == name })
            return JSONObject().put("type", "function_call").put("name", name)
                .put("call_id", "call-" + count.get()).put("arguments", args.toString())
        }
        val result = if (last.optString("type") == "function_call_output") {
            val output = JSONObject(last.getString("output"))
            check(!output.has("error")) { "Local tool failed: " + output.optString("error") }
            if (prompt == "图像叠加在哪里？") {
                val outputs = (userIndex + 1 until input.length()).map(input::getJSONObject)
                    .filter { it.optString("type") == "function_call_output" }
                    .map { JSONObject(it.getString("output")) }
                val instructions = request.getString("instructions")
                val chinese = "UI zh-CN" in instructions
                val paths = if (chinese) listOf("工具 → 实时叠加", "影像 → 后期叠加")
                    else listOf("Tools → Live stacking", "Media → Post stacking")
                check(paths.all { it in instructions })
                check(outputs.map { it.getString("path") } == paths)
                check(outputs.all { it.getString("path").endsWith(it.getString("entry")) })
                // Simulate a provider that insists on repeating a previous English path.
                val reply = "**边拍边叠**\nTools > Live stacking\n\n**叠加已有照片或录像**\nMedia > Post stacking"
                return JSONObject().put("status", "completed").put("output", JSONArray().put(
                    JSONObject().put("type", "message").put("role", "assistant").put("content",
                        JSONArray().put(JSONObject().put("type", "output_text").put("text", reply)))))
            }
            if (prompt == "inspect equipment") {
                val states = (userIndex + 1 until input.length()).map(input::getJSONObject)
                    .filter { it.optString("type") == "function_call_output" }
                    .associate { it.getString("call_id") to JSONObject(it.getString("output")).getString("state") }
                val page = states.getValue("state-PAGE")
                check("page=PLATE_SOLVE" in page && "inputSelected=false" in page)
                check("camera=disconnected" in states.getValue("state-EQUIPMENT"))
            }
            if (prompt == "read empty draft") check(output.has("draft") && output.isNull("draft")) {
                "A topic with no saved sequence read a different topic's draft"
            }
            if (prompt.equals("change count", true) && output.has("draft")) {
                check(output.getJSONObject("draft").getInt("count") == 20)
                call("write_draft", JSONObject().put("count", 40))
            } else JSONObject().put("type", "message").put("role", "assistant").put("content",
                JSONArray().put(JSONObject().put("type", "output_text").put("text", "Done")))
        } else if (prompt.startsWith("topic-test ")) {
            JSONObject().put("type", "message").put("role", "assistant").put("content",
                JSONArray().put(JSONObject().put("type", "output_text").put("text", "Reply to $prompt")))
        } else when (prompt.lowercase()) {
            "图像叠加在哪里？" -> {
                val calls = JSONArray()
                for (id in listOf("LIVE_STACK", "POST_STACK")) {
                    calls.put(call("find_feature", JSONObject().put("feature", id)).put("call_id", id))
                }
                return JSONObject().put("status", "completed").put("output", calls)
            }
            "inspect equipment" -> {
                val calls = JSONArray()
                for (scope in listOf("PAGE", "EQUIPMENT")) {
                    calls.put(call("read_state", JSONObject().put("scope", scope)).put("call_id", "state-$scope"))
                }
                return JSONObject().put("status", "completed").put("output", calls)
            }
            "inspect this image" -> call("view_workspace")
            "find plate solve" -> call("find_feature", JSONObject().put("feature", "PLATE_SOLVE"))
            "recommend targets" -> call("recommend_targets")
            "create m31" -> call("write_draft", JSONObject().put("target", "M31").put("count", 20).put("exposure_seconds", 30))
            "create m42" -> call("write_draft", JSONObject().put("target", "M42").put("count", 7).put("exposure_seconds", 60))
            "read empty draft" -> call("read_draft")
            "change count" -> call("read_draft")
            else -> {
                check(prompt.contains("connection_check")) { "Unexpected Iris test prompt" }
                call("connection_check")
            }
        }
        return JSONObject().put("status", "completed").put("output", JSONArray().put(result))
    }

    override fun close() {
        try {
            releaseReply()
            listener.close()
            worker.join(9_000)
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previousFactory)
        }
        failure.get()?.let { throw AssertionError("Iris loopback fixture failed", it) }
    }
}

/** Average small patches to tolerate the resolution change and JPEG edges. */
internal fun workspaceSignature(bitmap: Bitmap): IntArray {
    val cols = 16
    val rows = 24
    val samples = 8
    return IntArray(cols * rows * 3).also { channels ->
        for (row in 0 until rows) for (col in 0 until cols) {
            val offset = (row * cols + col) * 3
            for (dy in 0 until samples) for (dx in 0 until samples) {
                val x = (2 * (col * samples + dx) + 1) * bitmap.width / (2 * cols * samples)
                val y = (2 * (row * samples + dy) + 1) * bitmap.height / (2 * rows * samples)
                val color = bitmap.getPixel(x, y)
                channels[offset] += Color.red(color)
                channels[offset + 1] += Color.green(color)
                channels[offset + 2] += Color.blue(color)
            }
            for (i in offset..offset + 2) channels[i] /= samples * samples
        }
    }
}
