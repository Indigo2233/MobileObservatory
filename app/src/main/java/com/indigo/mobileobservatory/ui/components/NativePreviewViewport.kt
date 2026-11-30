package com.indigo.mobileobservatory.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.indigo.mobileobservatory.camera.PreviewScale
import com.indigo.mobileobservatory.camera.Roi
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal class NativePreviewViewport(
    private val viewport: IntSize,
    private val image: IntSize,
    private val rotation: Int,
    private val flipH: Boolean,
    private val flipV: Boolean,
    offset: Offset,
    private val scale: Float = 1f
) {
    private val halfWidth = image.width / 2f
    private val halfHeight = image.height / 2f
    private val swapped = rotation == 90 || rotation == 270
    private val rotatedWidth = if (swapped) image.height else image.width
    private val rotatedHeight = if (swapped) image.width else image.height
    val pan = clampPan(offset)

    // Align source pixel edges to physical screen pixels, including odd dimensions.
    val center = (Offset(viewport.width / 2f, viewport.height / 2f) + pan).let { center ->
        if (scale == 1f) Offset(
            (center.x - rotatedWidth / 2f).roundToInt() + rotatedWidth / 2f,
            (center.y - rotatedHeight / 2f).roundToInt() + rotatedHeight / 2f
        ) else center
    }

    fun visibleRegion(): Roi? {
        val corners = listOf(Offset.Zero, Offset(viewport.width.toFloat(), 0f),
            Offset(0f, viewport.height.toFloat()), Offset(viewport.width.toFloat(), viewport.height.toFloat())).map(::toImage)
        val left = floor(corners.minOf { it.x }).toInt().coerceIn(0, image.width)
        val top = floor(corners.minOf { it.y }).toInt().coerceIn(0, image.height)
        val right = ceil(corners.maxOf { it.x }).toInt().coerceIn(0, image.width)
        val bottom = ceil(corners.maxOf { it.y }).toInt().coerceIn(0, image.height)
        return if (right > left && bottom > top) Roi(left, top, right - left, bottom - top) else null
    }

    private fun toImage(point: Offset): Offset {
        val delta = (point - center) / scale
        val x = if (flipH) -delta.x else delta.x
        val y = if (flipV) -delta.y else delta.y
        val unrotated = when (rotation) {
            90 -> Offset(y, -x)
            180 -> Offset(-x, -y)
            270 -> Offset(-y, x)
            else -> Offset(x, y)
        }
        return unrotated + Offset(halfWidth, halfHeight)
    }

    fun clampPan(pan: Offset): Offset {
        val maxX = ((rotatedWidth * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((rotatedHeight * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
    }
}

internal fun nativePreviewSampleStep(scale: Float, region: Roi): Int {
    if (scale >= 1f) return 1
    var step = 1
    while (step * 2 * scale <= 1f) step *= 2
    while ((region.width / step + 1L) * (region.height / step + 1) > PreviewScale.MAX_PIXELS) step *= 2
    return step
}

internal fun previewFitScale(viewport: IntSize, image: IntSize, rotation: Int, fillWidth: Boolean): Float {
    val swapped = rotation == 90 || rotation == 270
    val width = if (swapped) image.height else image.width
    val height = if (swapped) image.width else image.height
    val widthScale = viewport.width.toFloat() / width
    return if (fillWidth) widthScale else minOf(widthScale, viewport.height.toFloat() / height)
}
