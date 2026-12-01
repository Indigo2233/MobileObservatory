package com.indigo.mobileobservatory.ui.viewmodel

import com.indigo.mobileobservatory.solar.SolarScanDirection
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.solar.SolarSlitModeRecord
import com.indigo.mobileobservatory.solar.SolarSlitReport
import com.indigo.mobileobservatory.solar.SolarSlitStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SolarSlitFeedbackTest {
    private fun measurement(error: Double?, leg: Int = 1) = SolarSlitReport(leg, SolarScanDirection.A_TO_B,
        if (error == null) SolarSlitStatus.CLIPPED else SolarSlitStatus.MONITORING, error)

    @Test fun monitorAndFailedQualificationRecordTheirActualModeOnEveryLeg() = runBlocking {
        suspend fun SolarSlitFeedback.inspect(number: Int) = evaluate(measurement(7.0, number), false) { _, _ ->
            error("Monitor must not move the mount")
        }
        assertEquals(SolarSlitModeRecord(SolarSlitMode.MONITOR), SolarSlitFeedback(SolarSlitMode.MONITOR).inspect(1).tracking)

        val weak = SolarSlitFeedback(SolarSlitMode.AUTO)
        weak.measuredProbe(measurement(0.5, 0), 8.0, 50)
        weak.verifyReturn(measurement(0.0, 0))
        val failedReturn = SolarSlitFeedback(SolarSlitMode.AUTO)
        failedReturn.measuredProbe(measurement(-8.0, 0), 8.0, 50)
        assertEquals(SolarSlitStatus.RETURN_UNCONFIRMED, failedReturn.verifyReturn(measurement(3.0, 0)).status)
        for ((batch, reason) in listOf(weak to SolarSlitStatus.RESPONSE_UNCERTAIN, failedReturn to SolarSlitStatus.RETURN_UNCONFIRMED)) {
            val expected = SolarSlitModeRecord(SolarSlitMode.AUTO, SolarSlitMode.MONITOR, 0, reason)
            for (leg in 1..3) {
                val decision = batch.inspect(leg)
                assertEquals(expected, decision.tracking)
                assertEquals(SolarSlitStatus.MONITORING, decision.report.status)
            }
        }
    }

    @Test fun invertedImageUsesMeasuredSignAndLocksOutAfterFailedImprovement() = runBlocking {
        val controller = SolarSlitFeedback(SolarSlitMode.AUTO)
        controller.measuredProbe(measurement(-8.0, 0), 10.0, 50)
        assertEquals(SolarSlitStatus.CALIBRATED, controller.verifyReturn(measurement(-0.3, 0)).status)
        val calls = mutableListOf<Int>()
        suspend fun leg(number: Int, offset: Double) = controller.evaluate(measurement(offset, number), false) { ms, arcsec ->
            calls += ms
            arcsec
        }
        val centered = leg(1, 0.0)
        val corrected = leg(2, 4.0)
        val noImprovement = leg(3, 4.0)
        val monitor = leg(4, 3.5)
        assertEquals(SolarSlitStatus.IN_DEADBAND, centered.report.status)
        assertEquals(5.0, corrected.report.northArcsec!!, 0.01)
        assertEquals(listOf(25), calls)
        assertEquals(SolarSlitStatus.NO_IMPROVEMENT, noImprovement.report.status)
        val auto = SolarSlitModeRecord(SolarSlitMode.AUTO)
        val atFailure = auto.copy(downgradedAtLeg = 3, downgradeReason = SolarSlitStatus.NO_IMPROVEMENT)
        assertEquals(auto, centered.tracking)
        assertEquals(auto, corrected.tracking)
        assertEquals(atFailure, noImprovement.tracking)
        assertEquals(atFailure.copy(effective = SolarSlitMode.MONITOR), monitor.tracking)
        assertEquals(SolarSlitStatus.MONITORING, monitor.report.status)
    }

    @Test fun losingEitherLimbDisarmsAndLastSweepNeverIssuesPulse() = runBlocking {
        fun calibrated() = SolarSlitFeedback(SolarSlitMode.AUTO).also {
            it.measuredProbe(measurement(6.0, 0), 6.0, 50)
            it.verifyReturn(measurement(0.0, 0))
        }
        val controller = calibrated()
        assertEquals(SolarSlitStatus.CLIPPED, controller.evaluate(measurement(null), false) { _, _ ->
            error("Clipped")
        }.report.status)
        val subsequent = controller.evaluate(measurement(2.0, 2), false) { _, _ -> error("Lost calibration") }
        assertEquals(SolarSlitMode.MONITOR, subsequent.tracking.effective)
        assertEquals(SolarSlitStatus.TRACK_LOST, subsequent.tracking.downgradeReason)
        val last = calibrated().evaluate(measurement(2.0), true) { _, _ ->
            error("No correction after the last sweep")
        }
        assertEquals(SolarSlitStatus.FINAL, last.report.status)
        assertEquals(SolarSlitModeRecord(SolarSlitMode.AUTO), last.tracking)
    }

    @Test fun manifestKeepsMissingPhaseGapsAndMeasuredMotion() {
        val report = measurement(2.0).copy(status = SolarSlitStatus.CORRECTED, northArcsec = -5.5,
            samples = 5, referencePx = listOf(10.0, null, 12.5), measuredPx = listOf(12.0, 13.5, null))
        assertEquals(report, SolarSlitReport.fromJson(JSONObject(report.json().toString())))
    }
}
