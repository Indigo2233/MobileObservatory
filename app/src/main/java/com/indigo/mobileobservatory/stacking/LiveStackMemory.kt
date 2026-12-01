package com.indigo.mobileobservatory.stacking

/** Peak live storage while ingesting and exporting. A held export drops the decoder first. */
internal object LiveStackMemory {
    const val PREVIEW_MAX_SIDE = 768
    const val MAX_IN_FLIGHT_FRAMES = 1
    const val HEADROOM = 8L * 1024 * 1024

    fun planetEngineManagedBytes(width: Int, height: Int, channels: Int, previewMaxSide: Int?,
                                 native: Boolean = NativePlanetaryAccumulator.available): Long {
        val pixels = width.toLong() * height
        val accumulator = pixels * (channels * 8L + 2)
        if (previewMaxSide == null) {
            // Full-resolution owned snapshots are supported by the standalone engine.
            return LivePlanetaryEngine.estimateWorkingBytes(width, height, channels) - if (native) accumulator else 0
        }
        val input = pixels * channels * 4
        val grayPlanes = pixels * 8
        return input + grayPlanes + LivePlanetaryEngine.meshBytes(width, height) +
            StackPreviewGrid.workingBytes(width, height, channels, previewMaxSide) + HEADROOM +
            if (native) 0L else accumulator
    }

    fun workingSet(key: StackSessionKey, calibrationBytes: Long, calibrated: Boolean,
                   planetNative: Boolean = NativePlanetaryAccumulator.available,
                   deepSkyNative: Boolean = NativeStackAccumulator.available): StackWorkingSet {
        if (key.softwareBin !in 1..4 || key.width / key.softwareBin < 12 || key.height / key.softwareBin < 12 ||
            !LiveStackAdmission.outputFitsPixelLimit(key.width, key.height, key.softwareBin))
            return StackWorkingSet(Long.MAX_VALUE)
        val plan = LiveFrameDecoder.plan(key, calibrationBytes, calibrated)
        val channels = plan.channels
        val pixels = plan.width.toLong() * plan.height
        val raw = key.width.toLong() * key.height * key.format.bytesPerPixel * MAX_IN_FLIGHT_FRAMES
        val planet = key.target == StackTarget.PLANETARY
        val native = if (planet) planetNative else deepSkyNative && !LiveFrameDecoder.usesCompactInput(key)
        val accumulator = pixels * (channels * 8L + 2L)
        val input = LiveFrameDecoder.outputStorageBytes(key)
        val mesh = if (planet) LivePlanetaryEngine.meshBytes(plan.width, plan.height) else 0L
        // Rust maintains index/fraction tables for both axes; JNI may copy its source image and mesh.
        val tables = if (planet && native) (plan.width.toLong() + plan.height) * 24L else 0L
        val nativeState = if (native) accumulator + tables else 0L
        val engine = if (planet) planetEngineManagedBytes(plan.width, plan.height, channels, PREVIEW_MAX_SIDE, native)
            else DeepSkyStacker.estimateWorkingBytes(plan.width, plan.height, channels, PREVIEW_MAX_SIDE, input, native)
        val bitmaps = StackPreviewGrid.bitmapBytes(plan.width, plan.height, PREVIEW_MAX_SIDE)
        val stacking = StackWorkingSet(engine)
            .plus(raw + plan.tileOverheadBytes + LiveFrameDecoder.compactScratchBytes(key),
                bitmaps + nativeState + if (native) input + mesh else 0)
        val preview = StackPreviewGrid.workingBytes(plan.width, plan.height, channels, PREVIEW_MAX_SIDE)
        val retained = (if (native) 0L else accumulator) + (if (planet) pixels * 8L + mesh else 0L)
        val exportImage = if (planet) 0L else pixels * if (native) channels * 4L + 4 else 4L
        val export = StackWorkingSet(retained + exportImage + preview + calibrationBytes + HEADROOM)
            .plus(StackStripeMemory.exportBytes(plan.width, plan.height, channels),
                bitmaps + nativeState + if (!planet && native) pixels * (channels * 4L + 2L) else 0)
        return stacking.peak(export)
    }

    fun workingBytes(key: StackSessionKey, calibrationBytes: Long, calibrated: Boolean): Long =
        workingSet(key, calibrationBytes, calibrated).heapBytes
}
