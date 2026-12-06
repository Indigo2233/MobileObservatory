package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarMountMotion
import com.indigo.mobileobservatory.mount.SolarSweepControl
import com.indigo.mobileobservatory.mount.SolarSweepRate
import com.indigo.mobileobservatory.pointing.MountModelRevision
import com.indigo.mobileobservatory.solar.SOLAR_MAX_TRIAL_MS
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SolarTrialMotion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SolarSweepTimingTest {
    @Test fun appTimedRepeatStopsAtTheDeadlineFromTheStartCommand() = runTest {
        val stops = mutableListOf<Pair<MountDirection, Long>>()
        val duration = sweep(mount(stops), MountDirection.WEST, limit = 1_200)
        assertEquals(1_200L, duration)
        assertEquals(listOf(MountDirection.WEST to 1_200L), stops)
    }

    @Test fun appTimedRepeatAcceptsStopWriteLatencyAtTheCommandLimit() = runTest {
        val stops = mutableListOf<Pair<MountDirection, Long>>()
        val mount = mount(stops).copy(stop = { direction ->
            stops += direction to testScheduler.currentTime
            delay(15)
            testScheduler.currentTime
        })
        val duration = sweep(mount, MountDirection.WEST, limit = SOLAR_MAX_TRIAL_MS)
        val motion = SolarTrialMotion(MountDirection.WEST, SolarPoint(-1_800.0, 0.0), SolarPoint(1_800.0, 0.0), duration)
        assertEquals(listOf(MountDirection.WEST to SOLAR_MAX_TRIAL_MS), stops)
        assertEquals(SOLAR_MAX_TRIAL_MS + 15, motion.motionMs)
        assertTrue(runCatching { motion.adjustedMotionMs(motion.start) }.isFailure)
    }

    @Test fun mountTestStopsInBothDirectionsAndAllowsTheMountToSettle() = runTest {
        val stops = mutableListOf<Pair<MountDirection, Long>>()
        for (direction in listOf(MountDirection.WEST, MountDirection.EAST)) {
            val startTime = testScheduler.currentTime
            val mount = mount(stops).copy(isStill = { testScheduler.currentTime >= startTime + SOLAR_MOUNT_TEST_MS + 200 })
            assertEquals(10_000L, sweep(mount, direction, SOLAR_MOUNT_TEST_MS))
            assertEquals(direction to (startTime + 10_000L), stops.last())
            assertTrue(awaitSolarMountStop(mount))
            assertEquals(startTime + 10_200L, testScheduler.currentTime)
        }
    }

    @Test fun appTimedTrialStopsWhenFinishedOrWhenTheDeadlineExpires() = runTest {
        val stops = mutableListOf<Pair<MountDirection, Long>>()
        val finished = CompletableDeferred<Unit>()
        launch { delay(600); finished.complete(Unit) }
        assertEquals(600L, sweep(mount(stops), MountDirection.EAST, limit = 1_200, finish = finished))
        val failure = runCatching {
            sweep(mount(stops), MountDirection.WEST, limit = 1_200, finish = CompletableDeferred())
        }.exceptionOrNull()
        assertEquals(R.string.solar_trial_time_limit.toString(), failure?.message)
        assertEquals(listOf(MountDirection.EAST to 600L, MountDirection.WEST to 1_800L), stops)
    }

    @Test fun appTimedSweepSendsStopOnCancellationAndMonitorFailure() = runTest {
        val stops = mutableListOf<Pair<MountDirection, Long>>()
        val moving = CompletableDeferred<Unit>()
        val job = launch { sweep(mount(stops), MountDirection.WEST, 1_200, onMoving = { moving.complete(Unit) }) }
        moving.await()
        job.cancelAndJoin()
        val failure = IllegalStateException("Mount left the allowed sweep corridor")
        val result = runCatching { sweep(mount(stops), MountDirection.EAST, 1_200) { throw failure } }
        assertEquals(failure.message, result.exceptionOrNull()?.message)
        assertEquals(listOf(MountDirection.WEST to 200L, MountDirection.EAST to 400L), stops)
    }

    private fun TestScope.mount(stops: MutableList<Pair<MountDirection, Long>>) = SolarMountMotion(
        revision = MountModelRevision(1, 0, 0, "equatorial"), rate = SolarSweepRate.FIND, pier = 'W',
        sweepControl = SolarSweepControl.APP,
        prepare = {}, read = { error("Unexpected read") }, start = { _, _ ->
            val sent = testScheduler.currentTime
            delay(200)
            sent
        },
        withCenteringRate = { error("Unexpected centering") }, startDeclination = { _, _ -> error("Unexpected DEC move") },
        stop = { direction -> testScheduler.currentTime.also { stops += direction to it } }, abort = {},
        isStill = { true }, verifyTracking = {}
    )

    private suspend fun TestScope.sweep(mount: SolarMountMotion, direction: MountDirection, limit: Long,
        finish: CompletableDeferred<Unit>? = null, onMoving: () -> Unit = {},
        monitor: suspend (Long) -> Unit = {}): Long = runTimedSolarSweep(
        mount, direction, limit, finish, { testScheduler.currentTime }, Int::toString, {}, onMoving, monitor
    )
}
