package com.indigo.mobileobservatory.accessories.focuser

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class AutofocusSettings(
    val exposureSeconds: Double = 2.0,
    val stepSize: Int = 50,
    val offsetSteps: Int = 4,
    val framesPerPosition: Int = 1
) {
    val valid get() = exposureSeconds.isFinite() && exposureSeconds in 0.001..120.0 &&
        stepSize in 1..100_000 && offsetSteps in 2..8 && framesPerPosition in 1..5
}

internal data class FocusMeasurement(val hfr: Double, val uncertainty: Double, val stars: Int)
internal data class FocusSample(val position: Int, val measurement: FocusMeasurement)
internal data class FocusFit(val center: Double, val scale: Double, val a: Double, val b: Double, val c: Double) {
    val bestPosition: Double get() = center - scale * b / (2 * a)
    fun valueAt(position: Double): Double {
        val x = (position - center) / scale
        return (a * x + b) * x + c
    }
}

internal enum class AutofocusPhase { IDLE, BASELINE, SWEEP, VERIFY, RETURNING, STOPPING, COMPLETE, FAILED, STOPPED }
internal enum class AutofocusIssue { TRAVEL, TOO_FEW_STARS, POOR_FIT, VALIDATION }
internal class AutofocusFailure(val issue: AutofocusIssue) : IllegalStateException(issue.name)

internal data class AutofocusProgress(
    val phase: AutofocusPhase = AutofocusPhase.IDLE,
    val samples: List<FocusSample> = emptyList(),
    val baseline: FocusMeasurement? = null,
    val fit: FocusFit? = null,
    val target: Int? = null,
    val validation: FocusMeasurement? = null,
    val sampledPositions: Int = 0,
    val plannedPositions: Int = 0,
    val positionRestored: Boolean = false,
    val issue: AutofocusIssue? = null,
    val detail: String? = null
) {
    val running get() = when (phase) {
        AutofocusPhase.BASELINE, AutofocusPhase.SWEEP, AutofocusPhase.VERIFY,
        AutofocusPhase.RETURNING, AutofocusPhase.STOPPING -> true
        else -> false
    }
}

internal fun median(values: List<Double>): Double {
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
}

private fun requiredHfrRise(minimum: Double) = maxOf(0.12, minimum * 0.08)

internal fun fitFocusCurve(samples: List<FocusSample>): FocusFit? {
    val points = samples.distinctBy { it.position }.sortedBy { it.position }
    if (points.size < 5 || points.any { !it.measurement.hfr.isFinite() || it.measurement.hfr <= 0 ||
            !it.measurement.uncertainty.isFinite() }) return null
    val low = points.first().position.toDouble()
    val high = points.last().position.toDouble()
    val center = (low + high) / 2
    val scale = (high - low) / 2
    val matrix = Array(3) { DoubleArray(4) }
    for ((position, measurement) in points) {
        val x = (position - center) / scale
        val basis = doubleArrayOf(x * x, x, 1.0)
        val weight = 1.0 / measurement.uncertainty.coerceIn(0.08, 2.0).let { it * it }
        for (row in basis.indices) {
            for (col in basis.indices) matrix[row][col] += weight * basis[row] * basis[col]
            matrix[row][3] += weight * basis[row] * measurement.hfr
        }
    }
    for (col in matrix.indices) {
        val pivot = (col..2).maxBy { abs(matrix[it][col]) }
        val row = matrix[pivot]
        matrix[pivot] = matrix[col]
        matrix[col] = row
        val factor = row[col]
        if (abs(factor) < 1e-10) return null
        for (i in col..3) row[i] /= factor
        for (i in matrix.indices) {
            if (i == col) continue
            val multiple = matrix[i][col]
            for (j in col..3) matrix[i][j] -= multiple * row[j]
        }
    }
    val fit = FocusFit(center, scale, matrix[0][3], matrix[1][3], matrix[2][3])
    if (fit.a <= 0) return null
    val best = fit.bestPosition
    val minimum = fit.valueAt(best)
    if (!best.isFinite() || minimum <= 0 || minimum < points.minOf { it.measurement.hfr } * 0.7 ||
        points.count { it.position < best } < 2 || points.count { it.position > best } < 2) return null
    val rise = requiredHfrRise(minimum)
    if (fit.valueAt(low) - minimum < rise || fit.valueAt(high) - minimum < rise) return null
    val average = points.map { it.measurement.hfr }.average()
    val residual = points.sumOf { (fit.valueAt(it.position.toDouble()) - it.measurement.hfr).let { d -> d * d } }
    val variance = points.sumOf { (it.measurement.hfr - average).let { d -> d * d } }
    return fit.takeIf { variance > 0 && residual <= variance * 0.30 }
}

