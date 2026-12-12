package com.indigo.mobileobservatory.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservingUiWiringTest {
    @Test
    fun togglingLongExposureDoesNotPublishAStatusMessage() {
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val toggle = viewModel.substring(
            viewModel.indexOf("fun toggleLongExposure()"),
            viewModel.indexOf("fun getExposureMax()")
        )
        assertTrue(!toggle.contains("_statusMessage"))
        assertTrue(!toggle.contains("long_exposure_enabled"))
        assertTrue(!toggle.contains("long_exposure_disabled"))
    }

    @Test
    fun cameraControlPanelKeepsBinningInRoiAndUsesCompactInlineReadouts() {
        val panel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/ControlPanel.kt"
        )
        val roiIndex = panel.indexOf("if (activeSection == ControlPanelSection.ROI)")
        val binIndex = panel.indexOf("R.string.bin_label")
        assertTrue(roiIndex >= 0 && binIndex > roiIndex)
        assertTrue(panel.indexOf("R.string.bin_label", binIndex + 1) < 0)
        assertTrue(panel.contains(".width(280.dp)"))
        assertTrue(panel.contains(".heightIn(min = 32.dp)"))
        assertTrue(panel.contains("ObservatoryType.readoutMedium.copy(fontSize = 11.sp)"))
    }

    @Test
    fun allTargetsOfferCustomCountAndDurationLimits() {
        val bar = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/RecordBar.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        assertTrue(bar.contains("custom_frame_limit"))
        assertTrue(bar.contains("custom_duration_limit"))
        assertTrue(bar.contains("parseCustomRecordDuration"))
        assertTrue(!bar.contains("supportsCustomRecordLimit"))
        assertTrue(camera.contains("liveFrameCount = liveStackState.accepted.toInt()"))
        assertTrue(camera.contains("liveExposureSeconds = liveStackState.exposureSeconds"))
    }

    @Test
    fun successfulCameraConnectionDoesNotExposeIdentityInThePreviewMessage() {
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val connected = viewModel.substring(
            viewModel.indexOf("is ConnectionState.Connected ->"),
            viewModel.indexOf("is ConnectionState.Error ->")
        )
        assertTrue(connected.contains("_statusMessage.value = \"\""))
        assertTrue(!viewModel.contains("R.string.camera_connected_status"))
    }

    @Test
    fun mountScreensHideThePickerWhileConnected() {
        val mountScreen = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/MountControlScreen.kt"
        )
        val controlPanel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/ControlPanel.kt"
        )
        assertTrue(mountScreen.contains("connectionUi.showSetupPanel"))
        assertTrue(controlPanel.contains("if (!mountConnected)"))
    }

    @Test
    fun cameraPreviewDrawsTheCenterMarkerInImageSpace() {
        val preview = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/LivePreview.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val tools = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/CameraPreviewTools.kt"
        )
        val transformIndex = preview.indexOf("withTransform")
        val markerIndex = preview.indexOf("if (showCenterMarker)")
        assertTrue(transformIndex >= 0)
        assertTrue(markerIndex > transformIndex)
        assertTrue(camera.contains("showCenterMarker = showCenterMarker"))
        assertTrue(tools.contains("R.string.image_center_marker"))
    }

    @Test
    fun cameraPreviewChromeUsesOverflowMenuInsteadOfVerticalFabStack() {
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val tools = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/CameraPreviewTools.kt"
        )
        assertTrue(camera.contains("CameraPreviewTools("))
        assertTrue(camera.contains(".align(Alignment.BottomEnd)"))
        assertTrue(tools.contains("R.string.camera_preview_tools"))
        assertTrue(tools.contains("Icons.Default.MoreVert"))
        assertTrue(tools.contains("onClick = onFitToView"))
        assertTrue(tools.contains("R.string.fit_to_view"))
        assertTrue(tools.contains("R.string.focus_assist"))
        assertTrue(tools.contains("R.string.image_center_marker"))
        assertTrue(tools.contains("R.string.plate_solve_current_frame"))
        assertTrue(tools.contains("R.string.wf_choose_target"))
        assertTrue(tools.contains("R.string.lp750_preview_mapping"))
        assertTrue(!tools.contains("R.string.red_night_mode"))
        assertTrue(!tools.contains("R.string.video_library"))
        assertTrue(tools.contains("if (focusAssistEnabled) menu = null"))
    }

    @Test
    fun starMapUsesTheActiveTrainAndTheSolvedExposureOverlay() {
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        assertTrue(starMap.contains("StarMapFovOverlay.scripts"))
        assertTrue(starMap.contains("computation = activeComputation"))
        assertTrue(starMap.contains("currentLabel = if (solvedFraming != null) solvedFieldLabel else overlayCurrentLabel"))
        assertTrue(starMap.contains("targetLabel = overlayTargetLabel"))
        assertTrue(starMap.contains("currentAnchor = solvedFraming?.anchor ?: currentFovReference?.anchor"))
        assertTrue(starMap.contains("currentComputation = solvedFraming?.field ?: activeComputation"))
        assertTrue(starMap.contains("targetAnchor = targetAnchor"))
        assertTrue(starMap.contains("StarMapFovOverlay.targetSensorFramingScripts"))
        assertTrue(starMap.contains("FovSkyAnchor("))
        assertTrue(!starMap.contains("eyepieceFovDeg = eyepieceComputation"))
        assertTrue(!starMap.contains("sensorWidthDeg = sensorComputation"))
    }

    @Test
    fun starMapOpticsTrainsAreSwitchedFromTheObservingPanel() {
        val hud = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapHud.kt"
        )
        val sheet = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapFovSheet.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        assertTrue(hud.contains("R.string.star_map_train_primary"))
        assertTrue(hud.contains("R.string.star_map_train_secondary"))
        assertTrue(hud.contains("onActiveTrainChange"))
        assertTrue(sheet.contains("onEditingTrainChange"))
        assertTrue(sheet.contains("R.string.star_map_train_primary"))
        assertTrue(sheet.contains("R.string.star_map_train_secondary"))
        assertTrue(sheet.contains("R.string.fov_equipment_name"))
        assertTrue(sheet.contains("R.string.fov_named_telescope"))
        assertTrue(sheet.contains("R.string.fov_named_eyepiece"))
        assertTrue(sheet.contains("R.string.fov_add_equipment"))
        assertTrue(sheet.contains("R.string.fov_delete_equipment"))
        assertTrue(sheet.contains("onTelescopesChange"))
        assertTrue(sheet.contains("onEyepiecesChange"))
        assertTrue(sheet.contains("onCamerasChange"))
        assertTrue(camera.contains("UserOpticsCatalog.loadTelescopes"))
        assertTrue(camera.contains("UserOpticsCatalog.loadEyepieces"))
        assertTrue(camera.contains("UserOpticsCatalog.loadCameras"))
        assertTrue(camera.contains("UserOpticsCatalog.combinationName"))
        assertTrue(!hud.contains("primaryTrainLabel"))
        assertTrue(!sheet.contains("primaryTrainLabel"))
        assertTrue(!camera.contains("UserOpticsCatalog.displayName"))
        assertTrue(camera.contains("maybeWritePlateFocalLength("))
        assertTrue(camera.contains("StarMapOpticsPrefs.loadPrimary"))
        assertTrue(camera.contains("star_map_secondary_fov_mode"))
    }

    @Test
    fun starMapDoesNotFollowMountByDefaultAndSyncsPanPause() {
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        assertTrue(
            starMap.contains("prefs.getBoolean(\"star_map_follow_mount\", false)")
        )
        assertTrue(!starMap.contains("prefs.getBoolean(\"star_map_follow_mount\", true)"))
        assertTrue(starMap.contains("fun onFollowMountChanged(enabled: String)"))
        assertTrue(starMap.contains("onFollowChanged = { enabled -> setFollowMountEnabled(enabled) }"))
        assertTrue(starMap.contains("stringResource(R.string.center_on_mount)"))
    }

    @Test
    fun starMapChromeUsesTwoHideableCornerPanels() {
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        val hud = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapHud.kt"
        )
        assertTrue(starMap.contains("StarMapCornerControls("))
        assertTrue(starMap.contains("StarMapCornerPanel.NONE"))
        assertTrue(starMap.contains("if (!overlaysVisible) interaction = interaction.copy(panel = StarMapCornerPanel.NONE)"))
        assertTrue(starMap.contains("BoxWithConstraints("))
        assertTrue(starMap.contains("Arrangement.SpaceBetween"))
        assertTrue(starMap.contains("val panelMax = minOf(360.dp, maxWidth - 16.dp)"))
        assertTrue(starMap.contains("val showTargetCard = target != null && interaction.targetCardVisible"))
        assertTrue(starMap.contains("interaction.dismissTopLayer()"))
        assertTrue(starMap.contains("onBlankTap = { latestOnBlankTap() }"))
        assertTrue(!starMap.contains("StarMapBackButton("))
        assertTrue(!starMap.contains("R.string.select_celestial_target"))
        assertTrue(!starMap.contains("bottomSlotMax"))
        assertTrue(hud.contains("modifier: Modifier = Modifier"))
        assertTrue(hud.contains("StarMapCornerPanel.OBSERVING"))
        assertTrue(hud.contains("StarMapCornerPanel.SKY"))
        assertTrue(hud.contains("stringResource(R.string.star_map_equatorial_grid)"))
        assertTrue(hud.contains("stringResource(R.string.star_map_azimuthal_grid)"))
        assertTrue(hud.contains("stringResource(R.string.star_map_constellation_lines)"))
        assertTrue(!hud.contains("stringResource(R.string.red_night_mode)"))
        assertTrue(starMap.contains("redNightMode: Boolean"))
        assertTrue(!starMap.contains("Icons.Default.Nightlight"))
        assertTrue(!starMap.contains("stringResource(R.string.red_night_mode)"))
        assertTrue(starMap.contains("applyNightVision()"))
        assertTrue(starMap.contains("ColorMatrixColorFilter"))
        assertTrue(starMap.contains("MercStarMap.setSkyAppearance("))
        assertTrue(starMap.contains("MercStarMap.setNightVision("))
        assertTrue(!starMap.contains("Icons.Default.MoreVert"))
    }

    @Test
    fun starMapDirectionPadCanGoHomeAndManualMoveDoesNotSpawnGlobalStop() {
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        val hud = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapHud.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val sky = read("src/main/java/com/indigo/mobileobservatory/ui/screens/SkyWorkspaceScreen.kt")
        val shell = read("src/main/java/com/indigo/mobileobservatory/ui/screens/ObservatoryShell.kt")
        val motion = read(
            "src/main/java/com/indigo/mobileobservatory/mount/MountMotionRunner.kt"
        )
        assertTrue(starMap.contains("onGoHome: () -> Unit"))
        assertTrue(hud.contains("stringResource(R.string.home)"))
        assertTrue(starMap.contains("onGoHome()"))
        assertTrue(sky.contains("onGoHome = viewModel::goMountHome"))
        assertTrue(camera.contains("if (!state.showsGlobalStop) return"))
        assertTrue(shell.contains("navigation.workspace == ObservatoryWorkspace.STAR_MAP && BuildConfig.STELLARIUM_ENABLED"))
        assertTrue(shell.contains("MountMotionStopPopup(motion, viewModel::stopMountMotion)"))
        assertTrue(shell.contains("quickDevice != null"))
        assertTrue(camera.contains("MountMotionStopBanner("))
        assertTrue(hud.contains("internal fun MountMotionStopBanner"))
        assertTrue(starMap.contains("mountMotionState.showsGlobalStop"))
        assertTrue(starMap.contains("MountMotionStopBanner("))
        assertTrue(starMap.contains("!showGlobalStop"))
        assertTrue(motion.contains("MountMotionType.MANUAL -> false"))
        assertTrue(motion.contains("holdStop || slewing"))
    }

    @Test
    fun plateSolveRecomputesJpegFovFromUserFocalLength() {
        val screen = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PlateSolveScreen.kt"
        )
        assertTrue(screen.contains("SolveOpticsFields("))
        assertTrue(screen.contains("PlateSolveOptics.astapFovDeg"))
        assertTrue(screen.contains("measuredFocalLengthMm"))
        assertTrue(screen.contains("solved_focal_length_mm"))
        assertTrue(!screen.contains("estimated_field_height_deg"))
        val optics = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/SolveOpticsFields.kt"
        )
        assertTrue(optics.contains("fun pixelSizeForSensor"))
        assertTrue(optics.contains("OpticsEquipment.CUSTOM_SENSOR_ID"))
        val polar = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PolarAlignmentScreen.kt"
        )
        assertTrue(polar.contains("SolveOpticsFields("))
        assertTrue(!polar.contains("estimated_field_height_deg"))
        val catalog = read(
            "src/main/java/com/indigo/mobileobservatory/astro/OpticsEquipment.kt"
        )
        assertTrue(catalog.contains("Nikon D5100 (IMX071)"))
        assertTrue(catalog.contains("IMX455"))
        assertTrue(catalog.contains("IMX571"))
        assertTrue(catalog.contains("IMX585"))
        val persist = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        val persistStart = persist.indexOf("fun persistFovPrefs()")
        val persistEnd = persist.indexOf("fun persistImagingFocalLength(")
        assertTrue(persistStart >= 0 && persistEnd > persistStart)
        assertTrue(
            !persist.substring(persistStart, persistEnd).contains("plate_focal_length_mm")
        )
        assertTrue(persist.contains("maybeWritePlateFocalLength("))
        assertTrue(persist.contains("persistImagingFocalLength("))
        assertTrue(persist.contains("StarMapOpticsPrefs.shouldWritePlateFocalLength"))
    }

    @Test
    fun targetLibraryUsesTheStarMapCatalog() {
        val library = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/TargetLibraryScreen.kt"
        )
        assertTrue(library.contains("AssetDeepSkyCatalog("))
        assertTrue(library.contains("catalog.search(query, category)"))
        assertTrue(library.contains("catalog.suggest("))
        assertTrue(!library.contains("DemoCatalog"))
        assertTrue(library.contains("fun TargetLibraryContent("))
    }

    @Test
    fun pushToKeepsTheScreenOnAndMapsSolveFailures() {
        val screen = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PushToExperienceScreen.kt"
        )
        val activity = read("src/main/java/com/indigo/mobileobservatory/MainActivity.kt")
        assertTrue(activity.contains("window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"))
        assertFalse(screen.contains("clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"))
        assertTrue(screen.contains("PhoneSolveCaptureLadder.next"))
        assertTrue(screen.contains("verificationState.consecutiveFailures > 0 -> R.string.sse_retry_now"))
        assertTrue(screen.contains("PushToSolveCopy.messageRes"))
        val copy = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PushToSolveCopy.kt"
        )
        assertTrue(copy.contains("push_to_fail_few_stars"))
        assertTrue(copy.contains("push_to_fail_motion"))
    }

    @Test
    fun toupTekCameraKeepsTheUsbConnectionAlive() {
        val manager = read(
            "src/main/java/com/indigo/mobileobservatory/camera/DahengCameraManager.kt"
        )
        val openStart = manager.indexOf("private fun openToupcamDevice")
        val openEnd = manager.indexOf("private fun closeToupcamUsbConnection")
        assertTrue("openToupcamDevice missing", openStart >= 0 && openEnd > openStart)
        val open = manager.substring(openStart, openEnd)
        val openCallStart = open.indexOf("camera.open(")
        val successStart = open.indexOf("if (ok)", openCallStart)
        val elseStart = open.indexOf("} else {", successStart)
        assertTrue(
            "ToupTek success branch missing",
            openCallStart >= 0 && successStart > openCallStart && elseStart > successStart
        )
        val success = open.substring(successStart, elseStart)
        assertTrue(
            "open() success must keep UsbDeviceConnection; dropping it lets GC close the fd",
            success.contains("toupcamUsbConnection = connection")
        )
        assertTrue(
            "open() success must not close the USB connection",
            !success.contains("connection.close()")
        )
        val closeStart = manager.indexOf("fun closeCamera()")
        val closeEnd = manager.indexOf("fun connectFilterWheel(")
        assertTrue("closeCamera missing", closeStart >= 0 && closeEnd > closeStart)
        assertTrue(
            manager.substring(closeStart, closeEnd).contains("closeToupcamUsbConnection()")
        )
        assertTrue(manager.contains("ToupTekDevices.classify(isfw, iseaf)"))
        assertTrue(manager.contains("ToupTekDevices.Kind.CAMERA"))
        assertTrue(
            "GPM/USB2 ToupTek units may report 0x04B4 or 0x2BA2, not only 0x0547",
            manager.contains("ToupTekDevices.isVendor")
        )
        assertTrue(
            "unknown ToupTek PIDs must still enumerate as cameras",
            !manager.contains("else if (modelName != null)")
        )
        assertTrue(
            "a finished scan must not leave the connect button under an endless spinner",
            !manager.contains("ConnectionState.Enumerating")
        )
        val requestStart = manager.indexOf("private fun requestToupcamPermission")
        val requestEnd = manager.indexOf("private fun openToupcamDevice")
        assertTrue(requestStart >= 0 && requestEnd > requestStart)
        assertTrue(
            "USB permission must be requested on the main thread",
            manager.substring(requestStart, requestEnd).contains("Looper.getMainLooper()")
        )
        val toupcam = read("src/main/java/com/indigo/mobileobservatory/camera/toupcam/ToupcamCamera.kt")
        assertTrue(
            "opening a ToupTek camera must not probe binning by writing the device",
            !toupcam.contains("probeSupportedBins")
        )
        val eaf = read(
            "src/main/java/com/indigo/mobileobservatory/camera/toupcam/EAFController.kt"
        )
        assertTrue(eaf.contains("usbConnection = connection"))
    }

    @Test
    fun scanListsCamerasWithoutStartingPlayerOne() {
        val manager = read(
            "src/main/java/com/indigo/mobileobservatory/camera/DahengCameraManager.kt"
        )
        val enumStart = manager.indexOf("fun enumerateDevices()")
        val enumEnd = manager.indexOf("fun scanAccessories()")
        assertTrue(enumStart >= 0 && enumEnd > enumStart)
        val scan = manager.substring(enumStart, enumEnd)
        assertTrue(
            "listing cameras must not start the Player One SDK",
            !scan.contains("PlayerOneSdkHost.enumerate") && !scan.contains("PlayerOneSdkHost.ensureStarted")
        )
        assertTrue(scan.contains("SDK deferred"))
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val requestStart = viewModel.indexOf("fun requestConnect()")
        val requestEnd = viewModel.indexOf("fun disconnectCamera()")
        assertTrue(requestStart >= 0 && requestEnd > requestStart)
        val request = viewModel.substring(requestStart, requestEnd)
        assertTrue(request.contains("enumerateDevices()"))
        assertTrue(request.contains("_showDevicePicker.value = true"))
        assertTrue(!request.contains("connectCameraBySn"))
    }

    @Test
    fun playerOneConnectionAuthorizesSelectedUsbBeforeEnumeratingSdkCameras() {
        val manager = read("src/main/java/com/indigo/mobileobservatory/camera/DahengCameraManager.kt")
        val start = manager.indexOf("private fun requestPlayerOnePermission(")
        val end = manager.indexOf("private fun openPlayerOneDevice(", start)
        assertTrue(start >= 0 && end > start)
        val connect = manager.substring(start, end)
        val select = connect.indexOf("PlayerOneSdkHost.findUsbForAndroidDevice")
        val authorize = connect.indexOf("PlayerOneSdkHost.requestPermission", select)
        val lookup = connect.indexOf("PlayerOneSdkHost.findForAndroidDevice", authorize)
        assertTrue("select the USB device, authorize it, then enumerate SDK cameras", select >= 0 && authorize > select && lookup > authorize)
    }

    @Test
    fun guideCameraDoesNotTakeTheUsbDeviceHeldByMain() {
        val manager = read(
            "src/main/java/com/indigo/mobileobservatory/camera/DahengCameraManager.kt"
        )
        assertTrue(manager.contains("fun holdsUsbDevice"))
        assertTrue(manager.contains("claimUsbDevice"))
        val detach = manager.substring(
            manager.indexOf("ACTION_USB_DEVICE_DETACHED"),
            manager.indexOf("actionUsbPermission ->")
        )
        assertTrue(
            "unplugging one camera must not disconnect the other session",
            detach.contains("!holdsUsbDevice(usbDevice)")
        )
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val guideStart = viewModel.indexOf("fun requestGuideConnect()")
        val guideEnd = viewModel.indexOf("fun disconnectGuideCamera()")
        assertTrue(guideStart >= 0 && guideEnd > guideStart)
        val guide = viewModel.substring(guideStart, guideEnd)
        assertTrue(guide.contains("camerasAvailableToGuide"))
        assertTrue(guide.contains("holdsUsbDevice"))
        assertTrue(
            "an empty guide list still scans so a guide camera can connect on its own",
            guide.contains("listed.isEmpty()") && guide.contains("enumerateDevices()")
        )
    }

    @Test
    fun wiredOnStepConnectIsLoggedAndDoesNotRaceThePreviousClose() {
        val module = read("src/main/java/com/indigo/mobileobservatory/mount/MountModule.kt")
        assertTrue(module.contains("transportLock.withLock"))
        assertTrue(module.contains("FileLogger.i(TAG, \"disconnectMount\")"))
        assertTrue(module.contains("FileLogger.e(TAG, \"connectUsb failed\", e)"))
        val controller = read(
            "src/main/java/com/indigo/mobileobservatory/mount/Lx200MountController.kt"
        )
        assertTrue(controller.contains("fun handshakeLx200WithoutReset"))
        assertTrue(controller.contains("port.setDTR(false)"))
        assertTrue(controller.contains("FileLogger.i"))
    }

    @Test
    fun previewDownsampleIsDisplayOnly() {
        val processor = read(
            "src/main/java/com/indigo/mobileobservatory/camera/FrameProcessor.kt"
        )
        val bitmapStart = processor.indexOf("fun frameToBitmap(")
        val downStart = processor.indexOf("private fun downsampleForPreview(")
        assertTrue(bitmapStart >= 0 && downStart > bitmapStart)
        assertTrue(
            processor.substring(bitmapStart, downStart).contains("downsampleForPreview(")
        )
        val capture = read(
            "src/main/java/com/indigo/mobileobservatory/recording/FITSWriter.kt"
        )
        assertTrue(!capture.contains("downsampleForPreview"))
        assertTrue(!capture.contains("PreviewScale"))
    }

    @Test
    fun precisionGotoUnifiesEpochsAndExposesOneArcminTolerance() {
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/SkyWorkspaceScreen.kt"
        )
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        val hud = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapHud.kt"
        )
        val mount = read(
            "src/main/java/com/indigo/mobileobservatory/mount/MountModule.kt"
        )
        val math = read(
            "src/main/java/com/indigo/mobileobservatory/mount/PrecisionGoto.kt"
        )
        assertTrue(camera.contains("frame = target.frame"))
        assertTrue(camera.contains("toleranceArcmin = toleranceArcmin"))
        assertTrue(viewModel.contains("EquatorialEpoch.toJnowHours(raHours, decDeg, frame)"))
        assertTrue(viewModel.contains("EquatorialEpoch.j2000DegToJnowHours(direction.raDeg, direction.decDeg)"))
        assertTrue(starMap.contains("PrecisionGotoMath.PREFS_TOLERANCE_ARCMIN"))
        assertTrue(starMap.contains("centerOnRaDec(ra, dec, frame = \"JNOW\")"))
        assertTrue(starMap.contains("onPrecisionGoto(target, currentPrecisionToleranceArcmin())"))
        assertTrue(hud.contains("R.string.precision_goto_tolerance"))
        assertTrue(math.contains("const val TOLERANCE_ARCMIN = 1.0"))
        assertTrue(mount.contains("null -> controller.supportsSync")) // Original star-map/sequence centering policy.
        assertTrue(mount.contains("if (writeSync())"))
        assertTrue(mount.contains("controller.syncTo(solved)"))
        assertTrue(mount.contains("PrecisionGotoMath.withinTolerance(errorArcmin, stopArcmin)"))
    }

    @Test
    fun starMapExposesVisualMountSyncWithoutExpandingTarget() {
        val starMap = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StarMapScreen.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/SkyWorkspaceScreen.kt"
        )
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val mount = read(
            "src/main/java/com/indigo/mobileobservatory/mount/MountModule.kt"
        )
        val gotoIndex = starMap.indexOf("R.string.goto_label")
        val syncIndex = starMap.indexOf("R.string.sync_label")
        val expandedIndex = starMap.indexOf("if (targetExpanded)")
        assertTrue(gotoIndex >= 0)
        assertTrue(syncIndex >= 0)
        assertTrue(expandedIndex >= 0)
        assertTrue(syncIndex < expandedIndex)
        assertTrue(starMap.contains("defaultMinSize(minWidth = 0.dp)"))
        assertTrue(starMap.contains("softWrap = false"))
        assertTrue(starMap.contains("val canSync = mountConnected && mountPointingCapabilities.sync && !mountBusy"))
        assertTrue(starMap.contains("syncConfirmation = target"))
        assertTrue(starMap.contains("R.string.star_map_visual_sync_hint"))
        assertTrue(starMap.contains("interaction = interaction.selectTarget()"))
        assertTrue(!starMap.contains("R.string.star_map_sync_visual_caption"))
        assertTrue(camera.contains("mountPointingCapabilities = mountCapabilities"))
        assertTrue(camera.contains("frame = target.frame"))
        assertTrue(viewModel.contains("fun syncMountToTarget("))
        assertTrue(viewModel.contains("EquatorialEpoch.toJnowHours(raHours, decDeg, frame)"))
        assertTrue(mount.contains("if (!controller.supportsSync)"))
        assertTrue(mount.contains("controller.syncTo(target)"))
        assertTrue(mount.contains("Visual sync: mount stays put"))
    }

    @Test
    fun sequenceHasItsOwnEditAndStatusPages() {
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val shell = read("src/main/java/com/indigo/mobileobservatory/ui/screens/ObservatoryShell.kt")
        val tools = read("src/main/java/com/indigo/mobileobservatory/ui/components/CameraPreviewTools.kt")
        val sequence = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/SequenceScreen.kt"
        )
        assertTrue(shell.contains("ObservatoryDestination.SEQUENCE"))
        assertTrue(tools.contains("R.string.tab_sequence"))
        assertTrue(shell.contains("SequenceScreen("))
        assertTrue(shell.contains("SequenceProgressStrip("))
        assertTrue(camera.contains("showSequence = SequenceFeature.ENABLED"))
        assertTrue(shell.contains("ObservatoryDestination.SEQUENCE -> if (SequenceFeature.ENABLED)"))
        assertTrue(sequence.contains("R.string.sequence_edit"))
        assertTrue(sequence.contains("R.string.sequence_status"))
        assertTrue(!camera.contains("SequenceScreen("))
    }

    @Test
    fun recordBarOffersFitsAsACrashSafeFormat() {
        val bar = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/RecordBar.kt"
        )
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val player = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PlayerScreen.kt"
        )
        assertTrue(bar.contains("""listOf("SER", "PSER", "MP4", "FITS")"""))
        assertTrue(bar.contains(".size(48.dp)"))
        assertTrue(viewModel.contains("enum class RecordFormat { SER, PSER, MP4, FITS }"))
        assertTrue(viewModel.contains("FitsSequenceWriter"))
        // Concrete FITS/session discovery is exercised by MediaLibraryTest.
        assertTrue(player.contains("MediaLibrary.list"))
    }

    @Test
    fun imageViewerRenameReusesTheRecentLibraryIndex() {
        val player = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/PlayerScreen.kt"
        )
        assertTrue(player.contains("indexedMedia"))
        assertTrue(player.contains("MediaLibrary.list(recordingsDir, capturesDir, MediaCategory.RECENT, excludeFile)"))
        assertTrue(player.contains("MediaRename.rename(original, name, indexed"))
        // File-system work stays off the main thread, and directories cannot be renamed.
        assertTrue(player.contains("Dispatchers.IO"))
        assertTrue(player.contains("enabled = fileInfo.file.isFile && !exporting"))
    }

    @Test
    fun liveStackingIsOwnedByTheToolsSectionAndTheCapturePreviewStaysCameraOnly() {
        val tools = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/CameraPreviewTools.kt"
        )
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val shell = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/ObservatoryShell.kt"
        )
        val toolsScreen = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/ToolsScreen.kt"
        )
        // The preview overflow menu carries no live-stack entry any more.
        assertTrue(!tools.contains("onOpenLiveStack"))
        assertTrue(!tools.contains("R.string.stack_live"))
        // The capture workspace shows the camera frame, never the accumulated stack.
        assertTrue(!camera.contains("stacking.livePreview"))
        assertTrue(!camera.contains("showLiveStack"))
        assertTrue(!camera.contains("EaaSessionBar"))
        // The tool section keeps the entry.
        assertTrue(toolsScreen.contains("onOpenLiveStacking"))
        assertTrue(toolsScreen.contains("R.string.stack_live"))
        // No workspace shows the live-session bar outside the tool page.
        assertTrue(!shell.contains("EaaSessionBar"))
    }

    @Test
    fun solarScanBackgroundCancellationLivesAtThePersistentShellHost() {
        val shell = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/ObservatoryShell.kt"
        )
        val screen = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/SolarScanScreen.kt"
        )
        val lifecycle = shell.substringAfter("val observer = LifecycleEventObserver")
            .substringBefore("lifecycleOwner.lifecycle.addObserver(observer)")
        val onStop = lifecycle.substringAfter("if (event == Lifecycle.Event.ON_STOP")
            .substringBefore("if (event == Lifecycle.Event.ON_START)")
        assertTrue("The shell must cancel solar work on backgrounding", onStop.contains("solarScanViewModel.cancel()"))
        assertTrue("The scan page must not register another background observer", !screen.contains("LifecycleEventObserver"))
        val reconstruction = screen.substringAfter("private fun ReconstructionTab(")
            .substringBefore("private fun SolarSourceDialog(")
        assertTrue("The reconstruction button must still allow manual cancellation",
            reconstruction.contains("if (state.busy) viewModel.cancel()"))
    }

    @Test
    fun theCapturePreviewShowsOnlyTheSaveNoticeForThreeSeconds() {
        val camera = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt"
        )
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        assertTrue(camera.contains("captureNotice"))
        assertTrue(!camera.contains("viewModel.statusMessage"))
        assertTrue(viewModel.contains("private const val CAPTURE_NOTICE_MS = 3_000L"))
        assertTrue(viewModel.contains("showCaptureNotice(app.getString(R.string.saved_file"))
        // A failed save is logged; it never covers the picture.
        val fitsCatch = viewModel.substring(
            viewModel.indexOf("Log.e(TAG, \"captureFits failed\""),
            viewModel.indexOf("private fun captureJpg()")
        )
        assertTrue(!fitsCatch.contains("showCaptureNotice"))
        val jpgCatch = viewModel.substring(
            viewModel.indexOf("FileLogger.e(TAG, \"captureJpg failed\""),
            viewModel.indexOf("private fun saveJpegFileToGallery")
        )
        assertTrue(!jpgCatch.contains("showCaptureNotice"))
    }

    @Test
    fun aFailedSaveReachesTheUserThroughTheShortToast() {
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val toast = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StatusMessageToast.kt"
        )
        // Every save path reports its failure. A silent failure would leave the
        // user without a file and without a reason.
        val fitsCatch = viewModel.substring(
            viewModel.indexOf("Log.e(TAG, \"captureFits failed\""),
            viewModel.indexOf("private fun captureJpg()")
        )
        assertTrue(fitsCatch.contains("_statusMessage.value = app.getString(R.string.capture_error_detail"))
        val stillCatch = viewModel.substring(
            viewModel.indexOf("Log.e(TAG, \"captureJpg still failed\""),
            viewModel.indexOf("private fun saveJpegFileToGallery")
        )
        assertTrue(stillCatch.contains("_statusMessage.value = app.getString(R.string.capture_error_detail"))
        val jpgCatch = viewModel.substring(
            viewModel.indexOf("FileLogger.e(TAG, \"captureJpg failed\""),
            viewModel.indexOf("private fun saveJpegFileToGallery")
        )
        assertTrue(jpgCatch.contains("_statusMessage.value = app.getString(R.string.capture_error_detail"))
        // The toast carries the device message, so the failure stays visible
        // without covering the picture.
        assertTrue(toast.contains("viewModel.statusMessage"))
        assertTrue(toast.contains("Toast.makeText"))
        assertTrue(toast.contains("consumeStatusMessage(message)"))
    }

    @Test
    fun consumedStatusMessagesCanBeShownAgain() {
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val consume = viewModel.substring(
            viewModel.indexOf("internal fun consumeStatusMessage"),
            viewModel.indexOf("private val _captureNotice")
        )
        assertTrue(consume.contains("if (_statusMessage.value == shown) _statusMessage.value = \"\""))
    }

    @Test
    fun aFullScreenPictureHidesTheNavigationRailAsWell() {
        val shell = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/ObservatoryShell.kt"
        )
        // The wide layout keeps the navigation in a rail. The full-screen
        // picture has to take the rail away as well.
        val railStatement = shell.substring(
            shell.indexOf("val rail ="),
            shell.indexOf("val railLabels =")
        )
        assertTrue(railStatement.contains("!immersion.pictureFullScreen"))
        // The bottom bar already steps aside for the full-screen picture.
        assertTrue(shell.contains("!immersion.pictureFullScreen && !rail"))
    }

    @Test
    fun stillSourcesAreSelectedByCaptureModeAndWhiteBalanceAppliesToTheSameFrame() {
        val viewModel = read(
            "src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt"
        )
        val processor = read(
            "src/main/java/com/indigo/mobileobservatory/camera/FrameProcessor.kt"
        )
        val fits = viewModel.substringAfter("private fun captureFits()").substringBefore("private fun captureJpg()")
        // QHY600M continuous preview needs a fresh, separately triggered FITS exposure.
        assertTrue(fits.contains("if (cam is QhyCamera && cam.isContinuous16Capture)"))
        assertTrue(fits.contains("save(captureQhyFitsFrame(cam))"))
        assertTrue(fits.contains("else awaitDisplayedScienceFrame(owner = \"photo_fits\", write = save)"))
        assertTrue(viewModel.substringAfter("private suspend fun captureQhyFitsFrame").substringBefore("suspend fun captureSequenceLight")
            .contains("withQhySingleExposure(cam)"))
        assertTrue(viewModel.contains("awaitDisplayedScienceFrame(owner = \"photo_jpg\")"))
        assertTrue(viewModel.contains("captureFrameProcessor.inheritDisplayStateFrom(frameProcessor)"))
        // The auto white balance is estimated before the pixel loop of the same frame.
        val rgb24 = processor.substring(
            processor.indexOf("private fun fillRgb24Pixels"),
            processor.indexOf("private fun computeRgb24Wb")
        )
        val estimate = rgb24.indexOf("computeRgb24Wb(frame, w, h)")
        val pixels = rgb24.indexOf("for (i in 0 until totalPixels)")
        assertTrue(estimate > 0 && pixels > estimate)
        val rgb48 = processor.substring(
            processor.indexOf("private fun fillRgb48Pixels"),
            processor.indexOf("private fun computeRgb48Wb")
        )
        val estimate48 = rgb48.indexOf("computeRgb48Wb(frame, w, h)")
        val pixels48 = rgb48.indexOf("for (i in 0 until totalPixels)")
        assertTrue(estimate48 > 0 && pixels48 > estimate48)
    }

    @Test
    fun theStackedPictureOpensAFullScreenViewerWithZoomAndRotation() {
        val stacking = read(
            "src/main/java/com/indigo/mobileobservatory/ui/screens/StackingScreen.kt"
        )
        val viewer = read(
            "src/main/java/com/indigo/mobileobservatory/ui/components/FullscreenImageViewer.kt"
        )
        assertTrue(stacking.contains("FullscreenImageViewer("))
        assertTrue(stacking.contains("fullscreenImage = true"))
        assertTrue(stacking.contains("fullscreenImage -> fullscreenImage = false"))
        // A magnify control opens the viewer, so it does not depend on a hidden gesture.
        assertTrue(stacking.contains("stack-fullscreen-open"))
        // The system back button closes the viewer.
        assertTrue(viewer.contains("BackHandler(onBack = onDismiss)"))
        // Pinch zoom, drag and rotation.
        assertTrue(viewer.contains("detectTransformGestures"))
        assertTrue(viewer.contains("detectTapGestures"))
        assertTrue(viewer.contains("rotation = (rotation + 90) % 360"))
    }

    @Test
    fun solarLineSelectionUsesTheCapturePreviewAndTheSharedRoiDraft() {
        val tools = read("src/main/java/com/indigo/mobileobservatory/ui/components/CameraPreviewTools.kt")
        val capture = read("src/main/java/com/indigo/mobileobservatory/ui/screens/CameraScreen.kt")
        assertTrue(tools.contains("onClick = { menu = PreviewMenu.SOLAR }"))
        val submenu = tools.substringAfter("private fun SolarPreviewMenu(").substringBefore("private fun PreviewChromeButton")
        assertTrue(submenu.contains("R.string.solar_capture_find_roi"))
        assertTrue(submenu.contains("R.string.solar_hardware_tab"))
        assertTrue(submenu.contains("R.string.solar_scan_reconstruct"))
        assertTrue(capture.contains("onFindSolarRoi = if (hasSpectralRoi) ::findSolarRoi else null"))
        val findSolarRoi = capture.substringAfter("fun findSolarRoi()").substringBefore("val previousRevision")
        assertTrue(findSolarRoi.contains("!(interpretedFrameFormat ?: pixelFormat).isMono -> R.string.solar_capture_use_mono"))
        assertTrue(capture.contains("proposedRoi = if (supportsHostRoi) draftRoi else null"))
        assertTrue(capture.contains("onApplyRoi = ::applyDraftRoi"))
        assertTrue(capture.contains("onClick = ::applyDraftRoi"))
    }

    @Test
    fun solarScanOffersTrackingSetupAndRequiresVerifiedSolarRate() {
        val screen = read("src/main/java/com/indigo/mobileobservatory/ui/screens/SolarScanScreen.kt")
        val mount = read("src/main/java/com/indigo/mobileobservatory/mount/MountModule.kt")
        assertTrue(screen.contains("camera.setMountTrackingRate(MountTrackingRate.SOLAR)"))
        val mountSetup = screen.substringAfter("val mountSetupBlocker = when {").substringBefore("val timedBlocker")
        assertTrue(mountSetup.contains("!solarTracking -> R.string.solar_hardware_tracking_required"))
        assertTrue(screen.substringAfter("val timedBlocker =").substringBefore("val canSetRate")
            .contains("mountSetupBlocker"))
        val timedActions = screen.substringAfter("internal fun SolarTrialActions(")
            .substringBefore("private fun SolarPreviewButton(")
        assertTrue(timedActions.contains("enabled = timedBlocker == null, onClick = { onTrial(MountDirection.WEST) }"))
        assertTrue(timedActions.contains("enabled = timedBlocker == null, onClick = { onTrial(MountDirection.EAST) }"))
        assertTrue(mount.contains("readMountTrackingLocked().rate == MountTrackingRate.SOLAR"))
    }

    @Test
    fun solarTasksWaitForStartupMaintenanceBeforeTouchingTaskFiles() {
        val viewModel = read("src/main/java/com/indigo/mobileobservatory/ui/viewmodel/SolarScanViewModel.kt")
        val manual = viewModel.substringAfter("fun reconstructSelected()").substringBefore("\n    fun ")
        val manualWait = manual.indexOf("startupMaintenance.join()")
        assertTrue(manualWait in 0 until manual.indexOf("SolarSourceIdentity.of("))
        assertTrue(manualWait < manual.indexOf("repository.createStaging("))
        val hardware = viewModel.substringAfter("private fun launchHardware(").substringBefore("\n    fun ")
        assertTrue(hardware.indexOf("startupMaintenance.join()") in 0 until hardware.indexOf("run(operationObserver("))
    }

    @Test
    fun solarScanChecksItsStartBeforeRecordingAndAgainBeforeMovement() {
        val capture = read("src/main/java/com/indigo/mobileobservatory/ui/viewmodel/SolarHardwareCapture.kt")
            .substringAfter("suspend fun capture(").substringBefore("private suspend fun sweep(")
        val startCheck = "readStart(direction, calibration)"
        val firstCheck = capture.indexOf(startCheck)
        val recording = capture.indexOf("camera.startSolarSer(")
        val secondCheck = capture.indexOf(startCheck, firstCheck + startCheck.length)
        assertTrue(firstCheck in 0 until recording)
        assertTrue(secondCheck in (recording + 1) until capture.indexOf("val during = sweep("))
    }

    @Test
    fun solarMountTestCanRunWithoutCameraAndUsesTheOwnedTimedMotion() {
        val screen = read("src/main/java/com/indigo/mobileobservatory/ui/screens/SolarScanScreen.kt")
        val controls = screen.substringAfter("val testEnabled =").substringBefore("trials.forEach")
        assertTrue(controls.contains("mountSetupBlocker == null && !state.busy && !mountBusy && !motion.isActive"))
        assertTrue(controls.contains("!recording && !finalizing"))
        assertTrue(controls.contains("viewModel.testMountMotion(camera, MountDirection.WEST)"))
        assertTrue(controls.contains("viewModel.testMountMotion(camera, MountDirection.EAST)"))
        val viewModel = read("src/main/java/com/indigo/mobileobservatory/ui/viewmodel/SolarScanViewModel.kt")
        val testMotion = viewModel.substringAfter("internal fun testMountMotion(").substringBefore("internal fun finishTrial(")
        assertTrue(testMotion.contains("camera.withSolarMount"))
        assertTrue(testMotion.contains("mount, direction, SOLAR_MOUNT_TEST_MS, finishTrial = null"))
        assertTrue(testMotion.contains("awaitSolarMountStop(mount)"))
        assertFalse(testMotion.contains("SolarHardwareCapture"))
    }

    @Test
    fun solarCaptureAndRegularRecordingShareTheRecordingAdmissionLock() {
        val camera = read("src/main/java/com/indigo/mobileobservatory/ui/viewmodel/CameraViewModel.kt")
        val lease = camera.substringAfter("internal suspend fun <T> withSolarCapture(")
            .substringBefore("internal suspend fun withSolarMount(")
        val claim = lease.substringBefore("return operation()")
        assertTrue(claim.indexOf("synchronized(recordingLifecycleLock)") in 0 until claim.indexOf("solarCaptureOwned = true"))
        assertTrue(claim.contains("!_isRecording.value && !_recordingFinalizing.value && recordingWriteSession == null"))
        assertTrue(lease.substringAfter("finally").contains("solarCaptureOwned = false"))
        val start = camera.substringAfter("private fun startRecording(").substringBefore("val fmt =")
        assertTrue(start.contains("synchronized(recordingLifecycleLock)"))
        assertTrue(start.contains("solarCadence == null && solarCaptureOwned"))
    }

    private fun read(relative: String): String {
        val candidates = listOf(File(relative), File("app/$relative"))
        val file = candidates.firstOrNull { it.isFile }
        assertTrue("missing $relative", file != null)
        return file!!.readText()
    }
}
