package com.indigo.mobileobservatory.camera.toupcam

import com.indigo.mobileobservatory.util.FileLogger

/** GS-AAF (0547:16c4) HID registers used by the Windows and Linux ToupTek 62.33261 SDK. */
internal class GsAafHidProtocol(
    private val send: (ByteArray) -> Boolean,
    private val receive: (ByteArray, Int) -> Int,
    private val pauseAfterWrite: () -> Unit = { Thread.sleep(16) }
) {
    private var travelLimit: Int? = null
    private var reverseDirection: Int? = null
    private var buzzer: Int? = null
    private val readFailures = mutableSetOf<Int>()
    private var inputNeedsDrain = true

    fun command(action: Int, argument: Int, result: IntArray?): Int = when (action) {
        ToupcamJni.AAF_GETPOSITION -> read(result) { readRegister(POSITION)?.takeIf { it <= MAX_TRAVEL } }
        ToupcamJni.AAF_ISMOVING -> read(result) { readSwitch(MOVING) }
        ToupcamJni.AAF_GETMAXSTEP -> read(result) { readTravelLimit() }
        ToupcamJni.AAF_RANGEMAX -> if (argument == ToupcamJni.AAF_GETMAXSTEP) {
            read(result) { MAX_TRAVEL }
        } else E_NOTIMPL
        ToupcamJni.AAF_GETDIRECTION -> read(result) { readSwitch(REVERSE_DIRECTION)?.also { reverseDirection = it } }
        ToupcamJni.AAF_GETFINE -> read(result) { readRegister(GET_FINE_STEP)?.takeIf { it in 1..MAX_FINE_STEP } }
        ToupcamJni.AAF_GETCOARSE -> read(result) { readRegister(GET_COARSE_STEP)?.takeIf { it in 1..MAX_COARSE_STEP } }
        ToupcamJni.AAF_GETSTEPSIZE -> read(result) { 1 }
        ToupcamJni.AAF_GETTEMP -> read(result) { readRegister(TEMPERATURE)?.div(10) }
        ToupcamJni.AAF_SETPOSITION -> moveTo(argument)
        ToupcamJni.AAF_HALT -> status(writeRegister(MOTOR, 0))
        ToupcamJni.AAF_SETZERO -> setWhileIdle(ZERO_POSITION, argument, 0..0)
        ToupcamJni.AAF_SETDIRECTION -> setDirection(argument)
        ToupcamJni.AAF_SETFINE -> setWhileIdle(SET_FINE_STEP, argument, 1..MAX_FINE_STEP)
        ToupcamJni.AAF_SETCOARSE -> setWhileIdle(SET_COARSE_STEP, argument, 1..MAX_COARSE_STEP)
        ToupcamJni.AAF_SETMAXSTEP -> setMaxStep(argument)
        else -> E_NOTIMPL
    }

    private fun moveTo(target: Int): Int {
        val limit = readTravelLimit() ?: return E_FAIL
        if (target !in 0..limit) return E_INVALIDARG
        val moving = readSwitch(MOVING) ?: return E_FAIL
        if (moving != 0) return E_BUSY
        val position = readRegister(POSITION)?.takeIf { it <= MAX_TRAVEL } ?: return E_FAIL
        val delta = target - position
        if (delta == 0) return 0
        val reverse = reverseDirection ?: readSwitch(REVERSE_DIRECTION)?.also { reverseDirection = it } ?: return E_FAIL
        val useBuzzer = buzzer ?: readSwitch(BUZZER_ENABLED)?.also { buzzer = it } ?: return E_FAIL
        val outward = delta > 0
        val direction = if (outward == (reverse == 0)) 0 else 1
        FileLogger.i(TAG, "Move position=$position target=$target delta=$delta direction=$direction limit=$limit")
        if (!writeRegister(MOVE_DIRECTION, direction)) return E_FAIL
        if (!writeRegister(MOVE_STEPS, kotlin.math.abs(delta))) return E_FAIL
        if (!writeRegister(MOVE_BUZZER, useBuzzer)) return E_FAIL
        return status(writeRegister(MOTOR, 1))
    }

    private fun setWhileIdle(register: Int, value: Int, range: IntRange): Int {
        if (value !in range) return E_INVALIDARG
        val moving = readSwitch(MOVING) ?: return E_FAIL
        if (moving != 0) return E_BUSY
        return status(writeRegister(register, value))
    }

    private fun setDirection(direction: Int): Int {
        if (direction !in 0..1) return E_INVALIDARG
        if (reverseDirection == direction) return 1
        val status = setWhileIdle(SET_REVERSE_DIRECTION, direction, 0..1)
        reverseDirection = if (status >= 0) direction else null
        return status
    }

    private fun setMaxStep(limit: Int): Int {
        if (limit !in 1..MAX_TRAVEL) return E_INVALIDARG
        if (travelLimit == limit) return 1
        val status = setWhileIdle(TRAVEL_LIMIT, limit, 1..MAX_TRAVEL)
        travelLimit = null
        return status
    }

    private fun readTravelLimit(): Int? =
        readRegister(TRAVEL_LIMIT)?.takeIf { it in 1..MAX_TRAVEL }.also { travelLimit = it }

    private fun readSwitch(register: Int): Int? = readRegister(register)?.let { if (it == 0) 0 else 1 }

    private inline fun read(result: IntArray?, value: () -> Int?): Int {
        if (result == null || result.isEmpty()) return E_INVALIDARG
        result[0] = value() ?: return E_FAIL
        return 0
    }

    private fun readRegister(register: Int): Int? {
        val report = ByteArray(REPORT_LENGTH)
        if (inputNeedsDrain) {
            // Discard any pending HID input left over from a previous session or timeout.
            repeat(3) {
                if (inputNeedsDrain && receive(report, 5) <= 0) inputNeedsDrain = false
            }
            if (inputNeedsDrain) return readFailed(register, "input queue did not drain")
        }
        if (!send(report(register, value = null))) return readFailed(register, "write failed")
        val length = receive(report, TIMEOUT_MS)
        if (length < 6 || report[0].toInt() != REPORT_ID) {
            val prefix = report.take(length.coerceIn(0, 6)).joinToString(" ") { hex(it.toInt() and 0xff) }
            return readFailed(register, "length=$length prefix=$prefix")
        }
        if (readFailures.remove(register)) {
            FileLogger.i(TAG, "Read recovered register=0x${hex(register)}")
        }
        return ((report[4].toInt() and 0xff) shl 8) or (report[5].toInt() and 0xff)
    }

    private fun readFailed(register: Int, reason: String): Int? {
        inputNeedsDrain = true
        if (readFailures.add(register)) {
            FileLogger.w(TAG, "Read failed register=0x${hex(register)} $reason")
        }
        return null
    }

    private fun writeRegister(register: Int, value: Int): Boolean {
        inputNeedsDrain = true
        val sent = send(report(register, value))
        val message = "Write register=0x${hex(register)} value=$value sent=$sent"
        if (!sent) {
            FileLogger.w(TAG, message)
            return false
        }
        FileLogger.i(TAG, message)
        pauseAfterWrite()
        return true
    }

    private fun report(register: Int, value: Int?): ByteArray = ByteArray(REPORT_LENGTH).apply {
        this[0] = REPORT_ID.toByte()
        this[1] = if (value == null) 0x0c else 0x0d
        this[2] = (register shr 8).toByte()
        this[3] = register.toByte()
        if (value != null) {
            this[4] = (value shr 8).toByte()
            this[5] = value.toByte()
        }
    }

    private fun status(received: Boolean) = if (received) 0 else E_FAIL
    private fun hex(value: Int) = value.toString(16).padStart(2, '0')

    companion object {
        const val TAG = "GS-AAF-HID"
        const val REPORT_ID = 1
        const val REPORT_LENGTH = 64
        const val TIMEOUT_MS = 200

        private const val POSITION = 0x01
        private const val MOTOR = 0x02
        private const val MOVE_STEPS = 0x03
        private const val MOVE_DIRECTION = 0x04
        private const val MOVE_BUZZER = 0x06
        private const val TRAVEL_LIMIT = 0x08
        private const val TEMPERATURE = 0x09
        private const val SET_REVERSE_DIRECTION = 0x10
        private const val REVERSE_DIRECTION = 0x12
        private const val SET_COARSE_STEP = 0x13
        private const val SET_FINE_STEP = 0x14
        private const val MOVING = 0x20
        private const val GET_COARSE_STEP = 0x22
        private const val GET_FINE_STEP = 0x23
        private const val BUZZER_ENABLED = 0x25
        private const val ZERO_POSITION = 0xff00
        private const val MAX_TRAVEL = 65_000
        private const val MAX_FINE_STEP = 1_000
        private const val MAX_COARSE_STEP = 5_000
        private const val E_NOTIMPL = -2147467263
        private const val E_FAIL = -2147467259
        private const val E_INVALIDARG = -2147024809
        private const val E_BUSY = -2147024726
    }
}
