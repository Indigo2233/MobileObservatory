package com.indigo.mobileobservatory.stacking

/** Peak row storage for full-resolution export. Includes both filter kernels and one live
 * planetary JNI output strip in addition to the two managed strips. */
internal object StackStripeMemory {
    const val FILTER_ROWS = 32
    const val MAX_RADIUS = 16

    fun exportBytes(width: Int, height: Int, channels: Int): Long {
        val strip = minOf(height, PlanetaryExportRows.STRIP_ROWS)
        val filter = minOf(height, FILTER_ROWS)
        val halo = minOf(height, FILTER_ROWS + 2 * MAX_RADIUS)
        val normalized = 3L * strip * (4 * channels + 2)
        val filterBytes = 4L * (2 * halo + 2 * filter)
        val png = channels * (2L * minOf(height, 32) + 6L)
        return width * (normalized + filterBytes + png) + 256L * 1024
    }
}
