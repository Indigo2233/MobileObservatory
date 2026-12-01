package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.LinearImage
import com.indigo.mobileobservatory.stacking.LinearPixelDecoder
import com.indigo.mobileobservatory.stacking.PixelRoi
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.stacking.PlanetaryImageEdges
import com.indigo.mobileobservatory.stacking.PlanetaryQualityEstimator
import com.indigo.mobileobservatory.stacking.PlanetaryRejection
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

enum class FocusTarget { STAR, PLANET }
enum class FocusIssue { NO_SIGNAL, SATURATED, INVALID_FRAME }

/** Star HFD in delivered pixels, or relative planetary edge sharpness. Brightness is linear % of full scale. */
data class FocusReading(val detail: Float?, val brightnessPercent: Float?, val issue: FocusIssue? = null)

/** Preview-worker owned. Only the selected native region is decoded, before display stretch or white balance. */
class FocusMeter {
    private val workspace = LinearPixelDecoder.SensorWorkspace()
    private var luma = FloatArray(0)
    private var visited = BooleanArray(0)
    private var component = IntArray(0)
    private val skySamples = FloatArray(1024)
    private val rings = DoubleArray(ceil(hypot(MAX_EDGE.toDouble(), MAX_EDGE.toDouble()) * 8).toInt() + 2)

    fun release() {
        workspace.release()
        luma = FloatArray(0)
        visited = BooleanArray(0)
        component = IntArray(0)
    }

    fun measure(frame: FrameData, traits: PixelTraits?, region: Roi, target: FocusTarget): FocusReading {
        if (frame.previewOnly || region.width !in MIN_EDGE..MAX_EDGE || region.height !in MIN_EDGE..MAX_EDGE ||
            region.x < 0 || region.y < 0 || region.x.toLong() + region.width > frame.width ||
            region.y.toLong() + region.height > frame.height ||
            frame.width.toLong() * frame.height > frame.data.size / frame.bytesPerPixel) {
            return FocusReading(null, null, FocusIssue.INVALID_FRAME)
        }
        val format = frame.pixelFormat
        val sensor = try {
            LinearPixelDecoder.decodeSensorRegionBorrowed(frame.data, frame.width * if (format.isRgb) 3 else 1,
                PixelRoi(region.x, region.y, region.width, region.height), format, traits ?: PixelTraits(),
                workspace = workspace)
        } catch (_: IllegalArgumentException) {
            return FocusReading(null, null, FocusIssue.INVALID_FRAME)
        }
        val image = luminance(sensor, format.isBayer)
        val bits = traits?.validBits ?: format.nativeBits
        val quantum = 1f / ((1 shl bits) - 1)
        return when (target) {
            FocusTarget.STAR -> star(image, sensor, quantum, format.isBayer)
            FocusTarget.PLANET -> planet(image, sensor, quantum, format.isBayer)
        }
    }

    private fun luminance(sensor: LinearImage, bayer: Boolean): LinearImage {
        if (!bayer && sensor.channels == 1) return sensor
        if (luma.size != sensor.pixelCount) luma = FloatArray(sensor.pixelCount)
        if (bayer) {
            // Sliding complete CFA cells suppress the colour grid and preserve the native pixel distance.
            for (y in 0 until sensor.height) {
                val row = y.coerceAtMost(sensor.height - 2) * sensor.width
                for (x in 0 until sensor.width) {
                    val i = row + x.coerceAtMost(sensor.width - 2)
                    val p = sensor.pixels
                    luma[y * sensor.width + x] = (p[i] + p[i + 1] + p[i + sensor.width] + p[i + sensor.width + 1]) * .25f
                }
            }
        } else {
            for (i in luma.indices) luma[i] = sensor.luminanceAt(i)
        }
        return LinearImage(sensor.width, sensor.height, 1, luma)
    }

    private data class Source(val first: Int, val sky: Float, val threshold: Float)

