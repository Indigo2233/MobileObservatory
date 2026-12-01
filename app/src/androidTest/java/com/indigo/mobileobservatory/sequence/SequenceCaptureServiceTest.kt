package com.indigo.mobileobservatory.sequence

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.ui.WorkflowTestActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 33)
class SequenceCaptureServiceTest {
    @Test fun backgroundStopTargetsOnlyTheRunThatCreatedItsNotification() = runBlocking {
        assumeTrue(SequenceFeature.ENABLED)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val state = MutableStateFlow(SequenceRunState(SequencePhase.Running))
        val scenario = ActivityScenario.launch(WorkflowTestActivity::class.java)
        try {
            var previous: PendingIntent? = null
            repeat(2) {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val run = launch {
                    SequenceCaptureService.protect(context, state, { stopped.complete(Unit) }) {
                        started.complete(Unit)
                        stopped.await()
                    }
                }
                try {
                    withTimeout(12_000) { started.await() }
                    val stop = withTimeout(5_000) {
                        var action: PendingIntent? = null
                        while (action == null) {
                            action = manager.activeNotifications.firstOrNull {
                                it.notification.channelId == "sequence_capture"
                            }?.notification?.actions?.singleOrNull()?.actionIntent
                            if (action == null) delay(50)
                        }
                        action
                    }
                    scenario.moveToState(Lifecycle.State.CREATED)
                    assertTrue(SequenceCaptureService.active.value)
                    previous?.let { stale ->
                        stale.send()
                        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                        assertFalse(stopped.isCompleted)
                    }
                    stop.send()
                    withTimeout(5_000) { run.join() }
                    assertFalse(SequenceCaptureService.active.value)
                    withTimeout(5_000) {
                        while (manager.activeNotifications.any { it.notification.channelId == "sequence_capture" }) delay(50)
                    }
                    previous = stop
                    scenario.moveToState(Lifecycle.State.RESUMED)
                } finally {
                    run.cancel()
                }
            }
        } finally {
            scenario.close()
        }
    }
}
