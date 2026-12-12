package com.indigo.mobileobservatory.assistant

import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import javax.crypto.BadPaddingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class IrisPackInstrumentedTest {
    @Test fun shippedAssetRejectsAnUnrelatedKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pack = context.assets.open("iris/persona.pack").use { it.readBytes() }
        assertThrows(BadPaddingException::class.java) {
            IrisPersonaCrypto.open(pack, ByteArray(32), IrisPersonaCrypto.PACK_MAGIC)
        }
    }

    /** Explicit maintainer check. The expected answer stays on the device and is never in the request. */
    @Test fun realProfileAnswersAnIndependentQuestion() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val question = args.getString("irisProfileQuestion")
        val expected = args.getString("irisExpectedFragment")
        val packSha256 = args.getString("irisExpectedPackSha256")
        assumeTrue("Live profile check was not requested", question != null || expected != null || packSha256 != null)
        require(packSha256 != null && packSha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Supply the digest of the upstream encrypted asset" }
        require(!question.isNullOrBlank() && !expected.isNullOrBlank())
        require(!question.contains(expected, ignoreCase = true)) { "Use a question that does not supply the answer" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val digest = context.assets.open("iris/persona.pack").use { MessageDigest.getInstance("SHA-256").digest(it.readBytes()) }
        val actual = digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        check(actual.equals(packSha256, ignoreCase = true)) { "Installed asset differs from the specified upstream pack" }
        check(IrisPersonaService.loadLocal(context) != null) { "This build has no authenticated character profile" }
        val store = IrisConfigStore.get(context)
        check(store.enabled.value) { "Enable the test provider first" }
        val config = checkNotNull(store.load()) { "Configure the test provider on this device" }
        val protocols = if (config.protocol == IrisProtocol.ANTHROPIC) listOf(IrisProtocol.ANTHROPIC)
            else listOf(IrisProtocol.RESPONSES, IrisProtocol.CHAT)
        for (protocol in protocols) {
            val answer = IrisService.reply(context, config.copy(protocol = protocol, toolsEnabled = false),
                listOf(IrisMessage("user", question)), "", emptyList()) { _, _ -> error("Unexpected tool call") }
            assertTrue("Profile answer did not match for $protocol", answer.contains(expected, ignoreCase = true))
        }
    }
}
