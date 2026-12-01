package com.indigo.mobileobservatory.stacking

import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import org.junit.Assert.*
import org.junit.Test

class StackWorkingSetTest {
    private val w = 3856
    private val h = 2180
    private val roi = PixelRoi(0, 0, w, h)
    private val key = StackSessionKey("678", w, h, PixelFormat.BAYER_RG16, Roi(0, 0, w, h),
        1, 1, 20_000.0, 1f, "none", "raw", target = StackTarget.PLANETARY)

    @Test fun managedAndPhysicalLimitsCanEachVetoANativePlan() {
        val full = LiveStackMemory.workingSet(key, 0, false, planetNative = true)
        val kotlin = LiveStackMemory.workingSet(key, 0, false, planetNative = false)
        assertTrue(kotlin.heapBytes - full.heapBytes >= w.toLong() * h * 26)
        assertTrue(full.fits(full.heapBytes, full.totalBytes))
        assertFalse(full.fits(full.heapBytes - 1, Long.MAX_VALUE))
        assertFalse(full.fits(Long.MAX_VALUE, full.totalBytes - 1))
        assertTrue(full.totalBytes >= full.heapBytes + w.toLong() * h * (26 + 12))
    }

    @Test fun offlineChecksBothPhasesAndActualBackend() {
        val plan = OfflineRegionPlan(w, h, key.format, roi, key.demosaicAlgorithm, key.target)
        val native = plan.workingSet(planetNative = true)
        val fallback = plan.workingSet(planetNative = false)
        assertTrue(native.heapBytes < fallback.heapBytes)
        assertTrue(native.totalBytes > fallback.totalBytes)
        val actual = plan.workingSet()
        assertEquals("offline_memory_budget", plan.issue(actual.heapBytes, actual.totalBytes - 1))
        val suggestion = requireNotNull(plan.suggested(actual.heapBytes, actual.totalBytes * 3 / 4))
        assertTrue(suggestion.width < w)
        assertNull(plan.copy(region = suggestion).issue(actual.heapBytes, actual.totalBytes * 3 / 4))
        println("3856x2180 RGB offline planet: native=$native Kotlin=$fallback")
        println("3856x2180 RGB live planet: native=" + LiveStackMemory.workingSet(key, 0, false, planetNative = true) +
            " Kotlin=" + LiveStackMemory.workingSet(key, 0, false, planetNative = false))
    }

    @Test fun systemPressureAndEachEnvelopeHaveIndependentLimits() {
        assertEquals(0L, StackMemoryBudget.forSystem(1000, 200, true))
        assertEquals(0L, StackMemoryBudget.forSystem(180, 200, false))
        assertEquals(50L, StackMemoryBudget.forSystem(250, 200, false))
        assertEquals(650L, StackMemoryBudget.forSystem(1000, 200, false))
        assertEquals(StackWorkingSet(400, 800), StackWorkingSet(100, 800).peak(StackWorkingSet(400)))
    }
}
