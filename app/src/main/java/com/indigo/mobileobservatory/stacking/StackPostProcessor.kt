package com.indigo.mobileobservatory.stacking

import java.util.concurrent.CancellationException
import kotlin.math.*

enum class ProcessingPreset { RAW, NATURAL, INTENSE }
data class StackProcessingParameters(
    val preset: ProcessingPreset = ProcessingPreset.NATURAL,
    val blackPoint: Double = 0.0, val whitePoint: Double = 1.0, val midtone: Double = .5,
    val curve: Double = 4.0, val brightness: Double = 1.0, val localContrast: Double = 0.0,
    val highlightCompression: Double = .3, val sharpening: Double = 0.0,
    val autoWhiteBalance: Boolean = false, val redBalance: Double = 1.0, val blueBalance: Double = 1.0,
    val saturation: Double = 1.0, val background: BackgroundParameters = BackgroundParameters(),
    val stretchEnabled: Boolean = true, val whiteBalanceEnabled: Boolean = true,
    val saturationEnabled: Boolean = true,
    val displayVersion: Int = 3
) {
    companion object {
        fun preset(preset: ProcessingPreset): StackProcessingParameters = when(preset) {
            ProcessingPreset.RAW -> StackProcessingParameters(preset,curve = 0.0,highlightCompression = 0.0)
            ProcessingPreset.NATURAL -> StackProcessingParameters(preset,autoWhiteBalance = true)
            ProcessingPreset.INTENSE -> StackProcessingParameters(preset,midtone = .25,curve = 80.0,localContrast = .15,highlightCompression = .65,autoWhiteBalance = true)
        }
    }
}

/**
 * Bounded display model for the version 3 multiscale stretch. The grid stores coarse
 * background and structure planes at a fixed ceiling independent of sensor resolution.
 * Rendering samples the model bilinearly and never allocates a full-resolution pyramid.
 */
internal class StackMultiscaleModel(
    val width: Int,
    val height: Int,
    val background: FloatArray,
    val structure: FloatArray,
    val noise: Double
) {
    init {
        require(width > 0 && height > 0)
        require(background.size == width * height && structure.size == width * height)
        require(noise.isFinite() && noise >= 0.0)
    }

    private fun sample(plane: FloatArray, x: Double, y: Double): Double {
        val gx = (x * (width - 1)).coerceIn(0.0, (width - 1).toDouble())
        val gy = (y * (height - 1)).coerceIn(0.0, (height - 1).toDouble())
        val x0 = gx.toInt(); val y0 = gy.toInt()
        val x1 = (x0 + 1).coerceAtMost(width - 1); val y1 = (y0 + 1).coerceAtMost(height - 1)
        val fx = gx - x0; val fy = gy - y0
        val top = plane[y0 * width + x0] + (plane[y0 * width + x1] - plane[y0 * width + x0]) * fx
        val bottom = plane[y1 * width + x0] + (plane[y1 * width + x1] - plane[y1 * width + x0]) * fx
        return top + (bottom - top) * fy
    }

    fun backgroundAt(x: Double, y: Double): Double = sample(background,x,y)
    fun structureAt(x: Double, y: Double): Double = sample(structure,x,y)
}

/** Immutable source + small model + optional full-resolution filter planes. Float export and
 * bounded-row Bitmap rendering share spatial and color processing, including original filter
 * halos; display rows may interpolate the nonlinear tone curve through a bounded LUT. */
