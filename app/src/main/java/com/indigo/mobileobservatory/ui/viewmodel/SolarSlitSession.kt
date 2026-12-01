package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.media.MediaUsageRegistry
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.solar.SolarNativeObserver
import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarScanNative
import com.indigo.mobileobservatory.solar.SolarSlitIssue
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarSlitModeRecord
import com.indigo.mobileobservatory.solar.SolarSlitProfile
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import com.indigo.mobileobservatory.solar.reverseSolar
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun SolarCapturedSweep.slitProfile(observer: SolarNativeObserver): SolarSlitProfile {
    val motionJob = checkNotNull(currentCoroutineContext()[Job])
    motionJob.ensureActive()
    return MediaUsageRegistry.acquire(file, waitForExclusive = false).use {
        check(file.isFile && file.length() == sourceBytes && file.lastModified() == sourceModified) {
            "The trial SER has changed. Repeat the trial."
        }
        SolarScanNative.slitProfile(file, coverage, object : SolarNativeObserver by observer {
            override fun isCancelled() = !motionJob.isActive || observer.isCancelled()
        }).also { motionJob.ensureActive() }
    }
}

private fun SolarSlitIssue.status() = when (this) {
    SolarSlitIssue.CLIPPED -> SolarSlitStatus.CLIPPED
    SolarSlitIssue.LOW_SIGNAL -> SolarSlitStatus.LOW_SIGNAL
    SolarSlitIssue.UNSTABLE -> SolarSlitStatus.UNSTABLE
    SolarSlitIssue.TOO_FEW -> SolarSlitStatus.INSUFFICIENT
}

internal fun SolarSlitProfile.report(number: Int, direction: MountDirection, reference: SolarSlitProfile,
    status: SolarSlitStatus): SolarSlitReport {
    val result = compare(reference)
    return SolarSlitReport(number, direction.scanDirection(), result.issue?.status() ?: status,
        result.offsetPx, result.matchingSamples, referencePx = reference.phases.map { it.center },
        measuredPx = phases.map { it.center })
}

internal fun MountDirection.scanDirection(): SolarScanDirection = when (this) {
    MountDirection.WEST -> SolarScanDirection.A_TO_B
    MountDirection.EAST -> SolarScanDirection.B_TO_A
    else -> error("Solar sweeps use the RA axis.")
}

internal data class SolarSlitLegDecision(val report: SolarSlitReport, val tracking: SolarSlitModeRecord)

/** Optical gate for one batch. A downgrade stays in effect until the next batch qualifies. */
internal class SolarSlitFeedback(requested: SolarSlitMode) {
    private var calibration: SolarSlitProbe<Double>? = null
    private var awaitingReturn = false
    private var firstSameDirection = false
    private var previousCorrection: Double? = null
    var tracking = SolarSlitModeRecord(requested)
        private set

    fun downgrade(measurement: SolarSlitReport, reason: SolarSlitStatus): SolarSlitReport {
        calibration = null
        tracking = tracking.copy(effective = SolarSlitMode.MONITOR, downgradeReason = reason, downgradedAtLeg = measurement.leg)
        return if (measurement.offsetPx == null) measurement else measurement.copy(status = reason)
    }

    fun measuredProbe(measurement: SolarSlitReport, northArcsec: Double, pulseMs: Int): SolarSlitReport {
        val shift = measurement.offsetPx ?: return downgrade(measurement, measurement.status)
        if (!shift.isFinite() || abs(shift) < 4.0) return downgrade(measurement, SolarSlitStatus.RESPONSE_UNCERTAIN)
        calibration = SolarSlitProbe(shift, northArcsec, pulseMs)
        awaitingReturn = true
        return measurement
    }

    fun verifyReturn(measurement: SolarSlitReport): SolarSlitReport {
        if (!awaitingReturn) return measurement
        awaitingReturn = false
        val error = measurement.offsetPx
        if (error == null || abs(error) > 1.0) {
            return downgrade(measurement, SolarSlitStatus.RETURN_UNCONFIRMED)
        }
        firstSameDirection = true
        return measurement.copy(status = SolarSlitStatus.CALIBRATED)
    }

    suspend fun evaluate(measurement: SolarSlitReport, finalLeg: Boolean,
        correct: suspend (Int, Double) -> Double): SolarSlitLegDecision {
        // The assessment runs after capture. A downgrade here takes effect on the next exposure.
        val duringCapture = tracking.effective
        val report = assess(measurement, finalLeg, correct)
        return SolarSlitLegDecision(report, tracking.copy(effective = duringCapture))
    }

