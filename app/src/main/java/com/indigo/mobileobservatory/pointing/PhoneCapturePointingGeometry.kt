package com.indigo.mobileobservatory.pointing

import com.indigo.mobileobservatory.camera.PhoneCaptureMetadata
import com.indigo.mobileobservatory.camera.PhoneSkyCaptureResult
import android.hardware.camera2.CaptureRequest

/** Actual physical identity and pixel geometry are shared by prior selection, stacking and evidence. */
internal fun PhoneCaptureMetadata.pointingIdentity(installationRevision: Long, opticsRevision: Long) =
    OpticalIdentity("phone", "$logicalCameraId/${physicalCameraId ?: logicalCameraId}",
        "phone", installationRevision, opticsRevision)

private const val PHONE_AXES_VERSION = "rear-image-axes-v2"

internal fun PhoneSkyCaptureResult.frameCalibration(): CameraLensCalibration? {
    val corrected = !usedRaw && metadata.distortionCorrectionMode in listOf(
        CaptureRequest.DISTORTION_CORRECTION_MODE_FAST, CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
    return StarCoordinateUndistorter.frameCalibration(metadata.lensCalibration, metadata.cropLeftPx,
        metadata.cropTopPx, metadata.cropWidthPx, metadata.cropHeightPx, frame.width, frame.height,
        corrected, metadata.calibrationCoordinateDomain, metadata.solveFootprint)
}

internal fun String.hasCurrentPhoneImageAxes() = endsWith("/$PHONE_AXES_VERSION")

internal fun PhoneCaptureMetadata.pointingGeometry(width: Int, height: Int, usedRaw: Boolean, mirrored: Boolean) =
    CameraGeometry(width, height, cropLeftPx ?: 0, cropTopPx ?: 0, cropWidthPx ?: width, cropHeightPx ?: height,
        if (mirrored) ImageParity.MIRRORED else ImageParity.NORMAL,
        intrinsicsFingerprint = listOf(focalLengthMm, sensorWidthMm, sensorHeightMm,
            activeArrayLeftPx, activeArrayTopPx, activeArrayWidthPx, activeArrayHeightPx,
            preCorrectionActiveArrayLeftPx, preCorrectionActiveArrayTopPx,
            preCorrectionActiveArrayWidthPx, preCorrectionActiveArrayHeightPx,
            cropLeftPx, cropTopPx, cropWidthPx, cropHeightPx, sensorOrientation, calibrationCoordinateDomain,
            distortionCorrectionMode, lensCalibration, usedRaw, solveFootprint, solveReduction, PHONE_AXES_VERSION).joinToString("/"))

/** X is the physical installation rotation; a parity flag alone cannot supply it. */
internal fun AttitudeSnapshot.opticalPoseForCapture(mirrored: Boolean, opticalInImu: SkyPose?): SkyPose? {
    if (mirrored && opticalInImu == null) return null
    val sensor = imuPose() ?: return null
    return opticalInImu?.let(sensor::apply) ?: sensor
}