class PreparedStack internal constructor(
    private val source: BackgroundPixels,
    override val parameters: StackProcessingParameters,
    override val background: BackgroundModel?,
    private val gains: DoubleArray,
    private val luma: FloatArray?,
    private val detailBlur: FloatArray?,
    private val contrastBlur: FloatArray?,
    private val noise: Double,
    private val started: Long,
    private val multiscale: StackMultiscaleModel? = null,
    private val strip: StackFilterStrip? = null
): StackProcessingResult {
    val width: Int get() = source.image.width
    val height: Int get() = source.image.height
    val channels: Int get() = source.image.channels
    override val whiteBalanceGains: List<Double> = gains.toList()
    override var elapsedMs: Long = (System.nanoTime()-started)/1_000_000
        private set
    internal val workingPlaneCount: Int = listOf(luma,detailBlur,contrastBlur).count { it != null }
    internal val noiseEstimated: Boolean = luma != null
    private val range = parameters.whitePoint-parameters.blackPoint
    private val curveNorm = if (parameters.curve > 0) asinh(parameters.curve) else 1.0
    private val saturation = if (parameters.saturationEnabled) parameters.saturation else 1.0
    private val multiscaleRangeX = max(1, width - 1).toDouble()
    private val multiscaleRangeY = max(1, height - 1).toDouble()
    @Volatile private var previewToneLut: FloatArray? = null
    internal val previewToneLutAllocated: Boolean get() = previewToneLut != null
    internal val multiscaleGridSize: Int get() = multiscale?.let { it.width * it.height } ?: 0

    /** Write one native-coordinate row, optionally sampling every [xStep] pixels. */
    fun writeRow(y: Int,output: FloatArray,xStep: Int = 1) {
        require(y in 0 until height && xStep > 0)
        strip?.prepareRow(y)
        val count = ((width.toLong()+xStep-1)/xStep).toInt()
        require(output.size.toLong() >= count.toLong()*channels)
        for (x in 0 until count) writePixel(y*width+x*xStep,output,x*channels)
    }

    /** Display-oriented row with interpolated nonlinear tone mapping. Export and [writeRow]
     * retain the exact scalar path. RAW and disabled stretch avoid creating the LUT.
     */
    fun writePreviewRow(y: Int,output: FloatArray,xStep: Int = 1) {
        require(y in 0 until height && xStep > 0)
        strip?.prepareRow(y)
        val count = ((width.toLong()+xStep-1)/xStep).toInt()
        require(output.size.toLong() >= count.toLong()*channels)
        val toneLut = previewToneLut()
        for (x in 0 until count) writePixel(y*width+x*xStep,output,x*channels,toneLut)
    }

    internal fun finishRender() { elapsedMs = (System.nanoTime()-started)/1_000_000 }

    internal fun writePixel(p: Int,output: FloatArray,out: Int,toneLut: FloatArray? = null) {
        // The quadratic background shares coordinates across channels. Keep the exact
        // division/order from BackgroundPixels.sample; reciprocal multiplication can round differently.
        val backgroundX = if (source.hasCorrection) 2.0*(p%width+.5)/width-1 else 0.0
        val backgroundY = if (source.hasCorrection) 2.0*(p/width+.5)/height-1 else 0.0
        val r = source.sample(p,0,backgroundX,backgroundY)
        val g = if (channels == 3) source.sample(p,1,backgroundX,backgroundY) else r
        val b = if (channels == 3) source.sample(p,2,backgroundX,backgroundY) else r
        if (parameters.preset == ProcessingPreset.RAW) {
            output[out] = r
            if (channels == 3) { output[out+1] = g; output[out+2] = b }
            return
        }
        // Retain the old Float luminance rounding even on the allocation-free path.
        val original = (strip?.luminance(p) ?: luma?.get(p))?.toDouble() ?: (if (channels == 1) r.toDouble()
            else r*gains[0]*.2126+g*gains[1]*.7152+b*gains[2]*.0722).toFloat().toDouble()
        var value = original
        val filterPixel = if (strip == null) p else p - strip.start * width
        val sharp = detailBlur ?: strip?.detail
        if (sharp != null) {
            val detail = value - sharp[filterPixel]
            val gated = sign(detail)*max(0.0,abs(detail)-noise*1.5)
            var lo = original; var hi = original
            val x = p%width; val y = p/width
            for (oy in -1..1) for (ox in -1..1) {
                val i = (y+oy).coerceIn(0,height-1)*width+(x+ox).coerceIn(0,width-1)
                val neighbor = (strip?.luminance(i) ?: luma!![i]).toDouble()
                lo = min(lo,neighbor); hi = max(hi,neighbor)
            }
            value = (value+parameters.sharpening*gated).coerceIn(lo,hi)
        }
        val contrast = contrastBlur ?: strip?.contrastBlur
        if (contrast != null) {
            val detail = value - contrast[filterPixel]
            value += sign(detail)*max(0.0,abs(detail)-noise*1.5)*parameters.localContrast/(1+8*max(value,0.0))
        }
        val displayValue = if (multiscale != null && parameters.displayVersion >= 3) {
            multiscaleRemap(value, p, multiscale)
        } else value
        val mapped = if (toneLut == null) mapToneExact(displayValue) else mapTonePreview(displayValue,toneLut)
        if (channels == 1) output[out] = mapped.toFloat()
        else {
            val colorScale = if (original > 1e-10) mapped/original else 0.0
            var chroma = 1.0
            for (c in 0..2) {
                val sample = when (c) { 0 -> r; 1 -> g; else -> b }
                val delta = (sample*gains[c]*colorScale-mapped)*saturation
                if (delta > 0) chroma = min(chroma,(1-mapped)/delta)
                if (delta < 0) chroma = min(chroma,-mapped/delta)
            }
            for (c in 0..2) {
                val sample = when (c) { 0 -> r; 1 -> g; else -> b }
                output[out+c] = (mapped+(sample*gains[c]*colorScale-mapped)*saturation*chroma.coerceIn(0.0,1.0)).coerceIn(0.0,1.0).toFloat()
            }
        }
    }

    /**
     * MAS-like multiscale transfer: normalize against a local low-frequency pedestal,
     * lift the background around a stable midtone, and add noise-gated detail after
     * the nonlinear curve. The low-resolution model bounds memory and remains smooth.
     */
    private fun multiscaleRemap(value: Double, p: Int, model: StackMultiscaleModel): Double {
        val x = (p % width) / multiscaleRangeX
        val y = (p / width) / multiscaleRangeY
        val background = model.backgroundAt(x, y)
        val midscale = model.structureAt(x, y)
        val coarse = background - midscale
        val fine = value - background
        val gate = max(model.noise * 3.5, range * .001)
        val excess = max(0.0, abs(fine) - gate)
        val gatedFine = sign(fine) * excess * excess / (excess + gate)
        val midGain = if (parameters.preset == ProcessingPreset.NATURAL) 1.25 else 1.65
        val fineGain = if (parameters.preset == ProcessingPreset.NATURAL) .55 else .85
        return coarse + midscale * midGain + gatedFine * fineGain
    }

    private fun mapToneExact(value: Double): Double {
        var mapped = value.coerceIn(0.0,1.0)
        if (parameters.stretchEnabled) {
            mapped = ((value-parameters.blackPoint)/range).coerceAtLeast(0.0)
            if (parameters.displayVersion == 1) mapped = mapped.coerceAtMost(1.0)
            mapped = mapNormalizedToneExact(mapped)
        }
        return mapped.coerceIn(0.0,1.0)
    }

    private fun mapNormalizedToneExact(normalized: Double): Double {
        var mapped = if (parameters.curve > 0) asinh(parameters.curve*normalized)/curveNorm else normalized
        val displayShoulder = if (parameters.displayVersion >= 3)
            max(parameters.highlightCompression,.58) else parameters.highlightCompression
        if (parameters.displayVersion == 2) mapped = compressHighlights(mapped,displayShoulder)
        val m = parameters.midtone
        mapped = if (mapped <= 0 || mapped >= 1) mapped else ((m-1)*mapped)/((2*m-1)*mapped-m)
        mapped = if (mapped <= 0 || mapped >= 1) mapped
            else 1.0-(1.0-mapped).pow(parameters.brightness)
        if (parameters.displayVersion >= 3) return compressHighlights(mapped, displayShoulder)
        if (parameters.displayVersion == 2) return mapped
        val shoulder = parameters.highlightCompression
        return (1-shoulder)*mapped+shoulder*(1-exp(-2*mapped))/(1-exp(-2.0))
    }

    private fun mapTonePreview(value: Double,toneLut: FloatArray): Double {
        val normalized = ((value-parameters.blackPoint)/range).coerceAtLeast(0.0)
        if (normalized <= 0.0) return toneLut[0].toDouble()
        if (normalized > 1.0 && parameters.displayVersion >= 2) return mapNormalizedToneExact(normalized).coerceIn(0.0,1.0)
        if (normalized >= 1.0) return toneLut[PREVIEW_TONE_LUT_INTERVALS].toDouble()
        val position = normalized*PREVIEW_TONE_LUT_INTERVALS
        val index = position.toInt()
        val fraction = position-index
        return toneLut[index]+(toneLut[index+1]-toneLut[index])*fraction
    }

    private fun previewToneLut(): FloatArray? {
        if (parameters.preset == ProcessingPreset.RAW || !parameters.stretchEnabled) return null
        previewToneLut?.let { return it }
        return synchronized(this) {
            previewToneLut ?: FloatArray(PREVIEW_TONE_LUT_INTERVALS+1) { index ->
                mapNormalizedToneExact(index.toDouble()/PREVIEW_TONE_LUT_INTERVALS).coerceIn(0.0,1.0).toFloat()
            }.also { previewToneLut = it }
        }
    }

    private companion object {
        const val PREVIEW_TONE_LUT_INTERVALS = 8192
    }
}

