package com.indigo.mobileobservatory.stacking

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.recording.FITSWriter
import com.indigo.mobileobservatory.util.FitsHeaderParser
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FitsDeepSkyCalibrationTest {
    @get:Rule val folder = TemporaryFolder()
    private val width = 160
    private val height = 96

    private fun frame(name: String, type: String, exposure: Float = 5f, format: PixelFormat = PixelFormat.MONO16,
                      code: (Int, Int) -> Int): File {
        val file = folder.newFile("$name.fits")
        val bytes = ByteArray(width * height * 2)
        for (y in 0 until height) for (x in 0 until width) {
            val offset = (y * width + x) * 2
            val value = code(x, y)
            bytes[offset] = value.toByte()
            bytes[offset + 1] = (value ushr 8).toByte()
        }
        FITSWriter().write(file, FrameData(bytes, width, height, format, 0, 0), exposure, 100f,
            cameraName = "Fixture", imageType = type)
        return file
    }

    private fun card(file: File, key: String, value: String) {
        RandomAccessFile(file, "rw").use { raf ->
            val end = FitsHeaderParser.read(raf).dataOffset
            raf.seek(0)
            while (raf.filePointer < end) {
                val pos = raf.filePointer
                val bytes = ByteArray(80)
                raf.readFully(bytes)
                val previous = String(bytes, Charsets.US_ASCII).take(8).trim()
                if (previous == key || previous == "END") {
                    raf.seek(pos)
                    raf.writeBytes((key.padEnd(8) + "= " + value).padEnd(80))
                    if (previous == "END") raf.writeBytes("END".padEnd(80))
                    return
                }
            }
            error("missing END")
        }
    }

    private fun master(type: CalibrationType, vararg frames: File, bias: CalibrationMaster? = null): CalibrationMaster =
        FitsCalibrationInput.build(type, frames.toList(), type.name, bias, 16L * 1024 * 1024, {}, { _, _ -> })

    private fun source(files: List<File>, selected: CalibrationSelection = CalibrationSelection(), roi: PixelRoi? = null,
                       bin: Int = 1) = FitsSequenceStackSource(files.first(), files, "test", DemosaicAlgorithm.BILINEAR,
        roi, bin, StackTarget.DEEP_SKY, selected) {}

    @Test fun everySubsetCorrectsExactlyTheSelectedSignalsIncludingNoMasters() {
        fun response(x: Int) = if (x < width / 2) 0.5 else 1.5
        val light = frame("light", "LIGHT") { x, _ -> (1600 + 8000 * response(x)).toInt() }
        val bias = master(CalibrationType.BIAS, frame("bias1", "BIAS", .01f) { _, _ -> 900 },
            frame("bias2", "BIAS", .01f) { _, _ -> 1100 })
        val dark = master(CalibrationType.DARK, frame("dark", "DARK") { _, _ -> 1600 })
        val flat = frame("flat", "FLAT", .1f) { x, _ -> (1000 + 12000 * response(x)).toInt() }
        for (mask in 0..7) {
            val b = bias.takeIf { mask and 1 != 0 }
            val d = dark.takeIf { mask and 2 != 0 }
            val f = if (mask and 4 != 0) master(CalibrationType.FLAT, flat, bias = b) else null
            val selected = CalibrationSelection(b, d, f)
            source(listOf(light), selected).use { reader ->
                val image = reader.readFrame(0)
                for (x in listOf(0, width / 2 - 1, width / 2, width - 1)) {
                    val subtraction = if (d != null) 1600 else if (b != null) 1000 else 0
                    val gain = if (f == null) 1.0 else if (b != null) response(x) else (1000 + 12000 * response(x)) / 13000
                    val expected = (1600 + 8000 * response(x) - subtraction) / gain / 65535
                    assertEquals("mask=$mask x=$x", expected, image.pixels[(height - 1) * width + x].toDouble(), 1e-6)
                }
                assertEquals((mask != 0).toString(), reader.calibrationMetadata()["calibrated"])
                assertEquals(mask != 0, reader.plan.calibrated)
            }
        }
    }

    @Test fun oddCropAndSoftwareBinUseOriginalBayerCoordinatesBeforeDemosaic() {
        fun clean(x: Int, y: Int) = 2000 + x * 7 + y * 3 + (x % 2) * 1200 + (y % 2) * 2300
        fun offset(x: Int, y: Int) = 100 + x * 2 + y * 5
        val fmt = PixelFormat.BAYER_RG16
        val ideal = frame("ideal", "LIGHT", format = fmt, code = ::clean)
        val light = frame("light", "LIGHT", format = fmt) { x, y -> clean(x, y) + offset(x, y) }
        val b = frame("bias", "BIAS", format = fmt, code = ::offset)
        listOf(ideal, light, b).forEach { card(it, "XBAYROFF", "1") }
        val selected = CalibrationSelection(bias = master(CalibrationType.BIAS, b))
        assertEquals("GRBG", selected.bias!!.descriptor.geometry.layout)
        val roi = PixelRoi(3, 5, 146, 82)
        val corrected = source(listOf(light), selected, roi, 2).use { it.readFrame(0) }
        val expected = source(listOf(ideal), roi = roi, bin = 2).use { it.readFrame(0) }
        assertEquals(3, corrected.channels)
        assertArrayEquals(expected.pixels, corrected.pixels, 2e-7f)
    }

    @Test fun rejectsWrongRoleChangedDarkExposureGainAndMosaicEvenOnLaterFrames() {
        val dark = frame("d", "Dark Frame") { _, _ -> 500 }
        val different = frame("d2", "DARK", 8f) { _, _ -> 500 }
        val light = frame("l", "Light Frame") { _, _ -> 2000 }
        val longer = frame("l2", "LIGHT", 8f) { _, _ -> 2000 }
        val selected = CalibrationSelection(dark = master(CalibrationType.DARK, dark))
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            master(CalibrationType.DARK, dark, different)
        }.message!!.contains("exposureUs"))
        source(listOf(light, longer), selected).use { s ->
            s.readFrame(0)
            assertTrue(assertThrows(IllegalArgumentException::class.java) { s.readFrame(1) }.message!!.contains("exposureUs"))
        }
        assertEquals("calibration_fits_type:FLAT", assertThrows(IllegalArgumentException::class.java) {
            master(CalibrationType.FLAT, light)
        }.message)
        card(light, "GAIN", "150")
        assertTrue(assertThrows(IllegalArgumentException::class.java) { source(listOf(light), selected).use { it.readFrame(0) } }
            .message!!.contains("gain"))
        card(light, "BAYERPAT", "'BGGR'")
        assertEquals("calibration_geometry_mismatch", assertThrows(IllegalArgumentException::class.java) {
            source(listOf(light), selected).use { it.readFrame(0) }
        }.message)
    }

    @Test fun calibratedFloatLightCanStackWithoutApplyingCalibrationTwice() {
        val light = File(folder.root, "processed.fits")
        StackFitsWriter.write(light, LinearImage(width, height, 1, FloatArray(width * height) { -.02f }),
            mapOf("calibrated" to "true"))
        source(listOf(light)).use { assertEquals(-.02f, it.readFrame(0).pixels.first(), 0f) }
        val b = master(CalibrationType.BIAS, frame("b", "BIAS") { _, _ -> 100 })
        assertEquals("calibration_fits_raw", assertThrows(IllegalArgumentException::class.java) {
            source(listOf(light), CalibrationSelection(bias = b)).use { it.readFrame(0) }
        }.message)
    }

    @Test fun readyMadeFloatFlatKeepsItsUnitResponseAndDoesNotSubtractBiasAgain() {
        val flat = File(folder.root, "master.fit")
        StackFitsWriter.write(flat, LinearImage(width, height, 1, FloatArray(width * height) {
            when (it % 4) { 0 -> .5f; 1 -> 1.5f; else -> 1f }
        }))
        card(flat, "IMAGETYP", "'Master Flat'")
        val b = master(CalibrationType.BIAS, frame("b", "BIAS") { _, _ -> 3000 })
        val f = master(CalibrationType.FLAT, flat, bias = b)
        assertNull(f.descriptor.biasId)
        assertArrayEquals(floatArrayOf(.5f, 1.5f, 1f, 1f), f.imageCopy().pixels.take(4).toFloatArray(), 1e-6f)
        val light = frame("light", "LIGHT") { _, _ -> 6000 }
        source(listOf(light), CalibrationSelection(bias = b, flat = f)).use {
            assertEquals(6000f / 65535f, it.readFrame(0).pixels.first(), 1e-6f)
        }
    }
}
