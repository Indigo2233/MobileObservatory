package com.indigo.mobileobservatory.pointing

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.OpticsTrainId
import com.indigo.mobileobservatory.astro.PointingOpticsConfiguration
import com.indigo.mobileobservatory.astro.StarMapOpticsPrefs
import com.indigo.mobileobservatory.camera.*
import com.indigo.mobileobservatory.stacking.PixelTraits
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** Real VM entry points with a fake camera; never connect or command physical hardware. */
class PointingReferencePreflightInstrumentedTest {
    private class TestApplication(base: Context) : Application() {
        private val prefix = "reference-preflight-${System.nanoTime()}-"
        val isolatedFiles = File(base.filesDir, prefix).also { it.mkdirs() }
        init { attachBaseContext(base) }
        override fun getFilesDir(): File = isolatedFiles
        override fun getExternalFilesDir(type: String?): File = File(isolatedFiles, "external/${type ?: "root"}").also { it.mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences(prefix + name, mode)
    }
    private class FakeCamera(val replay: ByteArray? = null, val bayer: Boolean = false, serial: String = "preflight") : Camera {
        override val isOpen = MutableStateFlow(true)
        override val isCapturing = MutableStateFlow(true)
        override val cameraInfo = when {
            replay == null -> CameraInfo("WF fake", serial, 1024, 768, 16, pixelSizeUm = 3.75f)
            bayer -> CameraInfo("IMX585 replay", "source-pixels", 3856, 2180, 8, pixelSizeUm = 2.9f)
            else -> CameraInfo("IMX585 replay", "binned-source-pixels", 1928, 1090, 16, pixelSizeUm = 5.8f)
        }
        override val exposureRange = FloatRange(1000f, 30_000_000f, 1_000_000f)
        override val gainRange = FloatRange(0f, 100f, 0f)
        override val currentExposureUs = 1_000_000f
        override val currentGain = 0f
        override val currentPixelFormat = if (bayer) PixelFormat.BAYER_RG8 else PixelFormat.MONO16
        override val supportedPixelFormats = listOf(currentPixelFormat)
        override val currentRoi = Roi(0, 0, cameraInfo.sensorWidth, cameraInfo.sensorHeight)
        override val cropInfo = CropInfo(0, 0, currentRoi.width, currentRoi.height)
        override val hwExposureMaxUs = 30_000_000f
        override var longExposureEnabled = false
        override val sciencePixelTraits = PixelTraits(validBits = currentPixelFormat.nativeBits)
        override val scienceCaptureGeneration get() = 7L + starts
        private var packet: Job? = null
        val firstStart = CompletableDeferred<Unit>()
        val gainWrite = CompletableDeferred<Unit>()
        var onGainWrite: () -> Unit = {}
        var starts = 0
        var stops = 0
        override fun close() { packet?.cancel(); isOpen.value = false; isCapturing.value = false }
        override fun startCapture(callback: FrameCallback) {
            starts++
            isCapturing.value = true
            firstStart.complete(Unit)
            val payload = replay ?: return
            val generation = scienceCaptureGeneration
            packet = CoroutineScope(Dispatchers.Default).launch {
                delay((currentExposureUs / 1000).toLong())
                callback.onFrame(FrameData(payload.copyOf(), currentRoi.width, currentRoi.height,
                    currentPixelFormat, generation, System.currentTimeMillis(), generation))
            }
        }
        override fun stopCapture() { packet?.cancel(); stops++; isCapturing.value = false }
        override fun setExposureTime(us: Float) = Unit
        override fun setGain(value: Float) { gainWrite.complete(Unit); onGainWrite() }
        override fun setPixelFormat(format: PixelFormat) = Unit
        override fun setRoi(roi: Roi) = Unit
        override fun resetRoi() = Unit
        override fun recycleBuffer(buf: ByteArray) = Unit
    }
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: TestApplication
    private lateinit var store: ViewModelStore
    private lateinit var vm: CameraViewModel
    private lateinit var camera: FakeCamera

