package com.indigo.mobileobservatory.stacking

/** Inputs have already been calibrated in sensor space before demosaic and software binning. */
class LiveDeepSkyEngine(
    memoryBudgetBytes: Long,
    previewMaxSide: Int? = null,
    requireAdditionalSystemMemory: (Long) -> Unit = {}
) : LiveStackEngine {
    private val algorithm = DeepSkyStacker(DeepSkyConfig(memoryBudgetBytes = memoryBudgetBytes),
        livePreviewMaxSide = previewMaxSide,
        requireAdditionalSystemMemory = requireAdditionalSystemMemory)

    override fun close() = algorithm.reset()

    override fun add(image: LinearImage, exposureSeconds: Double, cancelled: () -> Boolean): LiveFrameOutcome =
        add(image as LinearSamples, exposureSeconds, cancelled)

    override fun add(image: LinearSamples, exposureSeconds: Double, cancelled: () -> Boolean): LiveFrameOutcome {
        val result = algorithm.add(image, exposureSeconds, cancelled)
        return LiveFrameOutcome(result.accepted, result.stats.stars, result.stats.registrationRmsPx,
            result.stats.rotationDegrees, result.reason?.name.orEmpty())
    }

    override fun snapshot(state: LiveStackState): LiveStackSnapshot? {
        return result(algorithm.snapshot(), state)
    }

    override fun previewSnapshot(state: LiveStackState, maxSide: Int): LiveStackSnapshot? =
        result(algorithm.previewSnapshot(maxSide), state)

    override fun exportSnapshot(state: LiveStackState): LiveStackSnapshot? =
        result(algorithm.borrowedSnapshot(), state)

    override fun exportAdditionalMemoryBytes(): Long = algorithm.borrowedExportBytes()

    override fun releaseExportSource() = algorithm.releaseBorrowedSnapshot()

    private fun result(snapshot: DeepSkySnapshot?, state: LiveStackState): LiveStackSnapshot? {
        snapshot ?: return null
        return LiveStackSnapshot(snapshot.image, snapshot.weights, state, mapOf(
            "algorithm" to "rigid_star_ransac_online_welford_sigma",
            "rejectedPixelSamples" to snapshot.stats.rejectedPixelSamples,
            "estimatedWorkingBytes" to snapshot.stats.estimatedWorkingBytes,
            "inputEncoding" to snapshot.stats.inputEncoding,
            "maximumInputQuantizationError" to snapshot.stats.maximumInputQuantizationError,
            "rejectionLimit" to DeepSkyStacker.REJECTION_LIMITATION
        ))
    }
}
