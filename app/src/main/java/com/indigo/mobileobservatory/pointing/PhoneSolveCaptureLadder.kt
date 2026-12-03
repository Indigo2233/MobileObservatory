package com.indigo.mobileobservatory.pointing

import com.indigo.mobileobservatory.camera.PhoneManualExposure

internal data class PhoneCaptureAttempt(
    val exposureSeconds: Double,
    val iso: Int,
    val burstFrameCount: Int
)

/**
 * Next capture settings after a failed phone-sky solve. Burst and ISO go up when too few
 * stars were seen; a crowded but unmatched field is treated as a lens/geometry problem.
 */
internal object PhoneSolveCaptureLadder {
    /** The diagnostic burst preset must never become the starting point for a guided solve. */
    fun firstGuidedAttempt(configured: PhoneCaptureAttempt, lastGoodSingle: PhoneCaptureAttempt?) =
        (lastGoodSingle ?: configured).copy(burstFrameCount = 1)

    /** Leave room for camera setup and a new timed single after a preview burst. Actual heap,
     * native-buffer and storage admission still run inside Camera2 before every capture. */
    fun fitsAcquisitionBudget(startMs: Long, nowMs: Long, next: PhoneCaptureAttempt): Boolean {
        if (nowMs < startMs || next.burstFrameCount !in 1..4 || !next.exposureSeconds.isFinite() ||
            next.exposureSeconds <= 0) return false
        val frames = next.burstFrameCount + if (next.burstFrameCount > 1) 1 else 0
        return nowMs - startMs + frames * next.exposureSeconds * 1000 + 2_000 <= 20_000
    }

    fun next(
        current: PhoneCaptureAttempt,
        failure: WideFieldSolveFailure?,
        starCount: Int,
        attemptIndex: Int,
        maxExposureSeconds: Double,
        minIso: Int,
        maxIso: Int,
        allowBurst: Boolean = true
    ): PhoneCaptureAttempt? {
        if (attemptIndex >= 3) return null
        return when (failure) {
            WideFieldSolveFailure.RESOURCE_LIMIT, WideFieldSolveFailure.INVALID_LENS_METADATA,
            WideFieldSolveFailure.CAPTURE_FAILED -> null
            WideFieldSolveFailure.INSUFFICIENT_STARS -> bumpLight(
                current, maxExposureSeconds, minIso, maxIso, allowBurst
            )
            WideFieldSolveFailure.NO_CANDIDATE ->
                if (starCount < 10) bumpLight(current, maxExposureSeconds, minIso, maxIso, allowBurst) else null
            WideFieldSolveFailure.DEVICE_MOTION,
            WideFieldSolveFailure.AMBIGUOUS_CANDIDATE,
            WideFieldSolveFailure.HIGH_RESIDUAL ->
                if (attemptIndex == 0) current else null
            null -> if (starCount < 10) bumpLight(current, maxExposureSeconds, minIso, maxIso, allowBurst) else null
        }
    }

    private fun bumpLight(
        current: PhoneCaptureAttempt,
        maxExposureSeconds: Double,
        minIso: Int,
        maxIso: Int,
        allowBurst: Boolean
    ): PhoneCaptureAttempt? {
        val nextBurst = if (allowBurst) PhoneManualExposure.BURST_PRESETS.firstOrNull { it > current.burstFrameCount } else null
        if (nextBurst != null) return current.copy(burstFrameCount = nextBurst)
        if (current.iso == PhoneManualExposure.ISO_AUTO) {
            val manual = 3200.coerceIn(minIso, maxIso)
            if (manual != current.iso) return current.copy(iso = manual)
        } else if (current.iso < maxIso) {
            return current.copy(iso = (current.iso * 2).coerceAtMost(maxIso))
        }
        if (current.exposureSeconds < maxExposureSeconds - 0.04) {
            return current.copy(
                exposureSeconds = minOf(maxExposureSeconds, current.exposureSeconds * 1.6)
            )
        }
        return null
    }
}
