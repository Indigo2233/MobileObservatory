package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.pointing.MountModelRevision
import kotlinx.coroutines.delay

internal data class SolarMountStatus(val pier: Char, val still: Boolean)

internal class SolarSweepFailure(
    val messageRes: Int,
    val offerManual: Boolean = false,
    vararg val details: Any
) : IllegalStateException("Solar sweep check $messageRes ${details.joinToString()}")

/** :GU ends in two rate indices and a general-error byte encoded as '0' + error. */
internal fun solarMountStatus(reply: String, expected: MountSlewRate?, onStepX: Boolean): SolarMountStatus {
    val flags = reply.dropLast(3)
    val tail = reply.takeLast(3)
    if (flags.isEmpty() || tail[0] !in '0'..'9' || tail[1] !in '0'..'9' || tail[2] !in '0'..'~')
        throw SolarSweepFailure(R.string.solar_trial_status_unknown)
    val fault = tail[2] - '0'
    if (fault != 0) throw SolarSweepFailure(R.string.solar_trial_mount_fault, false, fault)
    if (('E' !in flags && 'K' !in flags) || 'A' in flags || 'p' !in flags || 'n' in flags || flags.any { it in "IPF" })
        throw SolarSweepFailure(R.string.solar_trial_mount_setup)
    val pier = if ('K' in flags) 'K' else flags.singleOrNull { it in "TW" }
        ?: throw SolarSweepFailure(R.string.solar_trial_pier_unknown)
    if (expected != null) {
        val manual = tail[1] - '0'
        val pulse = tail[0] - '0'
        if (manual != expected.index)
            throw SolarSweepFailure(R.string.solar_trial_rate_not_applied, false, expected.index, manual)
        // Classic reports the effective timed-pulse rate. X reports its stored guide preset even
        // when built with shared rates; its actual RA travel is checked from the live coordinates.
        if (pulse != expected.index && !(onStepX && pulse <= 2))
            throw SolarSweepFailure(R.string.solar_trial_separate_rates, true, manual, pulse)
    }
    return SolarMountStatus(pier, 'N' in flags && flags.none { it in "Gghw" })
}

/** Some controllers acknowledge :Rn with no reply and update the status on their next tick. */
internal suspend fun <T> awaitSolarRateChange(readBack: suspend () -> T): T {
    repeat(2) {
        try { return readBack() } catch (e: SolarSweepFailure) {
            if (e.messageRes != R.string.solar_trial_rate_not_applied) throw e
        }
        delay(100)
    }
    return readBack()
}

/** Firmware-timed DEC movements for limb centering have a separate cap from a full RA sweep. */
internal val SOLAR_SLIT_PULSE_MS = 20..180

internal enum class SolarSweepRate(val mountRate: MountSlewRate, val minimumTravelArcsec: Double) {
    FIND(MountSlewRate.RATE_16X, 100.0),
    FAST(MountSlewRate.RATE_24X, 150.0);

    fun checkTravel(elapsedMs: Long, arcsec: Double) {
        if (elapsedMs >= 2_000 && !(arcsec >= minimumTravelArcsec))
            throw SolarSweepFailure(R.string.solar_trial_slow, true, mountRate.index, elapsedMs / 1000.0, arcsec)
    }
}

internal data class SolarMountMotion(
    val revision: MountModelRevision,
    val rate: SolarSweepRate,
    val pier: Char,
    val prepare: suspend () -> Unit,
    val read: suspend () -> MountCoordinates,
    val start: suspend (MountDirection, Int) -> Long,
    val withCenteringRate: suspend (suspend () -> Unit) -> Unit,
    val startDeclination: suspend (MountDirection, Int) -> Unit,
    val stop: suspend (MountDirection) -> Long,
    val abort: suspend () -> Unit,
    val isStill: suspend () -> Boolean,
    val verifyTracking: suspend () -> Unit
)
