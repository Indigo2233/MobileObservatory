package com.indigo.mobileobservatory.camera.qhyccd

import com.indigo.mobileobservatory.camera.PixelFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QhyContinuousPreviewTest {
    @Test
    fun liveCapablePlane16CameraCanUseContinuousPreviewWithoutModelAllowlist() {
        assertTrue(eligible())
        assertTrue(eligible(format = PixelFormat.BAYER_RG16))
    }

    @Test
    fun verifiedOrLongAcquisitionsKeepSingleFramePath() {
        assertFalse(eligible(requireVerifiedFrames = true))
        assertFalse(eligible(longExposure = true))
        assertFalse(eligible(exposureUs = QhyCamera.LIVE16_MAX_EXPOSURE_US + 1f))
        assertFalse(eligible(exposureUs = Float.NaN))
    }

    @Test
    fun incompatibleStreamOrGeometryKeepsSingleFramePath() {
        assertFalse(eligible(liveVideoAvailable = false))
        assertFalse(eligible(previouslyRejected = true))
        assertFalse(eligible(includesOverscan = true))
        assertFalse(eligible(bin = 2))
        assertFalse(eligible(format = PixelFormat.MONO8))
        assertFalse(eligible(format = PixelFormat.BAYER_RG8))
        assertFalse(eligible(format = PixelFormat.RGB48))
    }

    @Test
    fun singleFrameFallbackRequiresARejectedContinuous16Attempt() {
        assertTrue(qhyShouldFallbackAfterContinuous16Failure(
            continuous16Attempt = true,
            continuous16Failure = true
        ))
        assertFalse(qhyShouldFallbackAfterContinuous16Failure(
            continuous16Attempt = true,
            continuous16Failure = false
        ))
        assertFalse(qhyShouldFallbackAfterContinuous16Failure(
            continuous16Attempt = false,
            continuous16Failure = true
        ))
    }

    private fun eligible(
        format: PixelFormat = PixelFormat.MONO16,
        liveVideoAvailable: Boolean = true,
        requireVerifiedFrames: Boolean = false,
        previouslyRejected: Boolean = false,
        longExposure: Boolean = false,
        exposureUs: Float = 20_000f,
        includesOverscan: Boolean = false,
        bin: Int = 1
    ) = qhyCanAttemptContinuous16Preview(
        format,
        liveVideoAvailable,
        requireVerifiedFrames,
        previouslyRejected,
        longExposure,
        exposureUs,
        includesOverscan,
        bin
    )
}
