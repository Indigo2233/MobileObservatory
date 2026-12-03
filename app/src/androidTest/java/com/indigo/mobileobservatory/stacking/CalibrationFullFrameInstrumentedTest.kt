package com.indigo.mobileobservatory.stacking

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.recording.FITSWriter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalibrationFullFrameInstrumentedTest {
    @Test fun fits3536SquareBuildsFullSensorBiasAndFlatForACroppedBayerLight() {
        val side = 3536
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "fits-3536-${System.nanoTime()}")
        assertTrue(dir.mkdir())
        fun capture(type: String, left: Int, right: Int): File {
            val bytes = ByteArray(side * side * 2)
            for (y in 0 until side) for (x in 0 until side) {
                val i = (y * side + x) * 2
                val code = if (x < side / 2) left else right
                bytes[i] = code.toByte()
                bytes[i + 1] = (code ushr 8).toByte()
            }
            return File(dir, "$type.fit").also {
                FITSWriter().write(it, FrameData(bytes, side, side, PixelFormat.BAYER_RG16, 0, 0),
                    2f, 20f, imageType = type)
            }
        }
        try {
            val budget = StackMemoryBudget.forHeap(256L * 1024 * 1024)
            val biasFile = capture("BIAS", 4096, 4096)
            val flatFile = capture("FLAT", 10096, 22096)
            val light = capture("LIGHT", 8096, 16096)
            val b = FitsCalibrationInput.build(CalibrationType.BIAS, listOf(biasFile), "bias", null, budget, {}, { _, _ -> })
            val f = FitsCalibrationInput.build(CalibrationType.FLAT, listOf(flatFile), "flat", b, budget - b.heapBytes, {}, { _, _ -> })
            val roi = PixelRoi(side / 2 - 81, 1321, 160, 144)
            FitsSequenceStackSource(light, listOf(light), "3536", DemosaicAlgorithm.BILINEAR, roi, 2, StackTarget.DEEP_SKY,
                CalibrationSelection(bias = b, flat = f)) {}.use { source ->
                val corrected = source.readFrame(0)
                assertEquals(80, corrected.width)
                assertTrue(corrected.pixels.all { kotlin.math.abs(it - 8000f / 65535f) < 1e-6f })
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun fullFrameFlatBiasAndDarkFitInTheMeasuredLargeHeapBudget() {
        val geometry = CalibrationGeometry(3536, 3536, "RGGB", 16)
        val heapLimit = Runtime.getRuntime().maxMemory()
        val budget = StackMemoryBudget.forHeap(heapLimit)
        val capture = CalibrationCapture("IMX585", 120_000_000.0, 100.0, 0.0, 0, 0, 1, "L", "RAW", -10.0)
        val residentBias = geometry.sampleCount * 4L
        val residentDark = geometry.sampleCount * 4L
        val available = budget - residentBias - residentDark
        val estimate = CalibrationBuilder.estimatedBuildBytes(geometry, withSampleCounts = true)

        assertTrue("heap=$heapLimit budget=$budget available=$available estimate=$estimate",
            available >= estimate)
        val flat = CalibrationBuilder.build(CalibrationType.FLAT, geometry, capture, 2,
            { frame ->
                LinearImage(geometry.width, geometry.height, 1,
                    FloatArray(geometry.sampleCount) { index ->
                        0.1f + 0.01f * ((index + frame) % 7)
                    })
            },
            bias = CalibrationMaster(CalibrationDescriptor(
                "bias", "bias", CalibrationType.BIAS, geometry, capture, "bias", 1, 1
            ), FloatArray(geometry.sampleCount) { 0.05f }),
            memoryBudgetBytes = available)

        assertEquals(CalibrationType.FLAT, flat.descriptor.type)
        assertEquals(2, flat.descriptor.frameCount)
    }
}
