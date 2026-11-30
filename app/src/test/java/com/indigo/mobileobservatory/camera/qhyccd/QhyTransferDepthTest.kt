package com.indigo.mobileobservatory.camera.qhyccd

import com.indigo.mobileobservatory.camera.Roi
import org.junit.Assert.assertEquals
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
        val cropped = Roi(16, 8, 800, 600)
        assertEquals(Roi(0, 0, 9600, 6440), qhyReadoutRoi(full, 9600, 6422, 9600, 6440, true))
        assertEquals(cropped, qhyReadoutRoi(cropped, 9600, 6422, 4800, 3211, true))
        assertEquals(Roi(0, 0, 640, 480), qhyReadoutRoi(cropped, 9600, 6422, 640, 480, true))
    }
}
