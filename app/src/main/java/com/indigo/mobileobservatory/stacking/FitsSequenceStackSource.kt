package com.indigo.mobileobservatory.stacking

import android.graphics.Bitmap
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.media.MediaImageEditing
import com.indigo.mobileobservatory.recording.MediaLibrary
import com.indigo.mobileobservatory.util.FitsHeaderParser
import java.io.File
import java.io.RandomAccessFile
import org.json.JSONArray

internal interface OfflineStackSource : BufferedPlanetaryFrameSource {
    val info: StackSourceInfo
    val calibration: CalibrationSelection
    val plan: OfflineRegionPlan
    val algorithm: DemosaicAlgorithm get() = plan.algorithm
    val interpretation: SerCfaInterpretation get() = SerCfaInterpretation.AUTO
    val processingOverheadBytes: Long get() = plan.overheadBytes
    val demosaicScratchBytes: Long get() = plan.demosaicScratchBytes
    val inputFormat: String
    val exposureSource: String
    override val width get() = plan.width
    override val height get() = plan.height
    override val channels get() = plan.channels
    override val frameCount get() = info.frames
    override val physicalEdges get() = PlanetaryImageEdges(plan.region.left == 0, plan.region.top == 0,
        plan.region.right == info.width, plan.region.bottom == info.height)
    fun calibrationMetadata(): Map<String, String>
}

internal fun File.isFitsImage(): Boolean = extension.equals("fit", true) || extension.equals("fits", true)

internal fun fitsSequenceMembers(directory: File): List<File> = directory.listFiles().orEmpty()
    .filter { it.isFitsImage() && MediaLibrary.describe(it) != null }
    .sortedWith(compareBy<File> { it.name.lowercase() }.thenBy { it.name })

internal fun previewFitsFrame(file: File, checkCancelled: () -> Unit = {}): Bitmap =
    MediaImageEditing.previewFitsFrame(file, checkCancelled)