    private fun source(image: LinearImage, quantum: Float): Source? {
        val p = image.pixels
        val n = minOf(p.size, skySamples.size)
        for (i in 0 until n) skySamples[i] = p[i * p.size / n]
        java.util.Arrays.sort(skySamples, 0, n)
        val sky = skySamples[n / 2]
        for (i in 0 until n) skySamples[i] = abs(skySamples[i] - sky)
        java.util.Arrays.sort(skySamples, 0, n)
        val noise = skySamples[n / 2] * 1.4826f
        val threshold = sky + maxOf(quantum, 3f * noise)
        val w = image.width
        var peak = sky + maxOf(2f * quantum, 5f * noise)
        var first = -1
        for (y in 2 until image.height - 2) for (x in 2 until w - 2) {
            val i = y * w + x
            // Both sides must carry signal. A hot pixel can contaminate four adjacent CFA cell means.
            val support = maxOf(minOf(p[i - 2], p[i + 2]), minOf(p[i - 2 * w], p[i + 2 * w]))
            val value = minOf(p[i], support)
            if (value > peak) { peak = value; first = i }
        }
        return if (first < 0) null else Source(first, sky, threshold)
    }

    /** Connected source prevents a second star in the box from contributing to size or peak. */
    private fun componentSize(image: LinearImage, source: Source): Int {
        val p = image.pixels
        if (component.size < p.size) {
            component = IntArray(p.size)
            visited = BooleanArray(p.size)
        } else visited.fill(false, 0, p.size)
        component[0] = source.first
        visited[source.first] = true
        var size = 1
        var next = 0
        while (next < size) {
            val seed = component[next++]
            val x = seed % image.width
            val y = seed / image.width
            for (yy in maxOf(0, y - 1)..minOf(image.height - 1, y + 1)) {
                for (xx in maxOf(0, x - 1)..minOf(image.width - 1, x + 1)) {
                    val i = yy * image.width + xx
                    if (!visited[i] && p[i] > source.threshold) {
                        visited[i] = true
                        component[size++] = i
                    }
                }
            }
        }
        return size
    }

    private fun star(image: LinearImage, sensor: LinearImage, quantum: Float, bayer: Boolean): FocusReading {
        val source = source(image, quantum) ?: return highlights(image, sensor,
            PixelRoi(0, 0, image.width, image.height), bayer).unresolved()
        val n = componentSize(image, source)
        if (n < 5) return noSignal()
        var flux = 0.0
        var mx = 0.0
        var my = 0.0
        var peak = 0f
        var second = 0f
        var clipped = 0
        var atEdge = false
        for (j in 0 until n) {
            val i = component[j]
            val x = i % image.width
            val y = i / image.width
            val value = image.pixels[i]
            if (value >= peak) { second = peak; peak = value } else if (value > second) second = value
            val weight = (value - source.sky).toDouble()
            flux += weight
            mx += x * weight
            my += y * weight
            // Source-channel clipping is detectable even when the composite luminance is below white.
            if (isClipped(sensor, i)) clipped++
            if (x == 0 || x == image.width - 1 || y == 0 || y == image.height - 1) atEdge = true
        }
        val brightness = second * 100f
        if (clipped > 0) return FocusReading(null, brightness, FocusIssue.SATURATED)
        if (atEdge || flux <= 0.0) return FocusReading(null, brightness, FocusIssue.NO_SIGNAL)
        val cx = mx / flux
        val cy = my / flux
        rings.fill(0.0)
        // Bin the encircled light in 1/8-pixel annuli; no per-pixel sort or fixed small-star aperture.
        for (j in 0 until n) {
            val i = component[j]
            val distance = hypot((i % image.width) - cx, (i / image.width) - cy)
            rings[(distance * 8).toInt()] += (image.pixels[i] - source.sky).toDouble()
        }
        var enclosed = 0.0
        for (i in rings.indices) {
            val light = rings[i]
            if (enclosed + light >= flux * .5) {
                val radius = (i + (flux * .5 - enclosed) / light) / 8
                return FocusReading((2 * radius).toFloat(), brightness)
            }
            enclosed += light
        }
        return noSignal()
    }

