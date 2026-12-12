package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.indigo.mobileobservatory.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

internal data class IrisLocalPersona(
    val soul: String,
    val redactions: List<String>
) {
    fun containsPrivateText(text: String): Boolean {
        val candidate = normalizeLeakText(text)
        if (candidate.isEmpty()) return false
        if (redactions.any {
                val redaction = normalizeLeakText(it)
                redaction.isNotEmpty() && candidate.contains(redaction)
            }) return true
        val source = normalizeLeakText(soul)
        if (source.length < LONG_EXCERPT_CHARS || candidate.length < LONG_EXCERPT_CHARS) return false
        for (index in 0..candidate.length - LONG_EXCERPT_CHARS) {
            if (source.contains(candidate.substring(index, index + LONG_EXCERPT_CHARS))) return true
        }
        return false
    }

    private fun normalizeLeakText(value: String): String = buildString(value.length) {
        for (character in value) {
            if (character.isLetterOrDigit()) append(character.lowercaseChar())
        }
    }

    private companion object {
        const val LONG_EXCERPT_CHARS = 64
    }
}

internal class IrisPrivateOutputException : IOException("Private character content in model output")
internal class IrisPersonaUnavailableException : IOException("Character profile could not be loaded")

/**
 * Local persona format. The APK carries one AES-GCM pack. After the first
 * successful open, the unpacked JSON is re-encrypted with a device-specific
 * Android Keystore key in the no-backup directory.
 */
internal object IrisPersonaCrypto {
    private const val VERSION = 1
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val MAX_BYTES = 512 * 1024
    internal const val MAX_CONTAINER_BYTES = MAX_BYTES + 4 * 1024
    internal val PACK_MAGIC = "IRISPACK".toByteArray(StandardCharsets.US_ASCII)
    internal val CACHE_MAGIC = "IRISCACHE".toByteArray(StandardCharsets.US_ASCII)

    internal fun seal(
        payload: ByteArray,
        key: ByteArray,
        magic: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        require(key.size == 32)
        return sealWithKey(payload, SecretKeySpec(key, "AES"), magic, aad)
    }

    internal fun sealWithKey(
        payload: ByteArray,
        key: SecretKey,
        magic: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        require(payload.isNotEmpty() && payload.size <= MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        if (aad != null) cipher.updateAAD(aad)
        val nonce = cipher.iv
        require(nonce.size == NONCE_BYTES)
        val ciphertext = cipher.doFinal(payload)
        return ByteBuffer.allocate(magic.size + 1 + NONCE_BYTES + 4 + ciphertext.size)
            .put(magic)
            .put(VERSION.toByte())
            .put(nonce)
            .putInt(if (magic.contentEquals(PACK_MAGIC)) payload.size else ciphertext.size)
            .put(ciphertext)
            .array()
    }

    internal fun open(
        container: ByteArray,
        key: ByteArray,
        magic: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        require(key.size == 32)
        return openWithKey(container, SecretKeySpec(key, "AES"), magic, aad)
    }

    internal fun openWithKey(
        container: ByteArray,
        key: SecretKey,
        magic: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        if (container.size !in magic.size + 1 + NONCE_BYTES + 4 + TAG_BYTES..MAX_CONTAINER_BYTES) {
            throw IOException("Invalid persona container size")
        }
        val input = ByteBuffer.wrap(container)
        val actualMagic = ByteArray(magic.size)
        input.get(actualMagic)
        if (!actualMagic.contentEquals(magic) || input.get().toInt() != VERSION) {
            throw IOException("Invalid persona container")
        }
        val nonce = ByteArray(NONCE_BYTES)
        input.get(nonce)
        val declaredLength = input.int
        val encryptedSize = input.remaining()
        // The pack writer appends the GCM tag after the declared ciphertext.
        // Device caches and early Kotlin-written packs include the tag in the length.
        val separateTag = magic.contentEquals(PACK_MAGIC) && declaredLength == encryptedSize - TAG_BYTES
        if (encryptedSize !in (TAG_BYTES + 1)..(MAX_BYTES + TAG_BYTES) ||
            (declaredLength != encryptedSize && !separateTag)) {
            throw IOException("Invalid persona ciphertext length")
        }
        val ciphertext = ByteArray(encryptedSize)
        input.get(ciphertext)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext).also {
            if (it.size > MAX_BYTES) throw IOException("Persona payload is too large")
        }
    }