/** Unit slope at the knee; finite highlights above the display white retain their ordering. */
internal fun compressHighlights(value: Double, strength: Double): Double {
    if (strength <= 0.0) return value.coerceIn(0.0,1.0)
    val knee = 1.0-strength
    if (value <= knee) return value.coerceAtLeast(0.0)
    return knee+strength*(value-knee)/(value-knee+strength)
}
interface StackProcessingResult {
    val parameters: StackProcessingParameters
    val background: BackgroundModel?
    val whiteBalanceGains: List<Double>
    val elapsedMs: Long
}
data class ProcessedStack(val image: LinearImage, override val parameters: StackProcessingParameters,
    override val background: BackgroundModel?, override val whiteBalanceGains: List<Double>, override val elapsedMs: Long): StackProcessingResult

/** Recomputed from the original every time. Full-image processing retains exact scalar tone mapping. */
object StackPostProcessor {
    fun process(linear: LinearImage, parameters: StackProcessingParameters, cancelled: () -> Boolean = { false }): ProcessedStack {
        val start = System.nanoTime()
        val prepared = prepare(linear,parameters,cancelled=cancelled)
        if (parameters.preset == ProcessingPreset.RAW)
            return ProcessedStack(linear,parameters,null,prepared.whiteBalanceGains,(System.nanoTime()-start)/1_000_000)
        val output = FloatArray(linear.pixels.size)
        for (y in 0 until linear.height) {
            if (cancelled()) throw CancellationException("Postprocessing cancelled")
            for (x in 0 until linear.width) {
                val p = y*linear.width+x
                prepared.writePixel(p,output,p*linear.channels)
            }
        }
        return ProcessedStack(LinearImage(linear.width,linear.height,linear.channels,output),parameters,
            prepared.background,prepared.whiteBalanceGains,(System.nanoTime()-start)/1_000_000)
    }

