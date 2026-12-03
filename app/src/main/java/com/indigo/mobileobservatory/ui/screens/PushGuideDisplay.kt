package com.indigo.mobileobservatory.ui.screens

import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.TopocentricCoordinates
import com.indigo.mobileobservatory.pointing.PushToGuidance
import kotlin.math.abs

internal data class GuideAxisPoint(val latitudeDeg: Double, val longitudeDeg: Double)

internal enum class ManualGuideAxes {
    ALT_AZ, EQUATORIAL;

    fun project(position: TopocentricCoordinates, siteLatitudeDeg: Double): GuideAxisPoint {
        if (this == ALT_AZ) return GuideAxisPoint(position.altitudeDeg, position.azimuthDeg)
        val value = CoordinateTransform.horizontalToEquatorial(position.altitudeDeg, position.azimuthDeg, siteLatitudeDeg)
        // Both positions share the same sidereal time. Negative hour angle increases with RA.
        return GuideAxisPoint(Math.toDegrees(value.declinationRad), -Math.toDegrees(value.hourAngleRad))
    }
}

/** Only the drawing may hold a previous measured position. Do not feed it into field
 * containment, motion detection, auto-capture, or freshness decisions. */
internal fun displayedGuideAxis(
    previous: TopocentricCoordinates?,
    measured: TopocentricCoordinates,
    target: TopocentricCoordinates,
    fieldDeg: Double
): TopocentricCoordinates {
    if (previous == null) return measured
    fun separation(a: TopocentricCoordinates, b: TopocentricCoordinates) =
        PushToGuidance.separationDeg(a.altitudeDeg, a.azimuthDeg, b.altitudeDeg, b.azimuthDeg)
    val remaining = separation(measured, target)
    val margin = abs(remaining - fieldDeg * 0.5)
    val tolerance = minOf(0.2, fieldDeg * 0.2, margin * 0.5)
    return if (separation(previous, measured) <= tolerance) previous else measured
}
