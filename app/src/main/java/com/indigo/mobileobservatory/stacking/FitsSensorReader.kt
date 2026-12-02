package com.indigo.mobileobservatory.stacking

import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.util.FitsHeader
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Shared physical-sample reader for light tiles and raw calibration frames. */
internal class FitsSensorReader(val layout: Layout, private val checkCancelled: () -> Unit) {
    private var row = ByteArray(0)
    private var bandBytes = ByteArray(0)

    fun readBand(input: RandomAccessFile, offset: Long, band: PixelRoi) {
        val stride = Math.multiplyExact(band.width, layout.bytes)
        val length = Math.multiplyExact(stride, Math.multiplyExact(band.height, layout.planes))
        if (bandBytes.size != length) bandBytes = ByteArray(length)
        for (plane in 0 until layout.planes) for (y in 0 until band.height) {
            checkCancelled()
            val first = ((plane.toLong() * layout.height + band.top + y) * layout.width + band.left)
            input.seek(offset + first * layout.bytes)
            input.readFully(bandBytes, (plane * band.height + y) * stride, stride)
        }
    }

    fun readTile(input: RandomAccessFile, offset: Long, region: PixelRoi, band: PixelRoi?, sensor: FloatArray,
                 relativeFlat: Boolean = false): LinearImage {
        require(relativeFlat || layout.bitpix != -32 || !layout.floatAdu || layout.validBits in 1..32) { "stack_fits_float_scale" }
        val length = region.width * layout.bytes
        if (band == null && row.size != length) row = ByteArray(length)
        val buffer = ByteBuffer.wrap(if (band == null) row else bandBytes)
        val samples = region.width * region.height * layout.planes
        require(sensor.size == samples) { "calibration_geometry_mismatch" }
        for (plane in 0 until layout.planes) for (y in 0 until region.height) {
            checkCancelled()
            if (band == null) {
                val first = ((plane.toLong() * layout.height + region.top + y) * layout.width + region.left)
                input.seek(offset + first * layout.bytes)
                input.readFully(row)
                buffer.rewind()
            } else {
                val start = ((plane * band.height + region.top - band.top + y) * band.width + region.left - band.left)
                buffer.position(start * layout.bytes)
            }
            for (x in 0 until region.width) {
                val raw = when (layout.bitpix) {
                    8 -> (buffer.get().toInt() and 255).toDouble()
                    16 -> buffer.short.toDouble()
                    32 -> buffer.int.toDouble()
                    else -> buffer.float.toDouble()
                }
                val value = ((raw * layout.scale + layout.zero) / layout.white).toFloat()
                require(value.isFinite()) { "stack_fits_invalid" }
                require(layout.bitpix != -32 || relativeFlat || layout.normalizedFloat || value in -1f..1f) { "stack_fits_float_scale" }
                sensor[(y * region.width + x) * layout.planes + plane] = value
            }
        }
        return LinearImage(region.width, region.height, layout.planes, sensor)
    }

    data class Layout(
        val width: Int, val height: Int, val planes: Int, val bitpix: Int, val validBits: Int,
        val scale: Double, val zero: Double, val format: PixelFormat, val xPhase: Int, val yPhase: Int,
        val normalizedFloat: Boolean, val floatAdu: Boolean
    ) {
        constructor(header: FitsHeader) : this(
            header.intValue("NAXIS1") ?: 0, header.intValue("NAXIS2") ?: 0,
            if (header["NAXIS"] == "3") header.intValue("NAXIS3") ?: 0 else 1,
            header.intValue("BITPIX") ?: 0, header.intValue("VALIDBIT") ?: header.intValue("BITDEPTH") ?: 0,
            header.doubleValue("BSCALE") ?: 1.0, header.doubleValue("BZERO") ?: 0.0,
            format(header), (header.intValue("XBAYROFF") ?: 0) and 1, (header.intValue("YBAYROFF") ?: 0) and 1,
            header["BUNIT"]?.equals("normalized linear", true) == true,
            header["BUNIT"]?.trim()?.uppercase() in setOf("ADU", "COUNT", "COUNTS")
        ) {
            require(header["SIMPLE"] == "T" && (header.intValue("NAXIS") ?: 0) in 2..3) { "stack_fits_invalid" }
            require(header["EDITED"] != "T") { "stack_fits_display_only" }
        }
        init {
            require(width > 0 && height > 0 && (planes == 1 || planes == 3) &&
                bitpix in listOf(8, 16, 32, -32) && scale.isFinite() && scale != 0.0 && zero.isFinite()) { "stack_fits_invalid" }
        }
        val bytes = kotlin.math.abs(bitpix) / 8
        val dataBytes = Math.multiplyExact(width.toLong() * height, (planes * bytes).toLong())
        private val sensorBits = if (bitpix == -32) validBits.takeIf { it in 1..32 } ?: 0 else {
            val bits = validBits.takeIf { it in 1..bitpix } ?: bitpix
            if (bitpix > 8 && zero == 0.0 && bits == bitpix) bits - 1 else bits
        }
        val white = when {
            bitpix != -32 -> ((1L shl sensorBits) - 1) * kotlin.math.abs(scale)
            floatAdu && sensorBits > 0 -> ((1L shl sensorBits) - 1).toDouble()
            else -> 1.0
        }
        val geometry by lazy { CalibrationGeometry.from(width, height, format,
            PixelTraits(validBits = sensorBits, roiX = xPhase, roiY = yPhase, bayerPatternAtOutput = false)) }
    }

    companion object {
        fun exposure(header: FitsHeader): Double =
            sequenceOf(header.doubleValue("EXPTIME"), header.doubleValue("EXPOSURE"))
                .filterNotNull().firstOrNull { it.isFinite() && it > 0.0 } ?: 0.0

        private fun format(header: FitsHeader): PixelFormat {
            val eightBit = header["BITPIX"] == "8"
            val pattern = header["BAYERPAT"]?.trim()?.uppercase()
            if (header["NAXIS"] == "3" && header["NAXIS3"] == "3") {
                require(pattern.isNullOrEmpty()) { "stack_fits_invalid" }
                return if (eightBit) PixelFormat.RGB24 else PixelFormat.RGB48
            }
            val prefix = when (pattern) {
                null, "" -> "MONO"
                "RGGB" -> "BAYER_RG"
                "GRBG" -> "BAYER_GR"
                "GBRG" -> "BAYER_GB"
                "BGGR" -> "BAYER_BG"
                else -> error("stack_fits_invalid")
            }
            return PixelFormat.valueOf(prefix + if (eightBit) "8" else "16")
        }
    }
}
