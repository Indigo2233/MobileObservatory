package com.indigo.mobileobservatory.camera.qhyccd

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import com.indigo.mobileobservatory.camera.*
import com.indigo.mobileobservatory.util.FileLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.round
import kotlin.math.roundToInt

class QhyCamera : Camera, CameraOffsetCapable, CameraNativeReadoutModeCapable,
    CameraUsbBandwidthCapable, CameraBinningCapable {

    override val sciencePixelTraits get() = if (binningStateValid && captureConfigurationValid)
        CameraScienceLayouts.fullContainer(currentPixelFormat) else null
    private val captureGeneration = CaptureGeneration()
    override val scienceCaptureGeneration get() = captureGeneration.scienceGeneration
    override val requiresHighBitScienceCapture get() = !useSingleFrameMode
    override val retainLargeExposuresOnDisk = true
    private var captureStopFailed = false
    @Volatile override var lastCaptureError: String? = null; private set
    private val singleExposureStartLock = Any()

    companion object {
        private const val TAG = "QhyCamera"
        internal const val MAX_RETAINED_FRAME_BYTES = 64 * 1024 * 1024
    }

    private val _isOpen = MutableStateFlow(false)
    override val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    private val _isCapturing = MutableStateFlow(false)
    override val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()
    override val isCaptureStopped: Boolean get() = !_isCapturing.value &&
        !captureStopFailed && captureThread?.isAlive != true

    override var cameraInfo: CameraInfo? = null; private set
    override var exposureRange = FloatRange(1f, 3600_000_000f, 20_000f); private set
    override var gainRange = FloatRange(0f, 80f, 0f); private set
    override var gainCapability = GainCapability(min = 0f, max = 80f, defaultValue = 0f); private set
    override var currentExposureUs = 20_000f; private set
    override var currentGain = 0f; private set
    override var offsetSupported = false; private set
    override var offsetRange = FloatRange(0f, 0f, 0f); private set
    override var offsetStep = 1f; private set
    override var currentOffset = 0f; private set
    override var usbBandwidthRange: IntRange? = null; private set
    override var currentUsbBandwidth: Int? = null; private set
    override var supportedNativeReadoutModes: List<CameraNativeReadoutMode> = emptyList(); private set
    override var currentNativeReadoutModeId: String = "0"; private set
    override var currentPixelFormat = PixelFormat.MONO16; private set
    override var supportedPixelFormats = listOf(PixelFormat.MONO16, PixelFormat.MONO8); private set
    override var currentRoi = Roi(0, 0, 1, 1); private set
    override var cropInfo = CropInfo(0, 0, 1, 1); private set
    override var hwExposureMaxUs = 3600_000_000f; private set
    override var longExposureEnabled = false

    private var sensorWidth = 0
    private var sensorHeight = 0
    private var currentBin = 1
    private var binningStateValid = true
    override val currentHardwareBin: Int get() = currentBin
    override val binningStateVerified: Boolean get() = binningStateValid
    override val roiSensorScale: Int get() = currentBin
    override var supportedHardwareBins: List<Int> = listOf(1); private set
    private var bayerType = -1
    @Volatile private var captureConfigurationValid = true

    private var frameCallback: FrameCallback? = null
    private var captureThread: Thread? = null
    private val frameCounter = AtomicLong(0)
    private val bufferPool = ReusableByteArrayPool(1)
    private val largeFrameSlot = Semaphore(1)
    private var leasedLargeFrame: ByteArray? = null

    @Volatile private var useSingleFrameMode = false
    private var savedCameraId: String? = null
    private var usbVid = 0
    private var usbPid = 0
    private var usbFd = 0
    private var usbDevice: UsbDevice? = null
    private var appContext: Context? = null
    private var usbConnection: android.hardware.usb.UsbDeviceConnection? = null

    fun setUsbInfo(vid: Int, pid: Int, fd: Int) {
        usbVid = vid
        usbPid = pid
        usbFd = fd
    }

    fun setUsbContext(context: Context, device: UsbDevice, connection: android.hardware.usb.UsbDeviceConnection) {
        appContext = context.applicationContext
        usbDevice = device
        usbConnection = connection
    }

    fun open(cameraId: String): Boolean {
        return openInternal(cameraId, singleFrame = false)
    }

    private fun openInternal(cameraId: String, singleFrame: Boolean, desiredBits: Int = 8,
                             readoutMode: Int = 0): Boolean {
        if (!CameraSdkLease.process.claim("qhy", this)) return false
        try {
            FileLogger.i(TAG, "openInternal: id=$cameraId singleFrame=$singleFrame usbFd=$usbFd")

            // Retry scan instead of a fixed sleep + single attempt
            var numCams = 0
            val scanDeadline = System.currentTimeMillis() + 5000
            while (true) {
                numCams = QhyccdJni.scan()
                if (numCams > 0 || System.currentTimeMillis() >= scanDeadline) break
                Thread.sleep(200)
            }
            FileLogger.i(TAG, "Scan found $numCams camera(s)")
            if (numCams <= 0) {
                Log.e(TAG, "No cameras found after scan")
                return false
            }

            val resolvedId = QhyccdJni.getId(0)
            FileLogger.i(TAG, "Scanned ID: $resolvedId")

            val openRet = QhyccdJni.open(resolvedId)
            FileLogger.i(TAG, "OpenQHYCCD result: $openRet")
            if (!openRet) {
                Log.e(TAG, "OpenQHYCCD failed for $resolvedId")
                return false
            }

            savedCameraId = resolvedId
            initNativeReadoutModes()
            check(initSdkMode(singleFrame, readoutMode)) { "Cannot initialize QHY readout mode $readoutMode" }

            val chipInfo = QhyccdJni.getChipInfo()
            if (chipInfo == null) {
                Log.e(TAG, "GetChipInfo failed")
                QhyccdJni.close()
                return false
            }

            sensorWidth = chipInfo[0]
            sensorHeight = chipInfo[1]
            val pixelSizeUm = chipInfo[3] / 1000.0f

            bayerType = QhyccdJni.getBayerType()

            if (bayerType < 0) {
                val model = cameraId.split("-").firstOrNull()?.uppercase() ?: ""
                val isColor = model.endsWith("C") || model.contains("COLOR")
                if (isColor) {
                    bayerType = QhyccdJni.BAYER_RG
                    Log.i(TAG, "Bayer fallback: detected color camera from ID '$cameraId', using BAYER_RG")
                }
            }

            currentRoi = Roi(0, 0, sensorWidth, sensorHeight)
            cropInfo = CropInfo(0, 0, sensorWidth, sensorHeight)

            check(QhyccdJni.setBinMode(1, 1) == QhyccdJni.QHYCCD_SUCCESS) { "Cannot initialize camera binning" }
            check(QhyccdJni.setResolution(0, 0, sensorWidth, sensorHeight) == QhyccdJni.QHYCCD_SUCCESS) { "Cannot initialize camera ROI" }
            currentBin = 1
            binningStateValid = true
            QhyccdJni.setDebayerOnOff(false)
            supportedHardwareBins = probeSupportedBins()

            val initialBits = if (applyTransferBit(desiredBits)) desiredBits else {
                check(desiredBits == 8 && chipInfo[2] in 8..16) { "Cannot set QHY transfer depth $desiredBits" }
                chipInfo[2]
            }
            useSingleFrameMode = singleFrame
            initPixelFormats(initialBits)
            currentNativeReadoutModeId = readoutMode.toString()

            val modelName = extractModelName(cameraId)
            cameraInfo = CameraInfo(
                name = modelName,
                serialNumber = resolvedId.trim(),
                sensorWidth = sensorWidth,
                sensorHeight = sensorHeight,
                maxBitDepth = supportedPixelFormats.maxOf(PixelFormat::nativeBits),
                sensorName = null,
                pixelSizeUm = pixelSizeUm.takeIf { it > 0f }
            )
            initExposureRange()
            initGainRange()
            initOffsetRange()

            initUsbBandwidth()
            setExposureTime(20_000f)
            setGain(20f)

            captureStopFailed = false
            captureConfigurationValid = true
            _isOpen.value = true
            Log.i(TAG, "Opened: $modelName ${sensorWidth}x${sensorHeight}, bayer=$bayerType pixelSize=${pixelSizeUm}um")
            return true
        } catch (e: Throwable) {
            FileLogger.e(TAG, "QHY open failed", e)
            try { QhyccdJni.close() } catch (_: Throwable) {}
            return false
        } finally {
            if (!_isOpen.value) CameraSdkLease.process.release("qhy", this)
        }
    }

    override fun setUsbBandwidth(value: Int): Boolean {
        val range = usbBandwidthRange ?: return false
        val target = value.coerceIn(range.first, range.last)
        val result = QhyccdJni.setParam(QhyccdJni.CONTROL_USBTRAFFIC, target.toDouble())
        if (result != QhyccdJni.QHYCCD_SUCCESS) {
            FileLogger.w(TAG, "Set USB traffic failed: target=$target result=$result")
            return false
        }
        val readBack = QhyccdJni.getParam(QhyccdJni.CONTROL_USBTRAFFIC)
        currentUsbBandwidth = readBack.takeIf { it.isFinite() }
            ?.roundToInt()?.takeIf { it in range } ?: target
        FileLogger.i(TAG, "USB traffic set: requested=$target current=$currentUsbBandwidth")
        return true
    }

    private fun initUsbBandwidth() {
        val sdkRange = QhyccdJni.getParamRange(QhyccdJni.CONTROL_USBTRAFFIC)
        if (sdkRange == null || sdkRange.size < 2) {
            usbBandwidthRange = null
            currentUsbBandwidth = null
            return
        }
        val min = sdkRange[0].roundToInt()
        val max = sdkRange[1].roundToInt()
        if (min > max) {
            usbBandwidthRange = null
            currentUsbBandwidth = null
            return
        }
        usbBandwidthRange = min..max
        setUsbBandwidth(0.coerceIn(min, max))
    }

    private fun initPixelFormats(activeBits: Int) {
        val range = QhyccdJni.getParamRange(QhyccdJni.CONTROL_TRANSFERBIT)
        val has16Bit = QhyccdJni.isControlAvailable(QhyccdJni.CAM_16BITS) == QhyccdJni.QHYCCD_SUCCESS
        supportedPixelFormats = qhyTransferDepths(range, has16Bit, activeBits).map(::pixelFormatForBits).distinct()
        currentPixelFormat = pixelFormatForBits(activeBits)
        FileLogger.i(TAG, "QHY transfer range=${range?.joinToString()} cam16=$has16Bit " +
            "active=$currentPixelFormat formats=$supportedPixelFormats")
    }

    private fun applyTransferBit(bits: Int): Boolean {
        val ret = QhyccdJni.setParam(QhyccdJni.CONTROL_TRANSFERBIT, bits.toDouble())
        val readback = QhyccdJni.getParam(QhyccdJni.CONTROL_TRANSFERBIT)
        val matches = readback !in 8.0..32.0 || readback == bits.toDouble()
        if (ret != QhyccdJni.QHYCCD_SUCCESS || !matches) {
            FileLogger.e(TAG, "SetTransferBit($bits) failed: ret=$ret readback=$readback")
            return false
        }
        return true
    }

    private fun pixelFormatForBits(bits: Int): PixelFormat {
        return when (bayerType) {
            QhyccdJni.BAYER_RG -> when { bits <= 8 -> PixelFormat.BAYER_RG8; bits <= 12 -> PixelFormat.BAYER_RG12; else -> PixelFormat.BAYER_RG16 }
            QhyccdJni.BAYER_GR -> when { bits <= 8 -> PixelFormat.BAYER_GR8; bits <= 12 -> PixelFormat.BAYER_GR12; else -> PixelFormat.BAYER_GR16 }
            QhyccdJni.BAYER_GB -> when { bits <= 8 -> PixelFormat.BAYER_GB8; bits <= 12 -> PixelFormat.BAYER_GB12; else -> PixelFormat.BAYER_GB16 }
            QhyccdJni.BAYER_BG -> when { bits <= 8 -> PixelFormat.BAYER_BG8; bits <= 12 -> PixelFormat.BAYER_BG12; else -> PixelFormat.BAYER_BG16 }
            else -> when { bits <= 8 -> PixelFormat.MONO8; bits <= 12 -> PixelFormat.MONO12; else -> PixelFormat.MONO16 }
        }
    }

    private fun initExposureRange() {
        val range = QhyccdJni.getParamRange(QhyccdJni.CONTROL_EXPOSURE)
        if (range != null) {
            exposureRange = FloatRange(range[0].toFloat(), range[1].toFloat(), currentExposureUs)
            hwExposureMaxUs = range[1].toFloat()
        }
    }

    private fun initGainRange() {
        val range = QhyccdJni.getParamRange(QhyccdJni.CONTROL_GAIN)
        if (range != null && range.size >= 2) {
            val min = range[0].toFloat()
            val max = range[1].toFloat()
            val step = range.getOrNull(2)?.toFloat()?.takeIf { it > 0f } ?: 1f
            val current = QhyccdJni.getParam(QhyccdJni.CONTROL_GAIN).toFloat().coerceIn(min, max)
            gainRange = FloatRange(min, max, current)
            gainCapability = GainCapability(
                min = min,
                max = max,
                step = step,
                defaultValue = current,
                decimalPlaces = GainValueNormalizer.decimalPlacesForStep(step),
                helperKind = GainHelperKind.VENDOR_NATIVE
            )
            currentGain = current
        }
    }

    private fun initOffsetRange() {
        offsetSupported = false
        offsetRange = FloatRange(0f, 0f, 0f)
        val range = QhyccdJni.getParamRange(QhyccdJni.CONTROL_OFFSET) ?: return
        if (range.size < 2 || range[1] < range[0]) return
        val current = QhyccdJni.getParam(QhyccdJni.CONTROL_OFFSET).toFloat()
        offsetSupported = true
        currentOffset = current.coerceIn(range[0].toFloat(), range[1].toFloat())
        offsetStep = range.getOrNull(2)?.toFloat()?.takeIf { it > 0f } ?: 1f
        offsetRange = FloatRange(range[0].toFloat(), range[1].toFloat(), currentOffset)
    }

    private fun initNativeReadoutModes() {
        val count = QhyccdJni.getNumberOfReadModes().coerceIn(0, 32)
        supportedNativeReadoutModes = (0 until count).mapNotNull { index ->
            val name = QhyccdJni.getReadModeName(index).trim()
            if (name.contains("Fiber Only", ignoreCase = true)) null
            else CameraNativeReadoutMode(index.toString(), name.ifBlank { "Read mode ${index + 1}" })
        }
        FileLogger.i(TAG, "QHY readout modes: ${supportedNativeReadoutModes.joinToString { it.displayName }}")
    }

    override fun close() {
        if (!CameraSdkLease.process.owns("qhy", this)) return
        try {
        stopCapture()
        if (_isOpen.value) {
            try { QhyccdJni.close() } catch (e: Throwable) {
                Log.e(TAG, "close error", e)
            }
            _isOpen.value = false
        }
        bufferPool.clear()
        savedCameraId = null
        useSingleFrameMode = false
        try { usbConnection?.close() } catch (_: Throwable) {}
        usbConnection = null
        } finally { CameraSdkLease.process.release("qhy", this) }
    }

    /**
     * Tear down after the USB device was physically unplugged.
     * Unlike [close], this performs NO USB I/O (StopLive / CancelExposing /
     * CloseQHYCCD would all issue transfers to a dead fd and can leave the
     * SDK's global state corrupted, causing "connected but no frames" on the
     * next plug-in). It only stops the capture thread and drops the handle.
     */
    fun markDisconnected() {
        if (!CameraSdkLease.process.owns("qhy", this)) return
        try {
        captureGeneration.stop()
        FileLogger.i(TAG, "markDisconnected: USB device gone, skipping SDK teardown I/O")
        _isCapturing.value = false
        val thread = captureThread
        thread?.interrupt()
        try { thread?.join(2000) } catch (_: InterruptedException) {}
        if (thread?.isAlive != true) captureThread = null
        frameCallback = null

        try { QhyccdJni.markDisconnected() } catch (_: Throwable) {}
        _isOpen.value = false
        bufferPool.clear()
        savedCameraId = null
        useSingleFrameMode = false
        try { usbConnection?.close() } catch (_: Throwable) {}
        usbConnection = null
        } finally { CameraSdkLease.process.release("qhy", this) }
    }

    @Synchronized override fun startCapture(callback: FrameCallback) {
        check(binningStateValid) { "Camera binning state is unknown; reconnect camera" }
        if (!captureConfigurationValid) {
            reportCaptureFailure("QHY readout configuration could not be restored; reconnect camera")
            return
        }
        if (!_isOpen.value || _isCapturing.value) return
        if (captureThread?.isAlive == true || captureStopFailed) {
            Log.w(TAG, "Cannot start while the previous capture has not stopped")
            return
        }
        lastCaptureError = null
        val singleFrame = useSingleFrameMode
        val verified = runCatching {
            val exposure = QhyccdJni.getParam(QhyccdJni.CONTROL_EXPOSURE).toFloat()
            val gain = QhyccdJni.getParam(QhyccdJni.CONTROL_GAIN).toFloat()
            if (exposure !in exposureRange.min..exposureRange.max || gain !in gainRange.min..gainRange.max) false
            else { currentExposureUs = exposure; currentGain = gain; true }
        }.getOrDefault(false)

        if (!singleFrame) {
            val ret = QhyccdJni.beginLive()
            if (ret != QhyccdJni.QHYCCD_SUCCESS) {
                reportCaptureFailure("BeginQHYCCDLive failed: $ret")
                return
            }
        }
        // The live SDK cannot distinguish an empty queue from a read error.
        val generation = captureGeneration.begin(singleFrame && verified)
        frameCallback = callback
        _isCapturing.value = true
        captureThread = Thread({
            captureLoop(generation, singleFrame, callback)
        }, if (singleFrame) "QHY-SingleFrame" else "QHY-CaptureThread").apply { isDaemon = true; start() }
    }

    private fun reportCaptureFailure(message: String, cause: Throwable? = null) {
        lastCaptureError = message
        FileLogger.e(TAG, message, cause)
    }

    private fun captureLoop(generation: Long, singleFrame: Boolean, callback: FrameCallback) {
        val roi = currentRoi
        val format = currentPixelFormat
        val mode = if (singleFrame) "single" else "live"
        try {
            if (!captureGeneration.isActive(generation)) return
            val frameBytes = roi.width.toLong() * roi.height * format.bytesPerPixel
            val sdkBytes = QhyccdJni.getMemLength()
            check(sdkBytes > 0 && frameBytes in 1..Int.MAX_VALUE.toLong()) {
                "Invalid QHY buffer size: sdkBytes=$sdkBytes frameBytes=$frameBytes"
            }
            val capacity = maxOf(sdkBytes, frameBytes.toInt())
            FileLogger.i(TAG, "Capture loop: mode=$mode ${roi.width}x${roi.height} fmt=$format frameBytes=$frameBytes nativeBytes=$capacity")
            QhyccdJni.withFrameBuffer(capacity) { buffer ->
                readFrames(generation, singleFrame, callback, buffer)
            }
        } catch (_: InterruptedException) {
            // A stop can interrupt the wait between SDK reads.
        } catch (oom: OutOfMemoryError) {
            synchronized(largeFrameSlot) { leasedLargeFrame?.let { releaseLargeFrame(it, reuse = false) } }
            bufferPool.clear()
            reportCaptureFailure("Insufficient memory for QHY $mode capture: ${roi.width}x${roi.height} $format", oom)
        } catch (e: Exception) {
            reportCaptureFailure("QHY $mode capture failed: ${e.message}", e)
        } finally {
            // On an allocation or readout failure the SDK may still be streaming.
            if (captureGeneration.isActive(generation)) stopCapture()
        }
    }

    private fun readFrames(generation: Long, singleFrame: Boolean, callback: FrameCallback, buffer: ByteBuffer) {
        val info = IntArray(4)
        val startup = if (singleFrame) null else CaptureStartupBarrier()
        val readOperation = if (singleFrame) "GetSingleFrame" else "GetLiveFrame"
        var nextWarningNs = System.nanoTime()
        var failures = 0L
        var firstFrame = true
        while (captureGeneration.isActive(generation) && !Thread.currentThread().isInterrupted) {
            var operation = readOperation
            var ret = QhyccdJni.QHYCCD_SUCCESS
            if (singleFrame) {
                // Cancellation must not race a new exposure after stop.
                ret = synchronized(singleExposureStartLock) {
                    if (!captureGeneration.isActive(generation)) return
                    QhyccdJni.expSingleFrame()
                }
                if (ret != QhyccdJni.QHYCCD_SUCCESS && ret != QhyccdJni.QHYCCD_READ_DIRECTLY) {
                    operation = "ExpSingleFrame"
                }
            }
            if (ret == QhyccdJni.QHYCCD_SUCCESS || ret == QhyccdJni.QHYCCD_READ_DIRECTLY) {
                ret = QhyccdJni.readFrame(singleFrame, buffer, info)
            }
            if (!captureGeneration.isActive(generation)) return
            if (ret != QhyccdJni.QHYCCD_SUCCESS) {
                failures++
                val now = System.nanoTime()
                if (now - nextWarningNs >= 0) {
                    val message = "$operation ret=$ret consecutiveFailures=$failures exposureUs=${currentExposureUs.toLong()}"
                    lastCaptureError = message
                    FileLogger.w(TAG, message)
                    nextWarningNs = now + 5_000_000_000L
                }
                Thread.sleep(if (singleFrame) 100L else 1L)
                continue
            }

            val (width, height, bits, channels) = info
            check(bits in 8..16 && (channels == 1 || channels == 3)) {
                "Unsupported QHY frame: ${width}x$height bits=$bits channels=$channels"
            }
            check((bits > 8) == currentPixelFormat.isHighBit) {
                "QHY frame depth is $bits bits with ${currentPixelFormat.nativeBits}-bit transfer selected " +
                    "(readout=$currentNativeReadoutModeId)"
            }
            val format = resolvePixelFormat(bits, channels)
            val largeFrame = width.toLong() * height * format.bytesPerPixel > MAX_RETAINED_FRAME_BYTES
            if (largeFrame) largeFrameSlot.acquire()
            val pixels = try {
                copyQhyFrame(buffer, width, height, format, bufferPool)
            } catch (failure: Throwable) {
                if (largeFrame) largeFrameSlot.release()
                throw failure
            }
            if (largeFrame) synchronized(largeFrameSlot) { leasedLargeFrame = pixels }
            val frame = FrameData(
                data = pixels, width = width, height = height, pixelFormat = format,
                frameId = frameCounter.incrementAndGet(), timestamp = System.nanoTime(),
                captureGeneration = generation, previewOnly = startup?.acceptCompleteFrame() == false
            )
            lastCaptureError = null
            failures = 0
            if (firstFrame) {
                FileLogger.i(TAG, "First QHY frame: ${width}x$height bits=$bits ch=$channels fmt=$format " +
                    "readout=$currentNativeReadoutModeId bytes=${pixels.size}")
                firstFrame = false
            }
            if (!captureGeneration.isActive(generation)) {
                recycleBuffer(pixels)
                return
            }
            try {
                callback.onFrame(frame)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Frame callback error", e)
                // Ownership is uncertain after a throwing consumer. Retire this array.
                if (largeFrame) releaseLargeFrame(pixels, reuse = false)
            }
        }
    }

    private fun resolvePixelFormat(bits: Int, channels: Int): PixelFormat {
        if (channels >= 3) return if (bits <= 8) PixelFormat.RGB24 else PixelFormat.RGB48
        if (bayerType > 0) return pixelFormatForBits(bits)
        return when (bits) {
            8 -> PixelFormat.MONO8
            10 -> PixelFormat.MONO10
            12 -> PixelFormat.MONO12
            14 -> PixelFormat.MONO14
            else -> PixelFormat.MONO16
        }
    }

    override fun stopCapture() {
        val thread = synchronized(this) {
            captureGeneration.stop()
            if (!_isCapturing.value && captureThread?.isAlive != true && !captureStopFailed) return
            val stopSdk = _isCapturing.value || captureStopFailed
            _isCapturing.value = false
            frameCallback = null
            bufferPool.clear()
            if (stopSdk) {
                captureStopFailed = runCatching {
                    (if (useSingleFrameMode) synchronized(singleExposureStartLock) { QhyccdJni.cancelExposing() }
                     else QhyccdJni.stopLive()) != QhyccdJni.QHYCCD_SUCCESS
                }.getOrDefault(true)
            }
            captureThread.also { it?.interrupt() }
        }
        try {
            if (thread !== Thread.currentThread()) thread?.join(5000)
        } catch (_: InterruptedException) {}
        synchronized(this) {
            if (captureThread === thread && thread?.isAlive != true) captureThread = null
        }
    }

    @Synchronized override fun setExposureTime(us: Float) {
        captureGeneration.invalidateScience()
        val requested = us.coerceIn(exposureRange.min, exposureRange.max)
        if (QhyccdJni.setParam(QhyccdJni.CONTROL_EXPOSURE, requested.toDouble()) != QhyccdJni.QHYCCD_SUCCESS) return
        currentExposureUs = QhyccdJni.getParam(QhyccdJni.CONTROL_EXPOSURE).toFloat()
            .takeIf { it in exposureRange.min..exposureRange.max } ?: requested
    }

    @Synchronized override fun setGain(value: Float) {
        captureGeneration.invalidateScience()
        val gain = GainValueNormalizer.normalize(gainCapability, value)
        if (QhyccdJni.setParam(QhyccdJni.CONTROL_GAIN, gain.toDouble()) != QhyccdJni.QHYCCD_SUCCESS) return
        currentGain = GainValueNormalizer.normalize(
            gainCapability,
            QhyccdJni.getParam(QhyccdJni.CONTROL_GAIN).toFloat()
        )
    }

    override fun adjustGainForExposure(stops: Float): Float = currentGain

    @Synchronized override fun setOffset(value: Float) {
        captureGeneration.invalidateScience()
        if (!offsetSupported || offsetRange.max < offsetRange.min) return
        val clamped = value.coerceIn(offsetRange.min, offsetRange.max)
        val requested = if (offsetStep > 0f) {
            (offsetRange.min + round((clamped - offsetRange.min) / offsetStep) * offsetStep)
                .coerceIn(offsetRange.min, offsetRange.max)
        } else {
            clamped
        }
        if (QhyccdJni.setParam(QhyccdJni.CONTROL_OFFSET, requested.toDouble()) != QhyccdJni.QHYCCD_SUCCESS) return
        currentOffset = QhyccdJni.getParam(QhyccdJni.CONTROL_OFFSET).toFloat()
            .takeIf { it in offsetRange.min..offsetRange.max } ?: requested
    }

    override fun setNativeReadoutMode(id: String): Boolean = setReadoutAndPixelFormat(id, null)

    override fun setPixelFormat(format: PixelFormat) {
        setReadoutAndPixelFormat(null, format)
    }

    @Synchronized internal fun setReadoutAndPixelFormat(id: String?, format: PixelFormat?): Boolean {
        val requestedMode = id ?: currentNativeReadoutModeId
        val mode = requestedMode.toIntOrNull() ?: return false
        if (id != null && supportedNativeReadoutModes.none { it.id == id }) return false
        if (format != null && format !in supportedPixelFormats) return false
        return changeReadout(mode, format ?: currentPixelFormat)
    }

    private fun changeReadout(mode: Int, format: PixelFormat): Boolean {
        if (!_isOpen.value || !captureConfigurationValid) return false
        val previousMode = currentNativeReadoutModeId.toInt()
        val previousFormat = currentPixelFormat
        if (mode == previousMode && format == previousFormat) return true
        val previousSingle = useSingleFrameMode
        val single = format.nativeBits > 8
        val callback = frameCallback
        if (_isCapturing.value) stopCapture()
        if (captureThread?.isAlive == true || captureStopFailed) return false
        captureGeneration.invalidateScience()

        val settings = ReadoutSettings(currentRoi, sensorWidth / currentBin, sensorHeight / currentBin,
            currentBin, currentExposureUs, currentGain, currentOffset.takeIf { offsetSupported }, currentUsbBandwidth)
        val needsInit = mode != previousMode || single != previousSingle
        val applied = runCatching {
            if (needsInit) configureReadout(mode, single, format, settings, allowUsbReset = single != previousSingle)
            else applyTransferBit(format.nativeBits)
        }.onFailure { FileLogger.e(TAG, "QHY readout change failed", it) }.getOrDefault(false)

        if (applied) {
            currentPixelFormat = format
        } else {
            captureConfigurationValid = runCatching {
                if (needsInit) configureReadout(previousMode, previousSingle, previousFormat, settings, allowUsbReset = single != previousSingle)
                else applyTransferBit(previousFormat.nativeBits)
            }.getOrDefault(false)
            FileLogger.e(TAG, "QHY readout change rejected: mode=$mode format=$format restored=$captureConfigurationValid")
        }
        if (captureConfigurationValid && callback != null) startCapture(callback)
        return applied
    }

    private data class ReadoutSettings(
        val roi: Roi,
        val fullWidth: Int,
        val fullHeight: Int,
        val bin: Int,
        val exposureUs: Float,
        val gain: Float,
        val offset: Float?,
        val usbBandwidth: Int?
    )

    private fun configureReadout(mode: Int, singleFrame: Boolean, format: PixelFormat,
                                 settings: ReadoutSettings, allowUsbReset: Boolean): Boolean {
        val cameraId = savedCameraId ?: return false
        val bits = format.nativeBits
        if ((!_isOpen.value || !initSdkMode(singleFrame, mode)) &&
            (!allowUsbReset || !reopenWithUsbReset(cameraId, singleFrame, bits, mode))) return false
        val chip = QhyccdJni.getChipInfo() ?: return false
        val bins = probeSupportedBins()
        val bin = settings.bin.takeIf { it in bins } ?: 1
        val roi = qhyReadoutRoi(settings.roi, settings.fullWidth, settings.fullHeight,
            chip[0] / bin, chip[1] / bin, bin == settings.bin)

        if (QhyccdJni.setBinMode(bin, bin) != QhyccdJni.QHYCCD_SUCCESS) return false
        if (!applyTransferBit(bits) ||
            QhyccdJni.setResolution(roi.x, roi.y, roi.width, roi.height) != QhyccdJni.QHYCCD_SUCCESS) return false
        QhyccdJni.setDebayerOnOff(false)

        sensorWidth = chip[0]
        sensorHeight = chip[1]
        supportedHardwareBins = bins
        currentBin = bin
        binningStateValid = true
        currentRoi = roi
        cropInfo = CropInfo(roi.x, roi.y, roi.width, roi.height)
        initPixelFormats(bits)
        cameraInfo = cameraInfo?.copy(
            sensorWidth = sensorWidth, sensorHeight = sensorHeight,
            maxBitDepth = supportedPixelFormats.maxOf(PixelFormat::nativeBits)
        )
        initExposureRange()
        initGainRange()
        initOffsetRange()
        setExposureTime(settings.exposureUs)
        setGain(settings.gain)
        settings.offset?.let(::setOffset)
        settings.usbBandwidth?.let(::setUsbBandwidth)
        useSingleFrameMode = singleFrame
        currentNativeReadoutModeId = mode.toString()
        FileLogger.i(TAG, "QHY readout applied: mode=$mode single=$singleFrame format=$format bin=$bin roi=$roi")
        return true
    }

    private fun initSdkMode(singleFrame: Boolean, readoutMode: Int): Boolean {
        val stream = if (singleFrame) 0 else 1
        val streamRet = QhyccdJni.setStreamMode(stream)
        if (streamRet != QhyccdJni.QHYCCD_SUCCESS) {
            FileLogger.e(TAG, "SetStreamMode($stream) failed: $streamRet")
            return false
        }
        val modeRet = QhyccdJni.setReadMode(readoutMode)
        // Older SDK models have no readout mode controls and open in vendor mode 0.
        if (modeRet != QhyccdJni.QHYCCD_SUCCESS &&
            (readoutMode != 0 || supportedNativeReadoutModes.isNotEmpty())) {
            FileLogger.e(TAG, "SetReadMode($readoutMode) failed: $modeRet")
            return false
        }
        val initRet = QhyccdJni.initCamera()
        val actual = if (modeRet == QhyccdJni.QHYCCD_SUCCESS && initRet == QhyccdJni.QHYCCD_SUCCESS) {
            QhyccdJni.getReadMode()
        } else null
        FileLogger.i(TAG, "QHY init: stream=$stream readout=$readoutMode modeRet=$modeRet initRet=$initRet readback=$actual")
        return initRet == QhyccdJni.QHYCCD_SUCCESS && (actual == null || actual == readoutMode)
    }

    private fun reopenWithUsbReset(cameraId: String, singleFrame: Boolean, desiredBits: Int, readoutMode: Int): Boolean {
        val ctx = appContext ?: run { Log.e(TAG, "No app context for USB reset"); return false }
        val dev = usbDevice ?: run { Log.e(TAG, "No USB device for reset"); return false }

        Log.i(TAG, "reopenWithUsbReset: closing camera + SDK + USB")

        try { QhyccdJni.close() } catch (_: Throwable) {}
        _isOpen.value = false

        try { QhyccdJni.releaseResource() } catch (_: Throwable) {}

        try { usbConnection?.close() } catch (_: Throwable) {}
        usbConnection = null
        usbFd = 0

        Thread.sleep(300)

        val usbManager = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val newConn = usbManager.openDevice(dev)
        if (newConn == null) {
            FileLogger.e(TAG, "reopenWithUsbReset: UsbManager.openDevice returned null")
            return false
        }
        usbConnection = newConn
        for (i in 0 until dev.interfaceCount) {
            if (!newConn.claimInterface(dev.getInterface(i), true)) {
                FileLogger.e(TAG, "reopenWithUsbReset: claimInterface($i) failed")
                newConn.close()
                usbConnection = null
                return false
            }
        }
        val newFd = newConn.fileDescriptor
        usbFd = newFd
        Log.i(TAG, "reopenWithUsbReset: new fd=$newFd")

        val resourceRet = QhyccdJni.initResource()
        if (resourceRet != QhyccdJni.QHYCCD_SUCCESS) {
            FileLogger.e(TAG, "reopenWithUsbReset: InitQHYCCDResource failed: $resourceRet")
            return false
        }
        QhyccdJni.initFirmware(usbVid, usbPid, newFd)
        Thread.sleep(300)

        return openInternal(cameraId, singleFrame, desiredBits, readoutMode)
    }

    @Synchronized override fun setRoi(roi: Roi) {
        captureGeneration.invalidateScience()
        try {
            val maxW = sensorWidth / currentBin
            val maxH = sensorHeight / currentBin
            val x = roi.x.coerceIn(0, (maxW - roiMinWidth).coerceAtLeast(0))
            val y = roi.y.coerceIn(0, (maxH - roiMinHeight).coerceAtLeast(0))
            val w = roi.width.coerceIn(roiMinWidth, maxW - x)
            val h = roi.height.coerceIn(roiMinHeight, maxH - y)

            val wasCapturing = _isCapturing.value
            val cb = frameCallback
            if (wasCapturing) stopCapture()
            if (captureThread?.isAlive == true || captureStopFailed) return

            Log.i(TAG, "setRoi: ${x},${y} ${w}x${h} bin=$currentBin")
            if (QhyccdJni.setResolution(x, y, w, h) != QhyccdJni.QHYCCD_SUCCESS) return
            currentRoi = Roi(x, y, w, h)
            cropInfo = CropInfo(x, y, w, h)

            if (wasCapturing && cb != null) startCapture(cb)
        } catch (e: Throwable) {
            Log.e(TAG, "setRoi failed", e)
        }
    }

    @Synchronized override fun resetRoi() {
        captureGeneration.invalidateScience()
        val maxW = sensorWidth / currentBin
        val maxH = sensorHeight / currentBin
        setRoi(Roi(0, 0, maxW, maxH))
    }

    @Synchronized override fun setHardwareBin(bin: Int): Boolean {
        captureGeneration.invalidateScience()
        val b = if (bin in supportedHardwareBins) bin else return false
        if (b == currentBin && binningStateValid) return true
        val wasCapturing = _isCapturing.value
        val cb = frameCallback
        if (wasCapturing) stopCapture()
        if (captureThread?.isAlive == true || captureStopFailed) return false
        val previous = currentBin
        val previousRoi = currentRoi
        val applied = try {
            check(QhyccdJni.setBinMode(b, b) == QhyccdJni.QHYCCD_SUCCESS) { "Camera bin mode rejected" }
            val maxW = sensorWidth / b
            val maxH = sensorHeight / b
            check(QhyccdJni.setResolution(0, 0, maxW, maxH) == QhyccdJni.QHYCCD_SUCCESS) { "Binned ROI rejected" }
            currentBin = b
            binningStateValid = true
            currentRoi = Roi(0, 0, maxW, maxH)
            cropInfo = CropInfo(0, 0, maxW, maxH)
            FileLogger.i(TAG, "Bin -> $b, imageSize=${maxW}x${maxH}")
            true
        } catch (e: Throwable) {
            Log.e(TAG, "setHardwareBin($b) failed", e)
            val restored = runCatching {
                check(QhyccdJni.setBinMode(previous, previous) == QhyccdJni.QHYCCD_SUCCESS)
                check(QhyccdJni.setResolution(previousRoi.x, previousRoi.y, previousRoi.width, previousRoi.height) == QhyccdJni.QHYCCD_SUCCESS)
            }.isSuccess
            if (!restored) {
                binningStateValid = false
                throw IllegalStateException("Cannot restore camera binning; reconnect camera", e)
            }
            currentBin = previous
            false
        }
        if (wasCapturing && cb != null) startCapture(cb)
        return applied
    }

    private fun probeSupportedBins(): List<Int> {
        val bins = mutableListOf(1)
        val probes = listOf(
            2 to QhyccdJni.CAM_BIN2X2MODE,
            3 to QhyccdJni.CAM_BIN3X3MODE,
            4 to QhyccdJni.CAM_BIN4X4MODE
        )
        for ((n, control) in probes) {
            if (QhyccdJni.isControlAvailable(control) == QhyccdJni.QHYCCD_SUCCESS) {
                bins.add(n)
            }
        }
        FileLogger.i(TAG, "Supported bins: ${bins.joinToString()}")
        return bins
    }

    override fun recycleBuffer(buf: ByteArray) {
        if (buf.size <= MAX_RETAINED_FRAME_BYTES) {
            if (_isCapturing.value) bufferPool.release(buf)
        } else {
            releaseLargeFrame(buf, reuse = true)
        }
    }

    private fun releaseLargeFrame(buf: ByteArray, reuse: Boolean) = synchronized(largeFrameSlot) {
        if (leasedLargeFrame === buf) {
            leasedLargeFrame = null
            if (reuse && _isCapturing.value) bufferPool.release(buf)
            largeFrameSlot.release()
        }
    }

    private fun extractModelName(cameraId: String): String {
        val dashIndex = cameraId.lastIndexOf('-')
        return if (dashIndex > 0) cameraId.substring(0, dashIndex) else cameraId
    }

    private fun extractSerialNumber(cameraId: String): String {
        val dashIndex = cameraId.lastIndexOf('-')
        return if (dashIndex >= 0 && dashIndex + 1 < cameraId.length)
            cameraId.substring(dashIndex + 1)
        else cameraId
    }

    fun getTemperature(): Double {
        return QhyccdJni.getParam(QhyccdJni.CONTROL_CURTEMP)
    }

    fun hasCooling(): Boolean {
        return QhyccdJni.isControlAvailable(QhyccdJni.CONTROL_COOLER) == QhyccdJni.QHYCCD_SUCCESS
    }

    fun setCoolerPwm(pwm: Double) {
        QhyccdJni.setParam(QhyccdJni.CONTROL_COOLER, pwm)
    }
}