    private fun planet(image: LinearImage, sensor: LinearImage, quantum: Float, bayer: Boolean): FocusReading {
        var region = PixelRoi(0, 0, image.width, image.height)
        var quality = PlanetaryQualityEstimator.measure(image, region, SOFTWARE_EDGES)
        if (quality.rejection == PlanetaryRejection.LOW_SIGNAL || quality.rejection == PlanetaryRejection.NOISE) {
            // A small disk in a wide selection can fall below the stacker's 98th percentile.
            val source = source(image, quantum)
            if (source != null) {
                val n = componentSize(image, source)
                var left = image.width; var right = 0; var top = image.height; var bottom = 0
                for (j in 0 until n) {
                    val x = component[j] % image.width
                    val y = component[j] / image.width
                    left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y)
                }
                val x0 = maxOf(0, left - 6); val y0 = maxOf(0, top - 6)
                val w = minOf(image.width, right + 7) - x0; val h = minOf(image.height, bottom + 7) - y0
                if (n >= 8 && w >= 12 && h >= 12 && w * h < image.pixelCount) {
                    region = PixelRoi(x0, y0, w, h)
                    quality = PlanetaryQualityEstimator.measure(image, region, SOFTWARE_EDGES)
                }
            }
        }
        val bright = highlights(image, sensor, region, bayer)
        if (quality.rejection == PlanetaryRejection.SATURATION) return bright.saturated()
        if (quality.rejection != PlanetaryRejection.NONE) return bright.unresolved()
        // Judge clipping against the disk rather than all of the sky surrounding it.
        val litSamples = quality.targetFraction * region.width * region.height
        if (bright.clipped >= 3 && bright.clipped > .10 * litSamples) return bright.saturated()
        val sharpness = 100 * quality.sharpness / quality.contrast
        return FocusReading(sharpness.toFloat(), bright.peakPercent)
    }

    private data class Highlights(val peakPercent: Float, val clipped: Int, val broadlyClipped: Boolean) {
        fun saturated() = FocusReading(null, peakPercent, FocusIssue.SATURATED)
        fun unresolved() = if (broadlyClipped) saturated() else FocusReading(null, null, FocusIssue.NO_SIGNAL)
    }

    /** A featureless clipped channel cannot be diagnosed from its luminance contrast.
     * A few isolated hot pixels do not count as an overexposed field. */
    private fun highlights(image: LinearImage, sensor: LinearImage, region: PixelRoi, bayer: Boolean): Highlights {
        val clipped = IntArray(if (bayer) 4 else 1)
        val counts = IntArray(clipped.size)
        var peak = 0f
        var second = 0f
        for (y in region.top until region.bottom) for (x in region.left until region.right) {
            val i = y * image.width + x
            val value = image.pixels[i]
            if (value >= peak) { second = peak; peak = value } else if (value > second) second = value
            val phase = if (bayer) (y and 1) * 2 + (x and 1) else 0
            counts[phase]++
            if (isClipped(sensor, i)) clipped[phase]++
        }
        val broad = clipped.indices.any { counts[it] > 0 && clipped[it] * 2 >= counts[it] }
        return Highlights(second * 100f, clipped.sum(), broad)
    }
    // A packed 10/12/14-bit ADC can reach 65472/65520/65532 in a declared 16-bit container.
    private fun isClipped(sensor: LinearImage, pixel: Int): Boolean =
        (0 until sensor.channels).any { sensor.pixels[pixel * sensor.channels + it] >= .999f }

    private fun noSignal() = FocusReading(null, null, FocusIssue.NO_SIGNAL)

    companion object {
        const val MIN_EDGE = 12
        const val MAX_EDGE = 256
        private val SOFTWARE_EDGES = PlanetaryImageEdges(false, false, false, false)
    }
}
