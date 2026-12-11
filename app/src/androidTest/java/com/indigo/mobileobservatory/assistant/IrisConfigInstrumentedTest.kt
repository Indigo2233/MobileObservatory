package com.indigo.mobileobservatory.assistant

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class IrisConfigInstrumentedTest {
    @Test fun disabledUntilOptedInAndSecretsOnlyPersistWhenRequested() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "iris-config-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = directory
        }
        try {
            val config = IrisConfig(model = "test-chat", key = "private-test-only-secret", protocol = IrisProtocol.CHAT)
            val store = IrisConfigStore(context)
            assertFalse(store.enabled.value)
            assertNull(store.load())
            assertFalse(store.reenableSaved())
            store.enable(config)
            assertTrue(store.enabled.value)
            val fresh = IrisConfigStore(context)
            assertTrue(fresh.enabled.value)
            assertEquals(config, fresh.load())
            for (file in directory.listFiles().orEmpty()) {
                assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(config.key))
            }
            fresh.disable()
            assertFalse(IrisConfigStore(context).enabled.value)
            assertEquals(config, fresh.load())
            assertTrue(fresh.reenableSaved())
            assertTrue(IrisConfigStore(context).enabled.value)
            fresh.enable(config, rememberKey = false)
            assertEquals(config, fresh.load())
            val restart = IrisConfigStore(context)
            assertFalse(restart.enabled.value)
            assertNull(restart.load())
            assertFalse(restart.reenableSaved())
            fresh.disable()
            assertNull(fresh.load())
        } finally {
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
}
