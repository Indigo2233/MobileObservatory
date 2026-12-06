package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.R
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SolarSweepStatusTest {
    private val find = MountSlewRate.RATE_16X

    @Test fun classicStatusFromFieldAllowsAppTimedRaButRequiresMatchingRateForFirmwareTiming() {
        val reply = "Npz/EW160"
        assertTrue(solarMountStatus(reply, expected = null, onStepX = false).still)
        assertEquals(SolarSweepControl.APP, solarMountStatus(reply, find, false, allowAppTiming = true).sweepControl)
        val failure = assertThrows(SolarSweepFailure::class.java) { solarMountStatus(reply, find, false) }
        assertEquals(R.string.solar_trial_separate_rates, failure.messageRes)
        assertArrayEquals(arrayOf(6, 1), failure.details)
        assertTrue(failure.offerManual)
    }

    @Test fun appTimingRequiresTheRequestedManualRateAndALowIndependentPulseRate() {
        val stale = assertThrows(SolarSweepFailure::class.java) {
            solarMountStatus("Npz/EW150", find, false, allowAppTiming = true)
        }
        assertEquals(R.string.solar_trial_rate_not_applied, stale.messageRes)
        val unexpected = assertThrows(SolarSweepFailure::class.java) {
            solarMountStatus("Npz/EW560", find, false, allowAppTiming = true)
        }
        assertEquals(R.string.solar_trial_separate_rates, unexpected.messageRes)
    }

    @Test fun distinguishesClassicTimedRateFromManualRateAndStoredOnStepXPreset() {
        for (rate in listOf(find, MountSlewRate.RATE_24X)) {
            val shared = "NpOET${rate.index}${rate.index}0"
            val split = "NpOET1${rate.index}0"
            assertTrue(solarMountStatus(shared, rate, false).still)
            val failure = assertThrows(SolarSweepFailure::class.java) { solarMountStatus(split, rate, false) }
            assertEquals(R.string.solar_trial_separate_rates, failure.messageRes)
            assertTrue(failure.offerManual)
            assertTrue(solarMountStatus(split, rate, true).still)
            assertTrue(solarMountStatus(shared, rate, true).still)
        }
    }

    @Test fun alarmsAndUncertainPositionNeverOfferToMove() {
        for (raw in listOf("NpOET161", "NpOET16:", "NpOET", "", "NpOET1x0", "NpOEo160", "NPET160", "NnpET160")) {
            for (rate in listOf(null, find)) {
                assertFalse(assertThrows(SolarSweepFailure::class.java) {
                    solarMountStatus(raw, rate, true)
                }.offerManual)
            }
        }
        assertFalse(solarMountStatus("NpgOET160", find, true).still)
    }

    @Test fun allowsLagAfterRateChangeButDoesNotRetryMountFaults() = runTest {
        var reads = 0
        val status = awaitSolarRateChange {
            solarMountStatus(if (++reads == 1) "NpOET550" else "NpOET660", find, false)
        }
        assertEquals(2, reads)
        assertTrue(status.still)
        reads = 0
        val fault = runCatching {
            awaitSolarRateChange { reads++; solarMountStatus("NpOET555", find, false) }
        }.exceptionOrNull() as SolarSweepFailure
        assertEquals(R.string.solar_trial_mount_fault, fault.messageRes)
        assertEquals(1, reads)
        reads = 0
        val stale = runCatching {
            awaitSolarRateChange { reads++; solarMountStatus("NpOET550", find, false) }
        }.exceptionOrNull() as SolarSweepFailure
        assertEquals(R.string.solar_trial_rate_not_applied, stale.messageRes)
        assertEquals(3, reads)
    }

    @Test fun lowTimedRateOnStepXIsCaughtByMeasuredTravel() {
        SolarSweepRate.FIND.checkTravel(1_999, 22.0)
        SolarSweepRate.FIND.checkTravel(2_001, 105.0)
        assertTrue(assertThrows(SolarSweepFailure::class.java) {
            SolarSweepRate.FAST.checkTravel(2_001, 29.0)
        }.offerManual)
    }
}
