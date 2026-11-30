package com.indigo.mobileobservatory.camera.qhyccd

import com.indigo.mobileobservatory.camera.Roi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QhyTransferDepthTest {
    @Test fun liveEightBitDoesNotHideAdvertisedSixteenBit() {
        assertEquals(listOf(8, 16), qhyTransferDepths(doubleArrayOf(8.0, 16.0, 8.0), false, 8))
        assertEquals(listOf(8, 16), qhyTransferDepths(null, true, 8))
    }

    @Test fun eightBitCameraKeepsItsOnlyDepth() {
        assertEquals(listOf(8), qhyTransferDepths(doubleArrayOf(8.0, 8.0, 1.0), false, 8))
    }

    @Test fun rangeCanAdvertiseTwelveBitWithoutSixteenBit() {
        assertEquals(listOf(8, 12), qhyTransferDepths(doubleArrayOf(8.0, 12.0, 4.0), false, 8))
    }

    @Test fun fullFrameFollowsReadoutGeometryWhileValidCustomRoiRemains() {
        val full = Roi(0, 0, 9600, 6422)
        val effective = Roi(24, 0, 9576, 6388)
        val cropped = Roi(64, 8, 800, 600)
        assertEquals(Roi(0, 0, 9576, 6388), qhyReadoutRoi(full, full, effective, true))
        assertEquals(Roi(40, 8, 800, 600), qhyReadoutRoi(cropped, full, effective, true))
        assertEquals(cropped, qhyReadoutRoi(Roi(40, 8, 800, 600), effective, full, true))
        assertEquals(Roi(0, 0, 9576, 6388), qhyReadoutRoi(cropped.copy(x = 16), full, effective, true))
        assertEquals(Roi(0, 0, 640, 480), qhyReadoutRoi(cropped, full, Roi(0, 0, 640, 480), true))
        assertEquals(Roi(0, 0, 4788, 3194), qhyReadoutRoi(cropped, effective, qhyBinnedArea(effective, 2), false))
    }

    @Test fun effectiveAreaUsesSdkCoordinatesWithQhy600Fallback() {
        val full = Roi(0, 0, 9600, 6422)
        assertEquals(Roi(24, 34, 9576, 6388), qhyEffectiveArea(full, intArrayOf(24, 34, 9576, 6388), "QHY600M"))
        assertEquals(Roi(24, 0, 9576, 6388), qhyEffectiveArea(full, null, "QHY600M"))
        assertNull(qhyEffectiveArea(full, intArrayOf(Int.MAX_VALUE, 0, 9576, 6388), "other"))
        assertNull(qhyEffectiveArea(full, intArrayOf(0, 0, 9600, 6422), "other"))
    }

    @Test fun binningKeepsOnlyCompleteBinsInsideEffectiveArea() {
        val effective = Roi(24, 0, 9576, 6388)
        assertEquals(Roi(12, 0, 4788, 3194), qhyBinnedArea(effective, 2))
        assertEquals(Roi(8, 0, 3192, 2129), qhyBinnedArea(effective, 3))
        assertEquals(Roi(6, 0, 2394, 1597), qhyBinnedArea(effective, 4))
        assertEquals(Roi(3, 9, 48, 24), qhyBinnedArea(Roi(5, 17, 98, 49), 2))
    }
}
