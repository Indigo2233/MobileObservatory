package com.indigo.mobileobservatory.solar

import kotlin.math.abs

internal enum class SolarSlitIssue { CLIPPED, LOW_SIGNAL, UNSTABLE, TOO_FEW }

internal data class SolarSlitSample(val left: Double?, val right: Double?, val issue: SolarSlitIssue?) {
    val center: Double? get() = if (left != null && right != null) (left + right) / 2 else null
}

internal data class SolarSlitComparison(val offsetPx: Double?, val matchingSamples: Int, val issue: SolarSlitIssue?)

/** Seven observations at 20%, 30%, …, 80% of this direction's measured disk crossing. */
internal data class SolarSlitProfile(val phases: List<SolarSlitSample>, val width: Int) {
    /** Compare only with a trial in the same direction, configuration and pier side. */
    fun compare(reference: SolarSlitProfile): SolarSlitComparison {
        if (width != reference.width || phases.size != 7 || reference.phases.size != 7) {
            return SolarSlitComparison(null, 0, SolarSlitIssue.TOO_FEW)
        }
        val issues = mutableListOf<SolarSlitIssue>()
        val offsets = mutableListOf<Double>()
        val edgeDisagreements = mutableListOf<Double>()
        val matchedPhases = mutableListOf<Int>()
        for ((index, sample) in phases.withIndex()) {
            val trial = reference.phases[index]
            if (sample.issue != null || trial.issue != null) {
                sample.issue?.let(issues::add)
                trial.issue?.let(issues::add)
                continue
            }
            val left = sample.left ?: continue
            val right = sample.right ?: continue
            val trialLeft = trial.left ?: continue
            val trialRight = trial.right ?: continue
            // A displaced solar chord moves both edges together; reject changes
            // in its width from clouds, clipping or mismatched scan phases.
            val leftShift = left - trialLeft
            val rightShift = right - trialRight
            if (abs(leftShift - rightShift) > maxOf(3.0, (trialRight - trialLeft) * .04)) {
                issues.add(SolarSlitIssue.UNSTABLE)
                continue
            }
            offsets.add((leftShift + rightShift) * .5)
            edgeDisagreements.add(leftShift - rightShift)
            matchedPhases.add(index)
        }
        val count = offsets.size
        if (SolarSlitIssue.CLIPPED in issues) return SolarSlitComparison(null, count, SolarSlitIssue.CLIPPED)
        if (count < 5 || matchedPhases.first() > 1 || matchedPhases.last() < 5) {
            return SolarSlitComparison(null, count, issues.groupingBy { it }.eachCount()
                .maxByOrNull { it.value }?.key ?: SolarSlitIssue.TOO_FEW)
        }
        offsets.sort()
        val median = (offsets[(count - 1) / 2] + offsets[count / 2]) * .5
        // A physical slit stop can sit *inside* the sensor ROI. On a long
        // chord one stationary edge can pass the relative width test above;
        // a persistent left/right discrepancy invalidates the pulse response.
        edgeDisagreements.sort()
        val edgeBias = (edgeDisagreements[(count - 1) / 2] + edgeDisagreements[count / 2]) * .5
        if (abs(edgeBias) > maxOf(1.5, abs(median) * .35) || offsets.any { abs(it - median) > 2.0 }) {
            return SolarSlitComparison(null, count, SolarSlitIssue.UNSTABLE)
        }
        return SolarSlitComparison(median, count, null)
    }
}
