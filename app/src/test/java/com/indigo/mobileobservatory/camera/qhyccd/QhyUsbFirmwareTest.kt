package com.indigo.mobileobservatory.camera.qhyccd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QhyUsbFirmwareTest {
    @Test fun qhy600ColdPlugTransitionsFromWestBridgeToRuntime() {
        assertFalse(isQhyRuntimeProduct(0xC600, knownLoaded = true))
        assertTrue(isQhyRuntimeProduct(0xC601, knownLoaded = false))
        assertTrue(isQhyFirmwareSuccessor(0xC600, 0xC601, newlyAttached = true, loaded = true))
        assertFalse(isQhyFirmwareSuccessor(0xC600, 0xC601, newlyAttached = false, loaded = true))
        assertFalse(isQhyFirmwareSuccessor(0xC600, 0xC183, newlyAttached = true, loaded = true))
    }
}
