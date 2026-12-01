package com.indigo.mobileobservatory.stacking

/** Borrowed by one export on the science worker. Two adjacent strips cover star/edge neighbours
 * straddling a strip boundary, without constructing a complete normalized image or count plane. */
internal class PlanetaryExportRows(
    override val width: Int,
    override val height: Int,
    override val channels: Int,
    private val read: (Int, Int, Int, FloatArray, ShortArray) -> Unit
) : LinearSamples {
    private val rows = minOf(STRIP_ROWS, height)
    private inner class Strip {
        var first = -1
        val counts = ShortArray(width * rows)
        val samples = FloatArray(counts.size * channels)
    }
    private val strips = arrayOf(Strip(), Strip())
    private var latest = 0
    private fun strip(pixel: Int): Strip {
        val first = pixel / (width * rows) * rows
        if (strips[latest].first != first) {
            latest = 1 - latest
            val next = strips[latest]
            if (next.first != first) {
                read(first, minOf(rows, height - first), 1, next.samples, next.counts)
                next.first = first
            }
        }
        return strips[latest]
    }

    override val storageBytes: Long get() = 2L * rows * width * (4 * channels + 2)
    override fun sample(index: Int): Float {
        val band = strip(index / channels)
        return band.samples[index - band.first * width * channels]
    }
    override fun allFinite() = (0 until pixelCount * channels).all { sample(it).isFinite() }

    val weights = object : PixelWeights {
        override val size get() = pixelCount
        override val encoding get() = "uint16"
        override fun get(index: Int) = countAt(index).toFloat()
        override fun countAt(index: Int): Int {
            val band = strip(index)
            return band.counts[index - band.first * width].toInt() and 0xffff
        }
        private val limits by lazy(LazyThreadSafetyMode.NONE) {
            var low = 65535
            var high = 0
            for (p in 0 until size) {
                val n = countAt(p)
                low = minOf(low, n)
                high = maxOf(high, n)
            }
            low to high
        }
        override val minimum: Int get() = limits.first
        override val maximum: Int get() = limits.second
    }

    companion object { const val STRIP_ROWS = 16 }
}
