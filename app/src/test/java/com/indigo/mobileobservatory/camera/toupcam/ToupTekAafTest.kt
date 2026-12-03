package com.indigo.mobileobservatory.camera.toupcam

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToupTekAafTest {
    @Test
    fun failedMotionReadAtZeroAllowsRelativeMovesAndPositionReadback() = runTest {
        val sdk = FocuserSdk()
        val controller = EAFController(sdk.aaf, backgroundScope) { testScheduler.currentTime }
        assertTrue(controller.initialize("GS-AAF", "0547:16c4"))
        runCurrent()
        assertEquals(0, controller.currentPosition.value)
        assertEquals(60000, controller.eafInfo.value?.maxPosition)
        assertFalse(controller.isMoving.value)

        controller.moveRelative(-100)
        assertTrue(sdk.targets.isEmpty())
        controller.moveRelative(100)
        assertEquals(listOf(100), sdk.targets)
        assertTrue(controller.isMoving.value)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(100, controller.currentPosition.value)
        assertFalse(controller.isMoving.value)
        assertFalse(controller.commandFailed.value)

        controller.moveRelative(-100)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(100, 0), sdk.targets)
        assertEquals(0, controller.currentPosition.value)
        assertFalse(controller.isMoving.value)
    }

    @Test
    fun rejectedOrUnreachedMoveReleasesControlsAndReportsFailure() = runTest {
        val sdk = FocuserSdk()
        val controller = EAFController(sdk.aaf, backgroundScope) { testScheduler.currentTime }
        assertTrue(controller.initialize("GS-AAF", "0547:16c4"))
        runCurrent()

        sdk.moveStatus = 0x80070057u.toInt()
        controller.moveTo(100)
        assertTrue(controller.commandFailed.value)
        assertFalse(controller.isMoving.value)

        sdk.moveStatus = 1 // The SDK can return a successful no-op.
        controller.moveTo(100)
        assertFalse(controller.commandFailed.value)
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(controller.commandFailed.value)
        assertFalse(controller.isMoving.value)
        assertEquals(0, controller.currentPosition.value)
    }

    @Test
    fun haltCancelsTheBacklashReturnBeforeTheNextPoll() = runTest {
        val sdk = FocuserSdk()
        val controller = EAFController(sdk.aaf, backgroundScope) { testScheduler.currentTime }
        assertTrue(controller.initialize("GS-AAF", "0547:16c4"))
        runCurrent()

        controller.setBacklash(20, 1)
        controller.moveTo(100)
        assertEquals(listOf(120), sdk.targets)
        controller.halt()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, sdk.halts)
        assertEquals(listOf(120), sdk.targets)
        assertFalse(controller.isMoving.value)
    }

    @Test
    fun lostPositionReadbackIsReportedAndNextMoveCanRunAfterRecovery() = runTest {
        val sdk = FocuserSdk()
        val controller = EAFController(sdk.aaf, backgroundScope) { testScheduler.currentTime }
        assertTrue(controller.initialize("GS-AAF", "0547:16c4"))
        runCurrent()

        sdk.positionStatus = 0x8001011fu.toInt()
        controller.moveTo(100)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0, controller.currentPosition.value)
        assertTrue(controller.commandFailed.value)
        controller.moveTo(200)
        assertEquals(listOf(100), sdk.targets)

        sdk.positionStatus = 0
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(100, controller.currentPosition.value)
        controller.moveTo(200)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(100, 200), sdk.targets)
        assertEquals(200, controller.currentPosition.value)
        assertFalse(controller.commandFailed.value)
    }

    @Test
    fun motionUsesReturnedValueAndPreservesSdkFailuresForWrites() {
        var moving = 0
        val aaf = ToupTekAaf { _, _, result ->
            if (result == null) 0x80070057u.toInt() else {
                result[0] = moving
                0
            }
        }
        assertEquals(false, aaf.isMoving())
        moving = 1
        assertEquals(true, aaf.isMoving())
        moving = -1
        assertNull(aaf.isMoving())
        assertFalse(aaf.write(ToupcamJni.AAF_SETPOSITION, 100))
    }

    @Test
    fun rangeQuerySelectsMaxStepAndKeepsConfiguredTravelSeparate() {
        val aaf = ToupTekAaf { action, argument, result ->
            result!![0] = when (action) {
                ToupcamJni.AAF_RANGEMAX -> {
                    assertEquals(ToupcamJni.AAF_GETMAXSTEP, argument)
                    65000
                }
                ToupcamJni.AAF_GETMAXSTEP -> 60000
                else -> error("Unexpected AAF action $action")
            }
            0
        }
        assertEquals(65000, aaf.readMaxStepLimit())
        assertEquals(60000, aaf.read(ToupcamJni.AAF_GETMAXSTEP))
    }

    private class FocuserSdk {
        private var position = 0
        var moveStatus = 0
        var positionStatus = 0
        var halts = 0
            private set
        val targets = mutableListOf<Int>()
        val aaf = ToupTekAaf { action, argument, result ->
            when (action) {
                ToupcamJni.AAF_SETPOSITION -> {
                    assertNull(result)
                    targets += argument
                    if (moveStatus == 0) position = argument
                    moveStatus
                }
                ToupcamJni.AAF_ISMOVING -> 0x80004001u.toInt()
                ToupcamJni.AAF_GETPOSITION -> {
                    result!![0] = position
                    positionStatus
                }
                ToupcamJni.AAF_HALT -> {
                    assertNull(result)
                    halts++
                    0
                }
                else -> {
                    result!![0] = when (action) {
                        ToupcamJni.AAF_GETMAXSTEP -> 60000
                        ToupcamJni.AAF_RANGEMAX -> 65000
                        else -> 1
                    }
                    0
                }
            }
        }
    }
}
