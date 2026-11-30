package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.media.MediaUsageRegistry
import com.indigo.mobileobservatory.mount.MountDirection
import com.indigo.mobileobservatory.solar.SolarNativeObserver
import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarScanNative
import com.indigo.mobileobservatory.solar.SolarSlitIssue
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

/** Optical gate for a single batch. An unreliable return/check disables further pulses until a new probe. */
internal class SolarSlitFeedback {
    private var calibration: SolarSlitProbe<Double>? = null
    private var awaitingReturn = false
    private var firstSameDirection = false
    private var previousCorrection: Double? = null
    private var disabledReason: SolarSlitStatus? = null

    fun disable(reason: SolarSlitStatus) {
        calibration = null
        disabledReason = reason
    }

    fun measuredProbe(response: SolarSlitProbe<Double>): Boolean {
        if (!response.sample.isFinite() || abs(response.sample) < 4.0) return false
        calibration = response
        awaitingReturn = true
        return true
    }

    private fun disabledReport(measurement: SolarSlitReport): SolarSlitReport =
        if (measurement.offsetPx != null && disabledReason != null)
            measurement.copy(status = checkNotNull(disabledReason))
        else measurement

    fun verifyReturn(measurement: SolarSlitReport): SolarSlitReport {
        if (!awaitingReturn) return disabledReport(measurement)
        awaitingReturn = false
        val error = measurement.offsetPx
        if (error == null || abs(error) > 1.0) {
            disable(SolarSlitStatus.RETURN_UNCONFIRMED)
            return disabledReport(measurement)
        }
        firstSameDirection = true
        return measurement.copy(status = SolarSlitStatus.CALIBRATED)
    }

    suspend fun evaluate(measurement: SolarSlitReport, finalLeg: Boolean,
        correct: suspend (Int, Double) -> Double): SolarSlitReport {
        val probe = calibration ?: return disabledReport(measurement)
        val error = measurement.offsetPx
        if (awaitingReturn || error == null) {
            disable(if (awaitingReturn) SolarSlitStatus.RETURN_UNCONFIRMED else SolarSlitStatus.TRACK_LOST)
            return disabledReport(measurement)
        }
        // Bracket the probe with two observations in its own direction. Remove
        // the measured zero-point error before converting pixels to pulse time.
        var responsePx = probe.sample
        if (firstSameDirection) {
            firstSameDirection = false
            responsePx -= error
            if (abs(error) > abs(probe.sample) * 0.4 || abs(responsePx) < 4.0) {
                disable(SolarSlitStatus.RESPONSE_UNCERTAIN)
                return measurement.copy(status = SolarSlitStatus.RESPONSE_UNCERTAIN)
            }
            calibration = probe.copy(sample = responsePx)
        }
        previousCorrection?.let { before ->
            previousCorrection = null
            if (abs(error) > maxOf(1.0, abs(before) * 0.65)) {
                disable(SolarSlitStatus.NO_IMPROVEMENT)
                return measurement.copy(status = SolarSlitStatus.NO_IMPROVEMENT)
            }
        }
        if (finalLeg) return measurement.copy(status = SolarSlitStatus.FINAL)
        val ms = SolarSlitMotion.planCorrection(error, responsePx, probe.pulseMs)
        if (ms == null) {
            disable(SolarSlitStatus.LIMIT)
            return measurement.copy(status = SolarSlitStatus.LIMIT)
        }
        if (ms == 0) return measurement.copy(status = SolarSlitStatus.IN_DEADBAND)
        val travel = correct(ms, probe.northArcsec * ms / probe.pulseMs)
        previousCorrection = error
        return measurement.copy(status = SolarSlitStatus.CORRECTED, northArcsec = travel)
    }
}

internal class SolarSlitSession(
    private val references: Map<MountDirection, SolarSlitProfile>,
    private val motion: SolarSlitMotion,
    private val observer: SolarNativeObserver,
    private val publish: (SolarSlitReport) -> Unit
) {
    private val feedback = SolarSlitFeedback()

    suspend fun qualify(direction: MountDirection, trial: SolarCapturedSweep,
        capture: suspend (MountDirection) -> SolarCapturedSweep) {
        val invalid = references.entries.firstOrNull { (_, profile) -> profile.compare(profile).issue != null }
        if (invalid != null) {
            feedback.disable(SolarSlitStatus.RESPONSE_UNCERTAIN)
            publish(invalid.value.report(0, invalid.key, invalid.value, SolarSlitStatus.REFERENCE))
            return
        }
        publish(SolarSlitReport(0, direction.scanDirection(), SolarSlitStatus.PROBING))
        val probe = motion.probe(trial.motion) { capture(direction) }
        currentCoroutineContext().ensureActive()
        val check = probe.sample.slitProfile(observer).report(0, direction, references.getValue(direction),
            SolarSlitStatus.PROBING)
        val offset = check.offsetPx
        val usable = offset != null && feedback.measuredProbe(SolarSlitProbe(offset, probe.northArcsec, probe.pulseMs))
        if (!usable) feedback.disable(SolarSlitStatus.RESPONSE_UNCERTAIN)
        publish(check.copy(status = if (offset != null && !usable) SolarSlitStatus.RESPONSE_UNCERTAIN else check.status,
            northArcsec = probe.northArcsec, sourceName = probe.sample.file.name))
        // Finish at the original endpoint and verify the optical return, even
        // when the displacement was too weak for automatic correction.
        val reverse = direction.reverseSolar()
        val returnSweep = capture(reverse)
        val restored = returnSweep.slitProfile(observer).report(0, reverse, references.getValue(reverse),
            SolarSlitStatus.MONITORING).copy(sourceName = returnSweep.file.name)
        currentCoroutineContext().ensureActive()
        publish(feedback.verifyReturn(restored))
    }

    suspend fun finishLeg(number: Int, sweep: SolarCapturedSweep, trial: SolarCapturedSweep, finalLeg: Boolean) {
        val direction = sweep.motion.direction
        val report = sweep.slitProfile(observer).report(number, direction, references.getValue(direction),
            SolarSlitStatus.MONITORING).copy(sourceName = sweep.file.name)
        currentCoroutineContext().ensureActive()
        try {
            publish(feedback.evaluate(report, finalLeg) { ms, expectedArcsec ->
                motion.correct(ms, trial.motion.end, expectedArcsec)
            })
        } catch (failure: SolarSlitMotionFailure) {
            publish(report.copy(status = SolarSlitStatus.RETURN_UNCONFIRMED))
            throw failure
        }
    }
}
