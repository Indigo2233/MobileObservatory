package com.indigo.mobileobservatory.ui

import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.assistant.IrisConfigStore
import com.indigo.mobileobservatory.ui.components.IrisSettings
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class IrisActivationCancellationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lateVerificationCannotSaveOrEnableAfterCancelOrSwitch() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "iris-cancel-${System.nanoTime()}").apply { mkdirs() }
        val store = IrisConfigStore(object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = directory
        })
        val pending = AtomicReference<Continuation<Boolean>>()
        try {
            compose.setContent {
                MobileObservatoryTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        IrisSettings(store, verify = { suspendCoroutine { pending.set(it) } })
                    }
                }
            }
            for (closeWithSwitch in listOf(false, true)) {
                compose.onNodeWithTag("iris-switch").performScrollTo().performClick()
                compose.waitUntil { compose.onAllNodes(hasTestTag("iris-api-key") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("iris-api-key").performTextInput("local-test-only")
                compose.onNodeWithTag("iris-model").performScrollTo().performTextInput("local-test-model")
                compose.onNodeWithTag("iris-remember").performScrollTo().performClick()
                compose.onNodeWithTag("iris-enable").performScrollTo().performClick()
                compose.waitUntil { pending.get() != null }
                val close = if (closeWithSwitch) compose.onNodeWithTag("iris-switch")
                    else compose.onNodeWithText(app.getString(android.R.string.cancel))
                close.performScrollTo().performClick()
                compose.runOnIdle { pending.getAndSet(null).resume(true) }
                compose.onNodeWithTag("iris-switch").assertIsOff()
                compose.onNodeWithTag("iris-api-key").assertDoesNotExist()
                assertFalse(store.enabled.value)
                assertNull(store.load())
            }
        } finally {
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
}
