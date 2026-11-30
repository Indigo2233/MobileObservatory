package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SolarSlitFeedbackTest {
    private fun measurement(error: Double?) = SolarSlitReport(1, SolarScanDirection.A_TO_B,
        if (error == null) SolarSlitStatus.CLIPPED else SolarSlitStatus.MONITORING, error)

    @Test fun monitorAndUnverifiedProbeCannotMoveMount() = runBlocking {
        val controller = SolarSlitFeedback()
        suspend fun inspect(error: Double) = controller.evaluate(measurement(error), false) { _, _ ->
            error("Monitor must not move the mount")
        }.status
        assertEquals(SolarSlitStatus.MONITORING, inspect(7.0))
        assertFalse(controller.measuredProbe(SolarSlitProbe(0.5, 8.0, 50)))
        assertEquals(SolarSlitStatus.MONITORING, inspect(-4.0))
        assertTrue(controller.measuredProbe(SolarSlitProbe(-8.0, 8.0, 50)))
        assertEquals(SolarSlitStatus.RETURN_UNCONFIRMED, controller.verifyReturn(measurement(3.0)).status)
        assertEquals(SolarSlitStatus.RETURN_UNCONFIRMED, inspect(-4.0))
    }

    @Test fun invertedImageUsesMeasuredSignAndLocksOutAfterFailedImprovement() = runBlocking {
        val controller = SolarSlitFeedback()
        assertTrue(controller.measuredProbe(SolarSlitProbe(-8.0, 10.0, 50)))
        assertEquals(SolarSlitStatus.CALIBRATED, controller.verifyReturn(measurement(-0.3)).status)
        val calls = mutableListOf<Int>()
        suspend fun leg(offset: Double) = controller.evaluate(measurement(offset), false) { ms, arcsec ->
            calls += ms
            arcsec
        }
        assertEquals(SolarSlitStatus.IN_DEADBAND, leg(0.0).status)
        assertEquals(5.0, leg(4.0).northArcsec!!, 0.01)
        assertEquals(listOf(25), calls)
        assertEquals(SolarSlitStatus.NO_IMPROVEMENT, leg(4.0).status)
        assertEquals(SolarSlitStatus.NO_IMPROVEMENT, leg(3.5).status)
        assertEquals(1, calls.size)
    }

    @Test fun losingEitherLimbDisarmsAndLastSweepNeverIssuesPulse() = runBlocking {
        fun calibrated() = SolarSlitFeedback().also {
            it.measuredProbe(SolarSlitProbe(6.0, 6.0, 50))
            it.verifyReturn(measurement(0.0))
        }
        val controller = calibrated()
        assertEquals(SolarSlitStatus.CLIPPED, controller.evaluate(measurement(null), false) { _, _ ->
            error("Clipped")
        }.status)
        controller.evaluate(measurement(2.0), false) { _, _ -> error("Lost calibration") }
        assertEquals(SolarSlitStatus.FINAL, calibrated().evaluate(measurement(2.0), true) { _, _ ->
            error("No correction after the last sweep")
        }.status)
    }

    @Test fun manifestKeepsMissingPhaseGapsAndMeasuredMotion() {
        val report = measurement(2.0).copy(status = SolarSlitStatus.CORRECTED, northArcsec = -5.5,
            samples = 5, referencePx = listOf(10.0, null, 12.5), measuredPx = listOf(12.0, 13.5, null))
        assertEquals(report, SolarSlitReport.fromJson(JSONObject(report.json().toString())))
    }
}
