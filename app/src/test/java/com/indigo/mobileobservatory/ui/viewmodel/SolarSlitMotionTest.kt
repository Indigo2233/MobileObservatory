package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.mount.MountCoordinates
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.SolarMountMotion
import com.indigo.mobileobservatory.mount.SolarSweepRate
import com.indigo.mobileobservatory.pointing.MountModelRevision
import com.indigo.mobileobservatory.solar.SolarPoint
import com.indigo.mobileobservatory.solar.SolarTrialMotion
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SolarSlitMotionTest {
    private val trial = SolarTrialMotion(MountDirection.WEST, SolarPoint(-1_300.0, 0.0), SolarPoint(1_300.0, 0.0), 8_000)

    private class Mount {
        var north = 0.0
        var west = -1_300.0
        var rejectSouth = false
        var cancelAfterSend = false
        val pulses = mutableListOf<Int>()
        val stops = mutableListOf<MountDirection>()
        val motion = SolarSlitMotion(SolarMountMotion(
            revision = MountModelRevision(1, 0, 0, "equatorial"), rate = SolarSweepRate.FIND, pier = 'E',
            prepare = {}, read = {
                val ep = SolarPoint(west, north).endpoint(Instant.now())
                MountCoordinates(ep.raHours, ep.decDegrees)
            },
            start = { _, _ -> error("Unexpected RA motion") },
            withCenteringRate = { move -> move() },
            startDeclination = { dir, ms ->
                val signed = if (dir == MountDirection.NORTH) ms else -ms
                pulses += signed
                if (dir != MountDirection.SOUTH || !rejectSouth) north += signed / 15.0
                if (cancelAfterSend) throw CancellationException("STOP during pulse acknowledgement")
            },
            stop = { stops += it; 0L }, abort = {}, isStill = { true }, verifyTracking = {}
        ), checkCamera = {})
    }

    @Test fun measuredResponseAndSignedCorrectionWorkForEitherOpticalOrientation() = runTest {
        val mount = Mount()
        val probe = mount.motion.probe(trial) {
            assertEquals(12.0, mount.north, 0.001)
            mount.west = -mount.west
            "north-offset sweep"
        }
        assertEquals("north-offset sweep", probe.sample)
        assertEquals(12.0, probe.northArcsec, 0.01)
        assertEquals(listOf(180, -180), mount.pulses)
        assertEquals(0.0, mount.north, 0.001)
        for (sign in listOf(-1, 1)) {
            val ms = SolarSlitMotion.planCorrection(3.0, sign * 6.0, probe.pulseMs)!!
            assertEquals(-sign * 90, ms)
            val arcsec = ms * probe.northArcsec / probe.pulseMs
            assertEquals(arcsec, mount.motion.correct(ms, trial.end, arcsec), 0.01)
        }
    }

    @Test fun clippedRequestsAndPoorResponseNeverGenerateALargePulse() {
        assertNull(SolarSlitMotion.planCorrection(8.0, 3.0, 50))
        assertNull(SolarSlitMotion.planCorrection(8.0, Double.NaN, 50))
        assertNull(SolarSlitMotion.planCorrection(1.0, 0.5, 50))
        assertEquals(0, SolarSlitMotion.planCorrection(0.3, 6.0, 50))
    }

    @Test fun cancellationOfQualificationDoesNotIssueANewMotorCommand() = runTest {
        val mount = Mount()
        try {
            mount.motion.probe(trial) { throw CancellationException("STOP") }
            fail("Probe returned after STOP")
        } catch (_: CancellationException) { }
        assertEquals(listOf(180), mount.pulses)
        assertEquals(listOf(MountDirection.NORTH), mount.stops)

        val inFlight = Mount().apply { cancelAfterSend = true }
        try {
            inFlight.motion.probe(trial) { fail("Sweep started after cancelled pulse acknowledgement") }
            fail("Cancelled pulse acknowledged")
        } catch (_: CancellationException) { }
        assertEquals(listOf(180), inFlight.pulses)
        assertEquals(listOf(MountDirection.NORTH), inFlight.stops)
    }

    @Test fun readbackRejectsStalledReturnAndCumulativeOffset() = runTest {
        val mount = Mount()
        mount.rejectSouth = true
        try {
            mount.motion.probe(trial) { mount.west = -mount.west }
            fail("Unconfirmed DEC return accepted")
        } catch (_: SolarSlitMotionFailure) { }
        assertEquals(listOf(180, -180), mount.pulses)
        mount.north = 20.0
        try {
            mount.motion.correct(50, trial.end, 12.0)
            fail("Correction exceeded the DEC corridor")
        } catch (_: SolarSlitMotionFailure) { }
        assertEquals(listOf(180, -180), mount.pulses)
    }

    @Test fun profileReadCannotLeadToPulseAtWrongLimb() = runTest {
        val mount = Mount().apply { west = trial.end.west }
        try {
            mount.motion.probe(trial) { fail("Moved from the wrong limb") }
            fail("Wrong limb accepted")
        } catch (_: SolarSlitMotionFailure) { }
        assertTrue(mount.pulses.isEmpty())
    }
}