    /** Prepare reusable tone mapping without an output image. Only enabled spatial filters
     * allocate full-resolution luminance/blur planes; the common no-filter path allocates none. */
    fun prepare(linear: LinearSamples, parameters: StackProcessingParameters,
                backgroundCache: BackgroundModelCache? = null, cancelled: () -> Boolean = { false }): PreparedStack =
        prepareInternal(linear, parameters, backgroundCache, false, cancelled)

    internal fun prepareExport(linear: LinearSamples, parameters: StackProcessingParameters,
                               backgroundCache: BackgroundModelCache?, cancelled: () -> Boolean): PreparedStack =
        prepareInternal(linear, parameters, backgroundCache, true, cancelled)

    private fun prepareInternal(linear: LinearSamples, parameters: StackProcessingParameters,
                                backgroundCache: BackgroundModelCache?, striped: Boolean, cancelled: () -> Boolean): PreparedStack {
        val start = System.nanoTime()
        require(parameters.whitePoint > parameters.blackPoint && parameters.whitePoint.isFinite() && parameters.blackPoint.isFinite())
        require(parameters.midtone in .01.. .99 && parameters.curve in 0.0..200.0 && parameters.brightness in .05..8.0)
        require(parameters.sharpening in 0.0..2.0 && parameters.localContrast in 0.0..1.0 && parameters.highlightCompression in 0.0..1.0)
        require(parameters.redBalance in .25..4.0 && parameters.blueBalance in .25..4.0 && parameters.saturation in 0.0..2.0)
        require(parameters.displayVersion in 1..3) { "Unsupported display processing version" }
        if (cancelled()) throw CancellationException("Processing cancelled")
        if (parameters.preset == ProcessingPreset.RAW) return PreparedStack(BackgroundPixels(linear,null),parameters,
            null,doubleArrayOf(1.0,1.0,1.0),null,null,null,0.0,start)
        val source = displaySource(linear,parameters,backgroundCache,cancelled)
        val bg = source.model
        val count = linear.pixelCount
        val gains = whiteBalance(source,parameters,cancelled)
        val filters = parameters.sharpening > 0 || parameters.localContrast > 0
        val strip = if (filters && striped) StackFilterStrip(source, gains, parameters.sharpening > 0, parameters.localContrast > 0, cancelled) else null
        val luma = if (filters && !striped) FloatArray(count) else null
        if (luma != null) for (p in 0 until count) {
            if (p % 32768 == 0 && cancelled()) throw CancellationException("Stretch cancelled")
            luma[p] = balancedLuminance(source,gains,p).toFloat()
        }
        // Separable bounded-radius blur is only allocated when requested. Detail threshold tracks
        // high frequency noise, and range clamping prevents overshoot at planetary/stellar edges.
        val detailBlur = if (luma != null && parameters.sharpening > 0) blur(luma,linear.width,linear.height,1,cancelled) else null
        val contrastBlur = if (luma != null && parameters.localContrast > 0) blur(luma,linear.width,linear.height,max(2,min(linear.width,linear.height)/80).coerceAtMost(16),cancelled) else null
        var noise = 0.0
        if (filters) {
            fun level(p: Int) = luma?.get(p) ?: balancedLuminance(source,gains,p).toFloat()
            val noiseSamples = ArrayList<Double>()
            val stride = max(1,count/12000)
            for (p in 0 until count - 1 step stride) if (p % linear.width != linear.width-1) noiseSamples += abs(level(p+1)-level(p)).toDouble()
            noise = StarRegistration.median(noiseSamples)/.9538726
        }
        val multiscale = if (parameters.displayVersion >= 3 && parameters.stretchEnabled)
            buildMultiscale(source,gains,cancelled) else null
        return PreparedStack(source,parameters,bg,gains,luma,detailBlur,contrastBlur,noise,start,multiscale,strip)
    }

