package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.astro.EquatorialEpoch
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.pointing.MountModelRevision
import com.indigo.mobileobservatory.pointing.PointingMountCapabilities
import java.time.Instant

data class FieldMountMovingTarget(val body: PushSolarBody, val site: ObserverSite) {
    fun at(utcMillis: Long): MountCoordinates {
        val instant = Instant.ofEpochMilli(utcMillis)
        val local = body.position(instant, site)
        val (ra, dec) = EquatorialEpoch.j2000DegToJnowHours(local.raDeg, local.decDeg, instant)
        return MountCoordinates(ra, dec)
    }
}

/** Explicit authority for one motorized action from the observing session. */
enum class FieldMountAction { OFFSET_CENTER, SYNC_CENTER, CHECK_POINTING }

data class FieldMountRequest(
    val action: FieldMountAction,
    val revision: MountModelRevision,
    val initializationConfirmed: Boolean = false,
    val referenceValidUntilElapsedMs: Long = Long.MAX_VALUE,
    val movingTarget: FieldMountMovingTarget? = null
) {
    fun permitted(capabilities: PointingMountCapabilities, current: MountModelRevision): Boolean =
        revision == current && capabilities.readCoordinates && capabilities.goto &&
            (action != FieldMountAction.SYNC_CENTER || capabilities.sync && initializationConfirmed)
}

/** Only session-local data, valid for the exact mount model to which the coordinates were written. */
data class FieldMountSyncFields(
    val revision: MountModelRevision,
    val names: Set<String>,
    val positions: List<MountCoordinates>
) {
    fun independent(name: String, position: MountCoordinates): Boolean =
        name.trim().lowercase() !in names && positions.all {
            PrecisionGotoMath.angularSeparationDeg(it, position) >= 1.0
        }

    companion object {
        fun record(previous: FieldMountSyncFields?, before: MountModelRevision, after: MountModelRevision,
                   name: String, requested: MountCoordinates, measured: MountCoordinates): FieldMountSyncFields {
            val prior = previous?.takeIf { it.revision == before }
            return FieldMountSyncFields(after, prior?.names.orEmpty() + name.trim().lowercase(),
                (prior?.positions.orEmpty() + requested + measured).distinct())
        }
    }
}
