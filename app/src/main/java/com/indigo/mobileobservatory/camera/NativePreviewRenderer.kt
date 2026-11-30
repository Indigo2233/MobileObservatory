package com.indigo.mobileobservatory.camera

import android.graphics.Bitmap
import com.indigo.mobileobservatory.stacking.PixelTraits
import java.io.RandomAccessFile

data class NativePreviewTile(val bitmap: Bitmap, val region: Roi, val sampleStep: Int = 1) {
    fun covers(visible: Roi): Boolean = region.x <= visible.x && region.y <= visible.y &&
        region.x + region.width >= visible.x + visible.width && region.y + region.height >= visible.y + visible.height
}

internal data class NativePreviewRequest(val width: Int, val height: Int, val region: Roi, val sampleStep: Int = 1)

/** Convert only the requested source region, at the sampling density needed by the viewport. */
internal class NativePreviewRenderer(private val overview: FrameProcessor) {
    data class Input(val frame: FrameData, val traits: PixelTraits?, val region: Roi, val sampleStep: Int)

    private var renderer: FrameProcessor? = null
    private var crop = ByteArray(0)
    private var diskRow = ByteArray(0)

    fun copyRegion(frame: FrameData, traits: PixelTraits?, request: NativePreviewRequest,
                   file: RandomAccessFile? = null): Input? {
        if (frame.width != request.width || frame.height != request.height) return null
        val bayer = frame.pixelFormat.isBayer
        val step = request.sampleStep
        val region = nativePreviewCrop(request.region, frame.width, frame.height, bayer, step) ?: return null
        val bpp = frame.bytesPerPixel
        require(frame.width.toLong() * frame.height * bpp <= (file?.length() ?: frame.data.size.toLong()))
        val width = (region.width - 1) / step + 1
        val height = (region.height - 1) / step + 1
        val rowBytes = width * bpp
        val bytes = rowBytes * height
        if (crop.size < bytes) crop = ByteArray(bytes)
        val sourceRowBytes = region.width * bpp
        if (file != null && step != 1 && diskRow.size < sourceRowBytes) diskRow = ByteArray(sourceRowBytes)
        for (y in 0 until height) {
            val sourceY = PreviewScale.sourceCoordinate(y, step, bayer).coerceAtMost(region.height - 1)
            val start = ((region.y + sourceY) * frame.width + region.x) * bpp
            if (file != null) file.seek(start.toLong())
            if (file != null && step == 1) {
                file.readFully(crop, y * rowBytes, rowBytes)
            } else if (step == 1) {
                frame.data.copyInto(crop, y * rowBytes, start, start + rowBytes)
            } else {
                if (file != null) file.readFully(diskRow, 0, sourceRowBytes)
                val source = if (file == null) frame.data else diskRow
                val rowOffset = if (file == null) start else 0
                for (x in 0 until width) {
                    val sourceX = PreviewScale.sourceCoordinate(x, step, bayer).coerceAtMost(region.width - 1)
                    val offset = rowOffset + sourceX * bpp
                    source.copyInto(crop, y * rowBytes + x * bpp, offset, offset + bpp)
                }
            }
        }
        return Input(frame.copy(data = crop, width = width, height = height), traits, region, step)
    }

    fun render(input: Input): NativePreviewTile? {
        val processor = renderer ?: FrameProcessor(downsample = false).also { renderer = it }
        processor.inheritDisplayStateFrom(overview)
        val image = processor.frameToBitmap(input.frame, input.traits)
        return if (image.width == input.frame.width && image.height == input.frame.height)
            NativePreviewTile(image, input.region, input.sampleStep) else null
    }

    fun clear() {
        renderer = null
        crop = ByteArray(0)
        diskRow = ByteArray(0)
    }
}

internal fun nativePreviewCrop(visible: Roi, width: Int, height: Int, bayer: Boolean, step: Int = 1): Roi? {
    val left = visible.x.coerceIn(0, width)
    val right = (visible.x + visible.width).coerceIn(0, width)
    val top = visible.y.coerceIn(0, height)
    val bottom = (visible.y + visible.height).coerceIn(0, height)
    if (left >= right || top >= bottom) return null

    // Match the full-frame sampling grid. Leave neighboring CFA cells for demosaicing.
    val alignment = if (bayer) 2 * step else step
    val halo = if (bayer) 2 * step else 0
    val x = (left - halo).coerceAtLeast(0) / alignment * alignment
    val y = (top - halo).coerceAtLeast(0) / alignment * alignment
    val endX = minOf(width, (right + halo + alignment - 1) / alignment * alignment)
    val endY = minOf(height, (bottom + halo + alignment - 1) / alignment * alignment)
    return Roi(x, y, endX - x, endY - y)
}
