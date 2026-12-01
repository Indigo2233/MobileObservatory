package com.indigo.mobileobservatory.camera

import android.graphics.Bitmap
import android.util.AtomicFile
import com.indigo.mobileobservatory.util.FileLogger
import com.indigo.mobileobservatory.util.BayerDemosaic
import com.indigo.mobileobservatory.util.ImageUtils
import com.indigo.mobileobservatory.util.Lp700PreviewMapping
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.stacking.SampleAlignment
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class HistogramData(
    val bins: IntArray,
    val maxCount: Int,
    val totalPixels: Int,
    val blackPoint: Int,
    val whitePoint: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramData) return false
        return bins.contentEquals(other.bins) && maxCount == other.maxCount
    }
    override fun hashCode() = bins.contentHashCode()
}

internal data class HighBitLayout(
    val effectiveBits: Int,
    val shift: Int,
    val zeroBits: Int
)

internal fun detectHighBitLayout(maxValue: Int, lowBitsMask: Int, declaredBits: Int): HighBitLayout {
    if (maxValue <= 0) return HighBitLayout(declaredBits, 0, 0)

    val zeroBits = when {
        (lowBitsMask and 0x3F) == 0 -> 6
        (lowBitsMask and 0x0F) == 0 -> 4
        (lowBitsMask and 0x03) == 0 -> 2
        else -> 0
    }
    val effectiveBits = when {
        zeroBits >= 6 -> 10
        zeroBits >= 4 -> 12
        zeroBits >= 2 -> 14
        else -> declaredBits
    }
    val shift = when {
        zeroBits >= 2 -> 6
        else -> (declaredBits - 10).coerceAtLeast(0)
    }
    return HighBitLayout(effectiveBits, shift, zeroBits)
}

internal class HighBitLayoutDetector(
    private val stableFrameCount: Int = 12
) {
    var sampledFrames: Int = 0
        private set

    private var sampledMaxValue = 0
    private var sampledLowBitsMask = 0

    fun observe(maxValue: Int, lowBitsMask: Int, declaredBits: Int): HighBitLayout {
        sampledFrames++
        sampledMaxValue = maxOf(sampledMaxValue, maxValue)
        sampledLowBitsMask = sampledLowBitsMask or lowBitsMask
        val layout = detectHighBitLayout(sampledMaxValue, sampledLowBitsMask, declaredBits)
        return if (sampledFrames >= stableFrameCount) {
            layout
        } else {
            layout.copy(effectiveBits = declaredBits)
        }
    }

    fun reset() {
        sampledFrames = 0
        sampledMaxValue = 0
        sampledLowBitsMask = 0
    }
}

/** One display recipe shared by live frames, saved frames and their native regions. */
data class CameraPreviewSettings(
    val autoStretch: Boolean = true, val blackPoint: Int = 0, val whitePoint: Int = 255,
    val redGain: Float = 1f, val greenGain: Float = 1f, val blueGain: Float = 1f,
    val lp700: Boolean = false, val focusAssist: Boolean = false,
    val monochrome: Boolean = false
)

/** Fraction of the delivered sample range; native regions retain the overview's stretch. */
data class PreviewWindow(val black: Float, val white: Float)

class FrameProcessor(private val bitmapBufferCount: Int = 2, private val downsample: Boolean = true) {
    private companion object {
        const val HISTOGRAM_PUBLISH_INTERVAL_MS = 200L
        const val HIGH_BIT_LAYOUT_STABLE_FRAMES = 12
        const val HIGH_BIT_LAYOUT_MAX_SAMPLE_FRAMES = 30
        const val JPEG_BAND_ROWS = 64
    }

    private val _histogram = MutableStateFlow<HistogramData?>(null)
    private var lastHistogramPublishMs = 0L
    private val histogramBins256 = IntArray(256)
    private val histogramBins1024 = IntArray(1024)
    val histogram: StateFlow<HistogramData?> = _histogram.asStateFlow()

    private val bayerGpu = VulkanBayerPreview()
    var vulkanBayerPreview: Boolean
        get() = bayerGpu.enabled
        set(value) = bayerGpu.configure(value)
    val vulkanBayerStatus get() = bayerGpu.status
    internal fun setPreviewStreamActive(active: Boolean) = bayerGpu.setStreamActive(active)

    private val _focusScore = MutableStateFlow<Float?>(null)
    val focusScore: StateFlow<Float?> = _focusScore.asStateFlow()

    var focusAssistEnabled: Boolean = false
    private var focusScoreMin = Float.MAX_VALUE
    private var focusScoreMax = Float.MIN_VALUE
    private var lastFocusComputeMs = 0L

    var autoStretchEnabled: Boolean = true
    /** Guide Bayer previews use 2×2 cell means; delivered RGB uses unbalanced luminance. */
    var rawMonochrome: Boolean = false
    private var monochromeDisplay: Boolean = false
    /** Infrared LP750 is an explicit display conversion, never the normal visible-light path. */
    var lp750Enabled: Boolean = false
    var manualBlackPoint: Int = 0
    var manualWhitePoint: Int = 255

    var wbRedGain: Float = 1.0f
    var wbGreenGain: Float = 1.0f
    var wbBlueGain: Float = 1.0f