/** Chip info reports the current transfer depth. The SDK range and flags advertise capabilities. */
internal fun qhyTransferDepths(range: DoubleArray?, has16Bit: Boolean, activeBits: Int): List<Int> {
    val min = range?.getOrNull(0)?.toInt() ?: activeBits
    val max = range?.getOrNull(1)?.toInt() ?: activeBits
    val step = range?.getOrNull(2)?.toInt() ?: 0
    return buildSet {
        if (8 in min..max) add(8)
        if (12 in min..max && (min == 12 || max == 12 || step > 0 && (12 - min) % step == 0)) add(12)
        if (16 in min..max || has16Bit) add(16)
        add(activeBits)
    }.sorted()
}

/** A full-frame ROI follows the new sensor size. A custom ROI keeps its position when it fits. */
internal fun qhyReadoutRoi(roi: Roi, previousWidth: Int, previousHeight: Int,
                           width: Int, height: Int, sameBin: Boolean): Roi {
    val full = Roi(0, 0, width, height)
    if (!sameBin || roi == Roi(0, 0, previousWidth, previousHeight)) return full
    return roi.takeIf { it.x + it.width <= width && it.y + it.height <= height } ?: full
}

/** Copy a complete SDK image. The native buffer can also contain unused capacity. */
internal fun copyQhyFrame(source: ByteBuffer, width: Int, height: Int, format: PixelFormat,
                          pool: ReusableByteArrayPool): ByteArray {
    require(width in 1..20000 && height in 1..20000) { "Invalid QHY dimensions: ${width}x$height" }
    val bytes = width.toLong() * height * format.bytesPerPixel
    require(bytes <= source.capacity()) { "QHY frame needs $bytes bytes, SDK buffer holds ${source.capacity()}" }
    val pixels = pool.acquire(bytes.toInt())
    source.position(0)
    source.get(pixels)
    return pixels
}
