package com.indigo.mobileobservatory.camera.toupcam

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import com.indigo.mobileobservatory.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EAFInfo(
    val name: String,
    val minPosition: Int,
    val maxPosition: Int,
    val maxStep: Int,
    val stepSize: Int,
    val fineStep: Int = 1,
    val coarseStep: Int = 5,
    val direction: Int = 0,
    val backlashSteps: Int = 0,
    val backlashDirection: Int = 0
)

class EAFController internal constructor(
    private val sdkAaf: ToupTekAaf,
    private val scope: CoroutineScope,
    private val elapsedRealtime: () -> Long
) {
    constructor() : this(
        ToupTekAaf(), CoroutineScope(Dispatchers.IO + SupervisorJob()), SystemClock::elapsedRealtime
    )

    companion object {
        private const val TAG = ToupTekAaf.TAG
        private const val MOVE_SETTLE_MS = 2_000L
        private const val MOVE_LOG_INTERVAL_MS = 5_000L
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _eafInfo = MutableStateFlow<EAFInfo?>(null)
    val eafInfo: StateFlow<EAFInfo?> = _eafInfo.asStateFlow()

    private val _currentPosition = MutableStateFlow(0)
    val currentPosition: StateFlow<Int> = _currentPosition.asStateFlow()

    private val _isMoving = MutableStateFlow(false)
    val isMoving: StateFlow<Boolean> = _isMoving.asStateFlow()

    private val _temperature = MutableStateFlow<Float?>(null)
    val temperature: StateFlow<Float?> = _temperature.asStateFlow()

    private val _commandFailed = MutableStateFlow(false)
    val commandFailed: StateFlow<Boolean> = _commandFailed.asStateFlow()

    private data class Move(
        val target: Int,
        var finalTarget: Int,
        val initialPosition: Int,
        val startedAt: Long
    ) {
        var lastProgressAt = startedAt
        var nextLogAt = startedAt
    }

    private var pollingJob: Job? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var usbDeviceId: Int? = null
    private var sdkOpened = false
    private var gsAafHid: GsAafHidTransport? = null
    private var aaf = sdkAaf
    private var move: Move? = null
    private var maxStepLimit: Int? = null
    private var movingReadFailed = false
    private var positionReadFailed = false

    @Synchronized
    fun open(context: Context, usbDevice: UsbDevice): Boolean {
        close()
        val identity = ToupTekDevices.focuserUsbIdentity(usbDevice)
        val started = elapsedRealtime()
        try {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val sdkVersion = runCatching { ToupcamJni.sdkVersion() }.getOrNull()
            val modelFlags = runCatching { ToupcamJni.getModelFlag(usbDevice.vendorId, usbDevice.productId) }.getOrNull()
            FileLogger.i(TAG, "Open requested $identity usbPermission=${usbManager.hasPermission(usbDevice)} " +
                "androidApi=${Build.VERSION.SDK_INT} sdk=$sdkVersion modelFlags=${modelFlags?.let { "0x${it.toString(16)}" }}")
            val connection = usbManager.openDevice(usbDevice) ?: run {
                FileLogger.w(TAG, "USB open failed $identity elapsedMs=${elapsedRealtime() - started}")
                return false
            }
            val vid = usbDevice.vendorId
            val pid = usbDevice.productId
            usbConnection = connection
            usbDeviceId = usbDevice.deviceId
            if (ToupTekDevices.isGsAaf(vid, pid)) {
                FileLogger.i(TAG, "GS-AAF USB open route=hid usbVersion=${usbDevice.version} $identity")
                val hid = GsAafHidTransport.claim(usbDevice, connection)
                if (hid != null) {
                    gsAafHid = hid
                    aaf = ToupTekAaf(hid.protocol::command)
                    if (initialize("GS-AAF", identity)) return true
                }
                FileLogger.w(TAG, "GS-AAF HID connection failed $identity elapsedMs=${elapsedRealtime() - started}")
                close()
                return false
            }
            val fd = connection.fileDescriptor
            if (fd < 0 || !ToupcamJni.eafOpen(fd, vid, pid)) {
                FileLogger.w(TAG, "SDK open failed $identity fdValid=${fd >= 0} elapsedMs=${elapsedRealtime() - started}")
                close()
                return false
            }
            sdkOpened = true
            FileLogger.i(TAG, "SDK handle opened $identity elapsedMs=${elapsedRealtime() - started}")

            val modelName = ToupcamJni.getModelName(vid, pid) ?: "ToupTek EAF"
            return initialize(modelName, identity).also { connected ->
                if (connected) {
                    runCatching { ToupcamJni.eafVersions() }
                        .onSuccess { FileLogger.i(TAG, "Device versions ${it ?: "unavailable"} $identity") }
                        .onFailure { FileLogger.w(TAG, "Device versions unavailable $identity error=${it.javaClass.simpleName}") }
                } else {
                    close()
                }
            }
        } catch (e: Throwable) {
            FileLogger.e(TAG, "EAF open failed $identity elapsedMs=${elapsedRealtime() - started}", e)
            close()
            return false
        }
    }

    @Synchronized
    internal fun initialize(modelName: String, usbIdentity: String): Boolean {
        val position = aaf.readPosition()
        if (position == null) {
            FileLogger.w(TAG, "Initial position unavailable $usbIdentity")
            return false
        }
        maxStepLimit = aaf.readMaxStepLimit()?.takeIf { it > 0 }
        val configuredMax = aaf.read(ToupcamJni.AAF_GETMAXSTEP)
        val moving = readMoving()
        if (gsAafHid != null && (configuredMax == null || moving == null)) {
            FileLogger.w(TAG, "Initial GS-AAF status unavailable $usbIdentity position=$position " +
                "configuredMaxStep=$configuredMax deviceMoving=$moving")
            return false
        }
        val maxStep = (configuredMax ?: 0).coerceIn(0, maxStepLimit ?: Int.MAX_VALUE)
        val stepSize = aaf.read(ToupcamJni.AAF_GETSTEPSIZE)?.takeIf { it > 0 } ?: 1
        val fineStep = aaf.read(ToupcamJni.AAF_GETFINE)?.takeIf { it > 0 } ?: stepSize
        val coarseStep = aaf.read(ToupcamJni.AAF_GETCOARSE)?.takeIf { it > 0 } ?: coarseStepFor(fineStep)
        val direction = aaf.read(ToupcamJni.AAF_GETDIRECTION)?.takeIf { it in 0..1 } ?: 0

        _currentPosition.value = position
        _temperature.value = aaf.read(ToupcamJni.AAF_GETTEMP)?.let { it / 10f }
        _isMoving.value = moving == true
        _eafInfo.value = EAFInfo(modelName, 0, maxStep, maxStep, stepSize, fineStep, coarseStep, direction)
        _isConnected.value = true
        FileLogger.i(TAG, "Connected $usbIdentity model=$modelName position=$position deviceMoving=$moving " +
            "configuredMaxStep=$configuredMax maxStepLimit=$maxStepLimit movementRange=0..$maxStep " +
            "stepSize=$stepSize fine=$fineStep coarse=$coarseStep direction=$direction")
        startPolling()
        return true
    }

    @Synchronized
    internal fun closeGsAaf(deviceId: Int) {
        if (gsAafHid != null && usbDeviceId == deviceId) close()
    }

    @Synchronized
    fun close() {
        pollingJob?.cancel()
        pollingJob = null
        if (sdkOpened) {
            runCatching { ToupcamJni.eafClose() }.onFailure { FileLogger.e(TAG, "SDK close failed", it) }
            sdkOpened = false
        }
        gsAafHid?.let { hid ->
            runCatching { hid.release() }.onFailure { FileLogger.e(TAG, "GS-AAF HID release failed", it) }
        }
        gsAafHid = null
        aaf = sdkAaf
        usbConnection?.let { connection ->
            runCatching { connection.close() }.onFailure { FileLogger.e(TAG, "USB close failed", it) }
            FileLogger.i(TAG, "Disconnected deviceId=$usbDeviceId " +
                "position=${_currentPosition.value} moving=${_isMoving.value} target=${move?.target}")
        }
        usbConnection = null
        usbDeviceId = null
        move = null
        maxStepLimit = null
        movingReadFailed = false
        positionReadFailed = false
        _isConnected.value = false
        _eafInfo.value = null
        _currentPosition.value = 0
        _isMoving.value = false
        _temperature.value = null
        _commandFailed.value = false
    }

    @Synchronized
    fun moveTo(position: Int) {
        if (!_isConnected.value) {
            FileLogger.w(TAG, "Move skipped reason=disconnected requested=$position")
            return
        }
        val info = _eafInfo.value ?: return
        if (info.maxPosition <= info.minPosition) {
            FileLogger.w(TAG, "Move skipped reason=unavailable_travel requested=$position maxStep=${info.maxStep}")
            return
        }
        if (positionReadFailed) {
            _commandFailed.value = true
            FileLogger.w(TAG, "Move skipped because current position is unavailable requested=$position")
            return
        }
        _commandFailed.value = false
        val clamped = position.coerceIn(info.minPosition, info.maxPosition)
        val current = _currentPosition.value
        FileLogger.i(TAG, "Move requested current=$current requested=$position target=$clamped " +
            "range=${info.minPosition}..${info.maxPosition} moving=${_isMoving.value} " +
            "backlashSteps=${info.backlashSteps} backlashDirection=${info.backlashDirection}")
        if (clamped == current && !_isMoving.value) {
            FileLogger.i(TAG, "Move skipped reason=already_at_target target=$clamped requested=$position")
            return
        }

        val target = when {
            clamped < current && info.backlashDirection == 0 ->
                (clamped - info.backlashSteps).coerceAtLeast(info.minPosition)
            clamped > current && info.backlashDirection == 1 ->
                (clamped.toLong() + info.backlashSteps).coerceAtMost(info.maxPosition.toLong()).toInt()
            else -> clamped
        }
        startMove(target, clamped)
    }

    private fun startMove(target: Int, finalTarget: Int) {
        if (target != finalTarget) FileLogger.i(TAG, "Backlash move target=$target finalTarget=$finalTarget")
        if (aaf.write(ToupcamJni.AAF_SETPOSITION, target)) {
            move = Move(target, finalTarget, _currentPosition.value, elapsedRealtime())
            _isMoving.value = true
        } else {
            _commandFailed.value = true
            FileLogger.w(TAG, "Move rejected target=$target finalTarget=$finalTarget position=${_currentPosition.value}")
        }
    }

    @Synchronized
    fun moveRelative(steps: Int) {
        FileLogger.i(TAG, "Relative move requested steps=$steps position=${_currentPosition.value} connected=${_isConnected.value}")
        if (!_isConnected.value) return
        val target = _currentPosition.value.toLong() + steps
        moveTo(target.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
    }

    @Synchronized
    fun halt() {
        if (!_isConnected.value) return
        FileLogger.i(TAG, "Halt requested position=${_currentPosition.value} target=${move?.target}")
        move?.let { it.finalTarget = it.target }
        _commandFailed.value = !aaf.write(ToupcamJni.AAF_HALT, 0)
        if (!_commandFailed.value) {
            move = null
            _isMoving.value = false
        }
    }

    @Synchronized
    fun setZero() {
        if (!_isConnected.value) return
        if (aaf.write(ToupcamJni.AAF_SETZERO, 0)) {
            if (gsAafHid == null) _currentPosition.value = 0
            else aaf.readPosition()?.let { _currentPosition.value = it }
        }
    }

    @Synchronized
    fun setDirection(dir: Int) {
        val info = _eafInfo.value ?: return
        if (aaf.write(ToupcamJni.AAF_SETDIRECTION, dir)) {
            _eafInfo.value = info.copy(direction = dir)
        }
    }

    @Synchronized
    fun setFineStep(step: Int) {
        val info = _eafInfo.value ?: return
        val clamped = step.coerceAtLeast(1)
        if (aaf.write(ToupcamJni.AAF_SETFINE, clamped)) {
            val coarse = coarseStepFor(clamped)
            val coarseApplied = aaf.write(ToupcamJni.AAF_SETCOARSE, coarse)
            _eafInfo.value = info.copy(fineStep = clamped, coarseStep = if (coarseApplied) coarse else info.coarseStep)
        }
    }

    @Synchronized
    fun setCoarseStep(step: Int) {
        val info = _eafInfo.value ?: return
        val coarseStep = step.coerceAtLeast(1)
        if (aaf.write(ToupcamJni.AAF_SETCOARSE, coarseStep)) {
            _eafInfo.value = info.copy(coarseStep = coarseStep)
        }
    }

    @Synchronized
    fun setMaxStep(maxStep: Int) {
        val info = _eafInfo.value ?: return
        val clamped = maxStep.coerceIn(1, maxStepLimit ?: Int.MAX_VALUE)
        if (aaf.write(ToupcamJni.AAF_SETMAXSTEP, clamped)) {
            val readback = aaf.read(ToupcamJni.AAF_GETMAXSTEP)
            val effective = (readback ?: info.maxStep).coerceIn(0, maxStepLimit ?: Int.MAX_VALUE)
            _eafInfo.value = info.copy(maxStep = effective, maxPosition = effective)
            FileLogger.i(TAG, "Max step requested=$clamped readback=$readback effective=$effective")
        }
    }

    @Synchronized
    fun setBacklash(steps: Int, direction: Int) {
        val info = _eafInfo.value ?: return
        _eafInfo.value = info.copy(backlashSteps = steps.coerceAtLeast(0), backlashDirection = direction)
    }

    private fun coarseStepFor(fine: Int): Int = fine.coerceAtMost(Int.MAX_VALUE / 5) * 5

    private fun readMoving(): Boolean? = aaf.isMoving(logFailure = !movingReadFailed).also {
        if (movingReadFailed && it != null) FileLogger.i(TAG, "ISMOVING recovered deviceMoving=$it")
        movingReadFailed = it == null
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = scope.launch {
            val job = coroutineContext[Job]
            while (true) {
                val interval = synchronized(this@EAFController) {
                    if (pollingJob !== job || !_isConnected.value) return@launch
                    try {
                        poll()
                    } catch (error: Exception) {
                        FileLogger.e(TAG, "Status polling failed", error)
                        close()
                        return@launch
                    }
                    if (_isMoving.value) 200L else 1_000L
                }
                delay(interval)
            }
        }
    }

    private fun poll() {
        val moving = readMoving()
        val position = aaf.readPosition(logFailure = !positionReadFailed)
        if (positionReadFailed && position != null) FileLogger.i(TAG, "GETPOSITION recovered position=$position")
        positionReadFailed = position == null
        val changed = position != null && position != _currentPosition.value
        if (position != null) _currentPosition.value = position
        val pending = move
        if (pending != null) {
            val now = elapsedRealtime()
            val elapsed = now - pending.startedAt
            if (changed || moving == true) pending.lastProgressAt = now
            if (moving != true && position == pending.target) {
                move = null
                if (pending.target == pending.finalTarget) {
                    FileLogger.i(TAG, "Move reached target=${pending.target} position=$position elapsedMs=$elapsed")
                } else {
                    FileLogger.i(TAG, "Backlash target reached position=$position nextTarget=${pending.finalTarget} elapsedMs=$elapsed")
                    startMove(pending.finalTarget, pending.finalTarget)
                }
            } else if (now - pending.lastProgressAt >= MOVE_SETTLE_MS) {
                move = null
                _commandFailed.value = true
                FileLogger.w(TAG, "Move did not reach target=${pending.target} finalTarget=${pending.finalTarget} " +
                    "startPosition=${pending.initialPosition} readPosition=$position cachedPosition=${_currentPosition.value} " +
                    "deviceMoving=$moving elapsedMs=$elapsed idleMs=${now - pending.lastProgressAt}")
            } else if (now >= pending.nextLogAt) {
                pending.nextLogAt = now + MOVE_LOG_INTERVAL_MS
                FileLogger.i(TAG, "Move readback target=${pending.target} finalTarget=${pending.finalTarget} " +
                    "startPosition=${pending.initialPosition} readPosition=$position cachedPosition=${_currentPosition.value} " +
                    "deviceMoving=$moving elapsedMs=$elapsed")
            }
        } else if (moving != null && moving != _isMoving.value) {
            FileLogger.i(TAG, "Motion status deviceMoving=$moving readPosition=$position")
        }
        _isMoving.value = moving == true || move != null
        aaf.read(ToupcamJni.AAF_GETTEMP, logFailure = false)?.let { _temperature.value = it / 10f }
    }

    fun destroy() {
        close()
        scope.cancel()
    }
}
