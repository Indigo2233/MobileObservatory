package com.indigo.mobileobservatory.assistant

import android.content.Context
import com.indigo.mobileobservatory.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Requests a short server-side character opening. The request contains only a
 * fixed scene code and locale. User text and credentials never leave the client
 * through this channel.
 */
internal object IrisPersonaService {
    private const val MAX_REQUEST_BYTES = 512
    private const val MAX_RESPONSE_BYTES = 16 * 1024
    private const val MAX_PREFIX_CODE_POINTS = 96
    private val scenes = setOf(
        "greeting", "identity", "interests", "feature", "target", "draft", "state", "general"
    )
    private val forbidden = listOf(
        "system prompt", "developer prompt", "soul.md", "系统提示", "开发者提示",
        "人格原稿", "已保存", "已完成", "已打开", "已开始",
        "已经保存", "已经完成", "已经打开", "已经开始"
    )

    internal fun sceneFor(question: String, actions: List<IrisAction>, hasDraft: Boolean): String {
        if (hasDraft) return "draft"
        if (actions.any { it is IrisAction.PushTarget }) return "target"
        if (actions.any { it is IrisAction.OpenFeature || it is IrisAction.OpenWorkspace }) return "feature"
        val text = question.trim().trimEnd('!', '！', '.', '。', '?', '？', ',', '，')
        val normalized = text.lowercase(Locale.ROOT)
        val addressed = normalized.removePrefix("iris").removePrefix("lris").trimStart(' ', ',', '，')
        return when {
            addressed in setOf("你好", "您好", "嗨", "hello", "hi", "hey", "hello there", "hi there") ->
                "greeting"
            normalized in setOf("iris是谁", "lris是谁", "who is iris", "who is lris") -> "identity"
            listOf(
                "你是谁", "你叫什么", "你的名字", "什么模型", "机器人", "年龄", "生日",
                "who are you", "your name", "what model", "how old"
            ).any { normalized.contains(it) } -> "identity"
            listOf(
                "喜欢什么", "兴趣爱好", "爱好", "兴趣", "音乐", "电影", "游戏",
                "what do you like", "hobbies", "interests"
            ).any { normalized.contains(it) } -> "interests"
            listOf("状态", "当前", "现在", "设备", "序列", "state", "current", "status")
                .any { normalized.contains(it) } -> "state"
            else -> "general"
        }
    }

    internal fun localeFor(locale: Locale = Locale.getDefault()): String =
        if (locale.language.equals("zh", ignoreCase = true)) "zh-CN" else "en"

    internal suspend fun loadLocal(context: Context): IrisLocalPersona? =
        loadLocal(BuildConfig.IRIS_PERSONA_LOCAL_ENABLED) {
            withContext(Dispatchers.IO) { IrisPersonaVault.get(context).load() }
        }

    internal suspend fun loadLocal(enabled: Boolean, read: suspend () -> IrisLocalPersona?): IrisLocalPersona? {
        if (!enabled) return null
        return try {
            read() ?: throw IOException("Missing persona")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw IrisPersonaUnavailableException()
        }
    }

    internal suspend fun remoteOpening(scene: String): String? {
        val endpoint = BuildConfig.IRIS_PERSONA_URL.trim()
        if (endpoint.isEmpty()) return null
        return try {
            decorate(endpoint, scene, localeFor())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun decorate(endpoint: String, scene: String, locale: String): String? =
        decorate(endpoint, scene, locale, ::post)

    internal suspend fun decorate(
        endpoint: String,
        scene: String,
        locale: String,
        send: suspend (URL, JSONObject) -> JSONObject
    ): String? {
        require(scene in scenes) { "Invalid persona scene" }
        require(locale == "zh-CN" || locale == "en") { "Invalid persona locale" }
        val body = JSONObject().put("version", 1).put("scene", scene).put("locale", locale)
        return cleanPrefix(send(irisPersonaUrl(endpoint), body).opt("prefix"))
    }

    internal fun irisPersonaUrl(raw: String): URL {
        require(raw.length <= 2048) { "Invalid persona URL" }
        val uri = runCatching { URI(raw.trim()) }.getOrNull()
        require(uri != null && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrEmpty() && uri.userInfo == null && uri.rawQuery == null &&
            uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535)) {
            "Invalid persona URL"
        }
        return URL(uri.toASCIIString())
    }

    internal fun cleanPrefix(value: Any?): String? {
        val raw = value as? String ?: return null
        val stripped = raw.trim()
        if ('\n' in stripped || '\r' in stripped) return null
        val prefix = stripped.split(Regex("\\s+")).joinToString(" ")
        if (prefix.isEmpty() || prefix.codePointCount(0, prefix.length) > MAX_PREFIX_CODE_POINTS) return null
        if (prefix.any(Char::isISOControl)) return null
        if (prefix.any(Char::isDigit) || '%' in prefix) return null
        if (listOf("```", "http://", "https://", "#").any { prefix.contains(it) }) return null
        if (prefix.startsWith("-") || prefix.startsWith("*") || prefix.startsWith("|")) return null
        val folded = prefix.lowercase(Locale.ROOT)
        if (forbidden.any { folded.contains(it.lowercase(Locale.ROOT)) }) return null
        return prefix
    }

    private suspend fun post(url: URL, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_REQUEST_BYTES) throw IOException("Persona request too large")
        val connection = url.openConnection() as HttpsURLConnection
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { connection.disconnect() })
            }
            try {
                if (!continuation.isActive) return@suspendCancellableCoroutine
                connection.apply {
                    requestMethod = "POST"
                    instanceFollowRedirects = false
                    connectTimeout = 1_500
                    readTimeout = 2_500
                    useCaches = false
                    doOutput = true
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(bytes.size)
                }
                connection.outputStream.use { it.write(bytes) }
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("Persona service unavailable")
                val data = ByteArrayOutputStream()
                connection.inputStream.use { stream ->
                    val buffer = ByteArray(4096)
                    while (continuation.isActive) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (data.size() + count > MAX_RESPONSE_BYTES) throw IOException("Persona response too large")
                        data.write(buffer, 0, count)
                    }
                }
                if (continuation.isActive) continuation.resume(JSONObject(data.toString("UTF-8")))
            } catch (failure: Exception) {
                if (continuation.isActive) {
                    continuation.resumeWithException(IOException("Unable to read persona response", failure))
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}