    var fixedWindow: PreviewWindow? = null
    var renderedWindow: PreviewWindow = PreviewWindow(0f, 1f)
        private set
    var fixedLpRecipe: Lp700PreviewMapping.ArgbRecipe? = null
    var renderedLpRecipe: Lp700PreviewMapping.ArgbRecipe? = null
        private set

    fun previewSettings() = CameraPreviewSettings(autoStretchEnabled, manualBlackPoint, manualWhitePoint,
        wbRedGain, wbGreenGain, wbBlueGain, lp750Enabled, focusAssistEnabled, monochromeDisplay)

    fun applyPreviewSettings(settings: CameraPreviewSettings) {
        monochromeDisplay = settings.monochrome
        autoStretchEnabled = settings.autoStretch; manualBlackPoint = settings.blackPoint; manualWhitePoint = settings.whitePoint
        wbRedGain = settings.redGain; wbGreenGain = settings.greenGain; wbBlueGain = settings.blueGain
        lp750Enabled = settings.lp700; focusAssistEnabled = settings.focusAssist
    }

    enum class AwbMode { OFF, ONCE, CONTINUOUS }
    var awbMode: AwbMode = AwbMode.OFF
    private var awbPending = false

    fun triggerAwbOnce() { awbPending = true }

    fun setAwbContinuous(on: Boolean) {
        awbMode = if (on) AwbMode.CONTINUOUS else AwbMode.OFF
    }

    fun resetWb() {
        wbRedGain = 1.0f
        wbGreenGain = 1.0f
        wbBlueGain = 1.0f
        awbMode = AwbMode.OFF
        awbPending = false
    }

    /**
     * A one-shot renderer for the frame currently on screen reuses the live display
     * recipe: the same gains, the same stretch and the same detected sample layout.
     * Without the layout a saved still would use a different black/white stretch
     * than the preview.
     */
    fun inheritDisplayStateFrom(source: FrameProcessor) {
        detectedBitShift = source.detectedBitShift
        detectedEffectiveBits = source.detectedEffectiveBits
        useInheritedBitLayout = source.detectedBitShift >= 0
        applyPreviewSettings(source.previewSettings())
        // Reuse the stretch and the LP700 mapping the live renderer last produced, so
        // the saved still shows the same brightness and colour as the preview.
        fixedWindow = source.renderedWindow
        fixedLpRecipe = source.renderedLpRecipe
    }

    private var cachedBitmaps: Array<Bitmap>? = null
    private var cachedPixels: IntArray? = null
    private var cachedBayerRaw8: IntArray? = null
    private var cachedW = 0
    private var cachedH = 0
    private var nextBitmapIndex = 0
    private var previewSampleBuf: ByteArray? = null
    private var cfaLuminanceBuf: ByteArray? = null
    private var lastPreviewScaleLogKey: String? = null
    private var useInheritedBitLayout = false

    internal fun writeFullResolutionJpeg(file: File, frame: FrameData, traits: PixelTraits?) {
        check(!downsample) { "JPG renderer must preserve source dimensions" }
        val width = frame.width
        val height = frame.height
        val rowBytes = width * frame.bytesPerPixel
        require(width in 1..20000 && height in 1..20000 && rowBytes.toLong() * height <= frame.data.size) {
            "Invalid JPG source dimensions or truncated frame"
        }
        // All bands must use the same stretch, high-bit layout and LP700 recipe.
        val needsLpRecipe = lp750Enabled && (frame.pixelFormat.isBayer || frame.pixelFormat == PixelFormat.RGB48)
        if (fixedWindow == null || (needsLpRecipe && fixedLpRecipe == null) ||
            (frame.pixelFormat.is10bit && !useInheritedBitLayout)) {
            val sample = FrameProcessor(bitmapBufferCount = 1)
            sample.applyPreviewSettings(previewSettings().copy(focusAssist = false))
            sample.fixedWindow = fixedWindow
            sample.fixedLpRecipe = fixedLpRecipe
            try {
                sample.frameToBitmap(frame, traits)
                if (fixedWindow == null) fixedWindow = sample.renderedWindow
                if (fixedLpRecipe == null) fixedLpRecipe = sample.renderedLpRecipe
                if (!useInheritedBitLayout && sample.detectedBitShift >= 0) {
                    detectedBitShift = sample.detectedBitShift
                    detectedEffectiveBits = sample.detectedEffectiveBits
                    useInheritedBitLayout = true
                }
            } finally {
                sample.releasePreviewBitmaps()
            }
        }
        val atomicFile = AtomicFile(file)
        val stream = atomicFile.startWrite()
        try {
            val rows = JPEG_BAND_ROWS
            val halo = if (frame.pixelFormat.isBayer) 2 else 0
            val buffer = ByteArray(rowBytes * minOf(height, rows + 2 * halo))
            StreamingJpeg.write(stream.fd, width, height, rows) { top, pixels ->
                val bottom = minOf(top + rows, height)
                // Even start rows preserve Bayer phase. Neighboring rows preserve interpolation at joins.
                val first = maxOf(0, top - halo)
                val end = minOf(height, bottom + halo)
                frame.data.copyInto(buffer, 0, first * rowBytes, end * rowBytes)
                val band = frameToBitmap(frame.copy(data = buffer, height = end - first), traits)
                check(band.width == width && band.height == end - first) { "Could not render full-resolution JPG" }
                band.getPixels(pixels, 0, width, 0, top - first, width, bottom - top)
            }
            atomicFile.finishWrite(stream)
        } catch (error: Throwable) {
            atomicFile.failWrite(stream)
            throw error
        } finally {
            releasePreviewBitmaps()
        }
    }

