package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.guide.GuideCalibration
import com.indigo.mobileobservatory.guide.GuideVector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PlanetTrackingMountTest {
    private class Telescope {
        var x = 200f
        var y = 150f
        var state = OnStepMotionStatus.decode("NpET150")
        val pulses = mutableListOf<Pair<MountDirection, Int>>()
        val rates = mutableListOf<Int>()
        val stops = mutableListOf<MountDirection>()

        fun move(direction: MountDirection, ms: Int) {
            pulses += direction to ms
            val signed = if (direction == MountDirection.EAST || direction == MountDirection.NORTH) ms else -ms
            if (direction == MountDirection.EAST || direction == MountDirection.WEST) {
                x += signed * .010f
                y += signed * .016f
            } else {
                x += signed * .016f
                y -= signed * .010f
            }
        }
        suspend fun session(started: () -> Unit = {}, onStop: () -> Unit = {}, block: suspend (PlanetTrackingMount) -> Unit) =
            withPlanetTrackingMount(read = { state }, setRate = {
                rates += it.index
                state = state.copy(manualRate = it.index, pulseRate = if (it.index <= 2) it.index else state.pulseRate)
            }, start = { direction, ms -> move(direction, ms); started() },
                stop = { stops += it; onStop() }, sameConnection = { true }, checkOwner = {}, operation = block)
    }

    @Test fun rotatedMainCameraCalibrationAndSingleAxisFeedbackPreserveRate() = runTest {
        val scope = Telescope()
        scope.session { mount ->
            val response = mount.calibrate(measure = { GuideVector(scope.x, scope.y) })
            assertEquals(.010f, response.eastXPerMs, .0001f)
            assertEquals(.016f, response.northXPerMs, .0001f)
            val before = scope.pulses.size
            assertTrue(mount.correct(response, 100f, 160f, edge = true))
            assertEquals(before + 1, scope.pulses.size)
            assertEquals(MountDirection.WEST to 5000, scope.pulses.last())
            assertTrue(mount.correct(response, -160f, 100f, edge = false))
            assertEquals(MountDirection.NORTH to 350, scope.pulses.last())
            assertFalse(mount.correct(response, 0f, 0f, edge = true))
            assertTrue(runCatching { mount.correct(response.copy(), 9f, 9f, true) }.isFailure)
            assertEquals(scope.pulses.map { it.first }, scope.stops)
        }
        assertEquals(listOf(1,5), scope.rates)
        assertEquals(OnStepMotionStatus.decode("NpET150"), scope.state)
    }

    @Test fun badMeasurementsAndDirectGuideCameraCalibrationsCannotMove() = runTest {
        val scope = Telescope()
        scope.session { mount ->
            assertTrue(runCatching { mount.correct(GuideCalibration(1f,0f,0f,1f,125), 25f, 1f, true) }.isFailure)
            assertTrue(runCatching { mount.calibrate({ GuideVector(Float.NaN, 1f) }) }.isFailure)
            assertTrue(scope.pulses.isEmpty())
        }
    }

    @Test fun alreadySlowAxisOneStillAppliesThePresetToBothAxesBeforeUse() = runTest {
        val telescope = Telescope().apply { state = state.copy(manualRate = 1, pulseRate = 1) }
        telescope.session { assertEquals(listOf(1), telescope.rates) }
        assertEquals(listOf(1), telescope.rates)
    }

    @Test fun changingPierOrRateOrFailureToSettlePreventsTheNextPulse() = runTest {
        for (change in listOf<(OnStepMotionStatus) -> OnStepMotionStatus>(
            { it.copy(pier = 'W') }, { it.copy(still = false) }, { it.copy(faultFree = false) },
            { it.copy(pulseRate = 0) }, { it.copy(trackingMode = '(') }
        )) {
            val scope = Telescope()
            val failure = runCatching {
                scope.session(onStop = { scope.state = change(scope.state) }) { mount ->
                    mount.calibrate({ GuideVector(scope.x, scope.y) })
                }
            }
            assertTrue(failure.isFailure)
            assertEquals(1, scope.pulses.size)
            assertEquals(1, scope.stops.size)
        }
    }

    @Test fun cancellingDuringPulseStopsItsAxisAndRestoresOriginalRate() = runTest {
        val scope = Telescope()
        val started = CompletableDeferred<Unit>()
        val job = launch {
            scope.session(started = { started.complete(Unit) }) { mount ->
                mount.calibrate({ GuideVector(scope.x, scope.y) })
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(listOf(MountDirection.WEST), scope.stops)
        assertEquals(listOf(1,5), scope.rates)
    }

    @Test fun stopFailureOrExternalRateChangeDoesNotApplyAFasterRate() = runTest {
        val moving = Telescope()
        assertTrue(runCatching {
            moving.session(onStop = { moving.state = moving.state.copy(still = false) }) { mount ->
                mount.calibrate({ GuideVector(moving.x, moving.y) })
            }
        }.isFailure)
        assertEquals(listOf(1), moving.rates)
        val changed = Telescope()
        changed.session { changed.state = changed.state.copy(manualRate = 7) }
        assertEquals(7, changed.state.manualRate)
        assertEquals(listOf(1), changed.rates)
    }

    @Test fun onStepStatusRejectsParkedNonTrackingOrUnknownPier() {
        for (reply in listOf("NPET110","NnpET110","NpAT110","NpE110"))
            assertTrue(runCatching { OnStepMotionStatus.decode(reply) }.isFailure)
        assertFalse(OnStepMotionStatus.decode("NGpET110").still)
        assertFalse(OnStepMotionStatus.decode("NhpKT110").still)
        assertFalse(OnStepMotionStatus.decode("NpET119").faultFree)
    }
}
