package com.indigo.mobileobservatory.pointing

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PhonePushRecoveryTest {
    private fun field(deg: Double) = Direction3(sin(Math.toRadians(deg)), cos(Math.toRadians(deg)), 0.0)
    private fun session() = PushToVerificationSession(VerificationPolicy(cooldownMs = 100,
        maxConsecutiveFailures = 2)).also { it.setTask("M45", "crosshair-1") }

    @Test fun aNewSettledViewRestartsTheBudgetButVibrationAndGapsDoNot() {
        val session = session()
        session.observeRetryField(field(359.8), 1, 0)
        session.fail(session.beginCapture(0)!!, 10)
        assertNull(session.beginCapture(109))
        session.fail(session.beginCapture(110)!!, 115)
        assertEquals(VerificationPhase.RETRY_LIMIT, session.tick(1_000).phase)
        session.observeMotion(1, MotionPhase.MOVING, 1_001)
        session.observeRetryField(field(9.0), 1, 1_002)
        session.observeMotion(1, MotionPhase.STILL, 1_500)
        repeat(8) { session.observeRetryField(field(if (it % 2 == 0) 0.2 else 359.2), 1, 1_501L + it) }
        assertNull(session.beginCapture(1_510))
        session.observeRetryField(field(38.0), 2, 1_511) // restarted fusion gives a new heading
        assertNull(session.beginCapture(1_512))
        session.observeMotion(2, MotionPhase.SETTLING, 1_550)
        session.observeRetryField(field(39.7), 2, 1_560)
        assertNull(session.beginCapture(1_560))
        session.observeMotion(2, MotionPhase.STILL, 2_000)
        session.observeRetryField(field(39.4), 2, 2_001)
        assertNull(session.beginCapture(2_001))
        session.observeRetryField(field(39.7), 2, 2_002)
        val quick = session.beginCapture(2_002)!!
        assertEquals(0, session.state.consecutiveFailures)
        assertTrue(session.acceptQuickReading(quick, 2_400))
        assertFalse(session.state.isVerified)
        assertNull(session.beginCapture(50_000)) // static quick field goes idle after success
    }

    @Test fun firstPushAfterSensorReconnectGetsOneRetryAfterSettling() {
        val s = session()
        s.observeRetryField(field(0.0), 1, 0)
        s.fail(s.beginCapture(0)!!, 10)
        s.fail(s.beginCapture(110)!!, 120)
        s.observeMotion(1, MotionPhase.SETTLING, 800)
        s.observeRetryField(field(80.0), 2, 800) // heading jump when fusion restarts
        s.observeMotion(1, MotionPhase.STILL, 1_200)
        s.observeRetryField(field(80.1), 2, 1_200)
        assertEquals(VerificationPhase.RETRY_LIMIT, s.state.phase)

        s.observeMotion(2, MotionPhase.SETTLING, 2_000)
        s.observeRetryField(field(20.0), 3, 2_000)
        s.observeMotion(3, MotionPhase.MOVING, 2_050)
        s.observeRetryField(field(22.5), 3, 2_100)
        assertNull(s.beginCapture(2_100))
        s.observeMotion(3, MotionPhase.STILL, 2_600)
        s.observeRetryField(field(22.5), 3, 2_600)
        assertNotNull(s.beginCapture(2_600))
        assertNull(s.beginCapture(2_601))
        assertFalse(s.state.isVerified)
    }

    @Test fun aSettledTurnOfTheFoldedSkyAllowsAnotherPhotoWithoutConfirmingTheTarget() {
        val s = session()
        val rear = field(0.0)
        s.observeRetryField(rear, 1, 0, field(10.0))
        s.fail(s.beginCapture(0)!!, 10)
        s.fail(s.beginCapture(110)!!, 120)
        s.observeMotion(1, MotionPhase.MOVING, 121)
        s.observeMotion(1, MotionPhase.STILL, 1_000)
        s.observeRetryField(rear, 1, 1_000, field(11.7))
        assertNull(s.beginCapture(1_000))
        s.observeRetryField(rear, 1, 1_010, field(12.1))
        assertNotNull(s.beginCapture(1_010))
        assertFalse(s.state.isVerified)
    }

    @Test fun clearingCloudsCanSucceedOnBackoffAndManualRetryCanWakeAnExhaustedField() {
        val s = session()
        s.fail(s.beginCapture(0)!!, 10)
        assertTrue(s.acceptQuickReading(s.beginCapture(110)!!, 130))
        s.retry(150)
        s.fail(s.beginCapture(150)!!, 160)
        s.fail(s.beginCapture(260)!!, 270)
        assertNull(s.beginCapture(5_000))
        s.retry(5_001)
        val stale = s.beginCapture(5_001)!!
        s.observeMotion(5, MotionPhase.MOVING, 5_002)
        assertFalse(s.acceptQuickReading(stale, 5_010))
    }

    @Test fun coveringACaptureRejectsLateCallbacksWithoutSpendingTheRetryBudget() {
        val s = session()
        s.fail(s.beginCapture(0)!!, 10)
        val covered = s.beginCapture(110)!!
        s.abandonCapture(115)
        s.fail(covered, 116)
        assertFalse(s.acceptQuickReading(covered, 117))
        assertEquals(1, s.state.consecutiveFailures)
        assertNull(s.beginCapture(214))
        assertTrue(s.acceptQuickReading(s.beginCapture(215)!!, 220))
        s.abandonCapture(250)
        assertFalse(s.state.needsReference)
    }

    @Test fun burstBudgetReservesTheIndependentSingleAndCapsTheFrameCount() {
        fun fits(t: Long, frames: Int) = PhoneSolveCaptureLadder.fitsAcquisitionBudget(0, t, PhoneCaptureAttempt(2.0, 3200, frames))
        assertTrue(fits(8_000, 4))
        assertFalse(fits(8_001, 4))
        assertFalse(fits(0, 8))
        assertTrue(fits(16_000, 1))
    }

    @Test fun sessionCountersExcludeBackgroundAndIncludeBackoffInReacquisitionTime() {
        val s = PhonePushSessionMetrics()
        s.foreground(true, 100, 83)
        val failed = s.begin(150)
        s.camera(failed, true, 160); s.camera(failed, false, 210); s.finish(failed, false, 230)
        val firstFix = s.begin(400)
        s.camera(firstFix, true, 420); s.camera(firstFix, false, 465); s.finish(firstFix, true, 500)
        val interrupted = s.begin(600)
        s.camera(interrupted, true, 615); s.foreground(false, 650, 82)
        assertEquals(3, s.reading(650).attempts)
        s.camera(interrupted, false, 700)
        assertNull(s.begin(800))
        s.foreground(true, 1_500, 82)
        val next = s.begin(1_520)
        s.camera(next, true, 1_525)
        s.camera(interrupted, false, 1_530)
        s.finish(interrupted, true, 1_531)
        s.camera(next, false, 1_540)
        s.finish(next, true, 1_560)
        s.finish(next, true, 1_580)
        val r = s.reading(1_600)
        assertEquals(4, r.attempts); assertEquals(2, r.successes)
        assertEquals(350L, r.firstFixMs); assertEquals(40L, r.lastRefixMs)
        assertEquals(650L, r.foregroundMs); assertEquals(145L, r.cameraMs)
        assertEquals(83, r.batteryStartPercent); assertEquals(82, r.batteryEndPercent)
    }
}
