package com.indigo.mobileobservatory.camera.toupcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GsAafHidProtocolTest {
    @Test
    fun movesFromFreshPositionInBothDirectionsAndStops() {
        val device = Device()
        val aaf = device.protocol
        assertEquals(0, aaf.command(ToupcamJni.AAF_SETPOSITION, 100, null))
        assertEquals(listOf(0x04 to 0, 0x03 to 100, 0x06 to 1, 0x02 to 1), device.writes)

        device.position = 100
        device.writes.clear()
        assertEquals(0, aaf.command(ToupcamJni.AAF_SETPOSITION, 0, null))
        assertEquals(listOf(0x04 to 1, 0x03 to 100, 0x06 to 1, 0x02 to 1), device.writes)

        device.writes.clear()
        assertEquals(0, aaf.command(ToupcamJni.AAF_HALT, 0, null))
        assertEquals(listOf(0x02 to 0), device.writes)
    }

    @Test
    fun rejectsUnconfirmedPositionAndNeverStartsAfterFailedSetup() {
        val device = Device()
        device.invalidPosition = true
        assertTrue(device.protocol.command(ToupcamJni.AAF_SETPOSITION, 100, null) < 0)
        assertTrue(device.writes.isEmpty())

        device.invalidPosition = false
        device.failedRegister = 0x03
        assertTrue(device.protocol.command(ToupcamJni.AAF_SETPOSITION, 100, null) < 0)
        assertEquals(listOf(0x04 to 0, 0x03 to 100), device.writes)
    }

    @Test
    fun usesBigEndianReportsAndRejectsMotionWhileBusyOrOutsideDeviceTravel() {
        val device = Device()
        val result = IntArray(1)
        device.position = 0x019f
        assertEquals(0, device.protocol.command(ToupcamJni.AAF_GETPOSITION, 0, result))
        assertEquals(415, result[0])
        assertEquals(listOf(1, 0x0c, 0, 1, 0, 0), device.reports.single().take(6).map { it.toInt() })

        assertTrue(device.protocol.command(ToupcamJni.AAF_SETPOSITION, 60_001, null) < 0)
        device.moving = 1
        assertTrue(device.protocol.command(ToupcamJni.AAF_SETPOSITION, 900, null) < 0)
        assertFalse(device.writes.any { it.first == 0x02 })
    }

    private class Device {
        val writes = mutableListOf<Pair<Int, Int>>()
        val reports = mutableListOf<ByteArray>()
        var position = 0
        var moving = 0
        var invalidPosition = false
        var failedRegister: Int? = null
        private var register = 0
        private var pendingReply = false
        val protocol = GsAafHidProtocol(
            send = { report ->
                reports += report
                assertEquals(64, report.size)
                assertEquals(1, report[0].toInt())
                register = (report[2].toInt() and 0xff) * 256 + (report[3].toInt() and 0xff)
                if (report[1].toInt() == 0x0d) {
                    val value = (report[4].toInt() and 0xff) * 256 + (report[5].toInt() and 0xff)
                    writes += register to value
                }
                pendingReply = report[1].toInt() == 0x0c
                register != failedRegister
            },
            receive = { report, _ ->
                if (!pendingReply) {
                    -1
                } else {
                    pendingReply = false
                    val value = when (register) {
                        1 -> position
                        8 -> 60_000
                        0x12 -> 0
                        0x20 -> moving
                        0x25 -> 1
                        else -> error("Unexpected read register $register")
                    }
                    report[0] = if (invalidPosition && register == 1) 2 else 1
                    report[4] = (value shr 8).toByte()
                    report[5] = value.toByte()
                    report.size
                }
            },
            pauseAfterWrite = {}
        )
    }
}
