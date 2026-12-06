package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Tests the shared USB/TCP protocol encoder against a local endpoint; no hardware motion. */
class OnStepGuidePulseTest {
    @Test fun onStepUsesAcknowledgedControllerTimedPulsesAndConsumesEveryReply(): Unit = runBlocking {
        Endpoint().use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                controller.setMoveRate(MountSlewRate.GUIDE)
                val directions = MountDirection.values()
                for ((index, direction) in directions.withIndex()) {
                    controller.startGuidePulse(direction, 1200 + index)
                    controller.stopGuidePulse(direction)
                }
                assertEquals(5.0, controller.readCoordinates().raHours, 0.0)
                assertTrue(endpoint.commands.containsAll(listOf(":R2#", ":MGn1200#", ":MGs1201#", ":MGe1202#", ":MGw1203#",
                    ":Qn#", ":Qs#", ":Qe#", ":Qw#", ":Q#")))
                assertFalse(endpoint.commands.any { it in listOf(":Mn#", ":Ms#", ":Me#", ":Mw#") })
            } finally { controller.disconnect() }
        }
    }

    @Test fun solarSlitPulsesEnforceTheirOwnAxisAndDeadline(): Unit = runBlocking {
        Endpoint().use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                for ((direction, ms) in listOf(MountDirection.WEST to 20, MountDirection.NORTH to 181,
                    MountDirection.SOUTH to 19)) {
                    assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { controller.startSolarSlitPulse(direction, ms) }
                    }
                }
                controller.startSolarSlitPulse(MountDirection.NORTH, 50)
                controller.stopSolarPulse(MountDirection.NORTH)
                val stopped = IllegalStateException("Lease stopped while waiting for the wire")
                val rejected = runCatching {
                    controller.startSolarSlitPulse(MountDirection.SOUTH, 180) { throw stopped }
                }
                assertEquals(stopped.message, rejected.exceptionOrNull()?.message)
                controller.startSolarSlitPulse(MountDirection.SOUTH, 20)
                controller.stopSolarPulse(MountDirection.SOUTH)
                controller.readCoordinates()
                assertEquals(listOf(":MGn50#", ":Qn#", ":MGs20#", ":Qs#"),
                    endpoint.commands.filter { it.startsWith(":MG") || it in listOf(":Qn#", ":Qs#", ":Mn#", ":Ms#") })
            } finally { controller.disconnect() }
        }
    }

    @Test fun sharedClassicAndStoredOnStepXRatesUseTimedSweepsInBothDirections(): Unit = runBlocking {
        for (model in listOf("On-Step", "OnStepX")) {
            Endpoint(model = model, solarStatus = { rate ->
                val pulse = if (model == "OnStepX") 1 else rate
                "NpOET${pulse}${rate}0#"
            }).use { endpoint ->
                val controller = Lx200MountController { 100 }
                try {
                    controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                    endpoint.commands.clear()
                    startTestSweep(controller, MountSlewRate.RATE_16X, MountDirection.WEST)
                    controller.stopSolarPulse(MountDirection.WEST)
                    startTestSweep(controller, MountSlewRate.RATE_24X, MountDirection.EAST)
                    controller.stopSolarPulse(MountDirection.EAST)
                    // A query with a reply also makes the final no-reply directional stop observable.
                    controller.readCoordinates()
                    assertEquals(model, listOf(":R6#", ":GU#", ":MGw1200#", ":Qw#",
                        ":R7#", ":GU#", ":MGe1200#", ":Qe#", ":GR#", ":GD#"), endpoint.commands.toList())
                } finally { controller.disconnect() }
            }
        }
    }

    @Test fun classicSplitRatesUseAppTimedMotionWithDirectionalStops(): Unit = runBlocking {
        Endpoint(solarStatus = { rate -> "Npz/EW1${rate}0#" }).use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                endpoint.commands.clear()
                for ((direction, rate) in listOf(MountDirection.WEST to MountSlewRate.RATE_16X,
                    MountDirection.EAST to MountSlewRate.RATE_16X,
                    MountDirection.EAST to MountSlewRate.RATE_24X)) {
                    assertEquals(SolarSweepControl.APP, startTestSweep(controller, rate, direction))
                    controller.stopSolarPulse(direction)
                }
                controller.readCoordinates()
                assertEquals(listOf(":R6#", ":GU#", ":Mw#", ":Qw#", ":R6#", ":GU#", ":Me#", ":Qe#",
                    ":R7#", ":GU#", ":Me#", ":Qe#",
                    ":GR#", ":GD#"), endpoint.commands.toList())
            } finally { controller.disconnect() }
        }
    }

    @Test fun appTimedSweepChecksOwnershipBeforeWritingMovement(): Unit = runBlocking {
        Endpoint(solarStatus = { rate -> "Npz/EW1${rate}0#" }).use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                endpoint.commands.clear()
                controller.setMoveRate(MountSlewRate.RATE_16X)
                val status = controller.readSolarStatus(MountSlewRate.RATE_16X, allowAppTiming = true)
                val stopped = IllegalStateException("STOP canceled the scan")
                val result = runCatching {
                    controller.startSolarSweep(MountDirection.WEST, 1200, status.sweepControl) { throw stopped }
                }
                assertEquals(stopped.message, result.exceptionOrNull()?.message)
                controller.readCoordinates()
                assertEquals(listOf(":R6#", ":GU#", ":GR#", ":GD#"), endpoint.commands.toList())
            } finally { controller.disconnect() }
        }
    }

    @Test fun mountFaultsFailBeforeAnyMotionCommand(): Unit = runBlocking {
        for (model in listOf("On-Step", "OnStepX")) {
            val fault = 1
            Endpoint(model = model, solarStatus = { rate -> "Npz/EW1${rate}${fault}#" }).use { endpoint ->
                val controller = Lx200MountController { 100 }
                try {
                    controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                    endpoint.commands.clear()
                    for (direction in listOf(MountDirection.EAST, MountDirection.WEST)) {
                        val failure = runCatching {
                            startTestSweep(controller, MountSlewRate.RATE_16X, direction)
                        }.exceptionOrNull()
                        assertTrue(failure is SolarSweepFailure)
                        failure as SolarSweepFailure
                        assertEquals(R.string.solar_trial_mount_fault, failure.messageRes)
                        assertFalse(failure.offerManual)
                    }
                    assertEquals(listOf(":R6#", ":GU#", ":R6#", ":GU#"), endpoint.commands.toList())
                } finally { controller.disconnect() }
            }
        }
    }

    @Test fun bothCaptureModesReadBusyAxesFromOneStatusReplyPerCheck(): Unit = runBlocking {
        for (flag in "Gghw") {
            Endpoint(solarStatus = { rate -> "N${flag}pOET${rate}${rate}0#" }).use { endpoint ->
                val controller = Lx200MountController { 100 }
                try {
                    controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                    endpoint.commands.clear()
                    assertFalse(controller.readOnStepMotionStatus().still)
                    assertFalse(controller.readSolarStatus(MountSlewRate.GUIDE).still)
                    assertEquals(listOf(":GU#", ":GU#"), endpoint.commands.toList())
                } finally { controller.disconnect() }
            }
        }
    }

    private suspend fun startTestSweep(controller: Lx200MountController, rate: MountSlewRate,
        direction: MountDirection): SolarSweepControl {
        controller.setMoveRate(rate)
        val status = controller.readSolarStatus(rate, allowAppTiming = true)
        check(status.still)
        controller.startSolarSweep(direction, 1200, status.sweepControl) {}
        return status.sweepControl
    }

    @Test fun rejectedTimedPulseDoesNotFallBackToContinuousMotionOrLeaveAReply(): Unit = runBlocking {
        Endpoint(acceptPulse = false).use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                assertThrows(IllegalStateException::class.java) { runBlocking { controller.startGuidePulse(MountDirection.EAST, 2000) } }
                assertEquals(5.0, controller.readCoordinates().raHours, 0.0)
                assertTrue(endpoint.commands.contains(":MGe2000#"))
                assertFalse(endpoint.commands.contains(":Me#"))
            } finally { controller.disconnect() }
        }
    }

    @Test fun limitsReadOnlyAndUnavailableStopAreReported(): Unit = runBlocking {
        Endpoint().use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                for (duration in listOf(0, 5001)) assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { controller.startGuidePulse(MountDirection.NORTH, duration) }
                }
                controller.setAccessMode(MountAccessMode.READ_ONLY)
                assertThrows(IllegalStateException::class.java) { runBlocking { controller.startGuidePulse(MountDirection.NORTH, 100) } }
                controller.stopGuidePulse(MountDirection.NORTH)
                controller.readCoordinates()
                assertFalse(endpoint.commands.any { it.startsWith(":MG") })
            } finally { controller.disconnect() }
            assertThrows(IllegalStateException::class.java) { runBlocking { controller.stopGuidePulse(MountDirection.NORTH) } }
        }
    }

    @Test fun otherLx200ControllersKeepTheirExistingMotionCommands(): Unit = runBlocking {
        Endpoint(model = "LX200 test").use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                assertThrows(IllegalStateException::class.java) { runBlocking {
                    controller.startPlanetPulse(MountDirection.NORTH, 500)
                } }
                assertFalse(endpoint.commands.any { it == ":Mn#" })
                controller.startGuidePulse(MountDirection.EAST, 500)
                controller.stopGuidePulse(MountDirection.EAST)
                controller.readCoordinates()
                assertTrue(endpoint.commands.contains(":Me#"))
                assertFalse(endpoint.commands.any { it.startsWith(":MG") })
            } finally { controller.disconnect() }
        }
    }

    @Test fun planetaryCommandBoundsBothAxesAndConsumesAcknowledgements(): Unit = runBlocking {
        Endpoint().use { endpoint ->
            val controller = Lx200MountController { 100 }
            try {
                controller.connectTcp("127.0.0.1", endpoint.port, protocol = MountProtocolType.LX200_ONSTEP)
                for (ms in listOf(19, 5001)) assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { controller.startPlanetPulse(MountDirection.WEST, ms) }
                }
                controller.startPlanetPulse(MountDirection.NORTH, 20)
                controller.stopSolarPulse(MountDirection.NORTH)
                controller.startPlanetPulse(MountDirection.WEST, 5000)
                controller.stopSolarPulse(MountDirection.WEST)
                assertEquals(5.0, controller.readCoordinates().raHours, 0.0)
                assertEquals(listOf(":MGn20#", ":Qn#", ":MGw5000#", ":Qw#"),
                    endpoint.commands.filter { it.startsWith(":MG") || it in listOf(":Qn#", ":Qw#", ":Mn#", ":Mw#") })
            } finally { controller.disconnect() }
        }
    }

    private class Endpoint(
        private val model: String = "On-Step",
        private val acceptPulse: Boolean = true,
        private val solarStatus: (Int) -> String = { rate -> "NpOET${rate}${rate}0#" }
    ) : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val commands = CopyOnWriteArrayList<String>()
        @Volatile private var client: Socket? = null
        private val worker = Thread {
            try {
                val connection = server.accept().also { client = it }
                val input = connection.getInputStream()
                val output = connection.getOutputStream()
                val packet = StringBuilder()
                var selectedRate = 2
                while (true) {
                    val next = input.read()
                    if (next < 0) break
                    packet.append(next.toChar())
                    if (next.toChar() != '#') continue
                    val command = packet.toString()
                    packet.setLength(0)
                    commands += command
                    val response = when {
                        command == ":GR#" -> "05:00:00#"
                        command == ":GD#" -> "+40*00:00#"
                        command == ":GVP#" -> "$model#"
                        command == ":GU#" -> solarStatus(selectedRate)
                        command.length == 4 && command.startsWith(":R") && command[2].isDigit() -> {
                            selectedRate = command[2].digitToInt()
                            ""
                        }
                        command.startsWith(":MG") -> if (acceptPulse) "1" else "0"
                        else -> ""
                    }
                    if (response.isNotEmpty()) { output.write(response.toByteArray()); output.flush() }
                }
            } catch (_: java.io.IOException) { /* Endpoint is closed by the test. */ }
        }.apply { isDaemon = true; start() }
        override fun close() { server.close(); client?.close(); worker.join(1000) }
    }
}
