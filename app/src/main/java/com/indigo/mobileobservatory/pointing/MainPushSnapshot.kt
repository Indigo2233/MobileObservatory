package com.indigo.mobileobservatory.pointing

import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.astrometry.ImagePoint
import com.indigo.mobileobservatory.astrometry.SolvedImageWcs
import java.time.Instant
import kotlin.math.abs
import kotlin.math.asin

/** The primary telescope axis and the actual science ROI from the same ASTAP exposure. */
internal class MainPushSnapshot(val observation: OpticalObservation, private val wcs: SolvedImageWcs) {
    init {
        require(observation.kind == OpticalObservationKind.MAIN_PLATE && observation.identity.opticalPathId == "primary")
        val geometry = requireNotNull(observation.geometry)
        require(geometry.width == wcs.width && geometry.height == wcs.height)
    }

    val at: Instant = Instant.ofEpochMilli(observation.stamp.utcMidpointMs)
    private val footprint = wcs.centeredFootprint()
    val fieldDeg = minOf(footprint.widthDeg, footprint.heightDeg)

    fun freshFor(cameraId: String?, nowElapsed: Long, nowUtc: Long): Boolean {
        val stamp = observation.stamp
        val age = nowElapsed - stamp.elapsedMidpointMs
        return observation.acquisitionDeviceId == cameraId && age >= 0 &&
            age + stamp.clockUncertaintyMs <= VerificationPolicy().maxAbsoluteAgeMs &&
            abs(nowUtc - stamp.utcMidpointMs - age) <= 250
    }

    /** The inward normals of a TAN image's four great-circle edges work for rotated, skew,
     * mirrored and off-axis ROIs. Pixels near an edge must clear the full uncertainty bound. */
    private val inwardNormals = run {
        val xmax = wcs.width - .5
        val ymax = wcs.height - .5
        val corners = listOf(ImagePoint(-.5, -.5), ImagePoint(xmax, -.5), ImagePoint(xmax, ymax), ImagePoint(-.5, ymax))
            .map { point -> wcs.direction(point).let { SkyDirection(it.raDeg, it.decDeg).vector() } }
        val center = footprint.center.vector()
        corners.indices.map { i ->
            val normal = corners[i].cross(corners[(i + 1) % corners.size]).unit()
            if (normal.dot(center) >= 0) normal else normal * -1.0
        }
    }

    fun comparison(target: SkyDirection?, body: PushSolarBody?, site: ObserverSite?): MainTargetComparison? {
        // Observer parallax matters even with a good WCS, especially for the Moon.
        val goal = if (body != null) {
            if (site == null) return null
            body.position(at, site).let { SkyDirection(it.raDeg, it.decDeg) }
        } else target ?: return null
        val ray = goal.vector()
        val margin = observation.uncertaintyDeg + observation.stamp.clockUncertaintyMs * .0042 / 1000 +
            if (body == null) 0.0 else PushSolarBody.MARGIN_DEG
        val clearanceDeg = Math.toDegrees(asin(inwardNormals.minOf { it.dot(ray) }.coerceIn(-1.0, 1.0)))
        return MainTargetComparison(EquatorialCoordinates(goal.raDeg, goal.decDeg),
            observation.direction.vector().angleDeg(ray), clearanceDeg >= margin)
    }
}

internal data class MainTargetComparison(val goal: EquatorialCoordinates, val separationDeg: Double, val inExposure: Boolean)
