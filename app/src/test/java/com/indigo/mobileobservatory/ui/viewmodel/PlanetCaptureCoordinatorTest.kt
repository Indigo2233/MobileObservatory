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

        val edge = PlanetCorrectionTrend(2)
        assertTrue(edge.converging(300.0, 300.0, moved = true))
        assertFalse(edge.converging(300.0, 300.0, moved = true))
    }

    private class Rig(val time: TestScope, val selected: PlanetTrackingMode) {
        var x = 64.0
        var y = 48.0
        var visible = true
        var recording = false
        var readoutAgeMs = 0L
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
            val output = coordinator.onFrame(FrameData(bytes, 128, 96, PixelFormat.MONO8, ++id, id * 40),
                null, recording, 10000L, readoutAgeMs)
            time.runCurrent()
            time.advanceTimeBy(40)
            return output
        }

        fun calibrate() {
            coordinator.configure(selected, .5)
            repeat(5) { frame() }
            coordinator.arm()
            for (i in 0..2000) {
                frame()
                if (coordinator.ui.value.phase == PlanetPhase.READY) return
                assertNotEquals(coordinator.ui.value.detail, PlanetPhase.FAILED, coordinator.ui.value.phase)
            }
            fail("Calibration failed to finish")
        }
    }

    @Test fun edgeBlocksTriggerFrameUntilTheDiskIsStableAcrossTheField() = runTest {
        val r = Rig(this, PlanetTrackingMode.EDGE)
        r.calibrate()
        r.recording = true
        assertFalse(r.frame().pause)
        var firstHeld: PlanetCaptureFrame
        do {
            r.x += 1.0
            firstHeld = r.frame()
        } while (!firstHeld.pause && r.x < 107)
        assertTrue(firstHeld.pause)
        assertEquals(PlanetPhase.RETURNING, r.coordinator.ui.value.phase)
        // Completed frames can sit in an SDK queue before they reach the camera callback.
        r.readoutAgeMs = 350
        var output = firstHeld
        repeat(350) { if (output.pause) output = r.frame() }
        assertFalse(r.coordinator.ui.value.detail, output.pause)
        assertTrue(r.x < 54)
        assertEquals(64, output.crop!!.width)
        assertTrue(r.gatesAtPulse.isNotEmpty() && r.gatesAtPulse.all { it })
        assertTrue(r.time.testScheduler.currentTime - r.lastPulseEnd >= r.readoutAgeMs + 180 + 10)
        r.coordinator.recordingStopped()
    }

    @Test fun continuousKeepsWritingDuringPulsesAndHoldsOnTargetLoss() = runTest {
        val r = Rig(this, PlanetTrackingMode.CONTINUOUS)
        r.calibrate()
        r.recording = true
        repeat(12) { r.x += 1; r.frame() }
        repeat(65) { r.frame() }
        assertTrue(r.gatesAtPulse.isNotEmpty() && r.gatesAtPulse.none { it })
        r.visible = false
        assertTrue(r.frame().pause)
        repeat(80) { r.frame() }
        assertEquals(PlanetPhase.FAILED, r.coordinator.ui.value.phase)
        val count = r.gatesAtPulse.size
        r.visible = true
        repeat(24) { assertTrue(r.frame().pause) }
        assertEquals(count, r.gatesAtPulse.size)
        r.coordinator.reset()
    }
}
