package com.indigo.mobileobservatory.stacking

import android.app.Application
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.recording.SERWriter
import com.indigo.mobileobservatory.recording.FITSWriter
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

/** Real SER, master library, coordinator, raw sensor calibration and exported FITS. */
@RunWith(AndroidJUnit4::class)
class CalibrationCoordinatorInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private val key = StackSessionKey("calibration-fixture", 128, 96, PixelFormat.MONO16,
        Roi(0, 0, 128, 96), 1, 1, 100_000.0, 20f, "L", "raw16", 10f)

    @Test fun realMasterSelectionPersistsAndCalibratesOfflineBeforeAnalysisAndExport() = runBlocking {
        val folder = File(app.cacheDir, "calibration-pipeline-${System.nanoTime()}").apply { mkdirs() }
        val masters = File(folder, "masters")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val exports = mutableListOf<File>()
        var c = StackingCoordinator(app, scope, calibrationDirectory = masters)
        try {
            val bias = recording(folder, "bias.ser", 4) { 4096 }
            val lights = recording(folder, "lights.ser", 6) { pixel -> cleanPlanet(pixel) + 4096 }
            CalibrationRecordingContext.writeForRecording(bias, key)
            CalibrationRecordingContext.writeForRecording(lights, key)
            val originalHash = hash(lights)
            val biasHash = hash(bias)
            await { c.calibration.state.value.initialized && !c.calibration.state.value.busy }
            main { c.calibration.createMaster(CalibrationType.BIAS, bias) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.masters.size == 1 }
            val descriptor = c.calibration.state.value.masters.single()
            assertEquals(4L, descriptor.frameCount)
            assertEquals("MONO", descriptor.geometry.layout)
            assertEquals(key.camera, descriptor.capture.camera)
            assertTrue(descriptor.sourceIdentity.startsWith("sha256:"))
            main { c.calibration.selectMaster(CalibrationType.BIAS, descriptor.id) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds[CalibrationType.BIAS] == descriptor.id }
            main { c.close() }
            c = StackingCoordinator(app, scope, calibrationDirectory = masters)
            await { c.calibration.state.value.initialized && !c.calibration.state.value.busy }
            assertEquals(descriptor.id, c.calibration.state.value.selectedIds[CalibrationType.BIAS])
            assertEquals(0L, c.calibration.memoryBytes)
            assertEquals(128L * 96 * 4, c.calibration.nativeBytes)
            main { c.calibration.deleteMaster(descriptor.id) }
            await { !c.calibration.state.value.busy }
            assertEquals("calibration_master_in_use", c.calibration.state.value.message)
            assertEquals(descriptor.id, c.calibration.state.value.masters.single().id)
            main { c.open(StackMode.PLANETARY); c.loadFile(lights) }
            awaitPhase(c, StackTaskPhase.READY)
            main { c.analyze(PixelRoi(4, 4, 120, 88), false) }
            awaitPhase(c, StackTaskPhase.ANALYZED)
            assertTrue(c.task.value.qualityFrames > 0)
            main { c.calibration.selectMaster(CalibrationType.BIAS, null) }
            assertEquals("calibration_reset_required", c.calibration.state.value.message)
            assertEquals(descriptor.id, c.calibration.state.value.selectedIds[CalibrationType.BIAS])
            main { c.stack(PlanetarySelection(100.0)) }
            awaitPhase(c, StackTaskPhase.COMPLETE)
            main { c.selectPreset(ProcessingPreset.RAW); c.export() }
            await { c.task.value.exportedFiles.size == 3 && !c.hasPlanetaryWork() }
            exports += c.task.value.exportedFiles.map(::File)
            val fits = exports.single { it.extension == "fits" }
            val output = StackFitsReader.read(fits)
            assertEquals(120, output.width); assertEquals(88, output.height)
            val metadata = StackFitsReader.readMetadata(fits)
            assertEquals("true", metadata["calibrated"])
            val provenance = JSONObject(metadata.getValue("calibration"))
            assertEquals("sensor_before_demosaic", provenance.getString("domain"))
            assertEquals(descriptor.id, provenance.getJSONObject("bias").getString("id"))
            assertEquals("[]", metadata["calibrationUnknownSettings"])
            assertEquals(.6, metadata.getValue("exposureSeconds").toDouble(), 1e-8)
            var error = 0.0; var samples = 0
            for (y in 8 until 88) for (x in 8 until 120) {
                val i = y * 128 + x
                error += abs(output.pixels[(y - 4) * output.width + x - 4] - cleanPlanet(i) / 65535f); samples++
            }
            assertTrue("The raw FITS must have the real bias removed, mean error=${error / samples}", error / samples < 0.0001)
            assertArrayEquals(originalHash, hash(lights))
            main { c.clearPlanetary() }
            awaitPhase(c, StackTaskPhase.EMPTY)
            main { c.calibration.selectMaster(CalibrationType.BIAS, null) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds.isEmpty() }
            main { c.calibration.deleteMaster(descriptor.id) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.masters.isEmpty() }
            assertTrue("Deleting a master must preserve its original SER", bias.isFile)
            assertArrayEquals(biasHash, hash(bias))
        } finally {
            main { c.close() }; scope.cancel(); exports.forEach { it.delete() }
            folder.deleteRecursively()
            app.getSharedPreferences("stack-calibration-selection-${masters.name}", 0).edit().clear().commit()
        }
    }

    @Test fun liveBayerBiasIsRemovedBeforeDemosaicAndKnownSettingsCannotBeOverridden() = runBlocking {
        val folder = File(app.cacheDir, "calibration-live-${System.nanoTime()}").apply { mkdirs() }
        val masters = File(folder, "library-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = StackingCoordinator(app, scope, calibrationDirectory = masters)
        val liveKey = key.copy(height = 128, format = PixelFormat.BAYER_RG16, roi = Roi(0, 0, 128, 128))
        val exports = mutableListOf<File>()
        try {
            val rawBias = FrameData(ByteArray(128 * 128 * 2), 128, 128, PixelFormat.BAYER_RG16, 0, 0)
            fun pedestal(x: Int, y: Int) = if (y % 2 == 0 && x % 2 == 0) 5000 else if (y % 2 == 1 && x % 2 == 1) 2000 else 3200
            for (y in 0 until 128) for (x in 0 until 128) put(rawBias.data, y * 128 + x, pedestal(x, y))
            val bias = File(folder, "bayer-bias.ser")
            SERWriter(bias).apply {
                open(128, 128, PixelFormat.BAYER_RG16)
                repeat(3) { writeFrame(rawBias.copy(frameId = it.toLong())) }
                close()
            }
            CalibrationRecordingContext.writeForRecording(bias, liveKey)
            await { c.calibration.state.value.initialized && !c.calibration.state.value.busy }
            main { c.calibration.createMaster(CalibrationType.BIAS, bias) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.masters.size == 1 }
            val id = c.calibration.state.value.masters.single().id
            main { c.calibration.selectMaster(CalibrationType.BIAS, id) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds.isNotEmpty() }
            main { c.startLive(liveKey.copy(gain = 99f)) }
            assertEquals(LiveStackPhase.EMPTY, c.live.state.value.phase)
            assertTrue(c.task.value.message.startsWith("calibration_settings_mismatch"))
            val random = Random(17)
            val stars = List(20) { Triple(10.0 + random.nextDouble() * 108, 10.0 + random.nextDouble() * 108, 5000.0 + random.nextDouble() * 12000) }
            val clean = rawBias.copy(data = ByteArray(rawBias.data.size), frameId = 1)
            val light = rawBias.copy(data = ByteArray(rawBias.data.size), frameId = 1)
            for (y in 0 until 128) for (x in 0 until 128) {
                var value = 700.0
                stars.forEach { (sx, sy, amplitude) -> value += amplitude * exp(-((x - sx).pow(2) + (y - sy).pow(2)) / (2 * 1.4 * 1.4)) }
                val sample = value.roundToInt()
                put(clean.data, y * 128 + x, sample); put(light.data, y * 128 + x, sample + pedestal(x, y))
            }
            val expected = LinearPixelDecoder.decode(clean, PixelTraits(alignment = SampleAlignment.RIGHT), algorithm = liveKey.demosaicAlgorithm)
            main { c.open(StackMode.LIVE); c.startLive(liveKey); c.acceptFrame(light, liveKey) }
            await { c.live.state.value.accepted == 1L || c.live.state.value.phase == LiveStackPhase.FAILED }
            assertEquals(1L, c.live.state.value.accepted)
            await { c.live.latestSnapshot != null }
            assertArrayEquals(expected.pixels, c.live.latestSnapshot!!.image.pixels, .00001f)
            main { c.selectPreset(ProcessingPreset.RAW); c.export() }
            await { c.task.value.exportedFiles.size == 3 && !c.hasPlanetaryWork() }
            exports += c.task.value.exportedFiles.map(::File)
            val metadata = StackFitsReader.readMetadata(exports.single { it.extension == "fits" })
            assertEquals(liveKey.demosaicAlgorithm.name, metadata["demosaicAlgorithm"])
            assertEquals(liveKey.demosaicAlgorithm.name,
                JSONObject(exports.single { it.extension == "json" }.readText()).getString("demosaicAlgorithm"))
            assertEquals(LiveFrameDecoder.plan(liveKey).demosaicScratchBytes.toString(),
                metadata["demosaicScratchBytes"])
            main { c.calibration.selectMaster(CalibrationType.BIAS, null) }
            assertEquals("calibration_reset_required", c.calibration.state.value.message)
            main { c.resetLive(); c.calibration.selectMaster(CalibrationType.BIAS, null) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds.isEmpty() }
        } finally {
            main { c.close() }; scope.cancel(); exports.forEach { it.delete() }; folder.deleteRecursively()
            app.getSharedPreferences("stack-calibration-selection-${masters.name}", 0).edit().clear().commit()
        }
    }

    @Test fun cancelledCreationLeavesNoMasterAndMixedCaptureCannotBeConfirmedAway() = runBlocking {
        val folder = File(app.cacheDir, "calibration-cancel-${System.nanoTime()}").apply { mkdirs() }
        val masters = File(folder, "library-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val busySource = AtomicBoolean(false)
        val c = StackingCoordinator(app, scope, calibrationDirectory = masters, isSourceBusy = { busySource.get() })
        try {
            val source = recording(folder, "unfinished-master-input.ser", 800) { 1024 }
            val original = hash(source)
            await { c.calibration.state.value.initialized }
            main { c.calibration.createMaster(CalibrationType.BIAS, source); c.calibration.cancel() }
            await { !c.calibration.state.value.busy }
            assertTrue(c.calibration.state.value.masters.isEmpty())
            assertTrue(masters.listFiles().orEmpty().none { it.extension == "icm" || it.name.endsWith(".partial") })
            assertArrayEquals(original, hash(source))
            busySource.set(true)
            main { c.calibration.createMaster(CalibrationType.BIAS, source) }
            await { !c.calibration.state.value.busy }
            assertEquals("recording_active", c.calibration.state.value.message)
            busySource.set(false)
            CalibrationRecordingContext.writeForRecording(source, key)
            CalibrationRecordingContext.invalidate(source, "gain changed during recording")
            main { c.calibration.createMaster(CalibrationType.BIAS, source) }
            await { !c.calibration.state.value.busy }
            assertEquals("calibration_capture_changed", c.calibration.state.value.message)
            assertTrue(c.calibration.state.value.masters.isEmpty())
        } finally {
            main { c.close() }; scope.cancel(); folder.deleteRecursively()
            app.getSharedPreferences("stack-calibration-selection-${masters.name}", 0).edit().clear().commit()
        }
    }

    @Test fun missingCaptureFromRecordingCreatesAndUsesMasterWithoutConfirmation() = runBlocking {
        val folder = File(app.cacheDir, "calibration-unknown-${System.nanoTime()}").apply { mkdirs() }
        val masters = File(folder, "library-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = StackingCoordinator(app, scope, calibrationDirectory = masters)
        try {
            val source = recording(folder, "external-no-sidecar.ser", 3) { 1024 }
            await { c.calibration.state.value.initialized && !c.calibration.state.value.busy }
            main { c.calibration.createMaster(CalibrationType.BIAS, source) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.masters.size == 1 }
            val descriptor = c.calibration.state.value.masters.single()
            assertEquals("calibration_master_created", c.calibration.state.value.message)
            assertNull(descriptor.capture.camera)
            main { c.calibration.selectMaster(CalibrationType.BIAS, descriptor.id) }
            await { !c.calibration.state.value.busy &&
                c.calibration.state.value.selectedIds[CalibrationType.BIAS] == descriptor.id }
            assertTrue(c.calibration.snapshot().enabled)
            main { c.calibration.selectMaster(CalibrationType.BIAS, null) }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds.isEmpty() }
            main { c.calibration.selectMaster(CalibrationType.BIAS, descriptor.id) }
            await { !c.calibration.state.value.busy &&
                c.calibration.state.value.selectedIds[CalibrationType.BIAS] == descriptor.id }
            assertTrue(c.calibration.snapshot().enabled)
        } finally {
            main { c.close() }; scope.cancel(); folder.deleteRecursively()
            app.getSharedPreferences("stack-calibration-selection-${masters.name}", 0).edit().clear().commit()
        }
    }

    @Test fun multipleMissingPersistedMastersCanBeDisabledWithoutLoadingEither() = runBlocking {
        val directory = File(app.cacheDir, "missing-masters-${System.nanoTime()}")
        val preferences = app.getSharedPreferences("stack-calibration-selection-${directory.name}", 0)
        preferences.edit().putString("BIAS", "missing-bias").putString("DARK", "missing-dark").commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = StackingCoordinator(app, scope, calibrationDirectory = directory)
        try {
            await { c.calibration.state.value.initialized && !c.calibration.state.value.busy }
            assertEquals(2, c.calibration.state.value.selectedIds.size)
            assertEquals("calibration_master_missing", c.calibration.state.value.message)
            main { c.startLive(key) }
            assertEquals(LiveStackPhase.EMPTY, c.live.state.value.phase)
            assertEquals("calibration_selection_unavailable", c.task.value.message)
            main { c.calibration.clearSelection() }
            await { !c.calibration.state.value.busy && c.calibration.state.value.selectedIds.isEmpty() }
            assertFalse(preferences.contains("BIAS")); assertFalse(preferences.contains("DARK"))
            main { c.startLive(key) }
            assertEquals(LiveStackPhase.RUNNING, c.live.state.value.phase)
        } finally { main { c.close() }; scope.cancel(); directory.deleteRecursively(); preferences.edit().clear().commit() }
    }

    @Test fun replacingSelectedMasterAccountsForOldAndNewMappedPayloadPeak() = runBlocking {
        val directory = File(app.cacheDir, "calibration-peak-${System.nanoTime()}").apply { mkdirs() }
        val geometry = CalibrationGeometry(128, 96, "MONO", 16)
        val capture = CalibrationCapture()
        val library = CalibrationLibrary(directory)
        fun save(type: CalibrationType, value: Float): CalibrationDescriptor {
            val master = CalibrationBuilder.build(type, geometry, capture, 1, {
                LinearImage(128, 96, 1, FloatArray(128 * 96) { value })
            })
            return library.save(master)
        }
        val bias = save(CalibrationType.BIAS, .05f)
        val dark = save(CalibrationType.DARK, .10f)
        val flat = save(CalibrationType.FLAT, .50f)
        val replacement = save(CalibrationType.BIAS, .06f)
        val masterBytes = 128L * 96 * 4
        val preferences = app.getSharedPreferences("stack-calibration-selection-${directory.name}", 0)
        preferences.edit()
            .putString(CalibrationType.BIAS.name, bias.id)
            .putString(CalibrationType.DARK.name, dark.id)
            .putString(CalibrationType.FLAT.name, flat.id)
            .commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val calibration = CalibrationCoordinator(app, scope, Any(), masterBytes * 3, { null }, directory = directory)
        try {
            await { calibration.state.value.initialized && !calibration.state.value.busy }
            assertEquals(3L * masterBytes, calibration.nativeBytes)
            main { calibration.selectMaster(CalibrationType.BIAS, replacement.id) }
            await { !calibration.state.value.busy }
            assertEquals("memory_budget", calibration.state.value.message)
            assertEquals(bias.id, calibration.state.value.selectedIds[CalibrationType.BIAS])
            assertEquals(3L * masterBytes, calibration.nativeBytes)
        } finally {
            calibration.close(); scope.cancel()
            preferences.edit().clear().commit()
            directory.deleteRecursively()
        }
    }

    @Test fun changingOneMasterStillValidatesOtherReusedIdsAgainstTheLibrary() = runBlocking {
        val directory = File(app.cacheDir, "calibration-reused-validation-${System.nanoTime()}").apply { mkdirs() }
        val geometry = CalibrationGeometry(128, 96, "MONO", 16)
        val library = CalibrationLibrary(directory)
        fun save(type: CalibrationType, value: Float): CalibrationDescriptor =
            library.save(CalibrationBuilder.build(type, geometry, CalibrationCapture(), 1, {
                LinearImage(128, 96, 1, FloatArray(128 * 96) { value })
            }))
        val bias = save(CalibrationType.BIAS, .05f)
        val dark = save(CalibrationType.DARK, .10f)
        val replacement = save(CalibrationType.DARK, .12f)
        val preferences = app.getSharedPreferences("stack-calibration-selection-${directory.name}", 0)
        preferences.edit()
            .putString(CalibrationType.BIAS.name, bias.id)
            .putString(CalibrationType.DARK.name, dark.id)
            .commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val calibration = CalibrationCoordinator(app, scope, Any(), 64L * 1024 * 1024, { null }, directory = directory)
        try {
            await { calibration.state.value.initialized && !calibration.state.value.busy }
            library.delete(bias.id)
            main { calibration.selectMaster(CalibrationType.DARK, replacement.id) }
            await { !calibration.state.value.busy }
            assertEquals("calibration_master_missing", calibration.state.value.message)
            assertEquals(bias.id, calibration.state.value.selectedIds[CalibrationType.BIAS])
            assertEquals(dark.id, calibration.state.value.selectedIds[CalibrationType.DARK])
            assertEquals(dark.id, preferences.getString(CalibrationType.DARK.name, null))
        } finally {
            calibration.close(); scope.cancel()
            preferences.edit().clear().commit()
            directory.deleteRecursively()
        }
    }

    @Test fun cancellingRestoreBeforeItsWorkerStartsStillUnlocksExplicitRecovery() = runBlocking {
        val directory = File(app.cacheDir, "cancel-restore-${System.nanoTime()}")
        val preferences = app.getSharedPreferences("stack-calibration-selection-${directory.name}", 0)
        preferences.edit().putString("BIAS", "unread-bias").putString("DARK", "unread-dark").commit()
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val occupied = CountDownLatch(1); val release = CountDownLatch(1)
        scope.launch { occupied.countDown(); release.await(10, TimeUnit.SECONDS) }
        assertTrue(occupied.await(5, TimeUnit.SECONDS))
        val calibration = CalibrationCoordinator(app, scope, Any(), 64L * 1024 * 1024, { null }, directory = directory)
        try {
            assertTrue(calibration.state.value.busy)
            calibration.cancel()
            release.countDown()
            await { calibration.state.value.initialized && !calibration.state.value.busy }
            assertEquals("calibration_cancelled", calibration.state.value.message)
            assertEquals(2, calibration.state.value.selectedIds.size)
            calibration.clearSelection()
            await { !calibration.state.value.busy && calibration.state.value.selectedIds.isEmpty() }
            assertFalse(calibration.snapshot().enabled)
        } finally {
            release.countDown(); calibration.close(); scope.cancel(); dispatcher.close()
            directory.deleteRecursively(); preferences.edit().clear().commit()
        }
    }

    @Test fun fitsLightsFirstThenOptionalMixedLocationMastersAreAppliedThroughDeepSkyExport() = runBlocking {
        val folder = File(app.cacheDir, "updates/fits-deep-${System.nanoTime()}").apply { mkdirs() }
        val directory = File(folder, "masters-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = StackingCoordinator(app, scope, calibrationDirectory = directory)
        val exported = mutableListOf<File>()
        try {
            fun fits(name: String, type: String, time: Float, intensity: (Int, Int) -> Int): File {
                val bytes = ByteArray(128 * 96 * 2)
                for (i in 0 until 128 * 96) put(bytes, i, intensity(i % 128, i / 128))
                return File(folder, "$name.fit").also {
                    FITSWriter().write(it, FrameData(bytes, 128, 96, PixelFormat.MONO16, 0, 0),
                        time, 20f, cameraName = "Test camera", imageType = type)
                }
            }
            val stars = listOf(13 to 11, 36 to 22, 72 to 16, 104 to 28, 22 to 47, 58 to 44,
                88 to 58, 111 to 78, 41 to 76, 69 to 83)
            fun signal(x: Int, y: Int) = 2000 + stars.sumOf { (cx, cy) ->
                (18000 * exp(-((x - cx) * (x - cx) + (y - cy) * (y - cy)) / 4.0)).roundToInt()
            }
            fun response(x: Int) = if (x < 64) .5 else 1.5
            val lights = List(3) { frame -> fits("light-$frame", "LIGHT", 5f) { x, y ->
                1600 + (signal(x, y) * response(x)).roundToInt()
            } }
            val bias = fits("sensor-bias", "BIAS", .01f) { _, _ -> 1000 }
            val flat = fits("sensor-flat", "FLAT", .1f) { x, _ -> 1000 + (12000 * response(x)).roundToInt() }
            val darkDir = File(folder, "dark-session").apply { mkdirs() }
            for (level in listOf(1500, 1700)) {
                val dark = fits("dark-$level", "DARK", 5f) { _, _ -> level }
                assertTrue(dark.renameTo(File(darkDir, dark.name)))
            }
            await { c.calibration.state.value.initialized }
            main { c.open(StackMode.PLANETARY); c.setTarget(StackMode.PLANETARY, StackTarget.DEEP_SKY); c.loadFitsFiles(lights) }
            awaitPhase(c, StackTaskPhase.READY)
            assertFalse(c.calibration.state.value.locked)
            // Deliberately pick the flat before the bias and use a real content provider for the flat.
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", flat)
            main {
                c.calibration.stageFits(CalibrationType.FLAT, listOf(uri))
                c.calibration.stageFits(CalibrationType.DARK, listOf(Uri.fromFile(darkDir)))
                c.calibration.stageFits(CalibrationType.BIAS, listOf(Uri.fromFile(bias)))
                c.calibration.applyChoices()
            }
            await { !c.calibration.state.value.busy }
            val state = c.calibration.state.value
            assertEquals(state.message, 3, state.selectedIds.size)
            assertEquals(2L, c.calibration.snapshot().dark!!.descriptor.frameCount)
            assertEquals(state.selectedIds[CalibrationType.BIAS], c.calibration.snapshot().flat!!.descriptor.biasId)
            assertEquals(lights, c.task.value.source!!.fitsFiles)
            // A bad second input must not leave an orphaned first master or replace the active selections.
            main {
                c.calibration.stageFits(CalibrationType.BIAS, listOf(Uri.fromFile(bias)))
                c.calibration.stageFits(CalibrationType.DARK, listOf(Uri.fromFile(flat)))
                c.calibration.applyChoices()
            }
            await { !c.calibration.state.value.busy }
            assertEquals("calibration_fits_type:DARK", c.calibration.state.value.message)
            assertEquals(state.selectedIds, c.calibration.state.value.selectedIds)
            assertEquals(3, CalibrationLibrary(directory).list().size)
            main { c.calibration.discardChoices() }
            main { c.stackDeepSky() }
            awaitPhase(c, StackTaskPhase.COMPLETE)
            assertEquals(3, c.task.value.deepSkyStats!!.stack.accepted)
            main { c.selectPreset(ProcessingPreset.RAW); c.export() }
            await { c.task.value.exportedFiles.size == 3 && !c.hasPlanetaryWork() }
            exported += c.task.value.exportedFiles.map(::File)
            val result = exported.single { it.extension == "fits" }
            val meta = StackFitsReader.readMetadata(result)
            assertEquals("true", meta["calibrated"])
            assertEquals(15.0, meta.getValue("exposureSeconds").toDouble(), .00001)
            val pixels = StackFitsReader.read(result).pixels
            for (x in listOf(8, 100)) assertEquals(2000.0 / 65535, pixels[40 * 128 + x].toDouble(), .0001)
            main { c.clearPlanetary() }
            await { !c.hasPlanetaryWork() && !c.calibration.state.value.locked }
            main { c.calibration.clearSelection() }
            await { !c.calibration.state.value.busy }
            main { c.loadFitsFiles(lights) }
            awaitPhase(c, StackTaskPhase.READY)
            main { c.stackDeepSky() }
            awaitPhase(c, StackTaskPhase.COMPLETE)
            assertEquals(3, c.task.value.deepSkyStats!!.stack.accepted)
        } finally {
            main { c.close() }; scope.cancel()
            exported.forEach { it.delete() }
            app.getSharedPreferences("stack-calibration-selection-${directory.name}", 0).edit().clear().commit()
            folder.deleteRecursively()
        }
    }

    private fun recording(folder: File, name: String, count: Int, sample: (Int) -> Int): File {
        val file = File(folder, name)
        val bytes = ByteArray(128 * 96 * 2)
        for (pixel in 0 until 128 * 96) put(bytes, pixel, sample(pixel))
        SERWriter(file).apply {
            open(128, 96, PixelFormat.MONO16)
            repeat(count) { writeFrame(FrameData(bytes, 128, 96, PixelFormat.MONO16, it.toLong(), it * 100_000L)) }
            close()
        }
        return file
    }

    private fun cleanPlanet(index: Int): Int {
        val x = index % 128; val y = index / 128
        val r = hypot((x - 64.0) / 44, (y - 48.0) / 32)
        return if (r < 1) (18000 + 6000 * sin(x * .27) * cos(y * .31) + 3000 * cos((x + y) * .51)).roundToInt() else 500
    }
    private fun put(bytes: ByteArray, index: Int, value: Int) { bytes[index * 2] = value.toByte(); bytes[index * 2 + 1] = (value ushr 8).toByte() }
    private fun hash(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync { action() }
    private suspend fun await(condition: () -> Boolean) = withTimeout(30_000) { while (!condition()) delay(20) }
    private suspend fun awaitPhase(c: StackingCoordinator, phase: StackTaskPhase) {
        await { !c.hasPlanetaryWork() && (c.task.value.phase == phase || c.task.value.phase == StackTaskPhase.FAILED) }
        assertEquals(c.task.value.message, phase, c.task.value.phase)
    }
}
