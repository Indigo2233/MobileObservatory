package com.indigo.mobileobservatory.accessories.focuser

import com.indigo.mobileobservatory.camera.CameraCfaLayout
import com.indigo.mobileobservatory.camera.FocusMeter
import com.indigo.mobileobservatory.camera.FocusTarget
import com.indigo.mobileobservatory.camera.Roi
import kotlin.math.abs
import kotlin.math.sqrt

/** Measure up to 25 separated stars in native-scale regions distributed across the sensor. */
internal class AutofocusMeter {
    private val meter = FocusMeter()

    fun measure(snapshot: CameraCfaLayout.Snapshot, checkActive: () -> Unit): FocusMeasurement? {
        val (frame, traits) = snapshot
        val columns = (frame.width / 48).coerceIn(1, 5)
        val rows = (frame.height / 48).coerceIn(1, 5)
        val width = minOf(frame.width / columns, FocusMeter.MAX_EDGE)
        val height = minOf(frame.height / rows, FocusMeter.MAX_EDGE)
        val stars = mutableListOf<Double>()
        for (y in 0 until rows) {
            for (x in 0 until columns) {
                checkActive()
                val left = (((2 * x + 1L) * frame.width / columns - width) / 2).toInt()
                val top = (((2 * y + 1L) * frame.height / rows - height) / 2).toInt()
                val diameter = meter.measure(frame, traits, Roi(left, top, width, height), FocusTarget.STAR)
                if (diameter.issue == null) {
                    diameter.detail?.toDouble()?.takeIf { it.isFinite() && it >= 1.0 }?.let { stars += it / 2 }
                }
            }
        }
        if (stars.size < 3) return null
        val center = median(stars)
        val deviation = 1.4826 * median(stars.map { abs(it - center) })
        val inliers = stars.filter { abs(it - center) <= maxOf(0.25, deviation * 3) }
        if (inliers.size < 3) return null
        val hfr = median(inliers)
        val uncertainty = (1.4826 * median(inliers.map { abs(it - hfr) }) / sqrt(inliers.size.toDouble()))
            .coerceAtLeast(0.08)
        return FocusMeasurement(hfr, uncertainty, inliers.size)
    }

    fun release() = meter.release()
}