    /** Bounded low-resolution background plus midscale structure. The full-resolution image is
     * only sampled on this grid, so live rendering cost does not scale with sensor resolution. */
    private fun buildMultiscale(
        source: BackgroundPixels,
        gains: DoubleArray,
        cancelled: () -> Boolean
    ): StackMultiscaleModel? {
        val image = source.image
        val longest = max(image.width, image.height)
        val width = max(24, image.width * 320 / longest)
        val height = max(24, image.height * 320 / longest)
        val count = width * height
        val luminance = FloatArray(count)
        val valid = BooleanArray(count)
        for (gy in 0 until height) {
            if (gy % 16 == 0 && cancelled()) throw CancellationException("Multiscale stretch cancelled")
            for (gx in 0 until width) {
                val sx = ((gx + .5) * image.width / width).toInt().coerceIn(0, image.width - 1)
                val sy = ((gy + .5) * image.height / height).toInt().coerceIn(0, image.height - 1)
                val p = sy * image.width + sx
                val value = balancedLuminance(source, gains, p)
                if (value.isFinite()) {
                    luminance[gy * width + gx] = value.toFloat()
                    valid[gy * width + gx] = true
                }
            }
        }
        if (valid.count { it } < max(16, count / 2)) return null
        val background = FloatArray(count)
        val radius = 3
        // Both median passes use the same small primitive workspace across the whole grid.
        val values = FloatArray((radius * 2 + 1) * (radius * 2 + 1))
        fun median(n: Int): Float {
            if (n == 0) return 0f
            java.util.Arrays.sort(values, 0, n)
            return if (n % 2 == 1) values[n / 2]
                else ((values[n / 2 - 1].toDouble() + values[n / 2]) * .5).toFloat()
        }
        for (gy in 0 until height) for (gx in 0 until width) {
            if (gx == 0 && cancelled()) throw CancellationException("Multiscale stretch cancelled")
            var n = 0
            for (oy in -radius..radius) for (ox in -radius..radius) {
                val x = (gx + ox).coerceIn(0, width - 1)
                val y = (gy + oy).coerceIn(0, height - 1)
                if (valid[y * width + x]) values[n++] = luminance[y * width + x]
            }
            background[gy * width + gx] = median(n)
        }
        // A second median pass separates broad background from the midscale structure.
        val structure = FloatArray(count)
        for (gy in 0 until height) for (gx in 0 until width) {
            var n = 0
            for (oy in -1..1) for (ox in -1..1) {
                val x = (gx + ox).coerceIn(0, width - 1)
                val y = (gy + oy).coerceIn(0, height - 1)
                values[n++] = background[y * width + x]
            }
            structure[gy * width + gx] = background[gy * width + gx] - median(n)
        }
        val samples = ArrayList<Double>(count / 4)
        for (gy in 1 until height - 1 step 2) for (gx in 1 until width - 1 step 2) {
            val center = luminance[gy * width + gx].toDouble()
            val left = luminance[gy * width + gx - 1].toDouble()
            val right = luminance[gy * width + gx + 1].toDouble()
            val up = luminance[(gy - 1) * width + gx].toDouble()
            val down = luminance[(gy + 1) * width + gx].toDouble()
            samples += (abs(center - left) + abs(center - right) + abs(center - up) + abs(center - down)) / 4.0
        }
        val noise = StarRegistration.median(samples) / .9538726
        return StackMultiscaleModel(width,height,background,structure,noise)
    }