    private suspend fun assess(measurement: SolarSlitReport, finalLeg: Boolean,
        correct: suspend (Int, Double) -> Double): SolarSlitReport {
        val probe = calibration ?: return measurement
        val error = measurement.offsetPx
        if (awaitingReturn || error == null) {
            return downgrade(measurement, if (awaitingReturn) SolarSlitStatus.RETURN_UNCONFIRMED else SolarSlitStatus.TRACK_LOST)
        }
        // Bracket the probe with two observations in its own direction. Remove
        // the measured zero-point error before converting pixels to pulse time.
        var responsePx = probe.sample
        if (firstSameDirection) {
            firstSameDirection = false
            responsePx -= error
            if (abs(error) > abs(probe.sample) * 0.4 || abs(responsePx) < 4.0) {
                return downgrade(measurement, SolarSlitStatus.RESPONSE_UNCERTAIN)
            }
            calibration = probe.copy(sample = responsePx)
        }
        previousCorrection?.let { before ->
            previousCorrection = null
            if (abs(error) > maxOf(1.0, abs(before) * 0.65)) {
                return downgrade(measurement, SolarSlitStatus.NO_IMPROVEMENT)
            }
        }
        if (finalLeg) return measurement.copy(status = SolarSlitStatus.FINAL)
        val ms = SolarSlitMotion.planCorrection(error, responsePx, probe.pulseMs)
        if (ms == null) {
            return downgrade(measurement, SolarSlitStatus.LIMIT)
        }
        if (ms == 0) return measurement.copy(status = SolarSlitStatus.IN_DEADBAND)
        val travel = correct(ms, probe.northArcsec * ms / probe.pulseMs)
        previousCorrection = error
        return measurement.copy(status = SolarSlitStatus.CORRECTED, northArcsec = travel)
    }
}

internal class SolarSlitSession(
    requested: SolarSlitMode,
    private val references: Map<MountDirection, SolarSlitProfile>,
    private val motion: SolarSlitMotion,
    private val observer: SolarNativeObserver,
    private val onReport: (SolarSlitReport, SolarSlitModeRecord) -> Unit
) {
    private val feedback = SolarSlitFeedback(requested)

    private fun publish(report: SolarSlitReport) = onReport(report, feedback.tracking)

    suspend fun qualify(direction: MountDirection, trial: SolarCapturedSweep,
        capture: suspend (MountDirection) -> SolarCapturedSweep) {
        val invalid = references.entries.firstOrNull { (_, profile) -> profile.compare(profile).issue != null }
        if (invalid != null) {
            val report = invalid.value.report(0, invalid.key, invalid.value, SolarSlitStatus.REFERENCE)
            publish(feedback.downgrade(report, report.status))
            return
        }
        publish(SolarSlitReport(0, direction.scanDirection(), SolarSlitStatus.PROBING))
        val probe = motion.probe(trial.motion) { capture(direction) }
        currentCoroutineContext().ensureActive()
        val check = probe.sample.slitProfile(observer).report(0, direction, references.getValue(direction),
            SolarSlitStatus.PROBING)
        publish(feedback.measuredProbe(check, probe.northArcsec, probe.pulseMs)
            .copy(northArcsec = probe.northArcsec, sourceName = probe.sample.file.name))
        // Finish at the original endpoint and verify the optical return, even
        // when the displacement was too weak for automatic correction.
        val reverse = direction.reverseSolar()
        val returnSweep = capture(reverse)
        val restored = returnSweep.slitProfile(observer).report(0, reverse, references.getValue(reverse),
            SolarSlitStatus.MONITORING).copy(sourceName = returnSweep.file.name)
        currentCoroutineContext().ensureActive()
        publish(feedback.verifyReturn(restored))
    }

    suspend fun finishLeg(number: Int, sweep: SolarCapturedSweep, trial: SolarCapturedSweep, finalLeg: Boolean): SolarSlitModeRecord {
        val direction = sweep.motion.direction
        val report = sweep.slitProfile(observer).report(number, direction, references.getValue(direction),
            SolarSlitStatus.MONITORING).copy(sourceName = sweep.file.name)
        currentCoroutineContext().ensureActive()
        try {
            val decision = feedback.evaluate(report, finalLeg) { ms, expectedArcsec ->
                motion.correct(ms, trial.motion.end, expectedArcsec)
            }
            publish(decision.report)
            return decision.tracking
        } catch (failure: SolarSlitMotionFailure) {
            publish(report.copy(status = SolarSlitStatus.RETURN_UNCONFIRMED))
            throw failure
        }
    }
}
