package com.indigo.mobileobservatory.assistant

import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.BadPaddingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    @Test fun opensPowerShellReleaseFormatAndLegacyCombinedLength() {
        // Written by scripts/Write-IrisPersonaPack.ps1 using the public test key 1..32.
        val pack = checkNotNull(javaClass.getResourceAsStream("/iris/powershell-v1.pack")).use { it.readBytes() }
        val key = ByteArray(32) { (it + 1).toByte() }
        val magic = IrisPersonaCrypto.PACK_MAGIC
        val lengthOffset = magic.size + 1 + 12
        val bodyBytes = pack.size - lengthOffset - Int.SIZE_BYTES
        assertEquals(bodyBytes - 16, ByteBuffer.wrap(pack).getInt(lengthOffset))
        fun open(bytes: ByteArray) = IrisPersonaCrypto.decode(IrisPersonaCrypto.open(bytes, key, magic))
        val expected = IrisLocalPersona("Synthetic packaging fixture. ".repeat(12), listOf("private-fixture-marker"))
        assertEquals(expected, open(pack))
        val legacy = pack.copyOf().also { ByteBuffer.wrap(it).putInt(lengthOffset, bodyBytes) }
        assertEquals(expected, open(legacy))

        val malformed = pack.copyOf().also { ByteBuffer.wrap(it).putInt(lengthOffset, bodyBytes - 1) }
        assertThrows(IOException::class.java) { open(malformed) }
        val damagedTag = pack.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        assertThrows(BadPaddingException::class.java) { open(damagedTag) }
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

    @Test fun publicIdentityFactsPassWhileLongPromptExcerptsAreBlocked() {
        val soul = "她来自南京大学，也参与南京大学天文爱好者协会的活动。".repeat(8)
        val persona = IrisLocalPersona(soul, emptyList())
        for (reply in listOf(
            "可以关注南京大学的公开活动。",
            "可以关注南京大学天文爱好者协会的公开活动。",
            "南京大学",
            "Iridium 的名字来自铱星和 NGC 7023。"
        )) {
            assertFalse(persona.containsPrivateText(reply))
        }
        assertTrue(persona.containsPrivateText(soul.take(96)))

        val explicit = IrisLocalPersona(soul, listOf("PRIVATE SENTINEL"))
        assertTrue(explicit.containsPrivateText("回复包含 private-sentinel"))
    }
}
