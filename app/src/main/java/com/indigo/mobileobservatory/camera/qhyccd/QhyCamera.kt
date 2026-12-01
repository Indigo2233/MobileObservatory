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

class QhyCamera private constructor(private val cooling: QhyCooling) : Camera, CameraSingleExposureCapable, CameraOffsetCapable,
    CameraNativeReadoutModeCapable, CameraUsbBandwidthCapable, CameraBinningCapable, CoolingCapable by cooling {

    constructor() : this(QhyCooling())

    override val sciencePixelTraits get() = if (binningStateValid && captureConfigurationValid)
        CameraScienceLayouts.fullContainer(currentPixelFormat)?.copy(
            roiX = cropInfo.offsetX, roiY = cropInfo.offsetY, binning = currentBin
        ) else null
    private val captureGeneration = CaptureGeneration()
    private val captureIntent = AtomicLong()
    override val scienceCaptureGeneration get() = captureGeneration.scienceGeneration
    override val requiresHighBitScienceCapture get() = !currentPixelFormat.isHighBit
    override val supportsSingleExposure get() = _isOpen.value &&
        currentPixelFormat.nativeBits == 16 && !currentPixelFormat.isRgb
    internal val canSwitchToMono16ForCentering get() = currentPixelFormat == PixelFormat.MONO8 &&
        PixelFormat.MONO16 in supportedPixelFormats
    internal val isContinuous16Capture get() = _isCapturing.value && !useSingleFrameMode && supportsSingleExposure
    @Volatile private var continuous16RejectedSignature: String? = null
    @Volatile private var liveVideoModeAvailable = false
    override val retainLargeExposuresOnDisk = true
    private var captureStopFailed = false
    @Volatile override var lastCaptureError: String? = null; private set
    private val singleExposureStartLock = Any()

    companion object {
        private const val TAG = "QhyCamera"
        internal const val MAX_RETAINED_FRAME_BYTES = 64 * 1024 * 1024
        internal const val LIVE16_MAX_EXPOSURE_US = 1_000_000f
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

    private var fullArea = Roi(0, 0, 1, 1)
    private var effectiveArea: Roi? = null
    @Volatile var includeOverscan = false; private set
    val supportsOverscan: Boolean get() = effectiveArea != null
    private val captureArea get() = effectiveArea?.takeUnless { includeOverscan } ?: fullArea
    private val binnedCaptureArea get() = qhyBinnedArea(captureArea, currentBin)
    internal val fullFrameRoi get() = binnedCaptureArea.let { Roi(0, 0, it.width, it.height) }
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
    // Set by the synchronous preview callback and read by the same capture thread.
    private var frameCacheIoNs = 0L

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
        captureIntent.incrementAndGet()
        includeOverscan = false
        continuous16RejectedSignature = null
        if (!openInternal(cameraId, singleFrame = false)) return false
        try {
            cooling.connect()
        } catch (failure: Exception) {
            FileLogger.e(TAG, "QHY cooling initialization failed", failure)
            cooling.disconnect(turnOff = false)
        }
        return true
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
            refreshStreamCapabilities()

            val chipInfo = QhyccdJni.getChipInfo()
            if (chipInfo == null) {
                Log.e(TAG, "GetChipInfo failed")
                QhyccdJni.close()
                return false
            }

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

            check(QhyccdJni.setBinMode(1, 1) == QhyccdJni.QHYCCD_SUCCESS) { "Cannot initialize camera binning" }
            currentBin = 1
            fullArea = Roi(0, 0, chipInfo[0], chipInfo[1])
            effectiveArea = readEffectiveArea(fullArea)
            val area = binnedCaptureArea
            val roi = Roi(0, 0, area.width, area.height)
            if (applyRoi(roi, area)) {
                updateRoi(roi, area)
            } else {
                check(area != fullArea && applyRoi(fullArea, fullArea)) { "Cannot initialize camera ROI" }
                FileLogger.w(TAG, "QHY effective area rejected at open: $area; using $fullArea")
                effectiveArea = null
                updateRoi(fullArea, fullArea)
            }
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
                sensorWidth = binnedCaptureArea.width,
                sensorHeight = binnedCaptureArea.height,
                maxBitDepth = supportedPixelFormats.maxOf(PixelFormat::nativeBits),
                sensorName = null,
                pixelSizeUm = pixelSizeUm.takeIf { it > 0f }
            )
            updateCaptureAreaInfo()
            initExposureRange()
            initGainRange()
            initOffsetRange()

            initUsbBandwidth()
            setExposureTime(20_000f)
            setGain(20f)

            captureStopFailed = false
            captureConfigurationValid = true
            _isOpen.value = true
            Log.i(TAG, "Opened: $modelName roi=$cropInfo bayer=$bayerType pixelSize=${pixelSizeUm}um")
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

    private fun refreshStreamCapabilities() {
        liveVideoModeAvailable = QhyccdJni.isControlAvailable(QhyccdJni.CAM_LIVEVIDEOMODE) ==
            QhyccdJni.QHYCCD_SUCCESS
        FileLogger.i(TAG, "QHY live mode available=$liveVideoModeAvailable readout=$currentNativeReadoutModeId")
    }

    override fun close() {
        if (!CameraSdkLease.process.owns("qhy", this)) return
        try {
        stopCapture()
        cooling.disconnect(turnOff = _isOpen.value)
        if (_isOpen.value) {
            try { QhyccdJni.close() } catch (e: Throwable) {
                Log.e(TAG, "close error", e)
            }
            _isOpen.value = false
        }
        bufferPool.clear()
        savedCameraId = null
        useSingleFrameMode = false
        liveVideoModeAvailable = false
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
        captureIntent.incrementAndGet()
        cooling.disconnect(turnOff = false)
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
        liveVideoModeAvailable = false
        try { usbConnection?.close() } catch (_: Throwable) {}
        usbConnection = null
        } finally { CameraSdkLease.process.release("qhy", this) }
    }

    @Synchronized override fun startCapture(callback: FrameCallback) = startAcquisition(callback)

    @Synchronized override fun startSingleExposure(callback: FrameCallback) {
        check(supportsSingleExposure && isCaptureStopped)
        startAcquisition(callback, oneExposure = true)
    }

    @Synchronized internal fun startPreviewCapture(callback: FrameCallback, requireVerifiedFrames: Boolean = false) {
        val continuous = qhyCanAttemptContinuous16Preview(
            format = currentPixelFormat,
            liveVideoAvailable = liveVideoModeAvailable,
            requireVerifiedFrames = requireVerifiedFrames,
            previouslyRejected = continuous16RejectedSignature == continuous16Signature(),
            longExposure = longExposureEnabled,
            exposureUs = currentExposureUs,
            includesOverscan = includeOverscan,
            bin = currentBin
        )
        startAcquisition(callback, continuous16 = continuous)
    }

    private fun startAcquisition(callback: FrameCallback, continuous16: Boolean = false, oneExposure: Boolean = false) {
        val request = captureIntent.incrementAndGet()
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
        val singleFrame = currentPixelFormat.isHighBit && !continuous16
        val requestedExposure = currentExposureUs
        val requestedGain = currentGain
        val requestedRoi = currentRoi
        val requestedBin = currentBin
        if (singleFrame != useSingleFrameMode && !changeReadout(currentNativeReadoutModeId.toInt(),
                currentPixelFormat, includeOverscan, singleFrame)) {
            if (continuous16 && captureConfigurationValid) {
                continuous16RejectedSignature = continuous16Signature()
                startAcquisition(callback)
            } else reportCaptureFailure("QHY acquisition mode could not be configured")
            return
        }
        val verified = runCatching {
            val exposure = QhyccdJni.getParam(QhyccdJni.CONTROL_EXPOSURE).toFloat()
            val gain = QhyccdJni.getParam(QhyccdJni.CONTROL_GAIN).toFloat()
            if (exposure !in exposureRange.min..exposureRange.max || gain !in gainRange.min..gainRange.max) false
            else { currentExposureUs = exposure; currentGain = gain; true }
        }.getOrDefault(false)

        if (oneExposure && (!verified || currentExposureUs != requestedExposure || currentGain != requestedGain ||
                currentRoi != requestedRoi || currentBin != requestedBin)) {
            reportCaptureFailure("QHY single exposure settings could not be verified")
            return
        }

        if (!singleFrame) {
            val ret = QhyccdJni.beginLive()
            if (ret != QhyccdJni.QHYCCD_SUCCESS) {
                reportCaptureFailure("BeginQHYCCDLive failed: $ret")
                if (continuous16 && runCatching { QhyccdJni.stopLive() == QhyccdJni.QHYCCD_SUCCESS }.getOrDefault(false)) {
                    continuous16RejectedSignature = continuous16Signature()
                    startAcquisition(callback)
                } else if (continuous16) {
                    captureStopFailed = true
                }
                return
            }
        }
        // The live SDK cannot distinguish an empty queue from a read error.
        val generation = captureGeneration.begin(singleFrame && verified)
        frameCallback = callback
        _isCapturing.value = true
        captureThread = Thread({
            captureLoop(generation, request, singleFrame, oneExposure, continuous16, callback)
        }, if (singleFrame) "QHY-SingleFrame" else "QHY-CaptureThread").apply { isDaemon = true; start() }
    }

    private fun reportCaptureFailure(message: String, cause: Throwable? = null) {
        lastCaptureError = message
        FileLogger.e(TAG, message, cause)
    }

    private fun captureLoop(
        generation: Long,
        request: Long,
        singleFrame: Boolean,
        oneExposure: Boolean,
        continuous16: Boolean,
        callback: FrameCallback
    ) {
        val roi = currentRoi
        val format = currentPixelFormat
        val mode = if (singleFrame) "single" else "live"
        var fallbackToSingleFrame = false
        try {
            if (!captureGeneration.isActive(generation)) return
            val frameBytes = roi.width.toLong() * roi.height * format.bytesPerPixel
            val sdkBytes = QhyccdJni.getMemLength()
            check(sdkBytes > 0 && frameBytes in 1..Int.MAX_VALUE.toLong()) {
                "Invalid QHY buffer size: sdkBytes=$sdkBytes frameBytes=$frameBytes"
            }
            val capacity = maxOf(sdkBytes, frameBytes.toInt())
            val usbLink = usbConnection?.fileDescriptor?.let(QhyccdJni::getUsbLinkSpeed) ?: "unknown"
            FileLogger.i(TAG, "Capture loop: mode=$mode ${roi.width}x${roi.height} fmt=$format " +
                "frameBytes=$frameBytes nativeBytes=$capacity usbLink=$usbLink")
            QhyccdJni.withFrameBuffer(capacity) { buffer ->
                readFrames(generation, singleFrame, oneExposure, callback, buffer)
            }
        } catch (_: InterruptedException) {
            // A stop can interrupt the wait between SDK reads.
        } catch (oom: OutOfMemoryError) {
            synchronized(largeFrameSlot) { leasedLargeFrame?.let { releaseLargeFrame(it, reuse = false) } }
            bufferPool.clear()
            reportCaptureFailure("Insufficient memory for QHY $mode capture: ${roi.width}x${roi.height} $format", oom)
        } catch (e: Exception) {
            if (e is Continuous16FrameException) {
                continuous16RejectedSignature = continuous16Signature()
                fallbackToSingleFrame = true
                fallbackAfterContinuous16Failure(e)
            }
            reportCaptureFailure("QHY $mode capture failed: ${e.message}", e)
        } finally {
            // On an allocation or readout failure the SDK may still be streaming.
            val generationActive = captureGeneration.isActive(generation)
            val mayFallback = qhyShouldFallbackAfterContinuous16Failure(
                continuous16Attempt = continuous16,
                continuous16Failure = fallbackToSingleFrame
            ) && synchronized(this) {
                captureIntent.get() == request && generationActive
            }
            if (generationActive) stopCapture(cancelIntent = false)
            if (mayFallback) scheduleSingleFrameFallback(request, callback)
        }
    }

    private class Continuous16FrameException(message: String) : IllegalStateException(message)

    private fun continuous16Signature(): String =
        "$currentNativeReadoutModeId|$currentPixelFormat|$currentRoi|$currentBin|$includeOverscan"

    private fun fallbackAfterContinuous16Failure(error: Continuous16FrameException) {
        FileLogger.w(
            TAG,
            "Continuous 16-bit acquisition rejected; single-frame fallback is pending: ${error.message}"
        )
    }

    private fun scheduleSingleFrameFallback(request: Long, callback: FrameCallback) {
        val failedThread = captureThread
        Thread({
            if (failedThread !== Thread.currentThread()) failedThread?.join(5_000)
            synchronized(this) {
                if (captureThread === failedThread && failedThread?.isAlive != true) captureThread = null
                if (_isOpen.value && !_isCapturing.value && captureIntent.get() == request) {
                    FileLogger.i(TAG, "Starting single-frame fallback after unsupported continuous 16-bit preview")
                    startAcquisition(callback)
                }
            }
        }, "QHY-SingleFrame-Fallback").apply { isDaemon = true; start() }
    }

    private fun readFrames(generation: Long, singleFrame: Boolean, oneExposure: Boolean, callback: FrameCallback, buffer: ByteBuffer) {
        val info = IntArray(4)
        val continuous16 = !singleFrame && supportsSingleExposure
        val startup = if (singleFrame) null else CaptureStartupBarrier()
        val readOperation = if (singleFrame) "GetSingleFrame" else "GetLiveFrame"
        var nextWarningNs = System.nanoTime()
        var lastValidFrameNs = nextWarningNs
        var timing = CaptureTiming(nextWarningNs)
        var failures = 0L
        var firstFrame = true
        while (captureGeneration.isActive(generation) && !Thread.currentThread().isInterrupted) {
            var attemptNs = System.nanoTime()
            if (attemptNs - timing.startNs >= 5_000_000_000L) {
                logCaptureTiming(timing, attemptNs, readOperation)
                attemptNs = System.nanoTime()
                timing = CaptureTiming(attemptNs)
            }
            var readStartNs = attemptNs
            var operation = readOperation
            var ret = QhyccdJni.QHYCCD_SUCCESS
            if (singleFrame) {
                // Cancellation must not race a new exposure after stop.
                ret = synchronized(singleExposureStartLock) {
                    if (!captureGeneration.isActive(generation)) return
                    QhyccdJni.expSingleFrame()
                }
                readStartNs = System.nanoTime()
                if (ret != QhyccdJni.QHYCCD_SUCCESS && ret != QhyccdJni.QHYCCD_READ_DIRECTLY) {
                    operation = "ExpSingleFrame"
                }
            }
            if (ret == QhyccdJni.QHYCCD_SUCCESS || ret == QhyccdJni.QHYCCD_READ_DIRECTLY) {
                ret = QhyccdJni.readFrame(singleFrame, buffer, info)
            }
            val readEndNs = System.nanoTime()
            timing.exposureStartNs += readStartNs - attemptNs
            timing.sdkReadNs += readEndNs - readStartNs
            if (!captureGeneration.isActive(generation)) return
            if (ret != QhyccdJni.QHYCCD_SUCCESS) {
                check(!oneExposure) { "$operation failed: $ret" }
                if (continuous16 && readEndNs - lastValidFrameNs > 12_000_000_000L) {
                    throw Continuous16FrameException("No valid ${cameraInfo?.name} continuous frame in 12 seconds")
                }
                failures++
                timing.retries++
                if (readEndNs - nextWarningNs >= 0) {
                    val message = "$operation ret=$ret consecutiveFailures=$failures exposureUs=${currentExposureUs.toLong()}"
                    lastCaptureError = message
                    FileLogger.w(TAG, message)
                    nextWarningNs = readEndNs + 5_000_000_000L
                }
                Thread.sleep(if (singleFrame) 100L else 1L)
                timing.retryNs += System.nanoTime() - readEndNs
                continue
            }

            val (width, height, bits, channels) = info
            if (continuous16) {
                val roi = currentRoi
                val received = resolvePixelFormat(bits, channels)
                if (bits != 16 || channels != 1 || width != roi.width || height != roi.height ||
                    received != currentPixelFormat) {
                    throw Continuous16FrameException(
                        "${cameraInfo?.name} continuous mode expected ${roi.width}x${roi.height} " +
                            "$currentPixelFormat, got ${width}x$height bits=$bits ch=$channels fmt=$received")
                }
            }
            check(bits in 8..16 && (channels == 1 || channels == 3)) {
                "Unsupported QHY frame: ${width}x$height bits=$bits channels=$channels"
            }
            check((bits > 8) == currentPixelFormat.isHighBit) {
                "QHY frame depth is $bits bits with ${currentPixelFormat.nativeBits}-bit transfer selected " +
                    "(readout=$currentNativeReadoutModeId)"
            }
            if (oneExposure) {
                val roi = currentRoi
                val received = resolvePixelFormat(bits, channels)
                check(bits == 16 && channels == 1 && width == roi.width && height == roi.height &&
                    received == currentPixelFormat) {
                    "${cameraInfo?.name} single exposure returned unexpected geometry or depth: ${width}x$height bits=$bits ch=$channels"
                }
            }
            val format = resolvePixelFormat(bits, channels)
            val largeFrame = width.toLong() * height * format.bytesPerPixel > MAX_RETAINED_FRAME_BYTES
            val leaseStartNs = System.nanoTime()
            if (largeFrame) largeFrameSlot.acquire()
            val copyStartNs = System.nanoTime()
            val pixels = try {
                copyQhyFrame(buffer, width, height, format, bufferPool)
            } catch (failure: Throwable) {
                if (largeFrame) largeFrameSlot.release()
                throw failure
            }
            val copyEndNs = System.nanoTime()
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
            frameCacheIoNs = 0L
            val callbackStartNs = System.nanoTime()
            try {
                callback.onFrame(frame)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Frame callback error", e)
                // Ownership is uncertain after a throwing consumer. Retire this array.
                if (largeFrame) releaseLargeFrame(pixels, reuse = false)
            }
            val callbackEndNs = System.nanoTime()
            lastValidFrameNs = callbackEndNs
            timing.frames++
            timing.leaseNs += copyStartNs - leaseStartNs
            timing.copyNs += copyEndNs - copyStartNs
            timing.callbackNs += callbackEndNs - callbackStartNs
            if (frameCacheIoNs > 0) {
                timing.cacheIoCalls++
                timing.cacheNs += frameCacheIoNs
            }
            if (oneExposure) return
        }
    }

    internal fun recordFrameCacheIo(elapsedNs: Long) {
        frameCacheIoNs = elapsedNs
    }

    private fun logCaptureTiming(timing: CaptureTiming, nowNs: Long, operation: String) {
        val windowNs = nowNs - timing.startNs
        val roi = currentRoi
        val fps = timing.frames * 1_000_000_000.0 / windowNs
        FileLogger.i(TAG, "QHY cadence: $operation roi=${roi.x},${roi.y},${roi.width}x${roi.height} " +
            "format=$currentPixelFormat readout=$currentNativeReadoutModeId bin=$currentBin " +
            "exposureUs=${currentExposureUs.toLong()} traffic=$currentUsbBandwidth " +
            "windowMs=${windowNs / 1_000_000} frames=${timing.frames} fps=${round(fps * 100) / 100} " +
            "retries=${timing.retries} cacheIoCalls=${timing.cacheIoCalls} " +
            "totalMs(expStart=${timing.exposureStartNs / 1_000_000} sdkRead=${timing.sdkReadNs / 1_000_000} " +
            "retry=${timing.retryNs / 1_000_000} lease=${timing.leaseNs / 1_000_000} " +
            "copy=${timing.copyNs / 1_000_000} callback=${timing.callbackNs / 1_000_000} " +
            "cacheIoWithinCallback=${timing.cacheNs / 1_000_000})")
    }

    private class CaptureTiming(val startNs: Long) {
        var frames = 0
        var retries = 0
        var cacheIoCalls = 0
        var exposureStartNs = 0L
        var sdkReadNs = 0L
        var retryNs = 0L
        var leaseNs = 0L
        var copyNs = 0L
        var callbackNs = 0L
        var cacheNs = 0L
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

    override fun stopCapture() = stopCapture(cancelIntent = true)

    private fun stopCapture(cancelIntent: Boolean) {
        if (cancelIntent) captureIntent.incrementAndGet()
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

    @Synchronized internal fun setReadoutAndPixelFormat(
        id: String?, format: PixelFormat?, overscan: Boolean = includeOverscan
    ): Boolean {
        val requestedMode = id ?: currentNativeReadoutModeId
        val mode = requestedMode.toIntOrNull() ?: return false
        if (id != null && supportedNativeReadoutModes.none { it.id == id }) return false
        if (format != null && format !in supportedPixelFormats) return false
        return changeReadout(mode, format ?: currentPixelFormat, overscan)
    }

    private fun changeReadout(mode: Int, format: PixelFormat, overscan: Boolean,
                              single: Boolean = format.isHighBit): Boolean {
        if (!_isOpen.value || !captureConfigurationValid) return false
        val previousMode = currentNativeReadoutModeId.toInt()
        val previousFormat = currentPixelFormat
        val previousOverscan = includeOverscan
        val previousSingle = useSingleFrameMode
        if (mode == previousMode && format == previousFormat && overscan == previousOverscan && single == previousSingle) return true
        val callback = frameCallback
        if (_isCapturing.value) stopCapture()
        if (captureThread?.isAlive == true || captureStopFailed) return false
        captureGeneration.invalidateScience()

        val settings = ReadoutSettings(currentRoi, binnedCaptureArea,
            currentBin, currentExposureUs, currentGain, currentOffset.takeIf { offsetSupported }, currentUsbBandwidth)
        val needsInit = mode != previousMode || single != previousSingle
        if (needsInit) cooling.pause()
        val applied = try {
            val changed = runCatching {
                if (needsInit) configureReadout(mode, single, format, overscan, settings, allowUsbReset = single != previousSingle)
                else (format == previousFormat || applyTransferBit(format.nativeBits)) && applyOverscan(overscan)
            }.onFailure { FileLogger.e(TAG, "QHY readout change failed", it) }.getOrDefault(false)

            if (changed) {
                currentPixelFormat = format
            } else {
                captureConfigurationValid = runCatching {
                    if (needsInit) configureReadout(previousMode, previousSingle, previousFormat, previousOverscan,
                        settings, allowUsbReset = single != previousSingle)
                    else (format == previousFormat || applyTransferBit(previousFormat.nativeBits)) &&
                        (overscan == previousOverscan || applyRoi(settings.roi, settings.area))
                }.getOrDefault(false)
                FileLogger.e(TAG, "QHY readout change rejected: mode=$mode format=$format restored=$captureConfigurationValid")
            }
            changed
        } finally {
            if (needsInit && _isOpen.value) cooling.resume()
        }
        if (captureConfigurationValid && callback != null) startCapture(callback)
        return applied
    }

    private data class ReadoutSettings(
        val roi: Roi,
        val area: Roi,
        val bin: Int,
        val exposureUs: Float,
        val gain: Float,
        val offset: Float?,
        val usbBandwidth: Int?
    )

    private fun configureReadout(mode: Int, singleFrame: Boolean, format: PixelFormat, overscan: Boolean,
                                 settings: ReadoutSettings, allowUsbReset: Boolean): Boolean {
        val cameraId = savedCameraId ?: return false
        val bits = format.nativeBits
        if ((!_isOpen.value || !initSdkMode(singleFrame, mode)) &&
            (!allowUsbReset || !reopenWithUsbReset(cameraId, singleFrame, bits, mode))) return false
        if (QhyccdJni.setBinMode(1, 1) != QhyccdJni.QHYCCD_SUCCESS) return false
        val chip = QhyccdJni.getChipInfo() ?: return false
        val bins = probeSupportedBins()
        val bin = settings.bin.takeIf { it in bins } ?: 1
        val full = Roi(0, 0, chip[0], chip[1])
        val effective = readEffectiveArea(full)
        if (bin != 1 && QhyccdJni.setBinMode(bin, bin) != QhyccdJni.QHYCCD_SUCCESS) return false
        val area = qhyBinnedArea(effective?.takeUnless { overscan } ?: full, bin)
        val roi = qhyReadoutRoi(settings.roi, settings.area, area, bin == settings.bin)

        if (!applyTransferBit(bits) || !applyRoi(roi, area)) return false
        QhyccdJni.setDebayerOnOff(false)

        fullArea = full
        effectiveArea = effective
        includeOverscan = overscan
        supportedHardwareBins = bins
        currentBin = bin
        binningStateValid = true
        updateRoi(roi, area)
        updateCaptureAreaInfo()
        initPixelFormats(bits)
        cameraInfo = cameraInfo?.copy(
            maxBitDepth = supportedPixelFormats.maxOf(PixelFormat::nativeBits),
            pixelSizeUm = (chip[3] / 1000.0f).takeIf { it > 0f } ?: cameraInfo?.pixelSizeUm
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
        refreshStreamCapabilities()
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

    private fun readEffectiveArea(full: Roi): Roi? {
        val effective = qhyEffectiveArea(full, QhyccdJni.getEffectiveArea(), savedCameraId.orEmpty())
        FileLogger.i(TAG, "QHY sensor area: full=$full effective=$effective")
        return effective
    }

    private fun applyRoi(roi: Roi, area: Roi): Boolean =
        QhyccdJni.setResolution(area.x + roi.x, area.y + roi.y, roi.width, roi.height) == QhyccdJni.QHYCCD_SUCCESS

    private fun updateRoi(roi: Roi, area: Roi) {
        currentRoi = roi
        cropInfo = CropInfo(area.x + roi.x, area.y + roi.y, roi.width, roi.height)
    }

    private fun updateCaptureAreaInfo() {
        val area = binnedCaptureArea
        val imagingArea = effectiveArea ?: fullArea
        cameraInfo = cameraInfo?.copy(
            sensorWidth = area.width * currentBin,
            sensorHeight = area.height * currentBin,
            opticalCenterOffsetX = imagingArea.x + imagingArea.width / 2.0 - (area.x + area.width / 2.0) * currentBin,
            opticalCenterOffsetY = imagingArea.y + imagingArea.height / 2.0 - (area.y + area.height / 2.0) * currentBin
        )
    }

    private fun applyOverscan(enabled: Boolean): Boolean {
        if (enabled == includeOverscan) return true
        val previousArea = binnedCaptureArea
        val area = qhyBinnedArea(effectiveArea?.takeUnless { enabled } ?: fullArea, currentBin)
        val roi = qhyReadoutRoi(currentRoi, previousArea, area, sameBin = true)
        if (area != previousArea && !applyRoi(roi, area)) return false
        includeOverscan = enabled
        updateRoi(roi, area)
        updateCaptureAreaInfo()
        FileLogger.i(TAG, "QHY include overscan=$enabled roi=$cropInfo")
        return true
    }

    @Synchronized override fun setRoi(roi: Roi) {
        captureGeneration.invalidateScience()
        try {
            val area = binnedCaptureArea
            val maxW = area.width
            val maxH = area.height
            val x = roi.x.coerceIn(0, (maxW - roiMinWidth).coerceAtLeast(0))
            val y = roi.y.coerceIn(0, (maxH - roiMinHeight).coerceAtLeast(0))
            val w = roi.width.coerceIn(roiMinWidth, maxW - x)
            val h = roi.height.coerceIn(roiMinHeight, maxH - y)

            val wasCapturing = _isCapturing.value
            val cb = frameCallback
            if (wasCapturing) stopCapture()
            if (captureThread?.isAlive == true || captureStopFailed) return

            Log.i(TAG, "setRoi: ${x},${y} ${w}x${h} bin=$currentBin")
            val requested = Roi(x, y, w, h)
            if (!applyRoi(requested, area)) return
            updateRoi(requested, area)

            if (wasCapturing && cb != null) startCapture(cb)
        } catch (e: Throwable) {
            Log.e(TAG, "setRoi failed", e)
        }
    }

    @Synchronized override fun resetRoi() {
        setRoi(fullFrameRoi)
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
        val previousArea = binnedCaptureArea
        val applied = try {
            check(QhyccdJni.setBinMode(b, b) == QhyccdJni.QHYCCD_SUCCESS) { "Camera bin mode rejected" }
            val area = qhyBinnedArea(captureArea, b)
            val roi = Roi(0, 0, area.width, area.height)
            check(applyRoi(roi, area)) { "Binned ROI rejected" }
            currentBin = b
            binningStateValid = true
            updateRoi(roi, area)
            updateCaptureAreaInfo()
            FileLogger.i(TAG, "Bin -> $b, roi=$cropInfo")
            true
        } catch (e: Throwable) {
            Log.e(TAG, "setHardwareBin($b) failed", e)
            val restored = runCatching {
                check(QhyccdJni.setBinMode(previous, previous) == QhyccdJni.QHYCCD_SUCCESS)
                check(applyRoi(previousRoi, previousArea))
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

internal fun qhyCanAttemptContinuous16Preview(
    format: PixelFormat,
    liveVideoAvailable: Boolean,
    requireVerifiedFrames: Boolean,
    previouslyRejected: Boolean,
    longExposure: Boolean,
    exposureUs: Float,
    includesOverscan: Boolean,
    bin: Int
): Boolean =
    format.nativeBits == 16 &&
        !format.isRgb &&
        liveVideoAvailable &&
        !requireVerifiedFrames &&
        !previouslyRejected &&
        !longExposure &&
        exposureUs.isFinite() &&
        exposureUs in 0f..QhyCamera.LIVE16_MAX_EXPOSURE_US &&
        !includesOverscan &&
        bin == 1

internal fun qhyShouldFallbackAfterContinuous16Failure(
    continuous16Attempt: Boolean,
    continuous16Failure: Boolean
): Boolean = continuous16Attempt && continuous16Failure

/** A full-frame ROI follows the new sensor size. A custom ROI keeps its position when it fits. */
internal fun qhyReadoutRoi(roi: Roi, previousArea: Roi, area: Roi, sameBin: Boolean): Roi {
    val full = Roi(0, 0, area.width, area.height)
    if (!sameBin || roi == Roi(0, 0, previousArea.width, previousArea.height)) return full
    val translated = roi.copy(x = roi.x + previousArea.x - area.x, y = roi.y + previousArea.y - area.y)
    return translated.takeIf { it.x in 0..(area.width - it.width) && it.y in 0..(area.height - it.height) } ?: full
}

internal fun qhyEffectiveArea(full: Roi, reported: IntArray?, cameraId: String): Roi? {
    if (reported?.size == 4) {
        val (x, y, width, height) = reported
        if (width in 8..full.width && height in 8..full.height &&
            x in 0..(full.width - width) && y in 0..(full.height - height)) {
            val area = Roi(x, y, width, height)
            if (area != full) return area
        }
    }
    // The bundled SDK's QHY600 1×1 bin path sets the effective origin to (24, 0).
    return Roi(24, 0, 9576, 6388).takeIf {
        full == Roi(0, 0, 9600, 6422) && cameraId.startsWith("QHY600", ignoreCase = true)
    }
}

internal fun qhyBinnedArea(area: Roi, bin: Int): Roi {
    // Keep only bins whose entire footprint lies inside the selected area.
    val x = (area.x + bin - 1) / bin
    val y = (area.y + bin - 1) / bin
    return Roi(x, y, (area.x + area.width) / bin - x, (area.y + area.height) / bin - y)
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