    internal fun encode(persona: IrisLocalPersona): ByteArray =
        JSONObject()
            .put("version", 1)
            .put("soul", persona.soul)
            .put("redactions", JSONArray().apply { persona.redactions.forEach(::put) })
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

    internal fun decode(payload: ByteArray): IrisLocalPersona {
        if (payload.size !in 256..MAX_BYTES) throw IOException("Invalid persona payload size")
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(payload))
                .toString()
        } catch (_: Exception) {
            throw IOException("Invalid persona payload text")
        }
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            throw IOException("Invalid persona payload")
        }
        if (json.getInt("version") != 1) throw IOException("Unsupported persona version")
        val soul = json.getString("soul")
        if (soul.length !in 256..MAX_BYTES) throw IOException("Invalid persona body")
        val values = json.getJSONArray("redactions")
        if (values.length() > 256) throw IOException("Invalid persona redactions")
        val redactions = (0 until values.length()).map { index ->
            values.getString(index).trim().takeIf { it.isNotEmpty() && it.length <= 256 }
                ?: throw IOException("Invalid persona redaction")
        }
        return IrisLocalPersona(soul, redactions)
    }
}

internal class IrisPersonaVault(context: Context) {
    private val appContext = context.applicationContext
    private val cache = AtomicFile(File(appContext.noBackupFilesDir, "iris-persona-cache.v1"))

    @Synchronized
    fun load(): IrisLocalPersona? {
        if (!BuildConfig.IRIS_PERSONA_LOCAL_ENABLED) return null
        val packSha256 = BuildConfig.IRIS_PERSONA_PACK_SHA256
        if (packSha256.length != 64) return null
        val aad = packSha256.toByteArray(Charsets.US_ASCII)
        readCache(aad)?.let { return it }
        val bootstrap = Base64.decode(BuildConfig.IRIS_PERSONA_BOOTSTRAP_KEY, Base64.DEFAULT)
        if (bootstrap.size != 32) throw IOException("Invalid Iris persona bootstrap key")
        val pack = appContext.assets.open("iris/persona.pack", android.content.res.AssetManager.ACCESS_STREAMING)
            .use(::readLimited)
        val payload = IrisPersonaCrypto.open(pack, bootstrap, IrisPersonaCrypto.PACK_MAGIC)
        val persona = IrisPersonaCrypto.decode(payload)
        // A device cache is optional. The authenticated pack can still serve this conversation.
        try {
            writeCache(payload, aad)
        } catch (_: GeneralSecurityException) {
            // A locked or unavailable Keystore can be retried on the next read.
        } catch (_: ProviderException) {
            // Some Android Keystore backends report temporary errors through their provider.
        } catch (_: IOException) {
            // Continue with the in-memory profile when private storage is unavailable.
        }
        return persona
    }

    private fun readCache(aad: ByteArray): IrisLocalPersona? {
        return try {
            val data = cache.readFully()
            val key = deviceKey(create = false) ?: return null
            val payload = IrisPersonaCrypto.openWithKey(data, key, IrisPersonaCrypto.CACHE_MAGIC, aad)
            IrisPersonaCrypto.decode(payload)
        } catch (_: Exception) {
            cache.delete()
            deleteDeviceKey()
            null
        }
    }

    private fun writeCache(payload: ByteArray, aad: ByteArray) {
        val key = deviceKey(create = true) ?: throw IOException("Android Keystore unavailable")
        val data = IrisPersonaCrypto.sealWithKey(payload, key, IrisPersonaCrypto.CACHE_MAGIC, aad)
        val stream = cache.startWrite()
        try {
            stream.write(data)
            cache.finishWrite(stream)
        } catch (failure: Throwable) {
            cache.failWrite(stream)
            throw failure
        }
    }

    private fun deviceKey(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(CACHE_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    CACHE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }

    private fun deleteDeviceKey() {
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(CACHE_ALIAS)
        }
    }

    private fun readLimited(input: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > IrisPersonaCrypto.MAX_CONTAINER_BYTES) {
                throw IOException("Iris persona pack is too large")
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val CACHE_ALIAS = "observatory.iris.persona.v1"
        @Volatile private var instance: IrisPersonaVault? = null

        fun get(context: Context): IrisPersonaVault = instance ?: synchronized(this) {
            instance ?: IrisPersonaVault(context.applicationContext).also { instance = it }
        }
    }
}
