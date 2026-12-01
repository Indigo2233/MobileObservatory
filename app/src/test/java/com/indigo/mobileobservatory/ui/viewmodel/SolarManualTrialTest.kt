package com.indigo.mobileobservatory.ui.viewmodel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SolarManualTrialTest {
    @Test fun finishWaitsForWriterBeforePublishingSuccess() = runTest {
        val finish = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
        var published = false
        val trial = launch {
            awaitManualSolarTrial(finish, { ready.complete(Unit) }, {}, {
                closing.complete(Unit)
                drained.await()
            })
            published = true
        }
        ready.await()
        finish.complete(Unit)
        closing.await()
        assertFalse(published)
        drained.complete(Unit)
        trial.join()
        assertTrue(published)
    }

    @Test fun leavingScreenClosesWriterOnceDespiteCancellation() = runTest {
        val ready = CompletableDeferred<Unit>()
        var closes = 0
        var published = false
        val trial = launch {
            awaitManualSolarTrial(CompletableDeferred(), { ready.complete(Unit) }, {}, {
                delay(25)
                closes++
            })
            published = true
        }
        ready.await()
        trial.cancelAndJoin()
        assertEquals(1, closes)
        assertFalse(published)
    }

    @Test fun cameraDisconnectEndsRecordingAndPropagatesError() = runTest {
        val disconnected = IllegalStateException("camera disconnected")
        var connected = true
        var closes = 0
        val result = runCatching {
            awaitManualSolarTrial(CompletableDeferred(), { connected = false },
                { if (!connected) throw disconnected }, { closes++ })
        }
        val error = result.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(disconnected.message, error?.message)
        assertEquals(1, closes)
    }

    @Test fun closeFailureIsNotReportedAsSaved() = runTest {
        val finish = CompletableDeferred<Unit>()
        val failure = IllegalStateException("writer failed while flushing")
        var published = false
        val result = runCatching {
            awaitManualSolarTrial(finish, { finish.complete(Unit) }, {}, { throw failure })
            published = true
        }
        val error = result.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(failure.message, error?.message)
        assertFalse(published)
    }
}
