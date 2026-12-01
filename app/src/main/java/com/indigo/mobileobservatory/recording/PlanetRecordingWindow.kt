package com.indigo.mobileobservatory.recording

import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.Roi

/** Fixed writer layout in samples, relative to the actual camera readout. */
internal class PlanetRecordingWindow(
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val initial: Roi,
    private val bin: Int
) {
    init {
        require(bin >= 1 && initial.width in 1..sourceWidth && initial.height in 1..sourceHeight)
    }

    val width = (initial.width / bin) and -2
    val height = (initial.height / bin) and -2
    val preservesReadout = bin == 1 && width == sourceWidth && height == sourceHeight &&
        initial.x == 0 && initial.y == 0

    init { require(width >= 2 && height >= 2) }

    // Owned by one recording, accessed under its enqueue lock. Between measurements
    // hundreds of input frames can share the same immutable crop.
    private var lastCrop: Roi? = null
    private var lastPosition: Roi? = null

    /** Null means skip this frame. The writer must never fall back to the full readout. */
    fun position(crop: Roi?, inputWidth: Int, inputHeight: Int): Roi? {
        if (crop == null || inputWidth != sourceWidth / bin || inputHeight != sourceHeight / bin) return null
        if (crop == lastCrop) return lastPosition
        if (crop.width != initial.width || crop.height != initial.height ||
            crop.x !in 0..sourceWidth - crop.width || crop.y !in 0..sourceHeight - crop.height) return null
        // Even offsets in the actual writer input preserve the CFA phase, including after software binning.
        val aligned = Roi((crop.x / bin) and -2, (crop.y / bin) and -2, width, height)
        lastCrop = crop
        lastPosition = aligned
        return aligned
    }

    companion object {
        /** Called with a validated rectangle and an exclusive buffer from the writer pool. */
        fun copyRows(frame: FrameData, crop: Roi, destination: ByteArray) {
            val rowBytes = crop.width * frame.bytesPerPixel
            val stride = frame.width * frame.bytesPerPixel
            var src = crop.y * stride + crop.x * frame.bytesPerPixel
            if (rowBytes == stride) {
                System.arraycopy(frame.data, src, destination, 0, rowBytes * crop.height)
                return
            }
            var dst = 0
            repeat(crop.height) {
                System.arraycopy(frame.data, src, destination, dst, rowBytes)
                src += stride
                dst += rowBytes
            }
        }
    }
}
