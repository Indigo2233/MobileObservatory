package com.indigo.mobileobservatory.pointing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionGateTest {
    @Test fun quickAlignmentSettlesThroughFusionJitterAndInvalidatesOnASlowRealRoll() {
        val gate = MotionGate()
        val sampler = QuickPushMotionSampler()
        val direction = SkyDirection(0.0, 0.0)
        gate.invalidateForDiscontinuity(1_000)
        fun sample(t: Long, roll: Double) {
            sampler.observe(SkyPose.fromSolution(direction, roll), t, gate)
            gate.tick(t)
        }
        // +/-0.002 degrees at 50 Hz differentiates to 0.2 deg/s, but the tube stays put.
        val startEpoch = gate.motionEpoch
        for (n in 0..80) sample(1_000L + n * 20, if (n % 2 == 0) 0.002 else -0.002)
        assertEquals(MotionPhase.STILL, gate.phase)
        assertEquals(startEpoch, gate.motionEpoch)
        assertTrue(gate.consumeAutoCapture())
        gate.notifyCaptureFinished()
        for (n in 1..120) sample(2_600L + n * 20, 0.002 + n * 0.00024)
        assertTrue("Slow, coherent 0.029° roll must invalidate the prior fix", gate.motionEpoch > startEpoch)
        val slowEpoch = gate.motionEpoch
        sample(5_020, 0.4)
        assertEquals(MotionPhase.MOVING, gate.phase)
        assertTrue(gate.motionEpoch >= slowEpoch)
        gate.invalidateForDiscontinuity(6_100)
        sampler.clear()
        sample(6_110, 0.4)
        assertEquals(MotionPhase.SETTLING, gate.tick(7_000))
        for (n in 1..40) sample(7_000L + n * 20, 0.4)
        assertEquals(MotionPhase.STILL, gate.phase)
    }

    @Test
    fun firstStillWindowIsDueForAlignment() {
        val gate = MotionGate()
        assertEquals(MotionPhase.STILL, gate.phase)
        assertTrue(gate.autoCaptureDue)
        assertTrue(gate.consumeAutoCapture())
        assertFalse(gate.consumeAutoCapture())
    }

    @Test
    fun doesNotCaptureWhileMoving() {
        val gate = MotionGate()
        gate.consumeAutoCapture()
        gate.ingest(8.0, 1_000)
        assertEquals(MotionPhase.MOVING, gate.phase)
        assertFalse(gate.consumeAutoCapture())
    }

    @Test
    fun pushThenHoldStillArmsAnotherCapture() {
        val gate = MotionGate(settleMs = 400)
        gate.consumeAutoCapture()
        gate.notifyCaptureFinished()

        var t = 1_000L
        gate.ingest(5.0, t)
        t += 200
        gate.ingest(5.0, t)
        assertEquals(MotionPhase.MOVING, gate.phase)
        assertTrue(gate.movedSinceCapture)

        t += 50
        gate.ingest(0.0, t)
        assertEquals(MotionPhase.SETTLING, gate.phase)
        t += 400
        gate.ingest(0.0, t)
        assertEquals(MotionPhase.STILL, gate.phase)
        assertTrue(gate.autoCaptureDue)
        assertTrue(gate.consumeAutoCapture())
    }

    @Test
    fun tinyJitterDoesNotCountAsAPush() {
        val gate = MotionGate(minPushDeg = 0.8, moveOnDegPerSec = 1.2)
        gate.consumeAutoCapture()
        gate.notifyCaptureFinished()
        gate.ingest(0.2, 1_000)
        gate.ingest(0.2, 1_200)
        assertEquals(MotionPhase.STILL, gate.phase)
        assertFalse(gate.movedSinceCapture)
        assertFalse(gate.autoCaptureDue)
    }
}

class PushToAutoSolveTest {
    @Test
    fun firstAlignmentFiresWhenStillAndDue() {
        assertTrue(
            PushToAutoSolve.shouldFire(
                phase = MotionPhase.STILL,
                autoCaptureDue = true,
                alreadySolved = false,
                onTarget = false,
                solving = false,
                nowMs = 2_000,
                lastSolveEndedMs = 0
            )
        )
    }

    @Test
    fun skipsWhileMovingOrOnTarget() {
        assertFalse(
            PushToAutoSolve.shouldFire(
                phase = MotionPhase.MOVING,
                autoCaptureDue = true,
                alreadySolved = true,
                onTarget = false,
                solving = false,
                nowMs = 5_000,
                lastSolveEndedMs = 0
            )
        )
        assertFalse(
            PushToAutoSolve.shouldFire(
                phase = MotionPhase.STILL,
                autoCaptureDue = true,
                alreadySolved = true,
                onTarget = true,
                solving = false,
                nowMs = 5_000,
                lastSolveEndedMs = 0,
                verifiedForCurrentMotion = true
            )
        )
    }
}
