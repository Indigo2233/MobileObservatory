package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.mount.PlanetTrackingMount
import com.indigo.mobileobservatory.planet.PlanetTrackingMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

@OptIn(ExperimentalCoroutinesApi::class)
class PlanetCaptureCoordinatorTest {
    @Test fun shortContinuousPulsesCanConvergeFromFarOutsideTheDeadband() {
        val progress = PlanetCorrectionTrend(6)
        var distance = 500.0
        // 350 ms at 15 px/s is 5.25 px no matter where the disk starts.
        repeat(10) {
            val next = distance - 5.25
            assertTrue(progress.converging(distance, next, moved = true))
            distance = next
        }
        // Smaller movements can establish the same trend over multiple observations.
        repeat(20) {
            val next = distance - 0.4
            assertTrue(progress.converging(distance, next, moved = true))
            distance = next
        }
    }

    @Test fun wrongDirectionAndFlatResidualsHaveFinitePulseBudgets() {
        val continuous = PlanetCorrectionTrend(6)
        assertTrue(continuous.converging(125.0, 128.0, moved = true))
        assertFalse(continuous.converging(128.0, 131.0, moved = true))
        continuous.reset()
        repeat(5) { assertTrue(continuous.converging(250.0, 250.0 + (it % 2) * .5, moved = true)) }
        assertFalse(continuous.converging(250.5, 250.0, moved = true))

    }

    private class Rig(val time: TestScope, val selected: PlanetTrackingMode) {
        var x = 64.0
        var y = 48.0
        var visible = true
        var recording = false
        var readoutAgeMs = 0L
        var generation = 0L
        var lastPulseEnd = 0L
        var id = 0L
        val gatesAtPulse = mutableListOf<Boolean>()
        private val driver = PlanetTrackingMount { direction, ms ->
            if (recording) gatesAtPulse += admissionPaused()
            delay(ms.toLong())
            lastPulseEnd = time.testScheduler.currentTime
            when (direction) {
                MountDirection.WEST -> x -= ms * .020
                MountDirection.EAST -> x += ms * .020
                MountDirection.NORTH -> y += ms * .020
                MountDirection.SOUTH -> y -= ms * .020
            }
        }
        val coordinator = PlanetCaptureCoordinator(time.backgroundScope, { true }, { _, work -> work(driver) },
            { time.testScheduler.currentTime }, StandardTestDispatcher(time.testScheduler))

        private fun admissionPaused(): Boolean = coordinator.recordingFrame().pause

        fun frame(): PlanetCaptureFrame {
            val bytes = ByteArray(128 * 96)
            if (visible) for (j in -5..5) for (i in -5..5) if (i*i + j*j <= 25) {
                bytes[(y.roundToInt() + j) * 128 + x.roundToInt() + i] = 160.toByte()
            }
            val output = coordinator.onFrame(FrameData(bytes, 128, 96, PixelFormat.MONO8, ++id, id * 40, captureGeneration = generation),
                null, recording, 10000L, readoutAgeMs)
            time.runCurrent()
            time.advanceTimeBy(40)
            return output
        }

        fun calibrate() {
            coordinator.configure(selected, .5)
            repeat(20) { frame() }
            coordinator.arm()
            for (i in 0..2000) {
                frame()
                if (coordinator.ui.value.phase == PlanetPhase.READY) return
                assertNotEquals(coordinator.ui.value.detail, PlanetPhase.FAILED, coordinator.ui.value.phase)
            }
            fail("Calibration failed to finish")
        }
    }

    @Test fun throttlesMeasurementsWhilePassingEachFrameAndResumesAfterLoss() = runTest {
        val r = Rig(this, PlanetTrackingMode.SOFTWARE)
        r.coordinator.configure(PlanetTrackingMode.SOFTWARE, .5, 200)
        // At 25 fps only frame 1, 6 and 11 confirm the initial target.
        repeat(10) { assertTrue(r.frame().pause) }
        val initial = requireNotNull(r.frame().crop)
        r.recording = true
        r.x += 2
        repeat(4) { assertEquals(initial, r.frame().crop) }
        val moved = requireNotNull(r.frame().crop)
        assertTrue(moved.x > initial.x)
        r.visible = false
        repeat(10) {
            val frame = r.frame()
            assertFalse(frame.pause)
            assertEquals(moved, frame.crop)
        }
        assertEquals(PlanetPhase.SEARCH, r.coordinator.ui.value.phase)
        assertTrue(r.coordinator.recordingFrame().pause)
        r.visible = true
        r.x += 5
        repeat(15) { assertFalse(r.frame().pause) }
        val latest = r.coordinator.recordingFrame()
        assertTrue(latest.crop!!.x > moved.x)
        r.coordinator.configure(PlanetTrackingMode.SOFTWARE, .5, 500)
        assertEquals(latest, r.coordinator.recordingFrame())
        assertEquals(500, r.coordinator.ui.value.detectionIntervalMs)
        r.coordinator.reset()
    }

