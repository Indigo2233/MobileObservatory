package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.net.URI
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class IrisProtocol { RESPONSES, CHAT, ANTHROPIC }

data class IrisConfig(
    val endpoint: String = "https://api.openai.com/v1",
    val model: String,
    val key: String,
    val protocol: IrisProtocol = IrisProtocol.RESPONSES,
    val toolsEnabled: Boolean = true
) {
    override fun toString(): String = "IrisConfig(protocol=$protocol, toolsEnabled=$toolsEnabled)"

    internal fun requestUrl(): URL {
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() }) {
            "Invalid model name"
        }
        val route = when (protocol) {
            IrisProtocol.RESPONSES -> "/responses"
            IrisProtocol.CHAT -> "/chat/completions"
            IrisProtocol.ANTHROPIC -> "/messages"
        }
        return irisApiUrl(endpoint, key, route)
    }
}

/** Accept both a provider's API base and a full endpoint pasted from its instructions. */
internal fun irisApiUrl(endpoint: String, key: String, route: String): URL {
    require(key.isNotBlank() && key.length <= 8192 && key.all { it.code in 33..126 }) {
        "Invalid API key"
    }
    require(endpoint.length <= 2048) { "Invalid API base URL" }
    val uri = runCatching { URI(endpoint.trim()) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", ignoreCase = true) &&
        !uri.host.isNullOrEmpty() && uri.userInfo == null && uri.rawQuery == null &&
        uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535)) {
        "Enter an HTTPS API base URL"
    }
    val path = uri.rawPath.orEmpty().trimEnd('/')
    val suffix = listOf("/responses", "/chat/completions", "/messages", "/models").firstOrNull { path.endsWith(it) }.orEmpty()
    val base = uri.toASCIIString().trimEnd('/').removeSuffix(suffix)
    val apiRoot = if (path.removeSuffix(suffix).isEmpty() && uri.host.equals("api.anthropic.com", true)) "$base/v1" else base
    return URL(apiRoot + route)
}

/** No preferences, backups or logging contain the API configuration. */
class IrisConfigStore internal constructor(context: Context) {
    private val settings = AtomicFile(File(context.noBackupFilesDir, "iris-api.v1"))
    private val marker = AtomicFile(File(context.noBackupFilesDir, "iris-enabled.v1"))
    private var sessionOnly: IrisConfig? = null
    private val state = MutableStateFlow(marker.baseFile.exists() && readEncrypted() != null)
    val enabled: StateFlow<Boolean> = state.asStateFlow()

    @Synchronized
    fun load(): IrisConfig? = sessionOnly ?: readEncrypted()

    /** The user turned Iris back on with an already verified, remembered connection. */
    @Synchronized
    fun reenableSaved(): Boolean {
        if (readEncrypted() == null) return false
        marker.atomicWrite(byteArrayOf(1))
        state.value = true
        return true
    }

    @Synchronized
    fun enable(config: IrisConfig, rememberKey: Boolean = true) {
        config.requestUrl()
        if (rememberKey) {
            val json = JSONObject().put("endpoint", config.endpoint).put("model", config.model)
                .put("protocol", config.protocol.name).put("key", config.key)
                .put("toolsEnabled", config.toolsEnabled)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(create = true))
            val iv = cipher.iv
            require(iv.size == IV_BYTES)
            settings.atomicWrite(iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8)))
            marker.atomicWrite(byteArrayOf(1))
            sessionOnly = null
        } else {
            marker.delete()
            settings.delete()
            sessionOnly = config
        }
        state.value = true
    }

    @Synchronized
    fun disable() {
        marker.delete()
        sessionOnly = null
        state.value = false
    }

    /** Hands an in-memory connection to its editor without persisting the credential. */
    @Synchronized
    fun disableForEditing(): IrisConfig? {
        val previous = sessionOnly
        disable()
        return previous
    }

    private fun readEncrypted(): IrisConfig? = try {
        val data = settings.readFully()
        require(data.size in IV_BYTES + 16..65_536)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(create = false),
            GCMParameterSpec(128, data, 0, IV_BYTES))
        val json = JSONObject(String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES), Charsets.UTF_8))
        IrisConfig(json.getString("endpoint"), json.getString("model"), json.getString("key"),
            IrisProtocol.valueOf(json.getString("protocol")), json.optBoolean("toolsEnabled", true))
            .also { it.requestUrl() }
    } catch (_: Exception) {
        null
    }

    private fun encryptionKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun AtomicFile.atomicWrite(bytes: ByteArray) {
        val stream = startWrite()
        try {
            stream.write(bytes)
            finishWrite(stream)
        } catch (exception: Exception) {
            failWrite(stream)
            throw exception
        }
    }

    companion object {
        private const val ALIAS = "observatory.iris.api.v1"
        private const val IV_BYTES = 12
        @Volatile private var instance: IrisConfigStore? = null

        fun get(context: Context): IrisConfigStore = instance ?: synchronized(this) {
            instance ?: IrisConfigStore(context.applicationContext).also { instance = it }
        }
    }
}
