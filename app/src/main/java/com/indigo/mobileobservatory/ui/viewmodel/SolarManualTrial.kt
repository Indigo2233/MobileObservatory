package com.indigo.mobileobservatory.ui.viewmodel

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The operator moves the mount independently. Keep the camera lease until the SER has been finalized. */
internal suspend fun awaitManualSolarTrial(
    finish: Deferred<Unit>,
    onReady: () -> Unit,
    checkRecording: () -> Unit,
    closeRecording: suspend () -> Unit
) {
    try {
        currentCoroutineContext().ensureActive()
        checkRecording()
        onReady()
        while (!finish.isCompleted) {
            delay(100)
            checkRecording()
        }
        finish.await()
    } finally {
        withContext(NonCancellable) { closeRecording() }
    }
}
