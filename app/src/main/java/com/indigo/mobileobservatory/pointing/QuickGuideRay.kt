package com.indigo.mobileobservatory.pointing

import kotlin.math.max

/** A drawing-only ray in the photographed camera's coordinate system. It has no verification
 * or mount-write authority. The upstream pose is the optically anchored relative rotation. */
internal class QuickGuideRay private constructor(
    private val photograph: OpticalObservation,
    private val observedElapsedMs: Long,
    private val telescopeInCamera: SkyVector,
    private val handEyeId: String?,
    private val handEyeVersion: Long?
) {
    fun project(currentAnchor: OpticalObservation?, currentCameraPose: SkyPose?, nowElapsedMs: Long,
                recentSensor: Boolean, calibrations: List<HandEyeCalibration>): SkyDirection? {
        if (!recentSensor || currentCameraPose == null || currentAnchor == null || currentAnchor != photograph ||
            nowElapsedMs - observedElapsedMs !in 0L until QuickPushAlignment.MAX_AGE_MS ||
            (handEyeId != null && calibrations.none { it.id == handEyeId && it.version == handEyeVersion && it.appliesTo(currentAnchor) })) return null
        return currentCameraPose.project(telescopeInCamera).direction()
    }

    companion object {
        fun from(observation: OpticalObservation, telescope: SkyDirection, handEye: HandEyeCalibration?): QuickGuideRay? {
            val camera = observation.pose ?: return null
            val correction = handEye?.takeIf { it.appliesTo(observation) }
            val parity = observation.geometry?.parity ?: return null
            if (parity == ImageParity.UNKNOWN || (parity == ImageParity.MIRRORED && correction == null)) return null
            return QuickGuideRay(observation, observation.stamp.elapsedMidpointMs - observation.stamp.clockUncertaintyMs,
                camera.unproject(telescope.vector()), correction?.id, correction?.version)
        }

        /** Large instantaneous changes can be a fusion reset. A very fast real shove can
         * also cross this limit; a fresh photographic fix is appropriate in both cases. */
        fun implausibleStep(degrees: Double, seconds: Double): Boolean =
            seconds in 0.001..0.5 && degrees > max(5.0, 240.0 * seconds)
    }
}