    @Before fun createVm() {
        app = TestApplication(instrumentation.targetContext.applicationContext)
        app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit().putBoolean("update_auto_check", false).commit()
        store = ViewModelStore()
        camera = FakeCamera()
        instrumentation.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
            vm.cameraManager.javaClass.getDeclaredField("activeCamera").apply { isAccessible = true }.set(vm.cameraManager, camera)
        }
    }
    @After fun clearVm() {
        instrumentation.runOnMainSync { store.clear() }
        // Test catalog may be a symlink to an explicitly provisioned, reusable local D20.
        val index = File(app.filesDir, "astap").toPath()
        if (java.nio.file.Files.isSymbolicLink(index)) java.nio.file.Files.delete(index)
        app.isolatedFiles.deleteRecursively()
    }

    private fun selectPrimaryCameraOptics() {
        app.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE).edit()
            .putString("star_map_fov_mode", "SENSOR")
            .putString(StarMapOpticsPrefs.focalOverrideKey(OpticsTrainId.PRIMARY), "450")
            .putBoolean(PointingOpticsConfiguration.confirmationKey(OpticsTrainId.PRIMARY), true).commit()
    }

    private fun attachGuide(guide: Camera) {
        val manager = vm.guideCameraManager
        manager.javaClass.getDeclaredField("activeCamera").apply { isAccessible = true }.set(manager, guide)
    }

    private fun prepareReferenceCapture() {
        selectPrimaryCameraOptics()
        File(app.filesDir, "astap").also { it.mkdirs() }.resolve("d50_preflight_fixture.1476").writeBytes(byteArrayOf(0))
    }

    @Test fun guideExposureProtectsSharedCaptureSettingsAndPauseButAllowsASecondCamera(): Unit = runBlocking {
        val guide = FakeCamera()
        attachGuide(guide)
        vm.setGuideExposureRunning(true)
        withTimeout(5_000) { while (!vm.guideExposing.value) delay(20) }
        val busy = app.getString(R.string.capture_camera_in_use_by_guider)
        vm.setGain(30f)
        assertEquals(busy, vm.statusMessage.value)
        vm.toggleLongExposure()
        assertFalse(camera.longExposureEnabled)
        var saveError: String? = null
        vm.saveCameraDefaults(com.indigo.mobileobservatory.settings.CameraDefaults(gain = 30f),
            onSaved = { fail("Guide-owned settings were saved") }, onFailure = { saveError = it.message })
        assertEquals(busy, saveError)
        vm.togglePreviewPause()
        assertFalse(vm.previewPaused.value)
        assertTrue(vm.guideExposureRequested.value)
        assertFalse(camera.gainWrite.isCompleted)
        assertEquals(0, camera.starts)
        assertEquals(0, camera.stops)
        assertEquals(app.getString(R.string.solar_trial_capture_busy),
            runCatching { vm.withSolarCapture { fail("Guide exposure owned this sensor") } }.exceptionOrNull()?.message)

        val second = FakeCamera(serial = "independent-guider")
        attachGuide(second)
        vm.setGain(30f)
        withTimeout(5_000) { camera.firstStart.await() }
        assertTrue(camera.gainWrite.isCompleted)
        assertTrue(vm.guideExposureRequested.value)
        vm.togglePreviewPause()
        withTimeout(5_000) { while (camera.isCapturing.value) delay(20) }
        assertTrue(vm.previewPaused.value)
        assertTrue(second.isCapturing.value)
        assertEquals(0, second.stops)
    }

    @Test fun primarySdkWriteReservesOnlyItsPhysicalCameraUntilRestart(): Unit = runBlocking {
        val guide = FakeCamera()
        attachGuide(guide)
        val gate = java.util.concurrent.CountDownLatch(1)
        camera.onGainWrite = { check(gate.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
        vm.setGain(30f)
        try {
            withTimeout(5_000) { camera.gainWrite.await() }
            vm.setGuideExposureRunning(true)
            assertEquals(app.getString(R.string.wfa_capture_busy), vm.guideStatus.value)
            assertFalse(vm.guideExposureRequested.value)
            val second = FakeCamera(serial = "independent-guider")
            attachGuide(second)
            vm.setGuideGain(25f)
            withTimeout(5_000) { second.gainWrite.await() }
        } finally { gate.countDown() }
        withTimeout(5_000) { camera.firstStart.await() }
    }

    @Test fun primaryCaptureRejectsGuideCommandsOnTheSameSerialButAllowsASecondCamera(): Unit = runBlocking {
        prepareReferenceCapture()
        val alias = FakeCamera() // Independent adapter handle with the same physical serial.
        attachGuide(alias)
        val job = launch(Dispatchers.Default) { vm.captureMainPushReference(requireNotNull(vm.primaryReferenceCameraId())) }
        try {
            withTimeout(10_000) { camera.firstStart.await() }
            val busy = app.getString(R.string.wfa_capture_busy)
            vm.startGuiding()
            assertEquals(app.getString(R.string.guide_operation_busy), vm.guideStatus.value)
            vm.startGuideCalibration()
            assertEquals(busy, vm.guideStatus.value)
            vm.setGuideRunning(true)
            assertEquals(busy, vm.guideStatus.value)
            vm.setGuideGain(22f)
            vm.setGuideExposure(500_000f)
            vm.setGuidePixelFormat(PixelFormat.MONO16)
            vm.setGuideExposureRunning(false)
            assertEquals(busy, vm.guideStatus.value)
            assertFalse(alias.gainWrite.isCompleted)
            assertEquals(0, alias.starts)
            assertEquals(0, alias.stops)
            val second = FakeCamera(serial = "another-sensor")
            attachGuide(second)
            vm.setGuideGain(22f)
            withTimeout(5_000) { second.gainWrite.await() }
            assertTrue(job.isActive)
        } finally { job.cancelAndJoin() }
        assertTrue(vm.pointingRepository.directObservations.value.isEmpty())
    }

    @Test fun guideSdkWriteBlocksAConcurrentMainReferenceUntilItFinishes(): Unit = runBlocking {
        prepareReferenceCapture()
        val gate = java.util.concurrent.CountDownLatch(1)
        val alias = FakeCamera().also { it.onGainWrite = { gate.await(10, java.util.concurrent.TimeUnit.SECONDS) } }
        attachGuide(alias)
        vm.setGuideGain(22f)
        try {
            withTimeout(5_000) { alias.gainWrite.await() }
            assertEquals(app.getString(R.string.wfa_wait_settings),
                runCatching { vm.captureAuxiliaryReference() }.exceptionOrNull()?.message)
            assertEquals(app.getString(R.string.solar_trial_capture_busy),
                runCatching { vm.withSolarCapture { fail("Guide write still owns this sensor") } }.exceptionOrNull()?.message)
            // Replacing the active adapter does not mean the old blocking SDK write has returned.
            attachGuide(FakeCamera(serial = "replacement-guider"))
            val failure = runCatching { vm.captureMainPushReference(requireNotNull(vm.primaryReferenceCameraId())) }.exceptionOrNull()
            assertEquals(app.getString(R.string.sse_main_camera_busy), failure?.message)
            assertEquals(0, camera.starts)
            assertEquals(0, camera.stops)
        } finally { gate.countDown() }
        withTimeout(5_000) { while(vm.mainPushReferenceBlocker(true) != null) delay(20) }
    }

    @Test fun guideChecksPrimaryOpticsAndRefusesUnrelatedRecordingOrChangedSensorBeforeCapture() = runBlocking {
        assertEquals(app.getString(R.string.sse_main_optics_needed), vm.mainPushReferenceBlocker())
        selectPrimaryCameraOptics()
        assertEquals(app.getString(R.string.precision_goto_need_d50), vm.mainPushReferenceBlocker())
        val field = vm.javaClass.getDeclaredField("_isRecording").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val recording = field.get(vm) as MutableStateFlow<Boolean>
        recording.value = true
        try {
            assertEquals(app.getString(R.string.sse_main_camera_busy), vm.mainPushReferenceBlocker(true))
            val error = runCatching { vm.captureMainPushReference(requireNotNull(vm.primaryReferenceCameraId())) }.exceptionOrNull()
            assertEquals(app.getString(R.string.sse_main_camera_busy), error?.message)
        } finally { recording.value = false }
        val changed = runCatching { vm.captureMainPushReference("another-camera") }.exceptionOrNull()
        assertEquals(app.getString(R.string.sse_main_camera_needed), changed?.message)
        assertEquals(0, camera.starts)
        assertEquals(0, camera.stops)
        assertTrue(vm.pointingRepository.directObservations.value.isEmpty())
    }

    @Test fun fieldGotoRequiresTheCurrentMainExposureAndAnIdleCameraBeforeReachingTheMount() {
        prepareReferenceCapture()
        instrumentation.runOnMainSync {
            @Suppress("UNCHECKED_CAST")
            val connection = vm.cameraManager.javaClass.getDeclaredField("_connectionState").apply { isAccessible = true }
                .get(vm.cameraManager) as MutableStateFlow<ConnectionState>
            connection.value = ConnectionState.Connected(camera.cameraInfo)
            val request = com.indigo.mobileobservatory.mount.FieldMountRequest(
                com.indigo.mobileobservatory.mount.FieldMountAction.OFFSET_CENTER, MountModelRevision(0, 0, 0, "EQ"))
            val primary = OpticalObservation("main-frame", OpticalIdentity("telescope", "axis", "primary"),
                ObservationStamp(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), 500, 2),
                SkyDirection(45.0, 20.0), null, null, .01, OpticalObservationKind.MAIN_PLATE,
                acquisitionDeviceId = requireNotNull(vm.primaryReferenceCameraId()))
            fun reject(reference: OpticalObservation?, reason: String) {
                assertFalse(vm.startPrecisionGoto("M45", 3.0, 20.0, "J2000", fieldRequest = request, fieldReference = reference))
                assertEquals(reason, vm.precisionGotoProgress.value.message)
                assertFalse(vm.mountMotionState.value.isActive)
            }
            val measureAgain = app.getString(R.string.field_mount_measure_again)
            reject(null, measureAgain)
            reject(primary, measureAgain) // A caller cannot invent a reference that the repository never received.
            val wrongCamera = primary.copy(acquisitionDeviceId = "previous-camera")
            vm.pointingRepository.recordDirectObservation(wrongCamera)
            reject(wrongCamera, measureAgain)
            vm.pointingRepository.recordDirectObservation(primary)
            @Suppress("UNCHECKED_CAST")
            val recording = vm.javaClass.getDeclaredField("_isRecording").apply { isAccessible = true }
                .get(vm) as MutableStateFlow<Boolean>
            recording.value = true
            try {
                reject(primary, app.getString(R.string.wfp_reference_busy))
            } finally { recording.value = false }
            // With matching optical evidence and a free camera, the next check is the mount connection.
            reject(primary, "Connect the mount before precision GOTO")
        }
    }

    @Test fun changingThePrimaryOpticalPathDuringExposureDiscardsTheFrame(): Unit = runBlocking {
        selectPrimaryCameraOptics()
        // This sample must be rejected before reaching ASTAP.
        File(app.filesDir, "astap").also { it.mkdirs() }.resolve("d50_preflight_fixture.1476").writeBytes(byteArrayOf(0))
        camera = FakeCamera(ByteArray(1928 * 1090 * 2))
        vm.cameraManager.javaClass.getDeclaredField("activeCamera").apply { isAccessible = true }.set(vm.cameraManager, camera)
        val id = requireNotNull(vm.primaryReferenceCameraId())
        val outcome = async(Dispatchers.Default) { runCatching { vm.captureMainPushReference(id) } }
        withTimeout(10_000) { camera.firstStart.await() }
        vm.pointingRepository.invalidateOpticalPath("primary", "optics physically changed")
        val failure = withTimeout(10_000) { outcome.await() }.exceptionOrNull()
        assertEquals(app.getString(R.string.wfp_configuration_changed), failure?.message)
        assertTrue(vm.pointingRepository.directObservations.value.isEmpty())
        assertTrue(camera.isCapturing.value)
        assertFalse(vm.mountMotionState.value.isActive)
    }

    @Test fun realImx585ReplayMeasuresPrimaryAxisThroughNativeAstap(): Unit = runBlocking { replayKnownField(bayer = false) }
    @Test fun originalWeakBayerReplayMeasuresPrimaryAxisAtFullResolution(): Unit = runBlocking { replayKnownField(bayer = true) }

    /** Both the untouched RGGB detector counts and their 2×2 sum exercise the real VM and
     * packaged native ASTAP. The full D20 catalog can be provisioned separately on the test device. */
    private suspend fun replayKnownField(bayer: Boolean) {
        val index = File(instrumentation.targetContext.cacheDir, "sse-p2-d20")
        org.junit.Assume.assumeTrue("Full reference D20 index was not provisioned", index.listFiles()?.size == 1476)
        android.system.Os.symlink(index.absolutePath, File(app.filesDir, "astap").absolutePath)
        selectPrimaryCameraOptics()
        val file = File(app.filesDir, "replay.fits")
        instrumentation.context.assets.open("weak-cfa.fits").use { input -> file.outputStream().use(input::copyTo) }
        val offset = com.indigo.mobileobservatory.util.FitsHeaderParser.read(file).dataOffset
        val raw = ByteArray(3856 * 2180)
        java.io.RandomAccessFile(file, "r").use { it.seek(offset); it.readFully(raw) }
        val pixels = if (bayer) raw else ByteArray(raw.size / 2).also { binned ->
            for (y in 0 until 1090) for (x in 0 until 1928) {
                val i = 2 * y * 3856 + 2 * x
                val sum = (raw[i].toInt() and 255) + (raw[i + 1].toInt() and 255) +
                    (raw[i + 3856].toInt() and 255) + (raw[i + 3857].toInt() and 255)
                val j = 2 * (y * 1928 + x)
                binned[j] = sum.toByte()
                binned[j + 1] = (sum ushr 8).toByte()
            }
        }
        camera = FakeCamera(pixels, bayer)
        vm.cameraManager.javaClass.getDeclaredField("activeCamera").apply { isAccessible = true }.set(vm.cameraManager, camera)
        val id = requireNotNull(vm.primaryReferenceCameraId())
        assertNull(vm.mainPushReferenceBlocker())
        val snapshot = withTimeout(130_000) { vm.captureMainPushReference(id) }
        val axis = snapshot.observation.direction
        val known = SkyDirection(26.33455630945, -13.69720215663)
        val residual = known.vector().angleDeg(axis.vector())
        android.util.Log.i("MainPushReplay", "${camera.currentPixelFormat} ASTAP J2000 ${axis.raDeg},${axis.decDeg}; field=${snapshot.fieldDeg}; residualDeg=$residual")
        assertTrue("ASTAP residual $residual deg", residual < .015)
        assertTrue(snapshot.comparison(known, null, null)!!.inExposure)
        assertEquals(OpticalObservationKind.MAIN_PLATE, snapshot.observation.kind)
        assertEquals(id, snapshot.observation.acquisitionDeviceId)
        assertEquals(camera.cameraInfo.sensorWidth, snapshot.observation.geometry?.width)
        assertEquals(camera.cameraInfo.sensorHeight, snapshot.observation.geometry?.height)
        assertTrue(vm.pointingRepository.directObservations.value.contains(snapshot.observation))
        assertFalse(File(app.cacheDir, "${snapshot.observation.id}.fits").exists())
        assertFalse(vm.mountMotionState.value.isActive)
    }

    @Test fun missingDatabaseRejectsAutomaticMotionAndDirectReferenceUsingTheSamePrecondition() = runBlocking {
        assertEarlyRejection(R.string.precision_goto_need_d50)
    }
    @Test fun pausedPreviewRejectsAutomaticMotionBeforeLookingForSiteOrSendingGoto() = runBlocking {
        // Presence-only fixture: no test executes ASTAP or claims this is a real star database.
        File(app.filesDir, "astap").also { it.mkdirs() }.resolve("d50_preflight_fixture.1476").writeBytes(byteArrayOf(0))
        val field = vm.javaClass.getDeclaredField("_previewPaused").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val paused = field.get(vm) as MutableStateFlow<Boolean>
        paused.value = true
        assertEarlyRejection(R.string.wfp_reference_preview)
    }

    private suspend fun assertEarlyRejection(message: Int) {
        var samples = 0
        val automatic = runCatching {
            vm.runPointingCalibrationMoves(listOf(PhoneCatalogStar(10.0, 20.0, 1.0, 1, "first"),
                PhoneCatalogStar(30.0, 25.0, 1.0, 2, "second"))) { samples++ }
        }.exceptionOrNull()
        assertTrue(automatic is IllegalStateException)
        assertEquals(app.getString(message), automatic?.message)
        val direct = runCatching { vm.capturePointingReference() }.exceptionOrNull()
        assertTrue(direct is IllegalStateException)
        assertEquals(app.getString(message), direct?.message)
        assertEquals(0, samples)
        assertEquals(0, camera.starts)
        assertEquals(0, camera.stops)
        assertFalse(vm.mountMotionState.value.isActive)
    }
}
