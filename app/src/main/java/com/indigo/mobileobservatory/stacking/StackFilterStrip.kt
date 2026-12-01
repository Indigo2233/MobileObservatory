package com.indigo.mobileobservatory.stacking

import java.util.concurrent.CancellationException

/** The same separable box filter as preview, restricted to a strip plus its source halo.
 * Intermediate horizontal and final vertical results retain the original Float rounding. */
internal class StackFilterStrip(
    private val source: BackgroundPixels,
    private val gains: DoubleArray,
    sharpen: Boolean,
    contrast: Boolean,
    private val cancelled: () -> Boolean
) {
    private val width = source.image.width
    private val height = source.image.height
    private val radius = if (contrast) (minOf(width, height) / 80).coerceIn(2, StackStripeMemory.MAX_RADIUS) else 1
    private val bandRows = minOf(height, StackStripeMemory.FILTER_ROWS)
    private val capacity = width * minOf(height, bandRows + 2 * radius)
    private val luma = FloatArray(capacity)
    private val horizontal = FloatArray(capacity)
    val detail = if (sharpen) FloatArray(width * bandRows) else null
    val contrastBlur = if (contrast) FloatArray(width * bandRows) else null
    var start = -1
        private set
    private var firstSource = 0

    fun luminance(pixel: Int): Float = luma[pixel - firstSource * width]

    fun prepareRow(y: Int) {
        if (start >= 0 && y in start until start + bandRows) return
        start = y / bandRows * bandRows
        val end = minOf(start + bandRows, height)
        firstSource = maxOf(0, start - radius)
        val endSource = minOf(height, end + radius)
        for (sy in firstSource until endSource) {
            if (cancelled()) throw CancellationException("Filter cancelled")
            val out = (sy - firstSource) * width
            for (x in 0 until width)
                luma[out + x] = StackPostProcessor.balancedLuminance(source, gains, sy * width + x).toFloat()
        }
        if (detail != null) blur(1, end, endSource, detail)
        if (contrastBlur != null) blur(radius, end, endSource, contrastBlur)
    }

    private fun blur(r: Int, end: Int, endSource: Int, output: FloatArray) {
        val divisor = 2 * r + 1
        for (sy in firstSource until endSource) {
            val i = (sy - firstSource) * width
            var sum = 0.0
            for (k in -r..r) sum += luma[i + k.coerceIn(0, width - 1)]
            for (x in 0 until width) {
                horizontal[i + x] = (sum / divisor).toFloat()
                sum -= luma[i + (x - r).coerceIn(0, width - 1)]
                sum += luma[i + (x + r + 1).coerceIn(0, width - 1)]
            }
        }
        for (x in 0 until width) {
            var sum = 0.0
            for (k in -r..r) sum += horizontal[((start + k).coerceIn(0, height - 1) - firstSource) * width + x]
            for (y in start until end) {
                output[(y - start) * width + x] = (sum / divisor).toFloat()
                if (y + 1 < end) {
                    sum -= horizontal[((y - r).coerceAtLeast(0) - firstSource) * width + x]
                    sum += horizontal[((y + r + 1).coerceAtMost(height - 1) - firstSource) * width + x]
                }
            }
        }
    }
}
