package com.indigo.mobileobservatory.mount

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.indigo.mobileobservatory.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.indigo.mobileobservatory.util.FileLogger

/** Owns mount state, transport lifecycle, permissions, and mutually exclusive motion. */
class MountModule(
    private val application: Application,
    private val scope: CoroutineScope
) {
    internal companion object {
        const val ACTION_MOUNT_USB_PERMISSION = "com.indigo.mobileobservatory.MOUNT_USB_PERMISSION"
        const val DEFAULT_TCP_HOST = "10.10.100.254"
        const val DEFAULT_TCP_PORT = 8899
        const val DEFAULT_SYNSCAN_HOST = "192.168.4.1"
        const val DEFAULT_SYNSCAN_PORT = 11880
        const val MOTION_STABLE_TOLERANCE_DEG = GotoArrival.MOTION_STABLE_DEG
        const val MOTION_STABLE_SAMPLES = GotoArrival.MOTION_STABLE_SAMPLES
        const val TAG = "MountModule"

        internal fun migratedSynScanEndpoint(host: String, port: Int): Pair<String, Int> {
            return if (host == "127.0.0.1" && port == 11882) {
                DEFAULT_SYNSCAN_HOST to DEFAULT_SYNSCAN_PORT
            } else {
                host to port
            }
        }

        /**
         * Legacy builds defaulted the iOptron TCP endpoint to an address that the
         * HAEc/HAEc2 built-in Wi-Fi module never serves. Move those users onto the
         * documented iOptron Wi-Fi endpoint so the TCP transport can reach HAE29C.
         */
        internal fun migratedTcpEndpoint(host: String, port: Int): Pair<String, Int> {
            return if (host == "192.168.0.1" && port == 9998) {
                DEFAULT_TCP_HOST to DEFAULT_TCP_PORT
            } else {
                host to port
            }
        }
    }

    private val prefs = application.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
    private val controller = Lx200MountController()
    val mountAccessMode = controller.accessMode
    val pointingCapabilities = controller.pointingCapabilities
    val modelRevision = controller.modelRevision
    val axisObservation = controller.axisObservation
    init {
        controller.setAccessMode(runCatching {
            MountAccessMode.valueOf(prefs.getString("mount_access_mode", MountAccessMode.READ_WRITE.name) ?: MountAccessMode.READ_WRITE.name)
        }.getOrDefault(MountAccessMode.READ_WRITE))
    }
    private val motionRunner = MountMotionRunner(scope) {
        controller.abortMotion()
        refreshMountTracking()
    }
    val motionState: StateFlow<MountMotionState> = motionRunner.state

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()
    private val _mountConnectionState = MutableStateFlow<MountConnectionState>(MountConnectionState.Disconnected)
    val mountConnectionState: StateFlow<MountConnectionState> = _mountConnectionState.asStateFlow()

    private val tcpEndpoint = migratedTcpEndpoint(
        prefs.getString("mount_lx200_host", DEFAULT_TCP_HOST) ?: DEFAULT_TCP_HOST,
        prefs.getInt("mount_lx200_port", DEFAULT_TCP_PORT)
    )

    private val _mountHost = MutableStateFlow(tcpEndpoint.first)
    val mountHost: StateFlow<String> = _mountHost.asStateFlow()

    private val _mountPort = MutableStateFlow(tcpEndpoint.second.toString())
    val mountPort: StateFlow<String> = _mountPort.asStateFlow()

    private val synScanEndpoint = migratedSynScanEndpoint(
        prefs.getString("synscan_host", DEFAULT_SYNSCAN_HOST) ?: DEFAULT_SYNSCAN_HOST,
        prefs.getInt("synscan_port", DEFAULT_SYNSCAN_PORT)
    )
    private val _synScanHost = MutableStateFlow(synScanEndpoint.first)
    val synScanHost: StateFlow<String> = _synScanHost.asStateFlow()

    private val _synScanPort = MutableStateFlow(synScanEndpoint.second.toString())
    val synScanPort: StateFlow<String> = _synScanPort.asStateFlow()

    private val _skyWatcherMountMode = MutableStateFlow(
        runCatching {
            SkyWatcherMountMode.valueOf(
                prefs.getString("skywatcher_mount_mode", SkyWatcherMountMode.EQUATORIAL.name)
                    ?: SkyWatcherMountMode.EQUATORIAL.name
            )
        }.getOrDefault(SkyWatcherMountMode.EQUATORIAL)
    )
    val skyWatcherMountMode: StateFlow<SkyWatcherMountMode> = _skyWatcherMountMode.asStateFlow()

    private val _mountTransport = MutableStateFlow(
        runCatching { MountTransportType.valueOf(prefs.getString("mount_transport", MountTransportType.TCP.name) ?: MountTransportType.TCP.name) }
            .getOrDefault(MountTransportType.TCP)
    )
    val mountTransport: StateFlow<MountTransportType> = _mountTransport.asStateFlow()

    private val _mountUsbDevices = MutableStateFlow<List<MountUsbDevice>>(emptyList())
    val mountUsbDevices: StateFlow<List<MountUsbDevice>> = _mountUsbDevices.asStateFlow()

    private val _mountUsbDeviceId = MutableStateFlow(prefs.getInt("mount_usb_device_id", -1))
    val mountUsbDeviceId: StateFlow<Int> = _mountUsbDeviceId.asStateFlow()

    /** USB serial currently held by a live mount connection; null when mount uses another transport or is disconnected. */
    private val _activeUsbMountDeviceId = MutableStateFlow<Int?>(null)
    val activeUsbMountDeviceId: StateFlow<Int?> = _activeUsbMountDeviceId.asStateFlow()

    private val _mountBaudRate = MutableStateFlow(prefs.getInt("mount_usb_baud", 9600).toString())
    val mountBaudRate: StateFlow<String> = _mountBaudRate.asStateFlow()

    private val _mountBluetoothDevices =
        MutableStateFlow<List<MountBluetoothDevice>>(emptyList())
    val mountBluetoothDevices: StateFlow<List<MountBluetoothDevice>> =
        _mountBluetoothDevices.asStateFlow()

    private val _mountBluetoothAddress =
        MutableStateFlow(prefs.getString("mount_bluetooth_address", "") ?: "")
    val mountBluetoothAddress: StateFlow<String> = _mountBluetoothAddress.asStateFlow()

    private val _mountProtocol = MutableStateFlow(
        runCatching {
            MountProtocolType.valueOf(
                prefs.getString("mount_protocol", MountProtocolType.AUTO.name)
                    ?: MountProtocolType.AUTO.name
            )
        }.getOrDefault(MountProtocolType.AUTO)
    )
    val mountProtocol: StateFlow<MountProtocolType> = _mountProtocol.asStateFlow()

    private val _mountDetectedInfo = MutableStateFlow("")
    val mountDetectedInfo: StateFlow<String> = _mountDetectedInfo.asStateFlow()

    private val _mountCoordinates = MutableStateFlow<MountCoordinates?>(null)
    val mountCoordinates: StateFlow<MountCoordinates?> = _mountCoordinates.asStateFlow()

    private val _mountSite = MutableStateFlow<MountSite?>(null)
    val mountSite: StateFlow<MountSite?> = _mountSite.asStateFlow()

    private val _mountTime = MutableStateFlow<MountTime?>(null)
    val mountTime: StateFlow<MountTime?> = _mountTime.asStateFlow()

    private val _mountBusy = MutableStateFlow(false)
    val mountBusy: StateFlow<Boolean> = _mountBusy.asStateFlow()

    /** Protocol sync is available for LX200/OnStep/iOptron and SynScan motor/Wi‑Fi, not USB handset. */
    val supportsSync: Boolean
        get() = controller.isConnected && controller.supportsSync

    val supportsTimeSync: Boolean
        get() = controller.isConnected && controller.supportsTimeSync

    private val _mountConnectionMessage = MutableStateFlow("")
    val mountConnectionMessage: StateFlow<String> = _mountConnectionMessage.asStateFlow()

    private val _mountMoveStatus = MutableStateFlow("")
    val mountMoveStatus: StateFlow<String> = _mountMoveStatus.asStateFlow()

    private val _mountSlewRate = MutableStateFlow(
        MountSlewRate.fromStoredName(prefs.getString("mount_slew_rate", MountSlewRate.DEFAULT.name))
    )
    val mountSlewRate: StateFlow<MountSlewRate> = _mountSlewRate.asStateFlow()

    private val _mountTrackingRate = MutableStateFlow<MountTrackingRate?>(null)
    val mountTrackingRate: StateFlow<MountTrackingRate?> = _mountTrackingRate.asStateFlow()

    private val _mountTrackingEnabled = MutableStateFlow<Boolean?>(null)
    val mountTrackingEnabled: StateFlow<Boolean?> = _mountTrackingEnabled.asStateFlow()
    private val trackingLock = Mutex()
    @Volatile private var trackingStartedByApplication = false
    private var requestedTrackingRate = MountTrackingRate.SIDEREAL

    private val _precisionGotoProgress = MutableStateFlow(PrecisionGotoProgress())
    val precisionGotoProgress: StateFlow<PrecisionGotoProgress> = _precisionGotoProgress.asStateFlow()
    private val _fieldSyncFields = MutableStateFlow<FieldMountSyncFields?>(null)
    val fieldSyncFields = _fieldSyncFields.asStateFlow()

    @Volatile private var pendingMountUsbConnect = false
    private var mountCoordinatePollingJob: kotlinx.coroutines.Job? = null
    private var mountConnectJob: kotlinx.coroutines.Job? = null
    private val transportLock = Mutex()
    private var mountConnectionGeneration = 0L

    private val mountUsbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_MOUNT_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted) {
                scanMountUsbDevices()
                if (pendingMountUsbConnect) {
                    pendingMountUsbConnect = false
                    connectMount()
                }
            } else {
                pendingMountUsbConnect = false
                _mountBusy.value = false
                _mountConnectionState.value = MountConnectionState.Error("Mount USB permission denied. Tap Connect again and allow USB access.")
                _statusMessage.value = "Mount USB permission denied"
            }
        }
    }


    fun setMountHost(host: String) {
        _mountHost.value = host
    }

    fun setMountPort(port: String) {
        _mountPort.value = port.filter { it.isDigit() }.take(5)
    }

    fun setSynScanHost(host: String) {
        _synScanHost.value = host
    }

    fun setSynScanPort(port: String) {
        _synScanPort.value = port.filter { it.isDigit() }.take(5)
    }

    fun setSkyWatcherMountMode(mode: SkyWatcherMountMode) {
        if (controller.isConnected && mode != _skyWatcherMountMode.value) {
            _statusMessage.value = "Reconnect the mount before changing its coordinate mode."
            return
        }
        _skyWatcherMountMode.value = mode
        prefs.edit().putString("skywatcher_mount_mode", mode.name).apply()
    }

    fun setMountAccessMode(mode: MountAccessMode) {
        if (mode == mountAccessMode.value) return
        controller.setAccessMode(mode) // Immediately deny all subsequent device writes.
        prefs.edit().putString("mount_access_mode", mode.name).apply()
        if (mode == MountAccessMode.READ_ONLY) {
            scope.launch {
                motionRunner.stop()
                if (controller.isConnected) {
                    trackingLock.withLock {
                        if (trackingStartedByApplication) {
                            runCatching { controller.stopTrackingForSafety() }
                                .onFailure { _statusMessage.value = "Read-only. Tracking stop was not confirmed: ${it.message}" }
                        }
                        readMountTrackingLocked()
                    }
                }
                _mountBusy.value = false
            }
        }
    }

    fun setMountLocalSite(latitudeDeg: Double, longitudeDeg: Double) {
        if (!controller.isConnected || !pointingCapabilities.value.siteUsesLocalConfiguration) return
        scope.launch {
            try {
                val site = MountSite(latitudeDeg, longitudeDeg)
                controller.setLocalSiteConfiguration(site)
                _mountSite.value = site
                _statusMessage.value = "Application site configuration updated; no location command sent to the mount."
                refreshMountCoordinatesAfterCommand()
            } catch (error: Throwable) { _statusMessage.value = "Application site configuration failed: ${error.message}" }
        }
    }

    fun setMountTransport(type: MountTransportType) {
        _mountTransport.value = type
        prefs.edit().putString("mount_transport", type.name).apply()
    }

    fun setMountProtocol(type: MountProtocolType) {
        _mountProtocol.value = type
        prefs.edit().putString("mount_protocol", type.name).apply()
    }

    fun setMountUsbDevice(deviceId: Int) {
        _mountUsbDeviceId.value = deviceId
        prefs.edit().putInt("mount_usb_device_id", deviceId).apply()
    }

    fun setMountBaudRate(baudRate: String) {
        _mountBaudRate.value = baudRate.filter { it.isDigit() }.take(7)
    }

    fun setMountBluetoothDevice(address: String) {
        _mountBluetoothAddress.value = address
        prefs.edit().putString("mount_bluetooth_address", address).apply()
    }

    fun scanMountUsbDevices() {
        val context = application
        val devices = runCatching { Lx200MountController.listUsbDevices(context) }
            .onFailure { FileLogger.e(TAG, "USB serial scan failed", it) }
            .getOrDefault(emptyList())
        _mountUsbDevices.value = devices
        if (devices.isNotEmpty() && devices.none { it.deviceId == _mountUsbDeviceId.value }) {
            setMountUsbDevice(devices.first().deviceId)
        }
    }

    fun scanMountBluetoothDevices() {
        val context = application
        val devices = runCatching {
            Lx200MountController.listBluetoothDevices(context)
        }.onFailure {
            _mountConnectionState.value =
                MountConnectionState.Error(it.message ?: "Bluetooth scan failed")
        }.getOrDefault(emptyList())
        _mountBluetoothDevices.value = devices
        if (devices.isNotEmpty() &&
            devices.none { it.address == _mountBluetoothAddress.value }) {
            setMountBluetoothDevice(devices.first().address)
        }
    }

    fun connectMount() {
        if (controller.virtualSession != null) { _statusMessage.value = "Exit virtual observation before connecting hardware"; return }
        resetMountTracking()
        when (_mountTransport.value) {
            MountTransportType.USB_SERIAL -> {
                connectUsbMount()
                return
            }
            MountTransportType.BLUETOOTH -> {
                connectBluetoothMount()
                return
            }
            MountTransportType.SYNSCAN_WIFI -> {
                connectSynScanWifiMount()
                return
            }
            MountTransportType.TCP -> Unit
        }
        val host = _mountHost.value.trim()
        val port = _mountPort.value.toIntOrNull() ?: DEFAULT_TCP_PORT
        if (host.isBlank()) {
            _mountConnectionState.value = MountConnectionState.Error("Mount host is empty")
            return
        }
        scope.launch {
            transportLock.withLock {
            FileLogger.i(TAG, "connectTcp host=$host port=$port protocol=${_mountProtocol.value}")
            _mountBusy.value = true
            _mountConnectionState.value = MountConnectionState.Connecting
            try {
                prefs.edit()
                    .putString("mount_lx200_host", host)
                    .putInt("mount_lx200_port", port)
                    .apply()
                _activeUsbMountDeviceId.value = null
                val coordinates = controller.connect(
                    host,
                    port,
                    protocol = _mountProtocol.value
                )
                runCatching { controller.setMoveRate(_mountSlewRate.value) }
                _mountCoordinates.value = coordinates
                runCatching { controller.readSite() }
                    .onSuccess { _mountSite.value = it }
                val timeWarning = initializeMountTime()
                refreshMountTracking()
                _mountConnectionState.value = MountConnectionState.Connected
                startMountCoordinatePolling()
                updateDetectedMountInfo()
                _statusMessage.value = "Mount connected: ${coordinates.formatRa()} ${coordinates.formatDec()}" + timeWarning
            } catch (e: Throwable) {
                controller.disconnect()
                _activeUsbMountDeviceId.value = null
                _mountCoordinates.value = null
                _mountSite.value = null
                _mountTime.value = null
                _mountDetectedInfo.value = ""
                FileLogger.e(TAG, "connectTcp failed", e)
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount connection failed")
                _statusMessage.value = "Mount error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
            }
        }


    }

    private fun connectUsbMount() {
        scanMountUsbDevices()
        val devices = _mountUsbDevices.value
        if (devices.isEmpty()) {
            val attachedCount = runCatching {
                val usbManager = application.getSystemService(Context.USB_SERVICE) as UsbManager
                usbManager.deviceList.size
            }.getOrDefault(-1)
            FileLogger.w(
                TAG,
                "connectUsb found no serial device attachedUsbDevices=$attachedCount"
            )
            val message = if (attachedCount == 0) {
                "No USB device attached. Check the cable, OTG support and the mount power."
            } else {
                "No USB serial mount found among $attachedCount attached device(s)."
            }
            _mountConnectionState.value = MountConnectionState.Error(message)
            _statusMessage.value = "Mount error: no USB serial device"
            return
        }
        val selected = devices.firstOrNull { it.deviceId == _mountUsbDeviceId.value } ?: devices.first()
        val baudRate = _mountBaudRate.value.toIntOrNull() ?: 9600
        val context = application
        val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val usbDevice = usbManager.deviceList.values.firstOrNull { it.deviceId == selected.deviceId }
        if (usbDevice == null) {
            _mountConnectionState.value = MountConnectionState.Error("Selected USB mount is detached")
            _statusMessage.value = "Mount USB detached"
            return
        }
        if (!usbManager.hasPermission(usbDevice)) {
            pendingMountUsbConnect = true
            _mountBusy.value = true
            _mountConnectionState.value = MountConnectionState.Connecting
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val intent = PendingIntent.getBroadcast(
                context,
                selected.deviceId,
                Intent(ACTION_MOUNT_USB_PERMISSION).setPackage(context.packageName),
                flags
            )
            usbManager.requestPermission(usbDevice, intent)
            _statusMessage.value = "Requesting mount USB permission..."
            return
        }
        scope.launch {
            transportLock.withLock {
            FileLogger.i(
                TAG,
                "connectUsb id=${selected.deviceId} name=${selected.label} baud=$baudRate protocol=${_mountProtocol.value}"
            )
            _mountBusy.value = true
            _mountConnectionState.value = MountConnectionState.Connecting
            try {
                prefs.edit()
                    .putString("mount_transport", MountTransportType.USB_SERIAL.name)
                    .putInt("mount_usb_device_id", selected.deviceId)
                    .putInt("mount_usb_baud", baudRate)
                    .apply()
                _activeUsbMountDeviceId.value = null
                val coordinates = controller.connectUsb(
                    context,
                    selected.deviceId,
                    baudRate,
                    _mountProtocol.value
                )
                _activeUsbMountDeviceId.value = selected.deviceId
                runCatching { controller.setMoveRate(_mountSlewRate.value) }
                _mountCoordinates.value = coordinates
                runCatching { controller.readSite() }
                    .onSuccess { _mountSite.value = it }
                val timeWarning = initializeMountTime()
                refreshMountTracking()
                _mountConnectionState.value = MountConnectionState.Connected
                startMountCoordinatePolling()
                updateDetectedMountInfo()
                _statusMessage.value = "Mount connected USB: ${coordinates.formatRa()} ${coordinates.formatDec()}" + timeWarning
                FileLogger.i(TAG, "connectUsb ok ${_statusMessage.value} model=${controller.mountModel}")
            } catch (e: Throwable) {
                FileLogger.e(TAG, "connectUsb failed", e)
                controller.disconnect()
                _activeUsbMountDeviceId.value = null
                _mountCoordinates.value = null
                _mountSite.value = null
                _mountTime.value = null
                _mountDetectedInfo.value = ""
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount USB connection failed")
                _statusMessage.value = "Mount USB error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
            }
        }
    }

    private fun connectBluetoothMount() {
        scanMountBluetoothDevices()
        val address = _mountBluetoothAddress.value
        if (address.isBlank()) {
            _mountConnectionState.value = MountConnectionState.Error(
                "Pair the OnStep or iOptron Bluetooth module in Android settings first."
            )
            return
        }
        val context = application
        val generation = ++mountConnectionGeneration
        mountConnectJob?.cancel()
        controller.cancelPendingBluetoothConnection()
        mountConnectJob = scope.launch {
            transportLock.withLock {
            FileLogger.i(TAG, "connectBluetooth address=$address protocol=${_mountProtocol.value}")
            _mountBusy.value = true
            _mountConnectionState.value = MountConnectionState.Connecting
            _mountConnectionMessage.value = "\u6807\u51c6\u6a21\u5f0f\u8fde\u63a5\u4e2d"
            try {
                prefs.edit()
                    .putString("mount_transport", MountTransportType.BLUETOOTH.name)
                    .putString("mount_bluetooth_address", address)
                    .putString("mount_protocol", _mountProtocol.value.name)
                    .apply()
                _activeUsbMountDeviceId.value = null
                val coordinates = controller.connectBluetooth(
                    context,
                    address,
                    _mountProtocol.value
                ) { mode ->
                    if (generation == mountConnectionGeneration) {
                        _mountConnectionMessage.value = when (mode) {
                            RfcommMode.STANDARD ->
                                "\u6807\u51c6\u6a21\u5f0f\u8fde\u63a5\u4e2d"
                            RfcommMode.COMPATIBLE ->
                                "\u6b63\u5728\u5c1d\u8bd5\u517c\u5bb9\u6a21\u5f0f"
                        }
                    }
                }
                if (generation != mountConnectionGeneration) return@launch
                runCatching { controller.setMoveRate(_mountSlewRate.value) }
                _mountCoordinates.value = coordinates
                runCatching { controller.readSite() }
                    .onSuccess { _mountSite.value = it }
                val timeWarning = initializeMountTime()
                refreshMountTracking()
                _mountConnectionState.value = MountConnectionState.Connected
                startMountCoordinatePolling()
                _mountConnectionMessage.value = "\u84dd\u7259\u5df2\u8fde\u63a5"
                updateDetectedMountInfo()
                _statusMessage.value =
                    "Mount connected Bluetooth: ${coordinates.formatRa()} ${coordinates.formatDec()}" + timeWarning
            } catch (cancelled: CancellationException) {
                if (generation == mountConnectionGeneration) {
                    _mountConnectionState.value = MountConnectionState.Disconnected
                    _mountConnectionMessage.value = "\u5df2\u53d6\u6d88"
                    _statusMessage.value = _mountConnectionMessage.value
                }
                throw cancelled
            } catch (error: Throwable) {
                if (generation != mountConnectionGeneration) return@launch
                FileLogger.e(TAG, "connectBluetooth failed", error)
                controller.disconnect()
                _activeUsbMountDeviceId.value = null
                _mountCoordinates.value = null
                _mountSite.value = null
                _mountTime.value = null
                _mountDetectedInfo.value = ""
                val message = if (error is RfcommConnectionTimeoutException) {
                    "\u8fde\u63a5\u8d85\u65f6"
                } else {
                    error.message ?: "Mount Bluetooth connection failed"
                }
                _mountConnectionState.value = MountConnectionState.Error(message)
                _mountConnectionMessage.value = message
                _statusMessage.value = "Mount Bluetooth error: $message"
            } finally {
                if (generation == mountConnectionGeneration) {
                    _mountBusy.value = false
                    mountConnectJob = null
                }
            }
            }
        }
    }

    private fun connectSynScanWifiMount() {
        val host = _synScanHost.value.trim().ifBlank { DEFAULT_SYNSCAN_HOST }
        val port = _synScanPort.value.toIntOrNull() ?: DEFAULT_SYNSCAN_PORT
        val site = _mountSite.value ?: storedObservatorySite()
        scope.launch {
            transportLock.withLock {
            FileLogger.i(TAG, "connectSynScan host=$host port=$port")
            _mountBusy.value = true
            _mountConnectionState.value = MountConnectionState.Connecting
            try {
                prefs.edit()
                    .putString("mount_transport", MountTransportType.SYNSCAN_WIFI.name)
                    .putString("synscan_host", host)
                    .putInt("synscan_port", port)
                    .putString("mount_protocol", MountProtocolType.SKYWATCHER.name)
                    .putString("skywatcher_mount_mode", _skyWatcherMountMode.value.name)
                    .apply()
                _activeUsbMountDeviceId.value = null
                val coordinates = controller.connectSynScanWifi(
                    host = host,
                    port = port,
                    context = application,
                    site = site,
                    mode = _skyWatcherMountMode.value
                )
                _mountProtocol.value = MountProtocolType.SKYWATCHER
                runCatching { controller.setMoveRate(_mountSlewRate.value) }
                _mountCoordinates.value = coordinates
                runCatching { controller.readSite() }
                    .onSuccess { _mountSite.value = it }
                val timeWarning = initializeMountTime()
                refreshMountTracking()
                _mountConnectionState.value = MountConnectionState.Connected
                updateDetectedMountInfo()
                startMountCoordinatePolling()
                _statusMessage.value =
                    "Sky-Watcher connected: ${coordinates.formatRa()} ${coordinates.formatDec()}" + timeWarning
            } catch (e: Throwable) {
                FileLogger.e(TAG, "connectSynScan failed", e)
                controller.disconnect()
                _mountCoordinates.value = null
                _mountSite.value = null
                _mountTime.value = null
                _mountDetectedInfo.value = ""
                _mountConnectionState.value =
                    MountConnectionState.Error(e.message ?: "SynScan Wi-Fi failed")
                _statusMessage.value = "SynScan Wi-Fi error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
            }
        }
    }

    private fun storedObservatorySite(): MountSite? {
        if (!prefs.contains("polar_latitude_deg") || !prefs.contains("polar_longitude_deg")) {
            return null
        }
        return MountSite(
            latitudeDeg = prefs.getFloat("polar_latitude_deg", 0f).toDouble(),
            longitudeDeg = prefs.getFloat("polar_longitude_deg", 0f).toDouble()
        )
    }

    private fun updateDetectedMountInfo() {
        val protocol = when (controller.activeProtocol) {
            MountProtocolType.IOPTRON -> "iOptron V3"
            MountProtocolType.LX200_ONSTEP -> "LX200 / OnStep"
            MountProtocolType.SKYWATCHER -> "Sky-Watcher SynScan"
            MountProtocolType.AUTO -> "Auto"
        }
        _mountDetectedInfo.value =
            listOfNotNull(controller.mountModel, protocol).joinToString(" / ")
    }

    fun cancelMountConnection() {
        mountConnectionGeneration++
        mountConnectJob?.cancel()
        mountConnectJob = null
        controller.cancelPendingBluetoothConnection()
        resetMountTracking()
        _mountBusy.value = false
        _mountConnectionState.value = MountConnectionState.Disconnected
        _mountConnectionMessage.value = "\u5df2\u53d6\u6d88"
        _statusMessage.value = _mountConnectionMessage.value
    }

    fun disconnectMount() {
        if (mountConnectJob?.isActive == true) {
            cancelMountConnection()
            return
        }
        stopMountCoordinatePolling()
        scope.launch {
            transportLock.withLock {
            FileLogger.i(TAG, "disconnectMount")
            _mountBusy.value = true
            try {
                val motionStopped = motionRunner.stop()
                if (!motionStopped) runCatching { controller.abortMotion() }
                controller.disconnect()
            } finally {
                _activeUsbMountDeviceId.value = null
                _mountCoordinates.value = null
                _mountSite.value = null
                _mountTime.value = null
                _mountDetectedInfo.value = ""
                resetMountTracking()
                _mountConnectionState.value = MountConnectionState.Disconnected
                _mountBusy.value = false
                FileLogger.i(TAG, "disconnectMount done")
            }
            }
        }
    }

    private suspend fun initializeMountTime(): String {
        _mountTime.value = null
        return try {
            _mountTime.value = controller.initializeTimeFromPhone()
            FileLogger.i(TAG, "Mount clock initialized epoch=${_mountTime.value?.epochMillis} writable=${controller.supportsTimeSync}")
            ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            FileLogger.e(TAG, "Mount clock initialization failed", failure)
            "\n" + application.getString(R.string.mount_clock_sync_failed, failure.message.orEmpty())
        }
    }

    fun readMountSite() {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                val site = controller.readSite()
                _mountSite.value = site
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = "Mount site: ${site.format()}"
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount site read failed")
                _statusMessage.value = "Mount site error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    fun syncPhoneSiteToMount(latitudeDeg: Double, longitudeDeg: Double) {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                val site = MountSite(latitudeDeg, longitudeDeg)
                controller.setSite(site)
                _mountSite.value = site
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = "Mount site updated: ${site.format()}"
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount site sync failed")
                _statusMessage.value = "Mount site error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    fun readMountTime() {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                val time = controller.readTime()
                _mountTime.value = time
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = "Mount time updated: ${time.epochMillis}"
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(
                    e.message ?: "Mount time read failed"
                )
                _statusMessage.value = "Mount time error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    fun syncPhoneTimeToMount(epochMillis: Long = System.currentTimeMillis()) {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                check(controller.pointingCapabilities.value.writeTime) { "Mount time write is unsupported." }
                _mountTime.value = null
                _mountTime.value = controller.initializeTimeFromPhone(epochMillis)
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = "Mount time updated from phone"
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(
                    e.message ?: "Mount time sync failed"
                )
                _statusMessage.value = "Mount time error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    fun gotoMountTarget(name: String, raHours: Double, decDeg: Double) {
        if (!controller.isConnected) {
            _statusMessage.value = "Connect the mount before GOTO"
            return
        }
        val target = MountCoordinates(raHours = raHours, decDeg = decDeg)
        val started = motionRunner.start(
            state = MountMotionState(
                type = MountMotionType.GOTO,
                label = "GOTO $name",
                slewing = false,
                holdStop = false
            ),
            onError = { error ->
                _mountConnectionState.value =
                    MountConnectionState.Error(error.message ?: "Mount GOTO failed")
                _mountMoveStatus.value = "Mount GOTO error: ${error.message}"
                _statusMessage.value = _mountMoveStatus.value
                _mountBusy.value = false
            }
        ) {
            _mountBusy.value = true
            try {
                controller.slewTo(target)
                _mountMoveStatus.value =
                    "GOTO $name: ${target.formatRa()} ${target.formatDec()}"
                _statusMessage.value = _mountMoveStatus.value
                awaitGotoTarget(name, target)
                _mountMoveStatus.value = "GOTO $name complete"
                _statusMessage.value = _mountMoveStatus.value
            } finally {
                _mountBusy.value = false
            }
        }
        if (!started) {
            _statusMessage.value = "Stop the current mount motion before starting another GOTO"
        }
    }

    internal suspend fun slewForSequence(target: MountCoordinates) {
        check(pointingCapabilities.value.goto) { "GOTO unavailable" }
        runOwnedMotion(MountMotionType.GOTO, "Sequence GOTO") {
            controller.slewTo(target)
            awaitGotoTarget("sequence", target)
        }
    }

    internal suspend fun homeForSequence() {
        check(controller.isConnected && controller.accessMode.value == MountAccessMode.READ_WRITE)
        runOwnedMotion(MountMotionType.HOME, "Sequence home") { moveHomeAndWait() }
    }

    internal suspend fun syncForSequence(target: MountCoordinates) {
        check(controller.isConnected && controller.supportsSync && controller.accessMode.value == MountAccessMode.READ_WRITE)
        check(!motionState.value.isActive) { "Mount is moving" }
        controller.syncTo(target)
        _mountCoordinates.value = controller.readCoordinates()
    }

    /** Visual sync: mount stays put; its reported pointing becomes [raHours]/[decDeg]. */
    fun syncMountToTarget(name: String, raHours: Double, decDeg: Double) {
        if (!controller.isConnected) {
            _statusMessage.value = application.getString(R.string.connect_mount_for_goto)
            return
        }
        if (!controller.supportsSync) {
            _statusMessage.value = application.getString(R.string.mount_sync_unsupported)
            return
        }
        val target = MountCoordinates(raHours = raHours, decDeg = decDeg)
        scope.launch {
            _mountBusy.value = true
            try {
                controller.syncTo(target)
                val coordinates = runCatching { controller.readCoordinates() }.getOrNull()
                if (coordinates != null) {
                    _mountCoordinates.value = coordinates
                }
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = application.getString(
                    R.string.mount_synced_to,
                    name,
                    target.formatRa(),
                    target.formatDec()
                )
            } catch (e: Throwable) {
                val detail = e.message ?: application.getString(R.string.mount_sync_failed)
                _mountConnectionState.value = MountConnectionState.Error(detail)
                _statusMessage.value = application.getString(R.string.mount_sync_error, detail)
            } finally {
                _mountBusy.value = false
            }
        }
    }

    /**
     * Closed-loop precision GOTO: slew → capture/solve → sync or corrective slew →
     * repeat until sky error ≤ [toleranceArcmin].
     *
     * [captureAndSolve] must wait for a fresh camera frame, plate-solve, and return the
     * solved sky pointing as mount coordinates (RA hours / Dec degrees).
     */
    suspend fun verifyCalibrationEnvironment(expected: com.indigo.mobileobservatory.astro.ObserverSite) {
        val capabilities = pointingCapabilities.value
        check(capabilities.goto && (capabilities.readSite || capabilities.siteUsesLocalConfiguration)) {
            application.getString(R.string.wfp_prepare_mount)
        }
        val site = controller.readSite()
        val longitudeDifference = ((site.longitudeDeg - expected.longitudeDeg + 540.0) % 360.0) - 180.0
        check(kotlin.math.abs(site.latitudeDeg - expected.latitudeDeg) <= .1 && kotlin.math.abs(longitudeDifference) <= .1) {
            application.getString(R.string.wfp_prepare_mount)
        }
        _mountSite.value = site
        if (capabilities.readTime) {
            val time = controller.readTime()
            check(kotlin.math.abs(time.epochMillis - System.currentTimeMillis()) <= 60_000) {
                application.getString(R.string.wfp_prepare_mount)
            }
            _mountTime.value = time
        }
    }

    suspend fun runCalibrationMotion(
        operation: suspend (slew: suspend (name: String, coordinates: MountCoordinates) -> Unit) -> Unit
    ) {
        check(pointingCapabilities.value.goto) { "GOTO is unavailable for this mount connection" }
        runOwnedMotion(MountMotionType.GOTO, application.getString(R.string.wf_pointing_setup)) { owner ->
            operation { name, coordinates ->
                check(motionState.value.ownerToken == owner && pointingCapabilities.value.goto)
                _mountMoveStatus.value = application.getString(R.string.wfp_auto_moving, name)
                controller.slewTo(coordinates)
                awaitGotoTarget(name, coordinates)
                delay(1_000)
                _mountMoveStatus.value = application.getString(R.string.wfp_sampling)
            }
        }
    }

    internal val canSolarSweep: Boolean
        get() = controller.supportsSolarSweep && pointingCapabilities.value.manualMove

    internal suspend fun runSolarMotion(operation: suspend (SolarMountMotion) -> Unit) {
        runOwnedMotion(MountMotionType.SOLAR_SWEEP, application.getString(R.string.solar_scan)) { owner ->
            val initial = controller.readSolarStatus()
            check(initial.still) { "Wait for the mount to stop moving." }
            val verifyTracking: suspend () -> Unit = {
                check(trackingLock.withLock { readMountTrackingLocked().rate == MountTrackingRate.SOLAR }) {
                    application.getString(R.string.solar_hardware_tracking_required)
                }
            }
            verifyTracking()
            val revision = modelRevision.value
            val selectedRate = mountSlewRate.value
            val rate = checkNotNull(SolarSweepRate.entries.firstOrNull { it.mountRate == selectedRate }) {
                "Select a supported solar sweep rate."
            }
            val checkMount = {
                check(motionState.value.ownerToken == owner && !motionState.value.isStopping &&
                    canSolarSweep && modelRevision.value == revision && mountSlewRate.value == selectedRate) {
                    "Mount connection or sweep settings changed."
                }
            }
            checkMount()
            controller.setMoveRate(selectedRate)
            val configured = awaitSolarRateChange { controller.readSolarStatus(selectedRate, allowAppTiming = true) }
            check(configured.still) { "Wait for the mount to stop moving." }
            check(configured.pier == initial.pier) { "The mount changed its pier side. Repeat both trials." }
            var expectedRate = selectedRate
            val isStill: suspend () -> Boolean = {
                checkMount()
                val scanningRate = expectedRate == selectedRate
                val current = controller.readSolarStatus(expectedRate, allowAppTiming = scanningRate)
                check(current.pier == initial.pier) { "The mount changed its pier side. Repeat both trials." }
                check(!scanningRate || current.sweepControl == configured.sweepControl) {
                    "The mount's sweep control changed. Repeat both trials."
                }
                current.still
            }
            withContext(Dispatchers.IO) {
                operation(SolarMountMotion(
                    revision = revision,
                    rate = rate,
                    pier = initial.pier,
                    sweepControl = configured.sweepControl,
                    prepare = {
                        checkMount()
                        verifyTracking()
                        check(isStill()) { "Wait for the mount to stop moving." }
                    },
                    read = {
                        checkMount()
                        controller.readSolarCoordinates().also { _mountCoordinates.value = it }
                    },
                    start = { direction, durationMs ->
                        check(expectedRate == selectedRate)
                        check(isStill()) { "Wait for the mount to stop moving." }
                        controller.startSolarSweep(direction, durationMs, configured.sweepControl, checkMount)
                    },
                    withCenteringRate = { center ->
                        // R4 is a preset on both classic OnStep and OnStepX. Firmware can
                        // use very different R6/R7 scan speeds; only pulse at the verified R4.
                        val centeringRate = MountSlewRate.RATE_4X
                        checkMount()
                        try {
                            controller.setMoveRate(centeringRate)
                            expectedRate = centeringRate
                            check(awaitSolarRateChange { isStill() }) { "OnStep did not confirm the centering rate at rest." }
                            center()
                        } finally {
                            expectedRate = selectedRate
                            withContext(kotlinx.coroutines.NonCancellable) {
                                // Changing a preset never starts an axis. Restore it only
                                // on this connection, after the timed pulse or STOP has settled.
                                runCatching {
                                    if (modelRevision.value == revision && canSolarSweep &&
                                        mountSlewRate.value == selectedRate && controller.readSolarStatus().still) {
                                        controller.setMoveRate(selectedRate)
                                    }
                                }
                            }
                        }
                        check(awaitSolarRateChange { isStill() }) { "OnStep did not restore the scan rate." }
                    },
                    startDeclination = { direction, durationMs ->
                        checkMount()
                        check(expectedRate == MountSlewRate.RATE_4X)
                        controller.startSolarSlitPulse(direction, durationMs, checkMount)
                    },
                    stop = controller::stopSolarPulse,
                    abort = controller::abortMotion,
                    isStill = isStill,
                    verifyTracking = verifyTracking,
                    startPositioning = { direction, durationMs ->
                        check(expectedRate == selectedRate && isStill())
                        controller.startSolarPositioning(direction, durationMs, configured.sweepControl, checkMount)
                    },
                    syncSun = {
                        checkMount()
                        verifyTracking()
                        check(isStill() && controller.supportsSync)
                        checkMount()
                        val sun = com.indigo.mobileobservatory.sequence.SequenceEphemeris.sunEquatorial(java.time.Instant.now())
                        val target = MountCoordinates(sun.raDeg / 15.0, sun.decDeg)
                        controller.syncTo(target)
                        val synced = controller.readSolarCoordinates()
                        check(PrecisionGotoMath.angularSeparationDeg(target, synced) * 3_600.0 <= 20.0) {
                            application.getString(R.string.solar_center_sync_unconfirmed)
                        }
                        _mountCoordinates.value = synced
                    }
                ))
            }
        }
    }

    private suspend fun runOwnedMotion(type: MountMotionType, label: String, operation: suspend (String) -> Unit) {
        val owner = java.util.UUID.randomUUID().toString()
        val completion = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = motionRunner.start(MountMotionState(type, label, holdStop = true, ownerToken = owner),
            onError = { completion.completeExceptionally(it) }) {
            _mountBusy.value = true
            try {
                operation(owner)
                completion.complete(Unit)
            } catch (cancelled: CancellationException) {
                completion.cancel(MountMotionStopped())
                throw cancelled
            } finally { _mountBusy.value = false }
        }
        check(started) { "Stop the current mount task before starting another." }
        try {
            kotlinx.coroutines.coroutineScope {
                // Cancellation can finish the runner before its lazy operation body ever starts.
                // In that case the body's catch cannot resolve this caller's promise.
                val ownerWatcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    motionState.first { it.ownerToken != owner }
                    if (!completion.isCompleted) {
                        completion.cancel(MountMotionStopped())
                    }
                }
                try {
                    completion.await()
                    motionState.first { it.ownerToken != owner }
                } finally { ownerWatcher.cancel() }
            }
        }
        catch (cancelled: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { motionRunner.stop(owner) }
            throw cancelled
        }
    }

    /** Preflight failures belong to the pointing task, so its caller can display recovery. */
    fun rejectPrecisionGoto(name: String, message: String): Boolean {
        _statusMessage.value = message
        if (!_precisionGotoProgress.value.isActive) {
            _precisionGotoProgress.value = PrecisionGotoProgress(phase = PrecisionGotoPhase.FAILED,
                targetName = name, message = message)
        }
        return false
    }

    fun startPrecisionGoto(
        name: String,
        raHours: Double,
        decDeg: Double,
        maxIterations: Int = PrecisionGotoMath.MAX_ITERATIONS,
        toleranceArcmin: Double = PrecisionGotoMath.TOLERANCE_ARCMIN,
        ownerToken: String? = null,
        onFinished: suspend () -> Unit = {},
        fieldRequest: FieldMountRequest? = null,
        checkFieldOptics: () -> Unit = {},
        fieldExposureMidpoint: () -> Long? = { null },
        captureAndSolve: suspend (hint: MountCoordinates?) -> MountCoordinates
    ): Boolean {
        if (!controller.isConnected) {
            return rejectPrecisionGoto(name, "Connect the mount before precision GOTO")
        }
        val movingTarget = fieldRequest?.movingTarget
        var target = movingTarget?.at(System.currentTimeMillis()) ?: MountCoordinates(raHours = raHours, decDeg = decDeg)
        fun exposureTarget(): MountCoordinates = if (movingTarget == null) target
            else movingTarget.at(checkNotNull(fieldExposureMidpoint()) { application.getString(R.string.field_mount_measure_again) })
        var authorized = fieldRequest
        fun validateFieldAction() {
            val request = authorized ?: return
            check(controller.isConnected && _mountConnectionState.value == MountConnectionState.Connected &&
                _mountCoordinates.value != null && request.permitted(pointingCapabilities.value, modelRevision.value)) {
                application.getString(R.string.field_mount_changed)
            }
            if (request.action == FieldMountAction.CHECK_POINTING) {
                val fields = _fieldSyncFields.value
                check(fields?.revision == request.revision && fields.independent(name, target)) {
                    application.getString(R.string.field_mount_another)
                }
            }
            checkFieldOptics()
        }
        try {
            validateFieldAction()
        } catch (error: IllegalStateException) {
            return rejectPrecisionGoto(name, error.message.orEmpty())
        }
        fun writeSync() = when (fieldRequest?.action) {
            null -> controller.supportsSync
            FieldMountAction.SYNC_CENTER -> true
            else -> false
        }
        suspend fun syncMeasured(solved: MountCoordinates) {
            validateFieldAction()
            val before = modelRevision.value
            controller.syncTo(solved)
            authorized?.let { request ->
                val after = modelRevision.value
                check(after == before.copy(model = before.model + 1)) { application.getString(R.string.field_mount_changed) }
                _fieldSyncFields.value = FieldMountSyncFields.record(_fieldSyncFields.value, before, after, name, target, solved)
                authorized = request.copy(revision = after)
            }
            refreshMountCoordinatesAfterCommand()
        }
        val stopArcmin = PrecisionGotoMath.clampToleranceArcmin(toleranceArcmin)
        val started = motionRunner.start(
            state = MountMotionState(
                type = MountMotionType.GOTO,
                label = "Precision GOTO $name",
                holdStop = true,
                ownerToken = ownerToken
            ),
            onError = { error ->
                val message = error.message ?: "Precision GOTO failed"
                if ((ownerToken == null && fieldRequest == null) || !controller.isConnected) {
                    _mountConnectionState.value = MountConnectionState.Error(message)
                }
                _mountMoveStatus.value = message
                _statusMessage.value = message
                _mountBusy.value = false
                _precisionGotoProgress.value = PrecisionGotoProgress(
                    phase = PrecisionGotoPhase.FAILED,
                    targetName = name,
                    maxIterations = maxIterations,
                    message = message
                )
            }
        ) {
            _mountBusy.value = true
            var command = target
            try {
                if (fieldRequest != null && android.os.SystemClock.elapsedRealtime() > fieldRequest.referenceValidUntilElapsedMs) {
                    validateFieldAction()
                    publishPrecisionProgress(PrecisionGotoPhase.SOLVING, name, 0, maxIterations,
                        message = application.getString(R.string.field_mount_rechecking))
                    captureAndSolve(controller.readCoordinates())
                    validateFieldAction()
                }
                for (iteration in 1..maxIterations) {
                    if (movingTarget != null) {
                        val atSlew = movingTarget.at(System.currentTimeMillis())
                        // Carry the last measured pointing offset forward while the target itself moves.
                        command = PrecisionGotoMath.correctiveCommand(command, atSlew, target)
                        target = atSlew
                    }
                    publishPrecisionProgress(
                        phase = PrecisionGotoPhase.SLEWING,
                        name = name,
                        iteration = iteration,
                        maxIterations = maxIterations,
                        message = application.getString(R.string.precision_goto_slewing,
                            application.getString(R.string.precision_goto_pass, iteration, maxIterations))
                    )
                    validateFieldAction()
                    controller.slewTo(command)
                    awaitGotoTarget(name, command)

                    publishPrecisionProgress(
                        phase = PrecisionGotoPhase.SETTLING,
                        name = name,
                        iteration = iteration,
                        maxIterations = maxIterations,
                        message = application.getString(R.string.precision_goto_settling)
                    )
                    awaitMountSettled(coordinates = {
                        controller.readCoordinates().also { _mountCoordinates.value = it }
                    })

                    val hint = runCatching { controller.readCoordinates() }.getOrNull()
                    publishPrecisionProgress(
                        phase = PrecisionGotoPhase.CAPTURING,
                        name = name,
                        iteration = iteration,
                        maxIterations = maxIterations,
                        message = application.getString(R.string.solve_capturing_task)
                    )
                    publishPrecisionProgress(
                        phase = PrecisionGotoPhase.SOLVING,
                        name = name,
                        iteration = iteration,
                        maxIterations = maxIterations,
                        message = application.getString(R.string.solve_solving_task)
                    )
                    val solved = captureAndSolve(hint)
                    target = exposureTarget()
                    validateFieldAction()
                    val errorDeg = PrecisionGotoMath.angularSeparationDeg(target, solved)
                    val errorArcmin = PrecisionGotoMath.degreesToArcmin(errorDeg)
                    publishPrecisionProgress(
                        phase = PrecisionGotoPhase.SOLVING,
                        name = name,
                        iteration = iteration,
                        maxIterations = maxIterations,
                        errorArcmin = errorArcmin,
                        solved = solved,
                        message = application.getString(R.string.precision_goto_error_arcmin, errorArcmin)
                    )
                    if (fieldRequest?.action == FieldMountAction.CHECK_POINTING) {
                        val within = PrecisionGotoMath.withinTolerance(errorArcmin, stopArcmin)
                        val message = application.getString(if (within) R.string.field_mount_check_ok else R.string.field_mount_check_missed, errorArcmin)
                        publishPrecisionProgress(if (within) PrecisionGotoPhase.SUCCEEDED else PrecisionGotoPhase.FAILED,
                            name, iteration, maxIterations, errorArcmin, solved, message)
                        return@start
                    }
                    if (PrecisionGotoMath.withinTolerance(errorArcmin, stopArcmin)) {
                        var verifiedSolved = solved
                        var verifiedErrorArcmin = errorArcmin
                        if (writeSync()) {
                            publishPrecisionProgress(
                                phase = PrecisionGotoPhase.SYNCING,
                                name = name,
                                iteration = iteration,
                                maxIterations = maxIterations,
                                errorArcmin = errorArcmin,
                                solved = solved,
                                message = application.getString(R.string.precision_goto_syncing)
                            )
                            syncMeasured(solved)
                            publishPrecisionProgress(phase = PrecisionGotoPhase.SOLVING, name = name,
                                iteration = iteration, maxIterations = maxIterations,
                                message = application.getString(R.string.precision_goto_verifying))
                            verifiedSolved = captureAndSolve(target)
                            target = exposureTarget()
                            validateFieldAction()
                            verifiedErrorArcmin = PrecisionGotoMath.angularSeparationDeg(target, verifiedSolved) * 60.0
                            check(PrecisionGotoMath.withinTolerance(verifiedErrorArcmin, stopArcmin)) {
                                application.getString(R.string.precision_goto_unverified, verifiedErrorArcmin)
                            }
                        }
                        publishPrecisionProgress(
                            phase = PrecisionGotoPhase.SUCCEEDED,
                            name = name,
                            iteration = iteration,
                            maxIterations = maxIterations,
                            errorArcmin = verifiedErrorArcmin,
                            solved = verifiedSolved,
                            message = application.getString(R.string.precision_goto_complete, verifiedErrorArcmin)
                        )
                        return@start
                    }

                    if (iteration == maxIterations) {
                        error(
                            application.getString(R.string.precision_goto_not_centered, errorArcmin, stopArcmin)
                        )
                    }

                    if (writeSync()) {
                        publishPrecisionProgress(
                            phase = PrecisionGotoPhase.SYNCING,
                            name = name,
                            iteration = iteration,
                            maxIterations = maxIterations,
                            errorArcmin = errorArcmin,
                            solved = solved,
                            message = application.getString(R.string.precision_goto_syncing)
                        )
                        syncMeasured(solved)
                        command = target
                    } else {
                        val mountNow = controller.readCoordinates()
                        command = PrecisionGotoMath.correctiveCommand(mountNow, target, solved)
                        publishPrecisionProgress(
                            phase = PrecisionGotoPhase.CORRECTING,
                            name = name,
                            iteration = iteration,
                            maxIterations = maxIterations,
                            errorArcmin = errorArcmin,
                            solved = solved,
                            message = application.getString(R.string.precision_goto_correcting)
                        )
                    }
                }
            } finally {
                _mountBusy.value = false
                withContext(kotlinx.coroutines.NonCancellable) { onFinished() }
            }
        }
        if (!started) {
            rejectPrecisionGoto(name, "Stop the current mount motion before precision GOTO")
        }
        return started
    }

    internal suspend fun stopOwnedPrecisionGoto(ownerToken: String) {
        if (motionRunner.stop(ownerToken) && _precisionGotoProgress.value.isActive) {
            _precisionGotoProgress.value = _precisionGotoProgress.value.copy(
                phase = PrecisionGotoPhase.CANCELLED, message = application.getString(R.string.precision_goto_cancelled))
        }
    }

    private fun publishPrecisionProgress(
        phase: PrecisionGotoPhase,
        name: String,
        iteration: Int,
        maxIterations: Int,
        errorArcmin: Double? = null,
        solved: MountCoordinates? = null,
        message: String
    ) {
        _precisionGotoProgress.value = PrecisionGotoProgress(
            phase = phase,
            targetName = name,
            iteration = iteration,
            maxIterations = maxIterations,
            errorArcmin = errorArcmin,
            solvedRaHours = solved?.raHours,
            solvedDecDeg = solved?.decDeg,
            message = message
        )
        _mountMoveStatus.value = message
        // Active phases are rendered in the task panel. Only terminal results belong in
        // transient notifications, otherwise a stale "Solving" can appear during exposure.
        if (!_precisionGotoProgress.value.isActive) _statusMessage.value = message
    }

    private suspend fun awaitGotoTarget(name: String, target: MountCoordinates) {
        val deadline = System.currentTimeMillis() + 300_000L
        var arrival = GotoArrival.State()
        var previous: MountCoordinates? = null
        while (System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(750)
            val coordinates = controller.readCoordinates()
            _mountCoordinates.value = coordinates
            _mountConnectionState.value = MountConnectionState.Connected
            val angularError = PrecisionGotoMath.angularSeparationDeg(target, coordinates)
            _mountMoveStatus.value = "GOTO $name  error %.2f deg"
                .format(java.util.Locale.US, angularError)
            val moved = previous?.let { last ->
                PrecisionGotoMath.angularSeparationDeg(last, coordinates)
            }
            val (next, decision) = GotoArrival.step(arrival, angularError, moved)
            arrival = next
            previous = coordinates
            if (arrival.sawSlewMotion) {
                motionRunner.update { it.copy(slewing = true) }
            }
            if (decision == GotoArrival.Decision.ARRIVED) {
                ensureMountTracking()
                return
            }
        }
        error("Mount GOTO timed out before reaching the target.")
    }

    fun moveMountRaBy(targetDistanceDeg: Double, east: Boolean, moveRateDegPerSec: Double) {
        if (!controller.isConnected || targetDistanceDeg <= 0.0) return
        val started = motionRunner.start(
            state = MountMotionState(MountMotionType.RA_MOVE, "RA move"),
            onError = { error ->
                _mountConnectionState.value =
                    MountConnectionState.Error(error.message ?: "Mount RA move failed")
                _mountMoveStatus.value = "RA move error: ${error.message}"
                _statusMessage.value = _mountMoveStatus.value
                _mountBusy.value = false
            }
        ) {
            _mountBusy.value = true
            try {
                ensureMountTracking()
                controller.virtualSession?.let {
                    it.observatory.manualDegreesPerSecond = moveRateDegPerSec.coerceIn(.1, 20.0)
                    it.setMoveRate(MountSlewRate.RATE_MAX)
                }
                val startRa = controller.readCoordinates().raDeg
                val timeoutMs = ((targetDistanceDeg /
                    moveRateDegPerSec.coerceAtLeast(0.1)) * 2.0 * 1000.0)
                    .toLong()
                    .coerceIn(10_000L, 180_000L)
                val deadline = System.currentTimeMillis() + timeoutMs
                controller.startRaMove(east)
                var distance = 0.0
                while (System.currentTimeMillis() < deadline && distance < targetDistanceDeg) {
                    kotlinx.coroutines.delay(500)
                    val coordinates = controller.readCoordinates()
                    _mountCoordinates.value = coordinates
                    distance = raDistanceDeg(startRa, coordinates.raDeg)
                    _mountMoveStatus.value = "RA move %.2f / %.2f deg"
                        .format(java.util.Locale.US, distance, targetDistanceDeg)
                }
                controller.stopRaMove()
                // Several controllers alter tracking when an axis stop is sent.
                ensureMountTracking()
                val finalCoordinates = controller.readCoordinates()
                _mountCoordinates.value = finalCoordinates
                val finalDistance = raDistanceDeg(startRa, finalCoordinates.raDeg)
                _mountMoveStatus.value = "RA move done %.2f / %.2f deg"
                    .format(java.util.Locale.US, finalDistance, targetDistanceDeg)
                _statusMessage.value = _mountMoveStatus.value
            } finally {
                _mountBusy.value = false
            }
        }
        if (!started) {
            _statusMessage.value = "Stop the current mount motion before starting an RA move"
        }
    }

    fun stopMountRaMove() {
        stopMountMotion()
    }

    fun stopMountMotion() {
        scope.launch {
            val active = motionState.value.isActive
            if (active) {
                _mountMoveStatus.value = "Stopping mount..."
                _statusMessage.value = _mountMoveStatus.value
            }
            val stopped = motionRunner.stop()
            if (!stopped && controller.isConnected) {
                runCatching { controller.abortMotion() }
            }
            _mountBusy.value = false
            if (_precisionGotoProgress.value.isActive) {
                _precisionGotoProgress.value = _precisionGotoProgress.value.copy(
                    phase = PrecisionGotoPhase.CANCELLED, message = application.getString(R.string.precision_goto_cancelled))
            }
            _mountMoveStatus.value = "Mount stopped"
            _statusMessage.value = _mountMoveStatus.value
            refreshMountCoordinatesAfterCommand()
            refreshMountTracking()
        }
    }
    fun startMountManualMove(direction: MountDirection, ownerToken: String? = null) {
        if (!controller.isConnected) return
        val started = motionRunner.start(
            state = MountMotionState(
                MountMotionType.MANUAL,
                "Manual ${direction.name.lowercase(java.util.Locale.US)}",
                manualDirection = direction,
                ownerToken = ownerToken
            ),
            onError = { error ->
                _mountConnectionState.value =
                    MountConnectionState.Error(error.message ?: "Mount move failed")
                _mountMoveStatus.value = "Mount move error: ${error.message}"
                _statusMessage.value = _mountMoveStatus.value
            }
        ) {
            controller.startMove(direction)
            startMountCoordinatePolling()
            _mountMoveStatus.value =
                "Moving ${direction.name.lowercase(java.util.Locale.US)}"
            _statusMessage.value = _mountMoveStatus.value
            kotlinx.coroutines.awaitCancellation()
        }
        if (!started) {
            _statusMessage.value = "Stop the current mount motion before manual movement"
        }
    }

    fun stopMountManualMove(direction: MountDirection? = null) {
        val motion = motionState.value
        if (motion.ownerToken == null && motion.permitsManualRelease(direction)) {
            stopMountMotion()
        }
    }

    internal fun releaseManualHold(ownerToken: String) {
        scope.launch {
            if (motionRunner.stop(ownerToken) && !motionState.value.isActive) {
                _mountMoveStatus.value = "Mount stopped"
                _statusMessage.value = _mountMoveStatus.value
            }
        }
    }

    private val captureOwnsMountSettings: Boolean
        get() = when (motionState.value.type) {
            MountMotionType.SOLAR_SWEEP, MountMotionType.PLANET_TRACKING -> true
            else -> false
        }

    private fun startMountCoordinatePolling() {
        mountCoordinatePollingJob?.cancel()
        mountCoordinatePollingJob = scope.launch {
            var trackingPoll = 0
            while (controller.isConnected) {
                if (!captureOwnsMountSettings) {
                    refreshMountCoordinatesAfterCommand()
                    runCatching { controller.refreshTracking() }
                    if (trackingPoll++ % 4 == 0 && !motionState.value.isActive) refreshMountTracking()
                }
                kotlinx.coroutines.delay(500)
            }
        }
    }

    private fun stopMountCoordinatePolling() {
        mountCoordinatePollingJob?.cancel()
        mountCoordinatePollingJob = null
    }

    fun setMountSlewRate(rate: MountSlewRate) {
        if (captureOwnsMountSettings) return
        if (!controller.isConnected) {
            _mountSlewRate.value = rate
            prefs.edit().putString("mount_slew_rate", rate.name).apply()
            return
        }
        scope.launch {
            if (captureOwnsMountSettings) return@launch
            try {
                controller.setMoveRate(rate)
                _mountSlewRate.value = rate
                prefs.edit().putString("mount_slew_rate", rate.name).apply()
                _mountMoveStatus.value = "Rate ${rate.label}"
                _statusMessage.value = _mountMoveStatus.value
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount rate failed")
                _statusMessage.value = "Mount rate error: ${e.message}"
            }
        }
    }

    fun setMountTracking(enabled: Boolean) {
        setMountTrackingRate(if (enabled) MountTrackingRate.SIDEREAL else MountTrackingRate.OFF)
    }

    fun setMountTrackingRate(rate: MountTrackingRate) {
        if (captureOwnsMountSettings) return
        if (!controller.isConnected) return
        scope.launch {
            if (captureOwnsMountSettings) return@launch
            _mountBusy.value = true
            try {
                trackingLock.withLock {
                    if (captureOwnsMountSettings) return@launch
                    applyTrackingRateLocked(rate)
                }
                _mountMoveStatus.value = if (rate.tracks) {
                    "Tracking ${rate.name.lowercase(java.util.Locale.US)}"
                } else {
                    "Tracking stopped"
                }
                _statusMessage.value = _mountMoveStatus.value
                refreshMountCoordinatesAfterCommand()
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount tracking failed")
                _statusMessage.value = "Mount tracking error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    internal suspend fun setSequenceTrackingRate(rate: MountTrackingRate) = trackingLock.withLock {
        check(controller.isConnected && controller.accessMode.value == MountAccessMode.READ_WRITE)
        check(!motionState.value.isActive) { "Mount is moving" }
        applyTrackingRateLocked(rate)
        if (controller.supportsTrackingReadback) {
            check(_mountTrackingEnabled.value == rate.tracks) { "Mount tracking state differs from request" }
            val actual = _mountTrackingRate.value
            if (rate.tracks && actual != null) check(actual == rate) { "Mount tracking rate differs from request" }
        }
    }

    private suspend fun applyTrackingRateLocked(rate: MountTrackingRate) {
        try {
            if (rate.tracks) trackingStartedByApplication = true
            controller.setTrackingRate(rate)
            requestedTrackingRate = rate
        } finally {
            readMountTrackingLocked()
        }
    }

    /** Required workflows may enable once after a confirmed OFF, followed by independent readback. */
    suspend fun ensureMountTracking() = trackingLock.withLock {
        check(controller.isConnected) { application.getString(R.string.mount_tracking_connection_required) }
        check(controller.accessMode.value == MountAccessMode.READ_WRITE) { "Mount connection is read-only." }
        val observed = readMountTrackingLocked()
        check(observed.enabled != null || !controller.supportsTrackingReadback) {
            application.getString(R.string.mount_tracking_read_failed)
        }
        if (observed.enabled != false) return@withLock
        val rate = requestedTrackingRate.takeIf { it.tracks } ?: MountTrackingRate.SIDEREAL
        // A write can reach the device before its acknowledgement returns.
        trackingStartedByApplication = true
        controller.setTrackingRate(rate)
        repeat(3) { attempt ->
            if (attempt > 0) delay(150)
            if (readMountTrackingLocked().enabled == true) return@withLock
        }
        error(application.getString(R.string.mount_tracking_enable_unconfirmed))
    }

    private fun resetMountTracking() {
        trackingStartedByApplication = false
        requestedTrackingRate = MountTrackingRate.SIDEREAL
        _mountTrackingEnabled.value = null
        _mountTrackingRate.value = null
    }

    private suspend fun refreshMountTracking() = trackingLock.withLock { readMountTrackingLocked() }

    private suspend fun readMountTrackingLocked(): MountTrackingState {
        val connection = controller.modelRevision.value.connection
        val observed = try {
            if (controller.isConnected) controller.readTracking() else MountTrackingState()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            FileLogger.w(TAG, "Tracking readback unavailable: ${error.message}")
            MountTrackingState()
        }
        if (connection != controller.modelRevision.value.connection) return MountTrackingState()
        _mountTrackingEnabled.value = observed.enabled
        _mountTrackingRate.value = observed.rate
        if (observed.enabled == true && observed.rate?.tracks == true) requestedTrackingRate = observed.rate
        if (observed.enabled == false) trackingStartedByApplication = false
        return observed
    }

    fun goMountHome() {
        if (!controller.isConnected) return
        val started = motionRunner.start(
            state = MountMotionState(MountMotionType.HOME, "Go home"),
            onError = { error ->
                _mountConnectionState.value =
                    MountConnectionState.Error(error.message ?: "Mount home failed")
                _mountMoveStatus.value = "Mount home error: ${error.message}"
                _statusMessage.value = _mountMoveStatus.value
                _mountBusy.value = false
            }
        ) {
            _mountBusy.value = true
            try {
                moveHomeAndWait()
            } finally {
                _mountBusy.value = false
            }
        }
        if (!started) {
            _statusMessage.value = "Stop the current mount motion before going home"
        }
    }

    private suspend fun moveHomeAndWait() {
        controller.goHome()
        _mountMoveStatus.value = "Mount going home"
        _statusMessage.value = _mountMoveStatus.value
        awaitMountStopped()
        controller.completeHome()
        refreshMountTracking()
        _mountMoveStatus.value = "Mount home complete"
        _statusMessage.value = _mountMoveStatus.value
    }

    private suspend fun awaitMountStopped() {
        val deadline = System.currentTimeMillis() + 300_000L
        var previous: MountCoordinates? = null
        var stableSamples = 0
        kotlinx.coroutines.delay(1_500)
        while (System.currentTimeMillis() < deadline) {
            val coordinates = controller.readCoordinates()
            _mountCoordinates.value = coordinates
            val last = previous
            if (last != null) {
                val raChange = raDistanceDeg(last.raDeg, coordinates.raDeg)
                val decChange = kotlin.math.abs(last.decDeg - coordinates.decDeg)
                stableSamples = if (raChange <= MOTION_STABLE_TOLERANCE_DEG &&
                    decChange <= MOTION_STABLE_TOLERANCE_DEG) {
                    stableSamples + 1
                } else {
                    0
                }
                if (stableSamples >= MOTION_STABLE_SAMPLES) return
            }
            previous = coordinates
            kotlinx.coroutines.delay(750)
        }
        error("Mount home motion timed out.")
    }

    fun setMountHomeHere() {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                controller.setHomeHere()
                refreshMountTracking()
                _mountMoveStatus.value = "Mount home reset"
                _statusMessage.value = _mountMoveStatus.value
                refreshMountCoordinatesAfterCommand()
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount home reset failed")
                _statusMessage.value = "Mount home reset error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    private fun raDistanceDeg(a: Double, b: Double): Double =
        PrecisionGotoMath.raDistanceDeg(a, b)

    private suspend fun refreshMountCoordinatesAfterCommand() {
        runCatching { controller.readCoordinates() }
            .onSuccess {
                _mountCoordinates.value = it
                _mountConnectionState.value = MountConnectionState.Connected
            }
    }

    fun readMountCoordinates() {
        if (!controller.isConnected) return
        scope.launch {
            _mountBusy.value = true
            try {
                val coordinates = controller.readCoordinates()
                _mountCoordinates.value = coordinates
                refreshMountTracking()
                _mountConnectionState.value = MountConnectionState.Connected
                _statusMessage.value = "Mount: ${coordinates.formatRa()} ${coordinates.formatDec()}"
            } catch (e: Throwable) {
                _mountConnectionState.value = MountConnectionState.Error(e.message ?: "Mount read failed")
                _statusMessage.value = "Mount error: ${e.message}"
            } finally {
                _mountBusy.value = false
            }
        }
    }

    val isConnected: Boolean get() = controller.isConnected
    val virtualObservatory get() = controller.virtualSession?.observatory

    internal val canPlanetTrack: Boolean
        get() = pointingCapabilities.value.manualMove && (controller.supportsSolarSweep || controller.virtualSession != null)

    internal suspend fun runPlanetTracking(
        guideBusy: () -> Boolean,
        operation: suspend (PlanetTrackingMount) -> Unit
    ) {
        check(canPlanetTrack && !guideBusy() && !motionState.value.isActive) {
            "Connect a pulse-capable equatorial mount and stop other motion."
        }
        // Decline an existing hand-controller slew before claiming the runner (which aborts
        // on failure). Check the device again inside ownership before sending a command.
        val preflight = controller.virtualSession?.motionStatus() ?: controller.readOnStepMotionStatus()
        check(preflight.still && preflight.faultFree) { "Wait for the mount to finish moving." }
        runOwnedMotion(MountMotionType.PLANET_TRACKING, application.getString(R.string.planet_mount_tracking_task)) { owner ->
            val revision = modelRevision.value
            val virtual = controller.virtualSession
            val sameConnection = { canPlanetTrack && modelRevision.value.connection == revision.connection }
            withPlanetTrackingMount(
                read = { virtual?.motionStatus() ?: controller.readOnStepMotionStatus() },
                setRate = controller::setMoveRate,
                start = controller::startPlanetPulse,
                stop = { direction ->
                    if (virtual != null) controller.stopGuidePulse(direction) else controller.stopSolarPulse(direction)
                },
                sameConnection = sameConnection,
                checkOwner = {
                    check(sameConnection() && modelRevision.value == revision && motionState.value.ownerToken == owner &&
                        !motionState.value.isStopping && !guideBusy()) { "Planet tracking lost mount ownership." }
                },
                operation = operation
            )
        }
    }

    suspend fun connectVirtual(session: com.indigo.mobileobservatory.simulation.VirtualMountSession) = transportLock.withLock {
        check(!controller.isConnected && mountConnectJob?.isActive != true && !pendingMountUsbConnect && !_mountBusy.value) {
            "Disconnect the mount before starting simulation"
        }
        val coordinates = controller.connectVirtual(session)
        _mountCoordinates.value = coordinates
        _mountSite.value = session.readSite()
        _mountTime.value = session.readTime()
        _mountDetectedInfo.value = session.modelName
        resetMountTracking()
        refreshMountTracking()
        _mountConnectionState.value = MountConnectionState.Connected
        startMountCoordinatePolling()
    }

    /**
     * Command the rate used for guide pulses. The calibration pulse estimator divides the
     * requested travel by the same sidereal multiplier, so both sides must agree.
     */
    suspend fun setGuideRate(rate: MountSlewRate = MountSlewRate.GUIDE) {
        check(motionState.value.type != MountMotionType.PLANET_TRACKING) { "Planet tracking owns the mount." }
        controller.setMoveRate(rate)
    }

    suspend fun startGuidePulse(direction: MountDirection, durationMs: Int) {
        check(motionState.value.type != MountMotionType.PLANET_TRACKING) { "Planet tracking owns the mount." }
        controller.startGuidePulse(direction, durationMs)
    }

    suspend fun stopGuidePulse(direction: MountDirection) {
        if (motionState.value.type == MountMotionType.PLANET_TRACKING) return
        controller.stopGuidePulse(direction)
    }

    suspend fun stopAllMotion() {
        val state = motionState.value
        if (state.type == MountMotionType.PLANET_TRACKING) {
            motionRunner.stop(checkNotNull(state.ownerToken))
            return
        }
        controller.stopMove()
    }

    fun reportError(message: String) {
        _mountConnectionState.value = MountConnectionState.Error(message)
    }

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_MOUNT_USB_PERMISSION)
        ContextCompat.registerReceiver(
            application,
            mountUsbPermissionReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        receiverRegistered = true
        scanMountUsbDevices()
    }

    fun cancelJobs() {
        stopMountCoordinatePolling()
        mountConnectionGeneration++
        mountConnectJob?.cancel()
        mountConnectJob = null
        pendingMountUsbConnect = false
    }

    fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { application.unregisterReceiver(mountUsbPermissionReceiver) }
        receiverRegistered = false
    }

    fun closeController() {
        FileLogger.i(TAG, "closeController connected=${controller.isConnected}")
        controller.close()
        resetMountTracking()
        FileLogger.i(TAG, "closeController complete connected=${controller.isConnected}")
    }

    private var receiverRegistered = false
}
