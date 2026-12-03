package com.indigo.mobileobservatory.pointing

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PointingRepositoryInstrumentedTest {
    private fun context(): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(base.cacheDir, "pointing-test-${System.nanoTime()}").also { it.mkdirs() }
        return object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences("${directory.name}-$name", mode)
        }
    }
    private fun pair(id: String, ra: Double): CalibrationPair {
        val pose = SkyPose.fromSolution(SkyDirection(ra, 20.0), 0.0)
        val stamp = ObservationStamp(1_700_000_000_000, 9000, 1000, 2)
        val phone = OpticalObservation("phone$id", OpticalIdentity("phone", "0/2", "phone"), stamp,
            SkyDirection(ra, 20.0), pose, CameraGeometry(1000, 800, parity = ImageParity.NORMAL, intrinsicsFingerprint = "f1"), .01, OpticalObservationKind.PHONE_PLATE)
        val reference = OpticalObservation("ref$id", OpticalIdentity("telescope", "axis", "primary"), stamp,
            SkyDirection(ra, 20.0), null, null, .02, OpticalObservationKind.CENTERED_STAR)
        return CalibrationPair(phone, reference)
    }
    @Test fun validatedRelationshipAndRawEvidencePersistButArrivalDoesNot() {
        val context = context(); val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val calibration = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        val store = PointingRepository(context)
        store.saveValidated(calibration, pairs)
        assertNotNull(store.publish(pairs[1].camera, pairs[1].reference.identity))
        val reopened = PointingRepository(context)
        assertEquals(calibration, reopened.relationships.value.single())
        assertNull(reopened.estimate.value)
        assertEquals(1, File(context.filesDir, "pointing").listFiles()!!.count { it.name.startsWith("evidence-") })
    }
    @Test fun failedReplacementAndLocalInvalidationPreserveOtherRelationships() {
        val context = context(); val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val calibration = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        val store = PointingRepository(context)
        store.saveValidated(calibration, pairs)
        assertThrows(IllegalArgumentException::class.java) { store.saveValidated(calibration.copy(version = 2), listOf(pairs[1], pairs[1])) }
        assertEquals(calibration, PointingRepository(context).relationships.value.single())
        store.invalidateOpticalPath("secondary", "changed finder")
        assertTrue(store.relationships.value.single().valid)
        store.invalidateSource("phone", "bracket moved")
        assertFalse(PointingRepository(context).relationships.value.single().valid)
        assertNull(store.publish(pairs[1].camera, pairs[1].reference.identity))
    }

    @Test fun remountedPhoneRequiresFreshIndependentCheckEvenAcrossRestartAndKeepsItsOriginalAxis() {
        fun currentPair(id: String, ra: Double): CalibrationPair {
            val sample = pair(id, ra)
            return sample.copy(camera = sample.camera.copy(geometry = sample.camera.geometry!!.copy(
                intrinsicsFingerprint = "f1/rear-image-axes-v2")))
        }
        val context = context()
        val pairs = listOf(currentPair("a", 10.0), currentPair("b", 50.0))
        val saved = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        val store = PointingRepository(context)
        store.saveValidated(saved, pairs)
        store.publish(pairs[1].camera, saved.target)
        store.beginPhoneRemount(saved)
        assertNull(store.estimate.value)
        val reopened = PointingRepository(context)
        val pending = reopened.relationships.value.single()
        val fresh = currentPair("new", 100.0)
        assertEquals(PHONE_REMOUNT_PENDING, pending.invalidReason)
        assertNull(reopened.publish(fresh.camera, saved.target))
        val field = VerificationField(circleDiameterDeg = 1.0)
        fun revisions() = listOf("phone", "primary").map(reopened::captureRevision)
        val missed = fresh.copy(reference = fresh.reference.copy(direction = SkyDirection(103.0, 20.0)))
        assertFalse(reopened.verifyPhoneRemount(pending, missed, 8000, field, revisions()).passed)
        assertFalse(PointingRepository(context).relationships.value.single().valid)
        val beforeMotion = revisions()
        reopened.invalidateCurrentDirections()
        assertThrows(IllegalStateException::class.java) { reopened.verifyPhoneRemount(pending, fresh, 8000, field, beforeMotion) }
        assertTrue(reopened.verifyPhoneRemount(pending, fresh, 8000, field, revisions()).passed)
        val restored = PointingRepository(context)
        val checked = restored.relationships.value.single()
        assertEquals(saved.axisInSource, checked.axisInSource)
        assertEquals(saved.trainingObservationIds, checked.trainingObservationIds)
        assertEquals(saved.version + 1, checked.version)
        val holdout = requireNotNull(checked.lastRemount)
        assertEquals("phonenew", holdout.cameraId)
        assertEquals(saved.uncertaintyDeg + holdout.errorBoundDeg, checked.installedUncertaintyDeg, 1e-12)
        assertTrue(checked.valid)
        assertTrue(restored.publish(fresh.camera, saved.target)!!.observationIds.contains("refnew"))
        assertEquals(1, File(context.filesDir, "pointing").listFiles()!!.count { it.name.startsWith("remount-") })
        reopened.invalidateOpticalPath("phone", "lens_changed")
        assertFalse(reopened.relationships.value.single().canCheckRemount())
    }

    @Test fun quickAxisIsRevokedAcrossScreensAndCannotBeSavedFromAnOldInstallation() = runBlocking {
        val context = context()
        val quick = QuickPushAlignmentStore(context)
        val source = PointingRepository(context)
        val revision = quick.revision
        val alignment = QuickPushAlignment("0", false, 100L, "0/2", "f1", 1000, 800, 500.0, 400.0)
        assertTrue(quick.save(alignment, revision))
        source.invalidateCurrentDirections()
        source.invalidateOpticalPath("secondary", "guide_scope_changed")
        assertEquals(alignment, QuickPushAlignmentStore(context).load("0"))
        val subscribed = CompletableDeferred<Unit>()
        val observed = async {
            quick.observe("0").onEach { subscribed.complete(Unit) }.take(2).toList()
        }
        withTimeout(5_000) {
            subscribed.await()
            source.invalidateOpticalPath("phone", "pointing_bracket_adjusted")
            assertEquals(listOf(alignment, null), observed.await())
        }
        val reopened = QuickPushAlignmentStore(context)
        assertFalse(reopened.save(alignment, revision))
        assertNull(reopened.load("0"))
        assertTrue(reopened.save(alignment, reopened.revision))
        source.invalidateOpticalPath("primary", "telescope_changed")
        assertNull(quick.load("0"))
    }

    @Test fun verifiedPhoneFitRetiresOnlyItsLensAndQuickSaveNeverOverwritesPrecision() {
        val context = context()
        val quick = QuickPushAlignmentStore(context)
        val store = PointingRepository(context)
        val first = QuickPushAlignment("0", false, 100L, "0/2", "f1", 1000, 800, 500.0, 400.0)
        val second = first.copy(cameraId = "1", physicalLensId = "1/3")
        val revision = quick.revision
        assertTrue(quick.save(first, revision))
        assertTrue(quick.save(second, revision))
        val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val precise = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        store.saveValidated(precise, pairs)
        assertNull(quick.load("0"))
        assertEquals(second, quick.load("1"))
        assertFalse(quick.save(first, revision))
        assertTrue(quick.save(first.copy(recordedUtcMs = 200L), quick.revision))
        assertEquals(precise, PointingRepository(context).relationships.value.single())
        store.invalidateSource("phone", "pointing_installation_changed")
        assertNull(QuickPushAlignmentStore(context).load("0"))
        assertFalse(PointingRepository(context).relationships.value.single().valid)
    }

    @Test fun opticalPathChangeRemovesOnlyItsDirectionsAndRejectsLateSolve() {
        val store = PointingRepository(context())
        fun observation(path: String) = pair(path, 10.0).camera.copy(
            identity = OpticalIdentity(path, "sensor", path), acquisitionDeviceId = "camera-$path",
            kind = if (path == "primary") OpticalObservationKind.MAIN_PLATE else OpticalObservationKind.AUXILIARY_PLATE)
        val primary = observation("primary"); val secondary = observation("secondary")
        val oldPrimary = store.captureRevision("primary"); val oldSecondary = store.captureRevision("secondary")
        store.recordDirectObservation(primary, oldPrimary); store.recordDirectObservation(secondary, oldSecondary)
        store.invalidateOpticalPath("primary", "telescope_changed")
        assertEquals(listOf(secondary), store.directObservations.value)
        assertThrows(IllegalStateException::class.java) { store.recordDirectObservation(primary, oldPrimary) }
        store.recordDirectObservation(secondary, oldSecondary)
        store.observeConnectedCamera("secondary", "replacement-camera")
        assertTrue(store.directObservations.value.isEmpty())
        assertThrows(IllegalStateException::class.java) { store.recordDirectObservation(secondary, oldSecondary) }
    }

    @Test fun motionInvalidationRejectsBothLateCameraResults() {
        val store = PointingRepository(context())
        val primary = store.captureRevision("primary"); val secondary = store.captureRevision("secondary")
        store.invalidateCurrentDirections()
        assertFalse(store.isCurrent(primary)); assertFalse(store.isCurrent(secondary))
        assertTrue(store.isCurrent(store.captureRevision("primary")))
    }

    @Test fun installationChangeRejectsCalibrationSaveBeforeEvidenceIsWritten() {
        val context = context(); val store = PointingRepository(context)
        val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val calibration = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        val revisions = listOf(store.captureRevision("primary"), store.captureRevision("phone"))
        store.invalidateOpticalPath("primary", "telescope_changed")
        assertThrows(IllegalStateException::class.java) { store.saveValidated(calibration, pairs, expectedRevisions = revisions) }
        assertTrue(store.relationships.value.isEmpty())
        assertEquals(0, File(context.filesDir, "pointing").listFiles()!!.count { it.name.startsWith("evidence-") })
    }

    @Test fun movingToAnotherDirectionDoesNotInvalidateCalibrationTrainingInstallation() {
        val store = PointingRepository(context())
        val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val calibration = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
        val revisions = listOf(store.captureRevision("primary"), store.captureRevision("phone"))
        store.invalidateCurrentDirections()
        assertFalse(revisions.all(store::isCurrent))
        assertTrue(revisions.all(store::isSameInstallation))
        store.saveValidated(calibration, pairs, expectedRevisions = revisions)
        assertEquals(calibration, store.relationships.value.single())
    }

    @Test fun legacyFullPoseWithoutPhysicalReferenceIdentityIsNotRestoredAsValid() {
        val pairs = listOf(pair("1", 10.0), pair("2", 70.0))
        val calibration = OpticalCalibrationFitter.fit(pairs[0], pairs[1])
            .copy(targetPoseInSource = SkyPose.fromSolution(SkyDirection(0.0, 0.0), 0.0))
        val legacy = CalibrationJson.encode(calibration).apply { remove("targetAcquisitionDeviceId") }
        val restored = CalibrationJson.decode(legacy)
        assertFalse(restored.valid)
        assertEquals("missing_reference_camera_identity", restored.invalidReason)
    }

    @Test fun physicalRotationRevokesFullPoseAndLatePrimaryCapturesButPreservesOtherOpticalPath() {
        val context = context(); val store = PointingRepository(context)
        val primaryPairs = listOf(pair("1", 10.0), pair("2", 70.0)).map {
            it.copy(reference = it.reference.copy(kind = OpticalObservationKind.MAIN_PLATE,
                pose = it.camera.pose, geometry = it.camera.geometry, acquisitionDeviceId = "main-camera"))
        }
        val secondaryPairs = listOf(pair("3", 10.0), pair("4", 70.0)).map {
            it.copy(reference = it.reference.copy(identity = it.reference.identity.copy(opticalPathId = "secondary")))
        }
        val guard = RotatorPointingGuard { store.invalidateOpticalPath("primary", "rotator_changed") }
        val idle = RotatorPointingGuard.State(true, false, 0.0, false, 100)
        guard.observe(idle)
        val primary = OpticalCalibrationFitter.fit(primaryPairs[0], primaryPairs[1])
        val secondary = OpticalCalibrationFitter.fit(secondaryPairs[0], secondaryPairs[1])
        assertEquals(RelationshipModel.FULL_POSE, primary.model)
        store.saveValidated(primary, primaryPairs); store.saveValidated(secondary, secondaryPairs)
        assertNotNull(store.publish(primaryPairs[1].camera, primary.target))
        val originalRevision = store.captureRevision("primary")
        val secondaryRevision = store.captureRevision("secondary")
        store.recordDirectObservation(primaryPairs[1].reference, originalRevision)
        guard.beforeCommand(true)
        assertNull(store.estimate.value)
        assertNull(store.publish(primaryPairs[1].camera, primary.target))
        assertTrue(store.directObservations.value.isEmpty())
        assertNotNull(store.publish(secondaryPairs[1].camera, secondary.target))
        assertFalse(store.isCurrent(originalRevision)); assertTrue(store.isCurrent(secondaryRevision))
        guard.observe(idle.copy(moving = true))
        val duringMotion = store.captureRevision("primary")
        guard.observe(idle.copy(angleDeg = 90.0))
        assertThrows(IllegalStateException::class.java) {
            store.recordDirectObservation(primaryPairs[1].reference, duringMotion)
        }
        assertThrows(IllegalStateException::class.java) {
            store.saveValidated(primary.copy(version = 2), primaryPairs, expectedRevisions = listOf(duringMotion))
        }
        val restored = PointingRepository(context)
        assertFalse(restored.relationships.value.first { it.id == primary.id }.valid)
        assertEquals(secondary, restored.relationships.value.first { it.id == secondary.id })
    }
}
