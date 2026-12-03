package com.indigo.mobileobservatory.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.max
import kotlin.math.min

/** The canvas fits the rotated image, then pans and zooms in view coordinates.
 * Sensor coordinates use zero-based pixel centres, exactly as the plate solver does. */
internal class QuickAlignmentViewport(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val mirrored: Boolean,
    val viewport: Size,
    val zoom: Float,
    pan: Offset
) {
    private val rotatedWidth = if (rotation % 180 == 0) width else height
    private val rotatedHeight = if (rotation % 180 == 0) height else width
    val scale = min(viewport.width / rotatedWidth, viewport.height / rotatedHeight) * zoom
    private val maxPanX = max(0f, (rotatedWidth * scale - viewport.width) / 2)
    private val maxPanY = max(0f, (rotatedHeight * scale - viewport.height) / 2)
    val pan = Offset(pan.x.coerceIn(-maxPanX, maxPanX), pan.y.coerceIn(-maxPanY, maxPanY))
    val origin = Offset(viewport.width / 2, viewport.height / 2) + this.pan

    fun sensorPoint(screenPoint: Offset): Offset? {
        if (scale <= 0f) return null
        val p = rotate((screenPoint - origin) / scale, (360 - rotation) % 360)
        val x = (if (mirrored) -p.x else p.x) + width / 2f
        val y = p.y + height / 2f
        if (x !in 0f..width.toFloat() || y !in 0f..height.toFloat()) return null
        return Offset((x - .5f).coerceIn(0f, width - 1f), (y - .5f).coerceIn(0f, height - 1f))
    }

    fun screenPoint(sensorPoint: Offset): Offset {
        val x = sensorPoint.x + .5f - width / 2f
        val y = sensorPoint.y + .5f - height / 2f
        return origin + rotate(Offset(if (mirrored) -x else x, y), rotation) * scale
    }

    private fun rotate(p: Offset, degrees: Int): Offset = when (degrees) {
        0 -> p
        90 -> Offset(-p.y, p.x)
        180 -> -p
        270 -> Offset(p.y, -p.x)
        else -> error("Unsupported image rotation: $degrees")
    }
}
