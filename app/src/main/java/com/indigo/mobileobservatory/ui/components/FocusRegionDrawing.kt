package com.indigo.mobileobservatory.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.indigo.mobileobservatory.camera.Roi

/** Fit the applied selection into the viewport. Both rectangles use unrotated source pixels. */
internal fun DrawScope.drawFocusRegion(
    image: ImageBitmap, area: Roi, roi: Roi, flipH: Boolean, flipV: Boolean, rotation: Int
) {
    if (roi.width <= 0 || roi.height <= 0 || area.width <= 0 || area.height <= 0) return
    val swapped = rotation == 90 || rotation == 270
    val fit = minOf(size.width / (if (swapped) roi.height else roi.width),
        size.height / (if (swapped) roi.width else roi.height))
    withTransform({
        translate(center.x, center.y)
        scale(if (flipH) -fit else fit, if (flipV) -fit else fit, Offset.Zero)
        rotate(rotation.toFloat(), Offset.Zero)
        translate(-roi.width / 2f, -roi.height / 2f)
    }) {
        clipRect(0f, 0f, roi.width.toFloat(), roi.height.toFloat()) {
            drawImage(image, dstOffset = IntOffset(area.x - roi.x, area.y - roi.y),
                dstSize = IntSize(area.width, area.height), filterQuality = FilterQuality.None)
        }
    }
}
