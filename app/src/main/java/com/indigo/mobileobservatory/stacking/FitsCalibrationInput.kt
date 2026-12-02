package com.indigo.mobileobservatory.stacking

import com.indigo.mobileobservatory.util.FitsHeader
import com.indigo.mobileobservatory.util.FitsHeaderParser
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** The light decoder and master builder both operate in the original FITS sensor coordinates. */
internal object FitsCalibrationInput {
    fun capture(header: FitsHeader): CalibrationCapture {
        val binX = header.intValue("XBINNING")
        val binY = header.intValue("YBINNING")
        return CalibrationCapture(
            camera = header["INSTRUME"],
            exposureUs = FitsSensorReader.exposure(header).takeIf { it > 0 }?.times(1_000_000),
            gain = header.doubleValue("GAIN"), offset = header.doubleValue("OFFSET"),
            roiX = header.intValue("XORGSUBF"), roiY = header.intValue("YORGSUBF"),
            hardwareBin = binX, filter = header["FILTER"],
            readout = header["READOUTM"] ?: header["READMODE"], temperatureC = header.doubleValue("CCD-TEMP"),
            hardwareBinY = binY, iso = header.intValue("ISOSPEED"),
            rowOrder = header["ROWORDER"]?.trim()?.uppercase()
        )
    }

    private fun frameLabel(header: FitsHeader) = (header["IMAGETYP"] ?: header["FRAME"]).orEmpty()
        .trim().uppercase().replace('_', ' ').replace('-', ' ')

    private fun imageType(header: FitsHeader): String? {
        val label = frameLabel(header).replace("MASTER", "").trim()
        return when {
            label.contains("DARKFLAT") || label.contains("FLATDARK") ||
                label.contains("DARK FLAT") || label.contains("FLAT DARK") -> "PROCESSED"
            label.startsWith("BIAS") || label.startsWith("OFFSET") -> "BIAS"
            label.startsWith("DARK") -> "DARK"
            label.startsWith("FLAT") -> "FLAT"
            label.startsWith("LIGHT") || label == "OBJECT" -> "LIGHT"
            else -> null
        }
    }

    private fun checkRaw(header: FitsHeader) {
        val status = header["CALSTAT"]?.trim()?.uppercase().orEmpty()
        require(status in setOf("", "NONE", "RAW", "UNCALIBRATED") && header["CALIBRAT"] != "T" && imageType(header) != "PROCESSED") {
            "calibration_fits_raw"
        }
    }

    fun validateLight(header: FitsHeader, geometry: CalibrationGeometry, selected: CalibrationSelection): CalibrationCapture {
        checkRaw(header)
        require((header.longValue("NCOMBINE") ?: 1L) <= 1L) { "calibration_fits_raw" }
        require(!frameLabel(header).contains("MASTER") && imageType(header).let { it == null || it == "LIGHT" }) {
            "calibration_fits_light"
        }
        return capture(header).also { selected.validate(geometry, it) }
    }

    fun build(type: CalibrationType, files: List<File>, name: String, bias: CalibrationMaster?,
              budget: Long, checkCancelled: () -> Unit, progress: (Long, Long) -> Unit): CalibrationMaster {
        require(files.isNotEmpty()) { "stack_fits_empty" }
        val header = FitsHeaderParser.read(files.first())
        val preparedFlat = type == CalibrationType.FLAT && frameLabel(header).contains("MASTER") && imageType(header) == "FLAT"
        val layout = FitsSensorReader.Layout(header)
        val firstCapture = capture(header)
        val geometry = layout.geometry
        val region = PixelRoi(0, 0, layout.width, layout.height)
        val reader = FitsSensorReader(layout, checkCancelled)
        val unknown = unknownCaptureFields(type, firstCapture)
        // Allocate the reusable frame only after the builder has admitted the working set.
        val samples by lazy { FloatArray(geometry.sampleCount) }
        val identity = MessageDigest.getInstance("SHA-256")
        val signatures = files.map { file ->
            checkCancelled()
            CalibrationCoordinator.sourceIdentity(file, checkCancelled).also { identity.update(it.toByteArray()) }
        }
        val source = "fits-sha256:" + identity.digest().joinToString("") { "%02x".format(it) }
        val master = CalibrationBuilder.build(type, geometry, firstCapture, files.size.toLong(), { index ->
            val file = files[index.toInt()]
            RandomAccessFile(file, "r").use { input ->
                val frame = FitsHeaderParser.read(input)
                if (!preparedFlat) checkRaw(frame)
                require(!frameLabel(frame).contains("MASTER") || files.size == 1) { "calibration_fits_single_master" }
                require(imageType(frame).let { it == null || it == type.name }) { "calibration_fits_type:${type.name}" }
                require(FitsSensorReader.Layout(frame) == layout) { "stack_fits_layout" }
                require(layout.dataBytes <= input.length() - frame.dataOffset) { "stack_fits_invalid" }
                val settings = capture(frame)
                val (mismatched, missing) = captureIssues(type, firstCapture, settings)
                require(mismatched.isEmpty() && missing == unknown && unknownCaptureFields(type, settings) == unknown) {
                    "calibration_settings_mismatch: ${type.name} ${mismatched.joinToString()}"
                }
                reader.readTile(input, frame.dataOffset, region, null, samples, relativeFlat = preparedFlat)
            }
        }, name = name, sourceIdentity = source, bias = if (preparedFlat) null else bias, memoryBudgetBytes = budget,
            cancelCheck = checkCancelled, progress = progress, reusableFitsInput = true, preparedFlat = preparedFlat)
        files.forEachIndexed { i, file ->
            require(CalibrationCoordinator.sourceIdentity(file, checkCancelled) == signatures[i]) { "source_changed" }
        }
        return master
    }
}
