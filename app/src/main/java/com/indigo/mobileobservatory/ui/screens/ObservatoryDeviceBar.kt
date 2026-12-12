package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.indigo.mobileobservatory.mount.MountConnectionState
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.ui.components.*
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.R

@Composable
internal fun ObservatoryDeviceBar(viewModel: CameraViewModel, redNightMode: Boolean,
    onRedNightModeChange: (Boolean) -> Unit, onSettings: () -> Unit, onDevice: (String) -> Unit,
    onAssistant: (() -> Unit)? = null) {
    val connectionState by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val isRecording by viewModel.isRecording.collectAsStateWithPageLifecycle()
    val recordingFrameCount by viewModel.recordingFrameCount.collectAsStateWithPageLifecycle()
    val fps by viewModel.fps.collectAsStateWithPageLifecycle()
    val globalMountMotionState by viewModel.mountMotionState.collectAsStateWithPageLifecycle()
    val mountConnectionState by viewModel.mountConnectionState.collectAsStateWithPageLifecycle()
    val mountTrackingEnabled by viewModel.mountTrackingEnabled.collectAsStateWithPageLifecycle()
    val coolerOn by viewModel.coolerOn.collectAsStateWithPageLifecycle()
    val coolingInfo by viewModel.coolingInfo.collectAsStateWithPageLifecycle()
    val sensorTempTenths by viewModel.sensorTempTenths.collectAsStateWithPageLifecycle()
    val rampStatus by viewModel.rampStatus.collectAsStateWithPageLifecycle()
    val fwConnected by viewModel.filterWheelConnected.collectAsStateWithPageLifecycle()
    val fwPosition by viewModel.filterWheelPosition.collectAsStateWithPageLifecycle()
    val fwMoving by viewModel.filterWheelMoving.collectAsStateWithPageLifecycle()
    val fwSlotNames by viewModel.filterWheelSlotNames.collectAsStateWithPageLifecycle()
    val eafConnected by viewModel.eafConnected.collectAsStateWithPageLifecycle()
    val eafPosition by viewModel.eafPosition.collectAsStateWithPageLifecycle()
    val eafMoving by viewModel.eafMoving.collectAsStateWithPageLifecycle()
    // Global status strip: one glance shows what the rig is doing right now.
    val guideConnectionState by viewModel.guideConnectionState.collectAsStateWithPageLifecycle()
    val guideRunning by viewModel.guideRunning.collectAsStateWithPageLifecycle()
    val cameraConnected = connectionState is ConnectionState.Connected
    val mountConnected =
        mountConnectionState is MountConnectionState.Connected
    val cameraPillValue = when {
        connectionState is ConnectionState.Connecting || connectionState is ConnectionState.Enumerating -> stringResource(R.string.connecting)
        connectionState is ConnectionState.Error -> stringResource(R.string.error)
        isRecording -> "REC ${recordingFrameCount}"
        cameraConnected -> "%.1f fps".format(fps)
        else -> null
    }
    val cameraPillCode = when {
        connectionState is ConnectionState.Connecting || connectionState is ConnectionState.Enumerating -> DeviceStatusCode.CONNECTING
        connectionState is ConnectionState.Error -> DeviceStatusCode.ERROR
        !cameraConnected -> DeviceStatusCode.OFF
        isRecording -> DeviceStatusCode.ACTIVE
        else -> DeviceStatusCode.READY
    }
    val mountPillValue = when {
        mountConnectionState is MountConnectionState.Connecting -> stringResource(R.string.connecting)
        mountConnectionState is MountConnectionState.Error -> stringResource(R.string.error)
        !mountConnected -> null
        globalMountMotionState.showsGlobalStop -> stringResource(R.string.moving_suffix).trim()
        mountTrackingEnabled == true -> stringResource(R.string.tracking)
        mountTrackingEnabled == false -> stringResource(R.string.tracking_stopped)
        else -> stringResource(R.string.tracking_unknown)
    }
    val mountPillCode = when {
        mountConnectionState is MountConnectionState.Connecting -> DeviceStatusCode.CONNECTING
        mountConnectionState is MountConnectionState.Error -> DeviceStatusCode.ERROR
        !mountConnected -> DeviceStatusCode.OFF
        globalMountMotionState.showsGlobalStop -> DeviceStatusCode.ACTIVE
        mountTrackingEnabled == true -> DeviceStatusCode.ACTIVE
        else -> DeviceStatusCode.READY
    }
    val guidePillValue = when {
        guideConnectionState is ConnectionState.Connecting -> stringResource(R.string.connecting)
        guideConnectionState is ConnectionState.Error -> stringResource(R.string.error)
        guideRunning -> stringResource(R.string.guiding)
        else -> null
    }
    val guidePillCode = when {
        guideRunning -> DeviceStatusCode.ACTIVE
        guideConnectionState is ConnectionState.Connected -> DeviceStatusCode.READY
        guideConnectionState is ConnectionState.Connecting -> DeviceStatusCode.CONNECTING
        guideConnectionState is ConnectionState.Error -> DeviceStatusCode.ERROR
        else -> DeviceStatusCode.OFF
    }
    val coolerPillValue = if (coolerOn || coolingInfo != null) {
        "%.1f°C".format(sensorTempTenths / 10f)
    } else {
        null
    }
    val statusDevices = listOf(
        DeviceStatus(
            key = "camera",
            label = stringResource(R.string.camera),
            value = cameraPillValue,
            code = cameraPillCode,
            icon = Icons.Default.CameraAlt
        ),
        DeviceStatus(
            key = "mount",
            label = stringResource(R.string.tab_mount),
            value = mountPillValue,
            code = mountPillCode,
            icon = Icons.Default.Explore
        ),
        DeviceStatus(
            key = "guide",
            label = stringResource(R.string.guiding),
            value = guidePillValue,
            code = guidePillCode,
            icon = Icons.Default.CenterFocusWeak
        ),
        DeviceStatus(
            key = "cooler",
            label = stringResource(R.string.cooler),
            value = coolerPillValue,
            code = when {
                coolingInfo == null && !coolerOn -> DeviceStatusCode.OFF
                rampStatus.isNotEmpty() -> DeviceStatusCode.ACTIVE
                coolerOn -> DeviceStatusCode.ACTIVE
                else -> DeviceStatusCode.READY
            },
            icon = Icons.Default.AcUnit
        ),
        DeviceStatus(
            key = "filter",
            label = stringResource(R.string.filter_wheel),
            value = if (fwConnected) {
                fwSlotNames.getOrNull(fwPosition) ?: "${fwPosition + 1}"
            } else {
                null
            },
            code = when {
                !fwConnected -> DeviceStatusCode.OFF
                fwMoving -> DeviceStatusCode.ACTIVE
                else -> DeviceStatusCode.READY
            },
            icon = Icons.Default.FilterAlt
        ),
        DeviceStatus(
            key = "focuser",
            label = stringResource(R.string.focuser),
            value = if (eafConnected) "$eafPosition" else null,
            code = when {
                !eafConnected -> DeviceStatusCode.OFF
                eafMoving -> DeviceStatusCode.ACTIVE
                else -> DeviceStatusCode.READY
            },
            icon = Icons.Default.Tune
        )
    )

    ObservatoryStatusBar(devices = statusDevices, redNightMode = redNightMode, modifier = Modifier.testTag("observatory-device-strip"),
        onToggleRedNight = onRedNightModeChange, onOpenSettings = onSettings,
        onDeviceClick = { onDevice(it.key) },
        assistantButton = onAssistant?.let { click -> { IrisLauncher(redNightMode, click) } })
}
