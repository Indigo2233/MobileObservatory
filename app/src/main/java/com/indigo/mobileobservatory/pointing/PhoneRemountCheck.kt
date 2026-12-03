package com.indigo.mobileobservatory.pointing

internal const val PHONE_REMOUNT_PENDING = "phone_remount_pending"

/** The display relationship id is shared by all phone lenses. A repeated check keeps the original fit. */
internal val OpticalCalibration.remountKey get() = "$source|$target|$validatedUtcMs"

/** A holdout at this mounting, measured against the original axis without fitting it again. */
data class RemountCheck(val cameraId: String, val referenceId: String, val measuredUtcMs: Long,
    val residualDeg: Double, val measurementUncertaintyDeg: Double) {
    init {
        require(cameraId.isNotBlank() && referenceId.isNotBlank() && cameraId != referenceId && measuredUtcMs > 0)
        require(residualDeg.isFinite() && residualDeg >= 0 && measurementUncertaintyDeg.isFinite() && measurementUncertaintyDeg > 0)
    }
    val errorBoundDeg get() = residualDeg + measurementUncertaintyDeg
}

internal data class RemountResult(val measurement: RemountCheck, val limitDeg: Double) {
    val passed get() = measurement.errorBoundDeg <= limitDeg
}

internal fun OpticalCalibration.canCheckRemount() = source.deviceId == "phone" && source.opticalPathId == "phone" &&
    target.opticalPathId == "primary" && validationObservationIds.isNotEmpty() &&
    sourceIntrinsicsFingerprint.hasCurrentPhoneImageAxes() && (valid || invalidReason == PHONE_REMOUNT_PENDING)

/** Camera2 may choose between several physical lenses behind the same logical camera id. */
internal fun List<OpticalCalibration>.remountForSelectedLens(): OpticalCalibration? {
    val eligible = filter { it.canCheckRemount() }
    if (eligible.map { it.source.physicalLensId }.distinct().size != 1) return null
    return eligible.maxWithOrNull(compareBy({ it.valid }, { it.validatedUtcMs }, { it.version }))
}

internal fun OpticalCalibration.checkRemount(pair: CalibrationPair, requestedElapsedMs: Long,
    field: VerificationField): RemountResult {
    require(canCheckRemount() && invalidReason == PHONE_REMOUNT_PENDING)
    pair.validate()
    val camera = pair.camera
    val reference = pair.reference
    require(camera.kind == OpticalObservationKind.PHONE_PLATE && camera.identity == source && reference.identity == target)
    val geometry = requireNotNull(camera.geometry)
    require(geometry.parity == sourceParity && geometry.intrinsicsFingerprint == sourceIntrinsicsFingerprint)
    require(isIndependentReading(camera) && isIndependentReading(reference))
    require(requestedElapsedMs >= 0 && camera.stamp.elapsedMidpointMs - camera.stamp.exposureDurationMs / 2 >= requestedElapsedMs)
    val referenceStarted = if (reference.kind == OpticalObservationKind.MAIN_PLATE)
        reference.stamp.elapsedMidpointMs - reference.stamp.clockUncertaintyMs + 1 // USB bracket rounded out to whole ms
    else reference.stamp.elapsedMidpointMs // eyewitness confirmation
    require(referenceStarted >= requestedElapsedMs)
    val pose = requireNotNull(camera.pose)
    val measured = pose.project(axisInSource).angleDeg(pair.referenceDirection.vector())
    if (targetAcquisitionDeviceId != null) {
        require(reference.kind == OpticalObservationKind.MAIN_PLATE && reference.acquisitionDeviceId == targetAcquisitionDeviceId)
    } else require(reference.kind == OpticalObservationKind.CENTERED_STAR)
    val residual = if (targetPoseInSource == null) measured else {
        maxOf(measured, pose.apply(targetPoseInSource).up.angleDeg(requireNotNull(pair.referencePose).up))
    }
    val diameter = field.circleDiameterDeg ?: minOf(requireNotNull(field.widthDeg), requireNotNull(field.heightDeg))
    return RemountResult(RemountCheck(camera.id, reference.id, camera.stamp.utcMidpointMs, residual, pair.uncertaintyDeg),
        minOf(.5, diameter * .25))
}
