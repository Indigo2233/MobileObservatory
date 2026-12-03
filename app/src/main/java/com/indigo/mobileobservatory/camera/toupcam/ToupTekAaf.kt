package com.indigo.mobileobservatory.camera.toupcam

import com.indigo.mobileobservatory.util.FileLogger
import java.util.concurrent.TimeUnit

internal class ToupTekAaf(
    private val command: (Int, Int, IntArray?) -> Int = { action, argument, result ->
        ToupcamJni.eafCommand(action, argument, result)
    }
) {
    fun read(action: Int, argument: Int = 0, logFailure: Boolean = true): Int? {
        val result = IntArray(1)
        val status = command(action, argument, result)
        if (status >= 0) return result[0]
        if (logFailure) FileLogger.w(TAG, "AAF read ${describe(action, argument, status)}")
        return null
    }

    fun readMaxStepLimit(): Int? = read(ToupcamJni.AAF_RANGEMAX, ToupcamJni.AAF_GETMAXSTEP)

    fun readPosition(logFailure: Boolean = true): Int? =
        readNonnegative(ToupcamJni.AAF_GETPOSITION, logFailure)

    fun isMoving(logFailure: Boolean = true): Boolean? =
        readNonnegative(ToupcamJni.AAF_ISMOVING, logFailure)?.let { it > 0 }

    private fun readNonnegative(action: Int, logFailure: Boolean): Int? {
        val value = read(action, logFailure = logFailure) ?: return null
        if (value >= 0) return value
        if (logFailure) FileLogger.w(TAG, "AAF read ${actionName(action)} returned invalid value=$value")
        return null
    }

    fun write(action: Int, value: Int): Boolean {
        val started = System.nanoTime()
        val status = command(action, value, null)
        val durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        val message = "AAF write ${describe(action, value, status)} durationMs=$durationMs"
        if (status < 0) FileLogger.w(TAG, message) else FileLogger.i(TAG, message)
        return status >= 0
    }

    private fun describe(action: Int, argument: Int, status: Int): String {
        val result = when (status) {
            0 -> "S_OK"
            1 -> "S_FALSE"
            0x80004001u.toInt() -> "E_NOTIMPL"
            0x80004005u.toInt() -> "E_FAIL"
            0x80070005u.toInt() -> "E_ACCESSDENIED"
            0x80070006u.toInt() -> "E_HANDLE"
            0x80070057u.toInt() -> "E_INVALIDARG"
            0x800700aau.toInt() -> "E_BUSY"
            0x8001010eu.toInt() -> "E_WRONG_THREAD"
            0x8001011fu.toInt() -> "E_TIMEOUT"
            else -> if (status < 0) "failed" else "success"
        }
        return "${actionName(action)} action=0x${action.toString(16)} argument=$argument " +
            "hr=0x${status.toUInt().toString(16).padStart(8, '0')} result=$result"
    }

    private fun actionName(action: Int): String = when (action) {
        ToupcamJni.AAF_SETPOSITION -> "SETPOSITION"
        ToupcamJni.AAF_GETPOSITION -> "GETPOSITION"
        ToupcamJni.AAF_SETZERO -> "SETZERO"
        ToupcamJni.AAF_SETDIRECTION -> "SETDIRECTION"
        ToupcamJni.AAF_GETDIRECTION -> "GETDIRECTION"
        ToupcamJni.AAF_SETFINE -> "SETFINE"
        ToupcamJni.AAF_GETFINE -> "GETFINE"
        ToupcamJni.AAF_SETCOARSE -> "SETCOARSE"
        ToupcamJni.AAF_GETCOARSE -> "GETCOARSE"
        ToupcamJni.AAF_GETTEMP -> "GETTEMP"
        ToupcamJni.AAF_ISMOVING -> "ISMOVING"
        ToupcamJni.AAF_HALT -> "HALT"
        ToupcamJni.AAF_SETMAXSTEP -> "SETMAXSTEP"
        ToupcamJni.AAF_GETMAXSTEP -> "GETMAXSTEP"
        ToupcamJni.AAF_GETSTEPSIZE -> "GETSTEPSIZE"
        ToupcamJni.AAF_RANGEMAX -> "RANGEMAX"
        else -> "UNKNOWN"
    }

    companion object {
        const val TAG = "EAF"
    }
}
