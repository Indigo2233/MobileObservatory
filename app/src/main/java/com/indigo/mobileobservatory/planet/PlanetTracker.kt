package com.indigo.mobileobservatory.planet

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.guide.GuideImage
import com.indigo.mobileobservatory.stacking.ChannelOrder
import com.indigo.mobileobservatory.stacking.PixelTraits
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** A single consumer calls measure while the camera owns the buffer. No frame is retained. */
class PlanetTracker {
    private var pixels = IntArray(0)
    private var queue = IntArray(0)
    private val skySample = IntArray(1024)
    private val differences = IntArray(skySample.size)
    private val brightSample = IntArray(skySample.size)
    private var previous: PlanetObservation? = null
    private var acquired: PlanetObservation? = null
    private var confirmations = 0
    private var frameWidth = 0
    private var frameHeight = 0
    private var format: PixelFormat? = null
    private var layout: PixelTraits? = null
    private var generation: Long? = null
    private var lastId: Long? = null
    private var lastTimestamp: Long? = null

    fun reset() {
        previous = null
        acquired = null
        confirmations = 0
        lastId = null
        lastTimestamp = null
    }

    fun measure(frame: FrameData, traits: PixelTraits? = null, sinceMeasurementMs: Long = 0): PlanetObservation? {
        if (frameWidth != frame.width || frameHeight != frame.height || format != frame.pixelFormat ||
            generation != frame.captureGeneration || layout != traits) {
            reset()
            frameWidth = frame.width
            frameHeight = frame.height
            format = frame.pixelFormat
            generation = frame.captureGeneration
            layout = traits
        }
        if (frame.previewOnly || frameWidth < 8 || frameHeight < 8 ||
            frameWidth.toLong() * frameHeight > frame.data.size / frame.bytesPerPixel) {
            previous = null
            confirmations = 0
            return null
        }
        if (frame.frameId == lastId && frame.timestamp == lastTimestamp) return null
        lastId = frame.frameId
        lastTimestamp = frame.timestamp
        // Sky and signal are compared in the same native unsigned units. A uniform
        // left/right bit shift scales both, while byte order and RGB order affect the samples.
        val image = GuideImage(frame, traits?.byteOrder != ByteOrder.BIG_ENDIAN,
            traits?.channelOrder == ChannelOrder.BGR)
        val full = Roi(0, 0, frameWidth, frameHeight)
        val prior = previous
        val search = prior?.let { around(it, maxOf(16, ceil(it.radius * 1.7).toInt())) } ?: full
        val candidate = detect(image, search) ?: if (search != full) detect(image, full) else null
        // Keep the disk footprint through cloud or motion. A newly visible moon alone must
        // not become the mount's guide target merely by staying visible for three frames.
        val identity = acquired
        val detected = candidate?.takeIf { identity == null ||
            it.halfWidth in identity.halfWidth * .60..identity.halfWidth * 1.65 &&
            it.halfHeight in identity.halfHeight * .60..identity.halfHeight * 1.65 }
        previous = detected
        if (detected == null) {
            confirmations = 0
            return null
        }
        // One stationary disk must persist. A jump, abrupt size change or loss starts a new lock.
        // With sparse measurements a slowly drifting disk travels several extra pixels.
        // Limit that allowance to one radius: a distant lookalike still needs a fresh lock.
        val driftAllowance = if (prior == null) 0.0 else minOf(prior.radius, sinceMeasurementMs.coerceIn(0, 500) * .02)
        val consistent = prior != null && detected.radius in prior.radius * .65..prior.radius * 1.55 &&
            hypot(detected.x - prior.x, detected.y - prior.y) <= maxOf(4.0, prior.radius * .8) + driftAllowance
        confirmations = if (consistent) minOf(confirmations + 1, 3) else 1
        if (confirmations < 3) return null
        if (acquired == null) acquired = detected
        return detected
    }

    private fun around(target: PlanetObservation, padding: Int): Roi {
        val left = (target.x - target.halfWidth - padding).toInt().coerceIn(0, frameWidth - 1)
        val top = (target.y - target.halfHeight - padding).toInt().coerceIn(0, frameHeight - 1)
        val right = ceil(target.x + target.halfWidth + padding + 1).toInt().coerceIn(left + 1, frameWidth)
        val bottom = ceil(target.y + target.halfHeight + padding + 1).toInt().coerceIn(top + 1, frameHeight)
        return Roi(left, top, right - left, bottom - top)
    }

    private fun detect(image: GuideImage, area: Roi): PlanetObservation? {
        val step = samplingStep(area)
        val coarse = component(image, area, step, null, allowSeed = step > 1) ?: return null
        if (step == 1) return coarse.target
        val detailed = around(coarse.target, maxOf(4, step * 3))
        val fineStep = samplingStep(detailed)
        return if (fineStep < step) component(image, detailed, fineStep, coarse.threshold)?.target
            else coarse.target.takeUnless { coarse.seedOnly }
    }