    @Test fun turningOffDuringRecordingFreezesTheLastWindowAndStopsAllPulses() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.calibrate()
        r.recording = true
        val held = r.frame()
        assertNotNull(held.crop)
        r.coordinator.stopFollowingForRecording()
        assertFalse(r.coordinator.enabled)
        val fixedUi = r.coordinator.ui.value
        val pulses = r.gatesAtPulse.size
        r.x += 24
        repeat(30) { assertSame(held, r.frame()) }
        assertSame(fixedUi, r.coordinator.ui.value)
        assertEquals(pulses, r.gatesAtPulse.size)
        r.generation++
        assertSame(PlanetCaptureFrame.HOLD, r.frame())
        r.generation--
        assertSame(PlanetCaptureFrame.HOLD, r.frame())
        r.coordinator.recordingStopped()
        assertNull(r.coordinator.ui.value.crop)
        assertSame(PlanetCaptureFrame.UNTRACKED, r.frame())
        assertFalse(r.coordinator.recordingFrame().pause)
    }

    @Test fun aLongExposureIsMeasuredOnEveryArrivalAndLayoutCannotChangeMidClip() = runTest {
        val r = Rig(this, PlanetTrackingMode.SOFTWARE)
        r.coordinator.configure(PlanetTrackingMode.SOFTWARE, .5, 500)
        repeat(3) { r.frame(); advanceTimeBy(1000) }
        assertFalse(r.coordinator.recordingFrame().pause)
        r.recording = true
        assertNotNull(r.frame().crop)
        r.generation++
        repeat(20) { assertNull(r.frame().crop) }
        r.coordinator.recordingStopped()
        r.recording = false
        repeat(3) { r.frame(); advanceTimeBy(1000) }
        assertFalse(r.coordinator.recordingFrame().pause)
    }

    @Test fun settingsRestartKeepsCropAndCadenceButRequiresANewLock() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.coordinator.configure(PlanetTrackingMode.CONTINUOUS, 2.0 / 3, 100)
        repeat(10) { r.frame() }
        assertNotNull(r.coordinator.recordingFrame().crop)
        r.coordinator.arm()
        r.coordinator.reset(keepSoftwareTracking = true)
        r.generation++
        val searching = r.coordinator.ui.value
        assertEquals(PlanetTrackingMode.SOFTWARE, searching.mode)
        assertEquals(PlanetPhase.SEARCH, searching.phase)
        assertEquals(2.0 / 3, searching.fraction, .0001)
        assertEquals(100, searching.detectionIntervalMs)
        assertNull(searching.crop)
        assertTrue(r.coordinator.recordingFrame().pause)
        assertTrue(r.frame().pause)
        repeat(9) { r.frame() }
        assertEquals(PlanetPhase.SOFTWARE, r.coordinator.ui.value.phase)
        assertFalse(r.coordinator.recordingFrame().pause)
        r.coordinator.reset()
        r.coordinator.reset(keepSoftwareTracking = true)
        assertEquals(PlanetTrackingMode.OFF, r.coordinator.ui.value.mode)
    }

    @Test fun settingsRestartKeepsAnUnarmedMountChoiceWithoutStartingMotion() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.coordinator.configure(PlanetTrackingMode.CONTINUOUS, .5, 100)
        r.coordinator.reset(keepSoftwareTracking = true)
        r.generation++
        repeat(10) { r.frame() }
        assertEquals(PlanetTrackingMode.CONTINUOUS, r.coordinator.ui.value.mode)
        assertEquals(PlanetPhase.ARM, r.coordinator.ui.value.phase)
        assertEquals(0L, r.lastPulseEnd)
    }

    @Test fun stoppingTheMountKeepsRecordingAtTheCurrentCrop() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.calibrate()
        r.recording = true
        val before = r.frame()
        assertFalse(before.pause)
        r.coordinator.leaveCapture()
        val count = r.gatesAtPulse.size
        assertEquals(PlanetTrackingMode.SOFTWARE, r.coordinator.ui.value.mode)
        assertEquals(before, r.frame())
        repeat(12) { r.x += 1; assertFalse(r.frame().pause) }
        repeat(65) { assertFalse(r.frame().pause) }
        assertTrue(r.coordinator.recordingFrame().crop!!.x > before.crop!!.x)
        assertEquals(count, r.gatesAtPulse.size)
    }

    @Test fun continuousKeepsWritingDuringPulsesAndStopsMovingOnTargetLoss() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.calibrate()
        r.recording = true
        repeat(12) { r.x += 1; r.frame() }
        repeat(65) { r.frame() }
        assertTrue(r.gatesAtPulse.isNotEmpty() && r.gatesAtPulse.none { it })
        r.visible = false
        repeat(80) { assertFalse(r.frame().pause) }
        assertEquals(PlanetPhase.FAILED, r.coordinator.ui.value.phase)
        val count = r.gatesAtPulse.size
        r.visible = true
        repeat(24) { assertFalse(r.frame().pause) }
        assertEquals(count, r.gatesAtPulse.size)
        r.coordinator.reset()
    }
}