    internal fun balancedLuminance(source: BackgroundPixels,gains: DoubleArray,p: Int): Double =
        if (source.image.channels == 1) source.sample(p,0).toDouble()
        else source.sample(p,0)*gains[0]*.2126+source.sample(p,1)*gains[1]*.7152+source.sample(p,2)*gains[2]*.0722

    internal fun displaySource(linear: LinearSamples,parameters: StackProcessingParameters,
                               backgroundCache: BackgroundModelCache? = null,cancelled: () -> Boolean = { false }): BackgroundPixels {
        val bg = if (parameters.background.enabled) backgroundCache?.model(linear,parameters.background,cancelled)
            ?: BackgroundGradient.estimate(linear,parameters.background,cancelled) else null
        return BackgroundPixels(linear,bg)
    }

    internal fun whiteBalance(source:BackgroundPixels,p:StackProcessingParameters,
                              cancelled: () -> Boolean = { false }):DoubleArray {
        val image = source.image
        if (!p.whiteBalanceEnabled) return doubleArrayOf(1.0,1.0,1.0)
        val gains=doubleArrayOf(p.redBalance,1.0,p.blueBalance)
        if(!p.autoWhiteBalance || image.channels!=3) return gains
        val ratiosR=ArrayList<Double>(); val ratiosB=ArrayList<Double>()
        val count=image.width*image.height; val stride=max(1,count/20000)
        val levels=ArrayList<Double>()
        for(i in 0 until count step stride) {
            if (i/stride%1024 == 0 && cancelled()) throw CancellationException("White balance cancelled")
            val level=source.luminance(i)
            if(p.displayVersion==1 || level.isFinite() && level>0) levels+=level
        }
        if(levels.size<16) return gains
        levels.sort(); val low=levels[(levels.size*.30).toInt()]
        val high=levels[(levels.size*(if(p.displayVersion==1) .95 else .70)).toInt()]
        for(i in 0 until count step stride) {
            if (i/stride%1024 == 0 && cancelled()) throw CancellationException("White balance cancelled")
            val r=source.sample(i,0).toDouble(); val g=source.sample(i,1).toDouble(); val b=source.sample(i,2).toDouble(); val l=source.luminance(i)
            val floor=if(p.displayVersion==1) .0001 else 1e-8
            val aboveLow=if(p.displayVersion==1) l>max(floor,low) else l>=max(floor,low)
            if(aboveLow && l<=high && r.isFinite() && g.isFinite() && b.isFinite() &&
                max(r,max(g,b))<.95 && min(r,min(g,b))>floor) { ratiosR+=g/r; ratiosB+=g/b }
        }
        if(ratiosR.size>=16) { gains[0]*=StarRegistration.median(ratiosR).coerceIn(.5,2.0); gains[2]*=StarRegistration.median(ratiosB).coerceIn(.5,2.0) }
        return gains
    }

    private fun blur(input:FloatArray,w:Int,h:Int,radius:Int,cancelled:()->Boolean):FloatArray {
        val horizontal=FloatArray(input.size); val out=FloatArray(input.size); val divisor=radius*2+1
        for(y in 0 until h) {
            if(cancelled()) throw CancellationException("Detail filter cancelled")
            var sum=0.0; for(k in -radius..radius) sum+=input[y*w+k.coerceIn(0,w-1)]
            for(x in 0 until w) { horizontal[y*w+x]=(sum/divisor).toFloat(); sum-=input[y*w+(x-radius).coerceIn(0,w-1)]; sum+=input[y*w+(x+radius+1).coerceIn(0,w-1)] }
        }
        for(x in 0 until w) {
            if(x%32==0 && cancelled()) throw CancellationException("Detail filter cancelled")
            var sum=0.0; for(k in -radius..radius) sum+=horizontal[k.coerceIn(0,h-1)*w+x]
            for(y in 0 until h) { out[y*w+x]=(sum/divisor).toFloat(); sum-=horizontal[(y-radius).coerceIn(0,h-1)*w+x]; sum+=horizontal[(y+radius+1).coerceIn(0,h-1)*w+x] }
        }
        return out
    }
}