    private fun samplingStep(area: Roi) =
        ceil(sqrt(area.width.toDouble() * area.height / 49152)).toInt().coerceAtLeast(1)

    private data class Detection(val target: PlanetObservation, val threshold: Int, val seedOnly: Boolean)

    /** Measure the centroid of the connected, illuminated silhouette. Background subtraction and
     * equal weights limit interference from moons, Saturn's bright globe, and individual hot pixels. */
    private fun component(image: GuideImage, area: Roi, step: Int, initialThreshold: Int?, allowSeed: Boolean = false): Detection? {
        // Sample both end pixels, including when the dimensions are not multiples of the stride.
        val columns = (area.width - 2) / step + 2
        val rows = (area.height - 2) / step + 2
        val count = columns * rows
        if (pixels.size < count) {
            pixels = IntArray(count)
            queue = IntArray(count)
        }
        var index = 0
        for (row in 0 until rows) {
            val y = area.y + minOf(row * step, area.height - 1)
            for (col in 0 until columns) {
                val x = area.x + minOf(col * step, area.width - 1)
                pixels[index++] = image.value(x, y)
            }
        }
        val threshold = initialThreshold ?: skyThreshold(count, columns)
        var largest = 0
        var runnerUp = 0
        var best: PlanetObservation? = null
        var seedOnly = false
        for (i in 0 until count) {
            if (pixels[i] <= threshold) continue
            var head = 0
            var tail = enqueue(i, threshold, 0)
            var minX = columns
            var maxX = 0
            var minY = rows
            var maxY = 0
            var sumX = 0L
            var sumY = 0L
            while (head < tail) {
                val current = queue[head++]
                val y = current / columns
                val x = current - y * columns
                minX = minOf(minX, x)
                maxX = maxOf(maxX, x)
                minY = minOf(minY, y)
                maxY = maxOf(maxY, y)
                sumX += x
                sumY += y
                if (x > 0) tail = enqueue(current - 1, threshold, tail)
                if (x + 1 < columns) tail = enqueue(current + 1, threshold, tail)
                if (y > 0) tail = enqueue(current - columns, threshold, tail)
                if (y + 1 < rows) tail = enqueue(current + columns, threshold, tail)
            }
            if (tail < largest) {
                runnerUp = maxOf(runnerUp, tail)
                continue
            }
            runnerUp = largest
            largest = tail
            best = null
            val w = maxX - minX + 1
            val h = maxY - minY + 1
            if (minX == 0 || minY == 0 || maxX == columns - 1 || maxY == rows - 1) continue
            // A distant small disk may occupy only one or two coarse grid cells. Such a seed
            // grants a bounded fine search only; mount motion always needs a resolved footprint.
            seedOnly = tail < 12 || minOf(w, h) < 3
            if ((seedOnly && !allowSeed) || maxOf(w, h) > 5 * minOf(w, h) || tail < w.toLong() * h * .24) continue
            val x = sumX.toDouble() / tail
            val y = sumY.toDouble() / tail
            val halfWidth = (maxOf(x - minX, maxX - x) + .5) * step
            val halfHeight = (maxOf(y - minY, maxY - y) + .5) * step
            best = PlanetObservation(area.x + x * step + image.sensorOffset, area.y + y * step + image.sensorOffset,
                maxOf(halfWidth, halfHeight), halfWidth, halfHeight)
        }
        if (runnerUp >= largest * .55) return null
        return best?.let { Detection(it, threshold, seedOnly) }
    }

    private fun enqueue(index: Int, threshold: Int, tail: Int): Int {
        if (pixels[index] <= threshold) return tail
        pixels[index] = -1
        queue[tail] = index
        return tail + 1
    }

    private fun skyThreshold(count: Int, columns: Int): Int {
        val n = minOf(count, skySample.size)
        for (i in 0 until n) {
            val k = (i.toLong() * count / n).toInt()
            skySample[i] = pixels[k]
            differences[i] = abs(pixels[k] - pixels[minOf(count - 1, k + 1)])
            // A hot CFA pixel can light a 2x2 block in the guide image. Require a
            // signal in both directions before it can set the bright reference.
            val column = k % columns
            brightSample[i] = if (k >= columns && k < count - columns && column in 1 until columns - 1) {
                minOf(pixels[k], minOf(pixels[k - 1], pixels[k + 1]), minOf(pixels[k - columns], pixels[k + columns]))
            } else 0
        }
        Arrays.sort(skySample, 0, n)
        Arrays.sort(differences, 0, n)
        Arrays.sort(brightSample, 0, n)
        val sky = skySample[n * 15 / 100]
        val spread = sky - skySample[n / 20]
        // A planet can occupy far less than 10% of the base ROI. Sample its bright
        // tail so a dim background gradient does not become the measured silhouette.
        // Discard the two brightest samples to limit the influence of hot pixels.
        val diskContrast = brightSample[(n - 3).coerceAtLeast(0)] - sky
        return sky + maxOf(3, spread * 8, differences[n / 2] * 6, diskContrast / 10)
    }
}