/** Reads physical linear samples directly from uncompressed FITS, with one reusable native tile. */
internal class FitsSequenceStackSource(
    file: File,
    private val frames: List<File>,
    identity: String,
    algorithm: DemosaicAlgorithm,
    region: PixelRoi?,
    softwareBin: Int,
    target: StackTarget,
    override val calibration: CalibrationSelection = CalibrationSelection(),
    private val checkCancelled: () -> Unit
) : OfflineStackSource {
    private val layout = FitsSensorReader.Layout(FitsHeaderParser.read(frames.first()))
    private val reader = FitsSensorReader(layout, checkCancelled)
    private val correction = CalibrationSelection.Workspace()
    private val unknownSettings = linkedSetOf<String>()
    override val plan = OfflineRegionPlan(layout.width, layout.height, layout.format,
        region ?: PixelRoi(0, 0, layout.width, layout.height), algorithm, target, softwareBin, calibration.heapBytes, calibration.enabled)
    override val inputFormat get() = "FITS BITPIX=${layout.bitpix}"
    override val exposureSource get() = "fits_exptime_or_exposure"
    override val info = StackSourceInfo(file, layout.width, layout.height, channels, kotlin.math.abs(layout.bitpix),
        frames.size.toLong(), identity, isBayer = layout.format.isBayer, effectiveLayout = layout.format.name,
        decodingIdentity = "$identity|${plan.region}|bin=$softwareBin|demosaic=$algorithm",
        canOverrideCfa = false, fitsFiles = frames, sensorFormat = layout.format)
    private val demosaic = DdfapdDemosaicer.Workspace()
    private var sensor = FloatArray(0)
    private var rgb = FloatArray(0)
    private var lastIndex = -1L
    private var lastExposure = 0.0

    override fun readFrame(index: Long): LinearImage {
        require(width >= 12 && height >= 12 && width.toLong() * height <= LinearImage.MAX_PIXELS) { "processing_size" }
        return readFrameInto(index, FloatArray(width * height * channels))
    }
    override fun readFrameInto(index: Long, destination: FloatArray) = decode(index, destination, false)
    override fun readLuminanceInto(index: Long, destination: FloatArray) = decode(index, destination, true)
    override fun exposureSeconds(index: Long): Double =
        if (index == lastIndex) lastExposure else FitsSensorReader.exposure(FitsHeaderParser.read(frames[index.toInt()]))

    private fun decode(index: Long, destination: FloatArray, luminance: Boolean): LinearImage {
        require(index in 0 until frameCount)
        val count = if (luminance) 1 else channels
        require(width >= 12 && height >= 12 && width.toLong() * height <= LinearImage.MAX_PIXELS &&
            destination.size.toLong() == width.toLong() * height * count) { "processing_size" }
        checkCancelled()
        RandomAccessFile(frames[index.toInt()], "r").use { input ->
            val header = FitsHeaderParser.read(input)
            val frame = FitsSensorReader.Layout(header)
            require(frame == layout) { "stack_fits_layout" }
            require(frame.dataBytes <= input.length() - header.dataOffset) { "stack_fits_invalid" }
            val capture = if (calibration.enabled) {
                FitsCalibrationInput.validateLight(header, layout.geometry, calibration).also {
                    unknownSettings += calibration.unknownWarnings(layout.geometry, it)
                }
            } else null
            val bin = plan.softwareBin
            for (y in 0 until height step OfflineRegionPlan.TILE) {
                // Integer capture frames share the planner's native band budget.
                val band = if (layout.bytes <= 2) plan.bandRegion(y) else null
                if (band != null) reader.readBand(input, header.dataOffset, band)
                for (x in 0 until width step OfflineRegionPlan.TILE) {
                    val tileWidth = minOf(OfflineRegionPlan.TILE, width - x)
                    val tileHeight = minOf(OfflineRegionPlan.TILE, height - y)
                    val tile = PixelRoi(plan.region.left + x * bin, plan.region.top + y * bin,
                        tileWidth * bin, tileHeight * bin)
                    val read = plan.readRegion(tile)
                    val samples = read.width * read.height * layout.planes
                    if (sensor.size != samples) sensor = FloatArray(samples)
                    val tileSamples = reader.readTile(input, header.dataOffset, read, band, sensor)
                    val raw = if (capture == null) tileSamples else calibration.applyValidatedRegion(
                        tileSamples, layout.geometry, read, correction, checkCancelled)
                    val linear = if (layout.format.isBayer) {
                        if (rgb.size != read.width * read.height * 3) rgb = FloatArray(read.width * read.height * 3)
                        LinearPixelDecoder.demosaicSensorInto(raw, layout.format, algorithm, rgb, demosaic,
                            PixelTraits(roiX = read.left + layout.xPhase, roiY = read.top + layout.yPhase,
                                bayerPatternAtOutput = false), checkCancelled)
                    } else raw
                    for (dy in 0 until tileHeight) {
                        checkCancelled()
                        for (dx in 0 until tileWidth) {
                            val output = ((y + dy) * width + x + dx) * count
                            var gray = 0f
                            for (channel in 0 until channels) {
                                var sum = 0.0
                                for (by in 0 until bin) for (bx in 0 until bin) {
                                    val sx = tile.left - read.left + dx * bin + bx
                                    val sy = tile.top - read.top + dy * bin + by
                                    sum += linear.pixels[(sy * read.width + sx) * channels + channel]
                                }
                                val value = (sum / (bin * bin)).toFloat()
                                if (!luminance) destination[output + channel] = value
                                else gray += when (channels) {
                                    1 -> value
                                    else -> when (channel) { 0 -> value * .2126f; 1 -> value * .7152f; else -> value * .0722f }
                                }
                            }
                            if (luminance) destination[output] = gray
                        }
                    }
                }
            }
            lastIndex = index
            lastExposure = FitsSensorReader.exposure(header)
        }
        return LinearImage(width, height, count, destination)
    }

    override fun calibrationMetadata() = calibration.metadata() + mapOf(
        "sourceWidth" to info.width.toString(), "sourceHeight" to info.height.toString(),
        "sourceRegion" to JSONArray(listOf(plan.region.left, plan.region.top, plan.region.width, plan.region.height)).toString(),
        "softwareBin" to plan.softwareBin.toString(), "processingDomain" to "linear_fits_calibrate_demosaic_then_bin",
        "calibrationEnabled" to calibration.enabled.toString(), "calibrationWorkingBytes" to plan.calibrationOverheadBytes.toString(),
        "calibrationUnknownSettings" to JSONArray(unknownSettings.toList()).toString()
    )

    override fun close() { demosaic.release(); correction.release() }
}
