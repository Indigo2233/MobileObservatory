package com.indigo.mobileobservatory.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPlotRangeTest {
    @Test fun eachTraceScalesToItsOwnValidMeasurements() {
        val diameter = focusPlotRange(listOf(2f, null, Float.NaN, 2.5f), percent = false)!!
        val brightness = focusPlotRange(listOf(96f, 100f), percent = true)!!
        assertTrue(diameter.start < 2f && diameter.endInclusive > 2.5f)
        assertTrue(diameter.endInclusive - diameter.start < 1f)
        assertTrue(brightness.start > 90f)
        assertEquals(100f, brightness.endInclusive, 0f)
        assertNull(focusPlotRange(listOf(null, Float.NaN, Float.POSITIVE_INFINITY), percent = false))
    }

    @Test fun resettingAroundTheCurrentObservationAllowsFineAdjustment() {
        val coarse = focusPlotRange(listOf(14f, 8f, 2f), percent = false)!!
        val fine = focusPlotRange(listOf(2f), percent = false)!!
        assertNotNull(focusPlotRange(listOf(0f), percent = false))
        assertTrue(coarse.endInclusive - coarse.start > 12f)
        assertTrue(fine.start < 2f && fine.endInclusive > 2f)
        assertTrue(fine.endInclusive - fine.start < .1f)
        for (sample in listOf(0f, 100f)) {
            val flat = focusPlotRange(listOf(sample, sample), percent = true)!!
            assertTrue(flat.endInclusive > flat.start)
            assertTrue(flat.start >= 0f && flat.endInclusive <= 100f)
        }
    }
}
