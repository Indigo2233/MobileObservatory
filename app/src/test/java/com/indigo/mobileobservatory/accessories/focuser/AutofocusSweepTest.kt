package com.indigo.mobileobservatory.accessories.focuser

import com.indigo.mobileobservatory.camera.CameraCfaLayout
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AutofocusSweepTest {
    @Test
    fun sweepFitsSubstepMinimumAndVerifiesBeforeCompleting() = runTest {
        var position = 1200
        val moves = mutableListOf<Int>()
        val states = mutableListOf<AutofocusProgress>()
        val result = runAutofocusSweep(position, 0..3000, AutofocusSettings(stepSize = 50, framesPerPosition = 2),
            move = { position = it; moves += it },
            measureFrame = { reading(position, 1232) },
            publish = states::add)
        assertEquals(AutofocusPhase.COMPLETE, result.phase)
        assertEquals(1232, result.target)
        assertEquals(listOf(1450, 1400, 1350), moves.take(3))
        assertEquals(listOf(1282, 1232), moves.takeLast(2))
        assertTrue(result.validation!!.hfr < result.baseline!!.hfr)
        assertTrue(states.any { it.phase == AutofocusPhase.VERIFY && it.validation == null })
    }

    @Test
    fun sweepExtendsUntilTheMinimumIsBracketedAndStaysInsideTravel() = runTest {
        var position = 500
        val result = runAutofocusSweep(position, 100..1000, AutofocusSettings(stepSize = 30, offsetSteps = 2),
            move = { assertTrue(it in 100..1000); position = it },
            measureFrame = { reading(position, 575) },
            publish = {})
        assertTrue(result.plannedPositions > 5)
        assertEquals(575, result.target)
        assertEquals(emptyList<Int>(), autofocusPositions(Int.MAX_VALUE, 0..1000, 25, 4))
    }

    @Test
    fun fitRejectsMonotonicFlatAndUnreliableData() {
        for (hfr in listOf(listOf(1.0, 1.3, 1.6, 1.9, 2.2), List(5) { 2.0 }, listOf(3.0, 1.0, 3.0, 1.0, 3.0))) {
            assertNull(fitFocusCurve(hfr.mapIndexed { i, value -> FocusSample(i, FocusMeasurement(value, 0.1, 8)) }))
        }
    }

    @Test
    fun verificationRejectsWorseFocusEvenWithAValidFit() = runTest {
        var position = 1000
        var verifying = false
        val error = try {
            runAutofocusSweep(position, 0..2000, AutofocusSettings(), { position = it },
                { if (verifying) FocusMeasurement(4.0, 0.1, 8) else reading(position, 1020) },
                { verifying = it.phase == AutofocusPhase.VERIFY })
            null
        } catch (failure: AutofocusFailure) { failure.issue }
        assertEquals(AutofocusIssue.VALIDATION, error)
    }

    @Test
    fun nativeScaleMultiStarHfrRejectsClippedStarsAndHotPixels() {
        val size = 192
        fun frame(sigma: Double, withStars: Boolean): CameraCfaLayout.Snapshot {
            val data = ByteArray(size * size) { i ->
                val x = i % size
                val y = i / size
                val dx = x % 48 - 24
                val dy = y % 48 - 24
                val peak = if (x / 48 == 0 && y / 48 == 0) 420 else 155
                val signal = if (withStars) peak * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma)) else 0.0
                if (withStars && x == 5 && y == 5) 255.toByte() else (12 + signal).roundToInt().coerceAtMost(255).toByte()
            }
            return CameraCfaLayout.Snapshot(FrameData(data, size, size, PixelFormat.MONO8, 1, 0), null)
        }
        val meter = AutofocusMeter()
        assertNull(meter.measure(frame(2.0, false)) {})
        val narrow = checkNotNull(meter.measure(frame(2.0, true)) {})
        val broad = checkNotNull(meter.measure(frame(4.0, true)) {})
        assertEquals(15, narrow.stars)
        assertEquals(2.35, narrow.hfr, 0.35)
        assertTrue(broad.hfr > narrow.hfr * 1.6)
    }

    private fun reading(position: Int, optimum: Int): FocusMeasurement {
        val x = (position - optimum) / 100.0
        return FocusMeasurement(2.0 + 0.4 * x * x, 0.1, 9)
    }
}
