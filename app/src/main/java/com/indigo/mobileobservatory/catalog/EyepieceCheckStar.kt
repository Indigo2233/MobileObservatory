package com.indigo.mobileobservatory.catalog

import com.indigo.mobileobservatory.astro.CoordinateTransform
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.pointing.PushToGuidance
import java.time.Instant

/** A named, naked-eye reference within a short push of a hard-to-see catalog target. */
internal fun DeepSkyCatalog.eyepieceCheckStar(
    targetName: String, site: ObserverSite, instant: Instant,
    guidePosition: EquatorialCoordinates? = null, solarBody: PushSolarBody? = null
): CatalogObject? {
    val target = if (solarBody == null) findById(targetName.substringBefore('·').trim()) ?: findById(targetName) else null
    val faint = when {
        solarBody != null -> solarBody == PushSolarBody.Uranus || solarBody == PushSolarBody.Neptune || solarBody == PushSolarBody.Pluto
        target == null -> false
        target.type.equals("Star", true) || target.type.equals("Double Star", true) ||
            target.type.contains("Cluster", true) && !target.type.contains("Nebula", true) -> (target.magnitude ?: 0.0) > 2.5
        else -> true // Extended objects can be hard to see even with a bright integrated magnitude.
    }
    if (!faint) return null
    val goal = solarBody?.position(instant, site) ?: guidePosition
        ?: target?.let { EquatorialCoordinates(it.raHours * 15.0, it.decDeg) } ?: return null
    val center = CoordinateTransform.j2000ToTopocentric(goal, instant, site, refraction = null)
    if (center.altitudeDeg <= 0.0) return null
    return all().asSequence()
        .filter { it.id != target?.id && it.type.equals("Star", ignoreCase = true) &&
            it.magnitude?.let { mag -> mag <= 2.5 } == true }
        .mapNotNull { star ->
            val candidate = CoordinateTransform.j2000ToTopocentric(
                EquatorialCoordinates(star.raHours * 15.0, star.decDeg), instant, site, refraction = null)
            if (candidate.altitudeDeg < VisibilityRanker.MIN_ALTITUDE_DEG) return@mapNotNull null
            val distance = PushToGuidance.separationDeg(center.altitudeDeg, center.azimuthDeg,
                candidate.altitudeDeg, candidate.azimuthDeg)
            if (distance > 20.0) null else star to distance
        }
        .minByOrNull { it.second }?.first
}