internal fun autofocusPositions(origin: Int, limits: IntRange, step: Int, offsets: Int): List<Int> =
    (offsets downTo -offsets).mapNotNull { offset ->
        (origin.toLong() + offset.toLong() * step)
            .takeIf { it in limits.first.toLong()..limits.last.toLong() }?.toInt()
    }

internal suspend fun runAutofocusSweep(
    origin: Int,
    limits: IntRange,
    settings: AutofocusSettings,
    move: suspend (Int) -> Unit,
    measureFrame: suspend () -> FocusMeasurement?,
    publish: (AutofocusProgress) -> Unit
): AutofocusProgress {
    require(settings.valid)
    val positions = autofocusPositions(origin, limits, settings.stepSize, settings.offsetSteps)
    if (positions.count { it > origin } < 2 || positions.count { it < origin } < 2) {
        throw AutofocusFailure(AutofocusIssue.TRAVEL)
    }
    suspend fun measure(): FocusMeasurement? {
        val frames = List(settings.framesPerPosition) {
            currentCoroutineContext().ensureActive()
            measureFrame()
        }.filterNotNull()
        if (frames.size <= settings.framesPerPosition / 2) return null
        val values = frames.map { it.hfr }
        val hfr = median(values)
        return FocusMeasurement(hfr, maxOf(median(frames.map { it.uncertainty }),
            1.4826 * median(values.map { abs(it - hfr) })), frames.sumOf { it.stars } / frames.size)
    }
    suspend fun approach(position: Int) {
        val preload = minOf(position.toLong() + settings.stepSize, limits.last.toLong()).toInt()
        if (preload > position) move(preload)
        move(position)
    }
    val baseline = measure() ?: throw AutofocusFailure(AutofocusIssue.TOO_FEW_STARS)
    val samples = mutableListOf<FocusSample>()
    var progress = AutofocusProgress(AutofocusPhase.SWEEP, baseline = baseline, plannedPositions = positions.size)
    publish(progress)
    suspend fun sample(position: Int, approachInward: Boolean) {
        currentCoroutineContext().ensureActive()
        if (approachInward) approach(position) else move(position)
        measure()?.let { samples += FocusSample(position, it) }
        progress = progress.copy(samples = samples.sortedByDescending { it.position },
            sampledPositions = progress.sampledPositions + 1)
        publish(progress)
    }
    for ((index, position) in positions.withIndex()) sample(position, approachInward = index == 0)
    var nextInward = positions.last().toLong() - settings.stepSize
    var nextOutward = positions.first().toLong() + settings.stepSize
    for (extension in 1..4) {
        if (fitFocusCurve(samples) != null) break
        val best = samples.minByOrNull { it.measurement.hfr } ?: break
        val left = samples.filter { it.position < best.position }.sortedBy { it.position }
        val right = samples.filter { it.position > best.position }.sortedByDescending { it.position }
        val required = best.measurement.hfr + requiredHfrRise(best.measurement.hfr)
        val next = when {
            (left.size < 2 || left.first().measurement.hfr < required) && nextInward >= limits.first ->
                nextInward.also { nextInward -= settings.stepSize }
            (right.size < 2 || right.first().measurement.hfr < required) && nextOutward <= limits.last ->
                nextOutward.also { nextOutward += settings.stepSize }
            else -> break
        }
        progress = progress.copy(plannedPositions = progress.plannedPositions + 1)
        publish(progress)
        sample(next.toInt(), approachInward = true)
    }
    if (samples.size < 5) throw AutofocusFailure(AutofocusIssue.TOO_FEW_STARS)
    val fit = fitFocusCurve(samples) ?: throw AutofocusFailure(AutofocusIssue.POOR_FIT)
    val target = fit.bestPosition.roundToInt()
    progress = progress.copy(phase = AutofocusPhase.VERIFY, fit = fit, target = target)
    publish(progress)
    approach(target)
    val result = measure() ?: throw AutofocusFailure(AutofocusIssue.VALIDATION)
    publish(progress.copy(validation = result))
    if (result.hfr > baseline.hfr * 1.15 || result.hfr > samples.minOf { it.measurement.hfr } * 1.25) {
        throw AutofocusFailure(AutofocusIssue.VALIDATION)
    }
    return progress.copy(phase = AutofocusPhase.COMPLETE, validation = result)
}