    fun frameToBitmap(frame: FrameData, traits: PixelTraits? = null): Bitmap {
        if (bayerGpu.enabled && (rawMonochrome || !frame.pixelFormat.isBayer)) bayerGpu.idle()
        val sourceBytes = frame.width.toLong() * frame.height * frame.pixelFormat.bytesPerPixel
        val preview = if (rawMonochrome && frame.pixelFormat.isBayer && frame.width > 0 && frame.height > 0 &&
            sourceBytes <= frame.data.size) {
            val step = if (downsample) PreviewScale.sampleStep(frame.width, frame.height, keepBayerPhase = true) else 1
            val needed = (frame.width / step).coerceAtLeast(1) * (frame.height / step).coerceAtLeast(1) * frame.pixelFormat.bytesPerPixel
            val buffer = cfaLuminanceBuf?.takeIf { it.size >= needed }
                ?: ByteArray(needed).also { cfaLuminanceBuf = it }
            // Compose source CFA cells before sampling the display grid; retain the original frame for analysis.
            CfaLuminancePreview.compose(frame, buffer, traits?.byteOrder ?: ByteOrder.LITTLE_ENDIAN, step)
        } else if (downsample) downsampleForPreview(frame) else frame
        val w = preview.width
        val h = preview.height
        if (w <= 0 || h <= 0 || w > 20000 || h > 20000) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }

        val expectedBytes = w.toLong() * h * preview.pixelFormat.bytesPerPixel
        if (preview.data.size < expectedBytes) {
            android.util.Log.e("FrameProcessor",
                "Buffer too small: got ${preview.data.size}, need $expectedBytes for ${w}x${h} ${preview.pixelFormat.name}")
            val bpp = preview.pixelFormat.bytesPerPixel
            val safeW = (preview.data.size / bpp / h).coerceAtLeast(1)
            return frameToBitmap(preview.copy(width = safeW.coerceAtMost(w)), traits)
        }

        val bitmap: Bitmap
        val pixels: IntArray
        try {
            val buffers = cachedBitmaps
            if (cachedW == w && cachedH == h && buffers != null && cachedPixels != null &&
                buffers.none { it.isRecycled }) {
                bitmap = buffers[nextBitmapIndex]
                pixels = cachedPixels!!
                nextBitmapIndex = (nextBitmapIndex + 1) % buffers.size
            } else {
                val created = Array(bitmapBufferCount.coerceAtLeast(1)) {
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                }
                bitmap = created.first()
                pixels = IntArray(w * h)
                cachedBitmaps = created
                cachedPixels = pixels
                cachedW = w
                cachedH = h
                nextBitmapIndex = 1 % created.size
            }
        } catch (e: OutOfMemoryError) {
            FileLogger.e("FrameProcessor", "OOM creating bitmap ${w}x${h}", e)
            releasePreviewBitmaps()
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }

        if (preview.pixelFormat == PixelFormat.RGB48) {
            fillRgb48Pixels(preview, pixels, w, h)
        } else if (preview.pixelFormat == PixelFormat.RGB24) {
            fillRgb24Pixels(preview, pixels, w, h)
        } else if (preview.pixelFormat.isBayer && !rawMonochrome) {
            fillBayerPixels(preview, pixels, w, h, traits)
        } else {
            fillMonoPixels(preview, pixels, w, h, traits)
        }

        if (lp750Enabled && !rawMonochrome && (preview.pixelFormat.isBayer || preview.pixelFormat == PixelFormat.RGB48)) {
            renderedLpRecipe = Lp700PreviewMapping.applyToArgb(pixels, recipe = fixedLpRecipe)
        }

