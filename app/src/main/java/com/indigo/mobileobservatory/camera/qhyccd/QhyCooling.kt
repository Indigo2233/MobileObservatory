package com.indigo.mobileobservatory.camera.qhyccd

import com.indigo.mobileobservatory.camera.CoolingCapable
import com.indigo.mobileobservatory.camera.CoolingInfo
import com.indigo.mobileobservatory.camera.TempHistoryPoint
import com.indigo.mobileobservatory.util.FileLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal class QhyCooling : CoolingCapable {
    private val _coolingInfo = MutableStateFlow<CoolingInfo?>(null)
    override val coolingInfo = _coolingInfo.asStateFlow()
    private val _coolerOn = MutableStateFlow(false)
    override val coolerOn = _coolerOn.asStateFlow()
    private val _targetTempTenths = MutableStateFlow(0)
    override val targetTempTenths = _targetTempTenths.asStateFlow()
    private val _sensorTempTenths = MutableStateFlow(0)
    override val sensorTempTenths = _sensorTempTenths.asStateFlow()
    override val tecVoltageTenths = MutableStateFlow(0).asStateFlow()
    private val _coolingPowerPct = MutableStateFlow(0f)
    override val coolingPowerPct = _coolingPowerPct.asStateFlow()
    private val _tempHistory = MutableStateFlow<List<TempHistoryPoint>>(emptyList())
    override val tempHistory = _tempHistory.asStateFlow()
    private val _rampStatus = MutableStateFlow("")
    override val rampStatus = _rampStatus.asStateFlow()

    private var worker: ScheduledExecutorService? = null
    private var paused = false
    private var pwmMax = 255.0
    private var regulatedTarget: Int? = null
    private var ramp: Ramp? = null
    private var lastWriteError: Int? = null

    private data class Ramp(val from: Int, val to: Int, val startedNs: Long, val seconds: Long, val warmUp: Boolean)

    @Synchronized fun connect() {
        if (QhyccdJni.isControlAvailable(QhyccdJni.CONTROL_COOLER) != QhyccdJni.QHYCCD_SUCCESS) return
        val range = QhyccdJni.getParamRange(QhyccdJni.CONTROL_COOLER)
        val min = range?.getOrNull(0) ?: Double.NaN
        val max = range?.getOrNull(1) ?: Double.NaN
        val capability = if (min in -100.0..100.0 && max in -100.0..100.0 && max > min) {
            CoolingInfo(true, true, (min * 10).roundToInt(), (max * 10).roundToInt())
        } else {
            CoolingInfo(true, true, -400, 300)
        }
        pwmMax = QhyccdJni.getParamRange(QhyccdJni.CONTROL_MANULPWM)?.getOrNull(1)
            ?.takeIf { it.isFinite() && it > 0 } ?: 255.0
        _targetTempTenths.value = 0.coerceIn(capability.targetMinTenths, capability.targetMaxTenths)
        readTelemetry()
        _coolerOn.value = _coolingPowerPct.value > 0f
        _coolingInfo.value = capability
        FileLogger.i(TAG, "QHY cooler detected, target=$capability PWM max=$pwmMax")
        worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "QHY-TEC").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay(::tick, 1, 1, TimeUnit.SECONDS) }
    }

    @Synchronized fun pause() { paused = true }

    @Synchronized fun resume() {
        paused = false
        regulatedTarget?.let(::writeTarget)
    }

    @Synchronized fun disconnect(turnOff: Boolean) {
        worker?.shutdownNow()
        worker = null
        if (turnOff && regulatedTarget != null) write(QhyccdJni.CONTROL_MANULPWM, 0.0)
        regulatedTarget = null
        paused = false
        stopRamp()
        _coolingInfo.value = null
        _coolerOn.value = false
        _targetTempTenths.value = 0
        _sensorTempTenths.value = 0
        _coolingPowerPct.value = 0f
        _tempHistory.value = emptyList()
        lastWriteError = null
    }

    @Synchronized override fun setCoolerOn(on: Boolean) {
        if (paused || _coolingInfo.value == null || on == _coolerOn.value) return
        stopRamp()
        setRegulation(on, _targetTempTenths.value)
    }

    @Synchronized override fun setTargetTemperature(tenthsDegC: Int) {
        val info = _coolingInfo.value ?: return
        if (paused) return
        stopRamp()
        val target = tenthsDegC.coerceIn(info.targetMinTenths, info.targetMaxTenths)
        if (_coolerOn.value) setRegulation(true, target)
        else _targetTempTenths.value = target
    }

    @Synchronized override fun startCoolDown(targetTenths: Int, durationMinutes: Int) {
        val info = _coolingInfo.value ?: return
        if (!paused) startRamp(targetTenths.coerceIn(info.targetMinTenths, info.targetMaxTenths), durationMinutes, false)
    }

    @Synchronized override fun startWarmUp(durationMinutes: Int) {
        val info = _coolingInfo.value ?: return
        if (!paused && _coolerOn.value) startRamp(200.coerceIn(info.targetMinTenths, info.targetMaxTenths), durationMinutes, true)
    }

    @Synchronized override fun stopRamp() {
        ramp = null
        _rampStatus.value = ""
    }

    private fun startRamp(target: Int, minutes: Int, warmUp: Boolean) {
        stopRamp()
        val info = checkNotNull(_coolingInfo.value)
        val from = _sensorTempTenths.value.coerceIn(info.targetMinTenths, info.targetMaxTenths)
        if (minutes <= 0 || warmUp && from >= target) {
            setRegulation(!warmUp, target)
        } else if (setRegulation(true, from)) {
            ramp = Ramp(from, target, System.nanoTime(), minutes * 60L, warmUp)
            updateRampStatus(from, minutes * 60L)
        }
    }

    @Synchronized private fun tick() {
        if (worker == null || paused || _coolingInfo.value == null) return
        val activeRamp = ramp
        if (activeRamp == null) regulatedTarget?.let(::writeTarget)
        else {
            val elapsed = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - activeRamp.startedNs)
            val remaining = (activeRamp.seconds - elapsed).coerceAtLeast(0)
            val target = (activeRamp.to + (activeRamp.from - activeRamp.to) * remaining.toDouble() / activeRamp.seconds).roundToInt()
            if (setRegulation(remaining > 0 || !activeRamp.warmUp, target)) {
                if (remaining == 0L) stopRamp() else updateRampStatus(target, remaining)
            }
        }
        readTelemetry()
    }

    private fun updateRampStatus(target: Int, seconds: Long) {
        _rampStatus.value = "${target / 10.0} °C · %d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun readTelemetry() {
        val temperature = QhyccdJni.getParam(QhyccdJni.CONTROL_CURTEMP)
        val pwm = QhyccdJni.getParam(QhyccdJni.CONTROL_CURPWM)
        if (pwm.isFinite() && pwm >= 0.0) _coolingPowerPct.value = (100 * pwm / pwmMax).toFloat().coerceAtMost(100f)
        if (temperature !in -100.0..100.0) return
        _sensorTempTenths.value = (temperature * 10).roundToInt()
        _tempHistory.value = _tempHistory.value.takeLast(179) +
            TempHistoryPoint(System.currentTimeMillis(), _sensorTempTenths.value, _coolingPowerPct.value)
    }

    private fun setRegulation(on: Boolean, target: Int): Boolean {
        val applied = if (on) writeTarget(target) else write(QhyccdJni.CONTROL_MANULPWM, 0.0)
        if (!applied) return false
        regulatedTarget = target.takeIf { on }
        _coolerOn.value = on
        if (on) _targetTempTenths.value = target else _coolingPowerPct.value = 0f
        return true
    }

    // This SDK dispatches CONTROL_COOLER writes to its automatic temperature routine under its parameter lock.
    private fun writeTarget(target: Int) = write(QhyccdJni.CONTROL_COOLER, target / 10.0)

    private fun write(control: Int, value: Double): Boolean {
        val result = QhyccdJni.setParam(control, value)
        if (result != QhyccdJni.QHYCCD_SUCCESS && result != lastWriteError) {
            FileLogger.w(TAG, "QHY cooler command failed: control=$control value=$value result=$result")
        }
        lastWriteError = result.takeUnless { it == QhyccdJni.QHYCCD_SUCCESS }
        return result == QhyccdJni.QHYCCD_SUCCESS
    }

    private companion object { const val TAG = "QhyCooling" }
}