        if (monochromeDisplay) for (index in pixels.indices) {
            val color = pixels[index]
            val luminance = (77 * ((color ushr 16) and 255) + 150 * ((color ushr 8) and 255) + 29 * (color and 255) + 128) ushr 8
            pixels[index] = (color and 0xff000000.toInt()) or (luminance shl 16) or (luminance shl 8) or luminance
        }

        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)

        if (focusAssistEnabled) {
            val now = System.currentTimeMillis()
            if (now - lastFocusComputeMs >= 200) {
                lastFocusComputeMs = now
                _focusScore.value = computeFocusScore(preview)
            }
        }

        return bitmap
    }

    private fun downsampleForPreview(frame: FrameData): FrameData {
        val w = frame.width
        val h = frame.height
        val step = PreviewScale.sampleStep(w, h, frame.pixelFormat.isBayer)
        if (step <= 1) return frame
        val bpp = frame.pixelFormat.bytesPerPixel.coerceAtLeast(1)
        val est = (w / step).coerceAtLeast(1) * (h / step).coerceAtLeast(1) * bpp
        val buf = previewSampleBuf?.takeIf { it.size >= est } ?: ByteArray(est).also { previewSampleBuf = it }
        val (ow, oh) = PreviewScale.subsample(frame.data, w, h, bpp, step, buf, keepBayerPhase = frame.pixelFormat.isBayer)
        val key = "${w}x${h}->${ow}x${oh} step=$step"
        if (lastPreviewScaleLogKey != key) {
            lastPreviewScaleLogKey = key
            FileLogger.i("FrameProcessor", "Preview downsample $key")
        }
        return frame.copy(data = buf, width = ow, height = oh)
    }

    private fun releasePreviewBitmaps() {
        cachedBitmaps?.forEach { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        cachedBitmaps = null
        cachedPixels = null
        cachedBayerRaw8 = null
        cfaLuminanceBuf = null
        cachedW = 0
        cachedH = 0
        nextBitmapIndex = 0
    }

    fun computeFocusScore(frame: FrameData): Float {
        val w = frame.width
        val h = frame.height
        if (w < 5 || h < 5) return 0f

        if (frame.pixelFormat == PixelFormat.RGB24) {
            return computeRgbLumaFocusScore(frame, bytesPerPixel = 3, valueShift = 0)
        }
        if (frame.pixelFormat == PixelFormat.RGB48) {
            return computeRgbLumaFocusScore(frame, bytesPerPixel = 6, valueShift = 8)
        }

        val data = frame.data
        val is10 = frame.pixelFormat.is10bit
        val step = 4
        var sumL = 0.0
        var sumL2 = 0.0
        var count = 0

        for (y in 2 until h - 2 step step) {
            for (x in 2 until w - 2 step step) {
                val c = getRawPixel(data, x, y, w, is10)
                val l = getRawPixel(data, x - 1, y, w, is10)
                val r = getRawPixel(data, x + 1, y, w, is10)
                val t = getRawPixel(data, x, y - 1, w, is10)
                val b = getRawPixel(data, x, y + 1, w, is10)
                val lap = (4 * c - l - r - t - b).toDouble()
                sumL += lap
                sumL2 += lap * lap
                count++
            }
        }

        if (count == 0) return 0f
        val mean = sumL / count
        val variance = (sumL2 / count - mean * mean).toFloat().coerceAtLeast(0f)

        if (variance < focusScoreMin) focusScoreMin = variance
        if (variance > focusScoreMax) focusScoreMax = variance
        val range = focusScoreMax - focusScoreMin
        return if (range > 0f) ((variance - focusScoreMin) / range * 100f) else 50f
    }

    private fun computeRgbLumaFocusScore(frame: FrameData, bytesPerPixel: Int, valueShift: Int): Float {
        val w = frame.width
        val h = frame.height
        val data = frame.data
        val step = 4
        var sumL = 0.0
        var sumL2 = 0.0
        var count = 0
        fun luma(x: Int, y: Int): Int {
            val base = (y * w + x) * bytesPerPixel
            val r: Int
            val g: Int
            val b: Int
            if (bytesPerPixel >= 6) {
                if (base + 5 >= data.size) return 0
                r = (data[base].toInt() and 0xFF) or ((data[base + 1].toInt() and 0xFF) shl 8)
                g = (data[base + 2].toInt() and 0xFF) or ((data[base + 3].toInt() and 0xFF) shl 8)
                b = (data[base + 4].toInt() and 0xFF) or ((data[base + 5].toInt() and 0xFF) shl 8)
            } else {
                if (base + 2 >= data.size) return 0
                r = data[base].toInt() and 0xFF
                g = data[base + 1].toInt() and 0xFF
                b = data[base + 2].toInt() and 0xFF
            }
            return ((r * 299 + g * 587 + b * 114) / 1000) shr valueShift
        }
        for (y in 2 until h - 2 step step) {
            for (x in 2 until w - 2 step step) {
                val c = luma(x, y)
                val lap = (4 * c - luma(x - 1, y) - luma(x + 1, y) - luma(x, y - 1) - luma(x, y + 1)).toDouble()
                sumL += lap
                sumL2 += lap * lap
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sumL / count
        val variance = (sumL2 / count - mean * mean).toFloat().coerceAtLeast(0f)
        if (variance < focusScoreMin) focusScoreMin = variance
        if (variance > focusScoreMax) focusScoreMax = variance
        val range = focusScoreMax - focusScoreMin
        return if (range > 0f) ((variance - focusScoreMin) / range * 100f) else 50f
    }

    fun resetFocusRange() {
        focusScoreMin = Float.MAX_VALUE
        focusScoreMax = Float.MIN_VALUE
        _focusScore.value = null
    }

    fun resetBitShiftDetection(forceDeclaredLayout: Boolean = false) {
        forceDeclaredHighBitLayout = forceDeclaredLayout
        useInheritedBitLayout = false
        detectedBitShift = -1
        detectedEffectiveBits = 16
        highBitLayoutDetector.reset()
    }

    fun getDetectedEffectiveBits(): Int = detectedEffectiveBits

    private fun fillRgb24Pixels(frame: FrameData, pixels: IntArray, w: Int, h: Int) {
        val hist = computeHistogram(frame)
        publishHistogram(hist)
        val data = frame.data
        val totalPixels = w * h
        val monoBounds = if (rawMonochrome) displayBounds(hist, 255) else null
        // Estimate the gains before the pixel loop so the very same frame already
        // carries the new white balance.
        if (!rawMonochrome && (awbPending || awbMode == AwbMode.CONTINUOUS)) {
            computeRgb24Wb(frame, w, h)
            awbPending = false
        }
        for (i in 0 until totalPixels) {
            val base = i * 3
            if (base + 2 >= data.size) break
            var r = data[base].toInt() and 0xFF
            var g = data[base + 1].toInt() and 0xFF
            var b = data[base + 2].toInt() and 0xFF
            if (rawMonochrome) {
                val bounds = requireNotNull(monoBounds)
                val luminance = (r * 299 + g * 587 + b * 114) / 1000
                val value = ((luminance - bounds.first) * 255 / (bounds.second - bounds.first).coerceAtLeast(1)).coerceIn(0, 255)
                r = value; g = value; b = value
            } else {
                r = (r * wbRedGain).toInt().coerceIn(0, 255)
                g = (g * wbGreenGain).toInt().coerceIn(0, 255)
                b = (b * wbBlueGain).toInt().coerceIn(0, 255)
            }
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun computeRgb24Wb(frame: FrameData, w: Int, h: Int) {
        val data = frame.data
        val step = 8
        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
        var count = 0
        for (i in 0 until w * h step step) {
            val base = i * 3
            if (base + 2 >= data.size) break
            sumR += data[base].toInt() and 0xFF
            sumG += data[base + 1].toInt() and 0xFF
            sumB += data[base + 2].toInt() and 0xFF
            count++
        }
        if (count == 0) return
        val avgR = sumR / count; val avgG = sumG / count; val avgB = sumB / count
        if (avgR > 0 && avgB > 0) {
            wbRedGain = (avgG / avgR).toFloat().coerceIn(0.2f, 5.0f)
            wbGreenGain = 1.0f
            wbBlueGain = (avgG / avgB).toFloat().coerceIn(0.2f, 5.0f)
            android.util.Log.i("FrameProcessor", "RGB24 AWB: R=%.3f G=1.0 B=%.3f".format(wbRedGain, wbBlueGain))
        }
    }

    private fun fillRgb48Pixels(frame: FrameData, pixels: IntArray, w: Int, h: Int) {
        detectedEffectiveBits = 16
        val numBins = 1024
        val bins = reusableHistogramBins(numBins)
        val data = frame.data
        val totalPixels = w * h

        val sampleCount = totalPixels.coerceAtMost(20000)
        val step = (totalPixels / sampleCount).coerceAtLeast(1)
        var si = 0
        for (i in 0 until totalPixels step step) {
            if (si >= sampleCount) break
            val base = i * 6
            if (base + 5 >= data.size) break
            val r = (data[base].toInt() and 0xFF) or ((data[base + 1].toInt() and 0xFF) shl 8)
            val g = (data[base + 2].toInt() and 0xFF) or ((data[base + 3].toInt() and 0xFF) shl 8)
            val b = (data[base + 4].toInt() and 0xFF) or ((data[base + 5].toInt() and 0xFF) shl 8)
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            si++
            bins[(lum shr 6).coerceIn(0, 1023)]++
        }

        val maxCount = bins.max()
        val hist = computeStretchPoints(bins, numBins, maxCount, si)
        publishHistogram(hist)

        val (bp, wp) = displayBounds(hist, 65535, 6)
        val range = (wp - bp).coerceAtLeast(1)

        // Estimate the gains before the pixel loop. Applying them afterwards made the
        // white balance land one frame late.
        if (!rawMonochrome && (awbPending || awbMode == AwbMode.CONTINUOUS)) {
            computeRgb48Wb(frame, w, h)
            awbPending = false
        }

        for (i in 0 until totalPixels) {
            val base = i * 6
            if (base + 5 >= data.size) {
                break
            }
            var r = (data[base].toInt() and 0xFF) or ((data[base + 1].toInt() and 0xFF) shl 8)
            var g = (data[base + 2].toInt() and 0xFF) or ((data[base + 3].toInt() and 0xFF) shl 8)
            var b = (data[base + 4].toInt() and 0xFF) or ((data[base + 5].toInt() and 0xFF) shl 8)
            if (rawMonochrome) {
                val luminance = (r * 299 + g * 587 + b * 114) / 1000
                r = luminance; g = luminance; b = luminance
            } else {
                r = (r * wbRedGain).toInt()
                g = (g * wbGreenGain).toInt()
                b = (b * wbBlueGain).toInt()
            }
            r = ((r - bp) * 255 / range).coerceIn(0, 255)
            g = ((g - bp) * 255 / range).coerceIn(0, 255)
            b = ((b - bp) * 255 / range).coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun computeRgb48Wb(frame: FrameData, w: Int, h: Int) {
        val data = frame.data
        val step = 8
        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
        var count = 0
        for (i in 0 until w * h step step) {
            val base = i * 6
            if (base + 5 >= data.size) break
            val r = (data[base].toInt() and 0xFF) or ((data[base + 1].toInt() and 0xFF) shl 8)
            val g = (data[base + 2].toInt() and 0xFF) or ((data[base + 3].toInt() and 0xFF) shl 8)
            val b = (data[base + 4].toInt() and 0xFF) or ((data[base + 5].toInt() and 0xFF) shl 8)
            sumR += r; sumG += g; sumB += b
            count++
        }
        if (count == 0) return
        val avgR = sumR / count; val avgG = sumG / count; val avgB = sumB / count
        if (avgR > 0 && avgB > 0) {
            wbRedGain = (avgG / avgR).toFloat().coerceIn(0.2f, 5.0f)
            wbGreenGain = 1.0f
            wbBlueGain = (avgG / avgB).toFloat().coerceIn(0.2f, 5.0f)
            android.util.Log.i("FrameProcessor", "RGB48 AWB: R=%.3f G=1.0 B=%.3f".format(wbRedGain, wbBlueGain))
        }
    }

    private fun fillMonoPixels(frame: FrameData, pixels: IntArray, w: Int, h: Int, traits: PixelTraits?) {
        val hist = computeHistogram(frame, traits)
        publishHistogram(hist)

        val maxVal = if (frame.pixelFormat.is10bit) 1023 else 255
        val (bp, wp) = displayBounds(hist, maxVal)
        val range = (wp - bp).coerceAtLeast(1)

        if (frame.pixelFormat.is10bit) {
            for (i in 0 until w * h) {
                var raw = readRaw16(frame.data, i * 2)
                if (detectedBitShift > 0) raw = raw shr detectedBitShift
                val stretched = ((raw - bp) * 255 / range).coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (stretched shl 16) or (stretched shl 8) or stretched
            }
        } else {
            for (i in 0 until w * h) {
                val raw = frame.data[i].toInt() and 0xFF
                val stretched = ((raw - bp) * 255 / range).coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (stretched shl 16) or (stretched shl 8) or stretched
            }
        }
    }

    private fun fillBayerPixels(frame: FrameData, pixels: IntArray, w: Int, h: Int, traits: PixelTraits?) {
        val hist = computeHistogram(frame, traits)
        publishHistogram(hist)
        if (awbPending || awbMode == AwbMode.CONTINUOUS) {
            computeGrayWorldWb(frame, w, h)
            awbPending = false
        }

        val maxVal = if (frame.pixelFormat.is10bit) 1023 else 255
        val (bp, wp) = displayBounds(hist, maxVal)
        val range = (wp - bp).coerceAtLeast(1)

        val is10 = frame.pixelFormat.is10bit
        val data = frame.data
        val pattern = when {
            frame.pixelFormat.name.startsWith("BAYER_RG") -> "RGGB"
            frame.pixelFormat.name.startsWith("BAYER_GR") -> "GRBG"
            frame.pixelFormat.name.startsWith("BAYER_GB") -> "GBRG"
            else -> "BGGR"
        }
        val pixelCount = w * h
        val raw8 = cachedBayerRaw8?.takeIf { it.size >= pixelCount }
            ?: IntArray(pixelCount).also { cachedBayerRaw8 = it }
        val redX = if (pattern == "RGGB" || pattern == "GBRG") 0 else 1
        val redY = if (pattern == "RGGB" || pattern == "GRBG") 0 else 1
        for (i in 0 until pixelCount) {
            val raw = getRawPixelFast(data, i, is10)
            val xParity = (i % w) and 1
            val yParity = (i / w) and 1
            val gain = when {
                xParity == redX && yParity == redY -> wbRedGain
                xParity != redX && yParity != redY -> wbBlueGain
                else -> wbGreenGain
            }
            // White balance is linear. Apply it before display black subtraction and
            // clipping, otherwise a clipped channel cannot be recovered by AWB.
            raw8[i] = (((raw * gain - bp) * 255f) / range).toInt().coerceIn(0, 255)
        }
        val mode = if (focusAssistEnabled) BayerDemosaic.Mode.DIRECTIONAL else BayerDemosaic.Mode.BILINEAR
        if (!downsample || !bayerGpu.enabled || !bayerGpu.render(raw8, w, h, pattern, mode, pixels)) {
            BayerDemosaic.demosaic8(raw8, w, h, pattern, mode, pixels)
        }
    }

    private fun displayBounds(histogram: HistogramData, maximum: Int, histogramShift: Int = 0): Pair<Int, Int> {
        val fixed = fixedWindow
        val bounds = when {
            fixed != null -> (fixed.black * maximum).roundToInt() to (fixed.white * maximum).roundToInt()
            autoStretchEnabled -> (histogram.blackPoint shl histogramShift) to (histogram.whitePoint shl histogramShift)
            else -> (manualBlackPoint * maximum / 255) to (manualWhitePoint * maximum / 255)
        }
        renderedWindow = PreviewWindow(bounds.first / maximum.toFloat(), bounds.second / maximum.toFloat())
        return bounds
    }

    private fun getRawPixelFast(data: ByteArray, idx: Int, is10: Boolean): Int {
        return if (is10) {
            val byteIdx = idx * 2
            if (byteIdx + 1 >= data.size) return 0
            var v = readRaw16(data, byteIdx)
            if (detectedBitShift > 0) v = v shr detectedBitShift
            v
        } else {
            if (idx >= data.size) 0 else data[idx].toInt() and 0xFF
        }
    }

    private fun computeGrayWorldWb(frame: FrameData, w: Int, h: Int) {
        val pfName = frame.pixelFormat.name
        val isRG = pfName.startsWith("BAYER_RG")
        val isGR = pfName.startsWith("BAYER_GR")
        val isGB = pfName.startsWith("BAYER_GB")

        val rX: Int; val rY: Int
        when {
            isRG -> { rX = 0; rY = 0 }
            isGR -> { rX = 1; rY = 0 }
            isGB -> { rX = 0; rY = 1 }
            else -> { rX = 1; rY = 1 }
        }

        val is10 = frame.pixelFormat.is10bit
        val data = frame.data
        val step = 4
        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
        var count = 0

        for (y in 0 until h - 1 step (step * 2)) {
            for (x in 0 until w - 1 step (step * 2)) {
                val x0 = x; val x1 = x + 1; val y0 = y; val y1 = y + 1
                val v00 = getRawPixel(data, x0, y0, w, is10)
                val v10 = getRawPixel(data, x1, y0, w, is10)
                val v01 = getRawPixel(data, x0, y1, w, is10)
                val v11 = getRawPixel(data, x1, y1, w, is10)

                val r: Int; val g1: Int; val g2: Int; val b: Int
                when {
                    rX == 0 && rY == 0 -> { r = v00; g1 = v10; g2 = v01; b = v11 }
                    rX == 1 && rY == 0 -> { g1 = v00; r = v10; b = v01; g2 = v11 }
                    rX == 0 && rY == 1 -> { g1 = v00; b = v10; r = v01; g2 = v11 }
                    else -> { b = v00; g1 = v10; g2 = v01; r = v11 }
                }
                sumR += r; sumG += (g1 + g2) * 0.5; sumB += b
                count++
            }
        }

        if (count == 0) return
        val avgR = sumR / count
        val avgG = sumG / count
        val avgB = sumB / count

        if (avgR > 0 && avgB > 0) {
            wbRedGain = (avgG / avgR).toFloat().coerceIn(0.2f, 5.0f)
            wbGreenGain = 1.0f
            wbBlueGain = (avgG / avgB).toFloat().coerceIn(0.2f, 5.0f)
            android.util.Log.i("FrameProcessor", "AWB: R=%.3f G=1.0 B=%.3f (avgR=%.0f avgG=%.0f avgB=%.0f)".format(
                wbRedGain, wbBlueGain, avgR, avgG, avgB))
        }
    }

    private fun getRawPixel(data: ByteArray, x: Int, y: Int, w: Int, is10: Boolean): Int {
        return if (is10) {
            val idx = (y * w + x) * 2
            if (idx + 1 >= data.size) return 0
            var v = readRaw16(data, idx)
            if (detectedBitShift > 0) v = v shr detectedBitShift
            v
        } else {
            val idx = y * w + x
            if (idx >= data.size) 0 else data[idx].toInt() and 0xFF
        }
    }

    private fun avgNeighborsG(data: ByteArray, x: Int, y: Int, w: Int, h: Int, is10: Boolean): Int {
        var sum = 0; var count = 0
        if (x > 0)     { sum += getRawPixel(data, x - 1, y, w, is10); count++ }
        if (x < w - 1) { sum += getRawPixel(data, x + 1, y, w, is10); count++ }
        if (y > 0)     { sum += getRawPixel(data, x, y - 1, w, is10); count++ }
        if (y < h - 1) { sum += getRawPixel(data, x, y + 1, w, is10); count++ }
        return if (count > 0) sum / count else 0
    }

    private fun avgDiagonal(data: ByteArray, x: Int, y: Int, w: Int, h: Int, is10: Boolean): Int {
        var sum = 0; var count = 0
        if (x > 0 && y > 0)         { sum += getRawPixel(data, x - 1, y - 1, w, is10); count++ }
        if (x < w - 1 && y > 0)     { sum += getRawPixel(data, x + 1, y - 1, w, is10); count++ }
        if (x > 0 && y < h - 1)     { sum += getRawPixel(data, x - 1, y + 1, w, is10); count++ }
        if (x < w - 1 && y < h - 1) { sum += getRawPixel(data, x + 1, y + 1, w, is10); count++ }
        return if (count > 0) sum / count else 0
    }

    @Suppress("UNUSED_PARAMETER")
    private fun avgHorizontal(data: ByteArray, x: Int, y: Int, w: Int, h: Int, is10: Boolean): Int {
        var sum = 0; var count = 0
        if (x > 0)     { sum += getRawPixel(data, x - 1, y, w, is10); count++ }
        if (x < w - 1) { sum += getRawPixel(data, x + 1, y, w, is10); count++ }
        return if (count > 0) sum / count else 0
    }

    private fun avgVertical(data: ByteArray, x: Int, y: Int, w: Int, h: Int, is10: Boolean): Int {
        var sum = 0; var count = 0
        if (y > 0)     { sum += getRawPixel(data, x, y - 1, w, is10); count++ }
        if (y < h - 1) { sum += getRawPixel(data, x, y + 1, w, is10); count++ }
        return if (count > 0) sum / count else 0
    }

    private var detectedBitShift = -1
    private var detectedEffectiveBits = 16
    private var forceDeclaredHighBitLayout = false
    private var rawByteOrder: ByteOrder = ByteOrder.LITTLE_ENDIAN
    private val highBitLayoutDetector = HighBitLayoutDetector(HIGH_BIT_LAYOUT_STABLE_FRAMES)

    private fun readRaw16(data: ByteArray, index: Int): Int {
        val first = data[index].toInt() and 255
        val second = data[index + 1].toInt() and 255
        return if (rawByteOrder == ByteOrder.BIG_ENDIAN) (first shl 8) or second else first or (second shl 8)
    }

    fun computeHistogram(frame: FrameData, traits: PixelTraits? = null): HistogramData {
        val totalPixels = frame.width * frame.height
        rawByteOrder = traits?.byteOrder ?: ByteOrder.LITTLE_ENDIAN

        if (frame.pixelFormat == PixelFormat.RGB48) {
            detectedEffectiveBits = 16
            val numBins = 1024
            val bins = reusableHistogramBins(numBins)
            for (i in 0 until totalPixels) {
                val base = i * 6
                if (base + 5 >= frame.data.size) break
                val r = (frame.data[base].toInt() and 0xFF) or ((frame.data[base + 1].toInt() and 0xFF) shl 8)
                val g = (frame.data[base + 2].toInt() and 0xFF) or ((frame.data[base + 3].toInt() and 0xFF) shl 8)
                val b = (frame.data[base + 4].toInt() and 0xFF) or ((frame.data[base + 5].toInt() and 0xFF) shl 8)
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                bins[(lum shr 6).coerceIn(0, 1023)]++
            }
            val maxCount = bins.max()
            return computeStretchPoints(bins, numBins, maxCount, totalPixels)
        }

        if (frame.pixelFormat == PixelFormat.RGB24) {
            detectedEffectiveBits = 8
            val numBins = 256
            val bins = reusableHistogramBins(numBins)
            for (i in 0 until totalPixels) {
                val base = i * 3
                if (base + 2 >= frame.data.size) break
                val r = frame.data[base].toInt() and 0xFF
                val g = frame.data[base + 1].toInt() and 0xFF
                val b = frame.data[base + 2].toInt() and 0xFF
                val lum = ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
                bins[lum]++
            }
            val maxCount = bins.max()
            return computeStretchPoints(bins, numBins, maxCount, totalPixels)
        }

        if (frame.pixelFormat.is10bit) {
            val confirmedBits = traits?.validBits?.takeIf { it in 10..16 }
            if (traits != null && confirmedBits != null && traits.alignment != SampleAlignment.AUTO) {
                detectedEffectiveBits = confirmedBits
                detectedBitShift = if (traits.alignment == SampleAlignment.LEFT) 6 else (confirmedBits - 10).coerceAtLeast(0)
            } else if (forceDeclaredHighBitLayout) {
                detectedEffectiveBits = frame.pixelFormat.nativeBits
                detectedBitShift = (frame.pixelFormat.nativeBits - 10).coerceAtLeast(0)
            } else if (!useInheritedBitLayout && highBitLayoutDetector.sampledFrames < HIGH_BIT_LAYOUT_MAX_SAMPLE_FRAMES) {
                var maxVal = 0
                var lowBitsMask = 0
                val sampleCount = totalPixels.coerceAtMost(10000)
                for (i in 0 until sampleCount) {
                    val v = readRaw16(frame.data, i * 2)
                    if (v > maxVal) maxVal = v
                    lowBitsMask = lowBitsMask or v
                }
                val previousBits = detectedEffectiveBits
                val layout = highBitLayoutDetector.observe(maxVal, lowBitsMask, frame.pixelFormat.nativeBits)
                detectedBitShift = layout.shift
                detectedEffectiveBits = layout.effectiveBits

                if (highBitLayoutDetector.sampledFrames == HIGH_BIT_LAYOUT_STABLE_FRAMES ||
                    detectedEffectiveBits != previousBits
                ) {
                    android.util.Log.i(
                        "FrameProcessor",
                        "Detected: frames=${highBitLayoutDetector.sampledFrames} maxVal=$maxVal " +
                            "zeroBits=${layout.zeroBits} effectiveBits=${layout.effectiveBits} shift=${layout.shift}"
                    )
                }
            }

            val numBins = 1024
            val bins = reusableHistogramBins(numBins)
            for (i in 0 until totalPixels) {
                var value = readRaw16(frame.data, i * 2)
                if (detectedBitShift > 0) value = value shr detectedBitShift
                bins[value.coerceIn(0, 1023)]++
            }
            val maxCount = bins.max()
            return computeStretchPoints(bins, numBins, maxCount, totalPixels)
        } else {
            detectedEffectiveBits = 8
            detectedBitShift = 0
            val numBins = 256
            val bins = reusableHistogramBins(numBins)
            for (i in 0 until totalPixels) {
                val value = frame.data[i].toInt() and 0xFF
                bins[value]++
            }
            val maxCount = bins.max()
            return computeStretchPoints(bins, numBins, maxCount, totalPixels)
        }
    }

    private fun reusableHistogramBins(size: Int): IntArray {

        val bins = if (size == 256) histogramBins256 else histogramBins1024

        java.util.Arrays.fill(bins, 0)

        return bins

    }

    private fun publishHistogram(histogram: HistogramData) {

        val now = System.currentTimeMillis()

        if (now - lastHistogramPublishMs >= HISTOGRAM_PUBLISH_INTERVAL_MS) {

            lastHistogramPublishMs = now

            _histogram.value = histogram.copy(bins = histogram.bins.copyOf())

        }

    }

    private fun computeStretchPoints(
        bins: IntArray,
        numBins: Int,
        maxCount: Int,
        totalPixels: Int
    ): HistogramData {
        val lowThreshold = (totalPixels * PreviewStretch.LOW_FRACTION).toInt()
        val highThreshold = (totalPixels * PreviewStretch.HIGH_FRACTION).toInt()

        var cumulative = 0
        var blackPoint = 0
        for (i in bins.indices) {
            cumulative += bins[i]
            if (cumulative >= lowThreshold) {
                blackPoint = i
                break
            }
        }

        cumulative = 0
        var whitePoint = numBins - 1
        for (i in bins.indices) {
            cumulative += bins[i]
            if (cumulative >= highThreshold) {
                whitePoint = i
                break
            }
        }

        return HistogramData(bins, maxCount, totalPixels, blackPoint, whitePoint)
    }
}
