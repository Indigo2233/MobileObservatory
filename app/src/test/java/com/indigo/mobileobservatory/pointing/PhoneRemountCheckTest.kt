package com.indigo.mobileobservatory.pointing

import org.junit.Assert.*
import org.junit.Test

class PhoneRemountCheckTest {
    private val phone = OpticalIdentity("phone", "0/2", "phone")
    private val tube = OpticalIdentity("telescope", "axis", "primary")
    private val geometry = CameraGeometry(100, 80, parity = ImageParity.NORMAL, intrinsicsFingerprint = "f/rear-image-axes-v2")
    private val field = VerificationField(circleDiameterDeg = 1.0)

    private fun pair(id: String, ra: Double, offset: Double = 0.0, roll: Double? = null): CalibrationPair {
        val stamp = ObservationStamp(1700000000000, 9000, 100, 2)
        val axis = SkyDirection(ra, 20.0)
        val reference = axis.copy(decDeg = axis.decDeg + offset)
        return CalibrationPair(
            OpticalObservation("phone$id", phone, stamp, axis, SkyPose.fromSolution(axis, 0.0), geometry, .01, OpticalObservationKind.PHONE_PLATE),
            OpticalObservation("ref$id", tube, stamp, reference, roll?.let { SkyPose.fromSolution(reference, it) }, geometry.takeIf { roll != null }, .02,
                if (roll != null) OpticalObservationKind.MAIN_PLATE else OpticalObservationKind.CENTERED_STAR, acquisitionDeviceId = "mainCamera"))
    }

    private fun pending(roll: Double? = null) =
        OpticalCalibrationFitter.fit(pair("1", 30.0, roll = roll), pair("2", 65.0, roll = roll)).copy(invalidReason = PHONE_REMOUNT_PENDING)

    @Test fun logicalCameraWithTwoPhysicalFitsRequiresLensSelectionEvenIfOneVersionIsNewer() {
        val main = pending().copy(invalidReason = null, version = 9)
        val other = pending().copy(source = phone.copy(physicalLensId = "0/3"))
        assertNull(listOf(main, other).remountForSelectedLens())
        assertEquals(main, listOf(main, other.copy(invalidReason = "optics_changed")).remountForSelectedLens())
        assertEquals(other, listOf(other).remountForSelectedLens())
    }

    @Test fun independentEyepieceCheckUsesUnmodifiedAxisAndFieldErrorBudget() {
        val saved = pending()
        val fresh = pair("3", 102.0, .18)
        val checked = saved.checkRemount(fresh, 8900, field)
        assertTrue(checked.passed)
        assertEquals(.18, checked.measurement.residualDeg, 1e-8)
        assertEquals(.21, checked.measurement.errorBoundDeg, 1e-8)
        val installed = saved.copy(invalidReason = null, lastRemount = checked.measurement)
        assertFalse(installed.isIndependentReading(fresh.camera))
        assertFalse(installed.isIndependentReading(fresh.camera.copy(id = "new-file", independentReferenceId = fresh.camera.id)))
        assertTrue(installed.isIndependentReading(pair("4", 102.0).camera))
        assertFalse(saved.checkRemount(fresh, 8900, VerificationField(circleDiameterDeg = .8)).passed)
        assertFalse(saved.checkRemount(pair("4", 102.0, .7), 8900, VerificationField(circleDiameterDeg = 8.0)).passed)
        assertFalse(saved.valid)
    }

    @Test fun requiresIndependentNewExposuresAndExactPhysicalConfiguration() {
        val saved = pending()
        val fresh = pair("3", 102.0)
        val replay = fresh.copy(camera = fresh.camera.copy(independentReferenceId = "phone1"))
        val wrongLens = fresh.copy(camera = fresh.camera.copy(identity = phone.copy(physicalLensId = "0/1")))
        val wrongCrop = fresh.copy(camera = fresh.camera.copy(geometry = geometry.copy(intrinsicsFingerprint = "other/rear-image-axes-v2")))
        val wrongParity = fresh.copy(camera = fresh.camera.copy(geometry = geometry.copy(parity = ImageParity.MIRRORED)))
        val controller = fresh.copy(reference = fresh.reference.copy(kind = OpticalObservationKind.MOUNT_MODEL))
        for (bad in listOf(replay, pair("2", 65.0), wrongLens, wrongCrop, wrongParity, controller)) {
            assertThrows(IllegalArgumentException::class.java) { saved.checkRemount(bad, 8900, field) }
        }
        assertThrows(IllegalArgumentException::class.java) { saved.checkRemount(fresh, 8990, field) }
        assertThrows(IllegalArgumentException::class.java) { saved.copy(invalidReason = "optics_changed").checkRemount(fresh, 8900, field) }
        assertFalse(saved.copy(sourceIntrinsicsFingerprint = "legacy").canCheckRemount())
    }

    @Test fun fullPoseChecksRollAndPhysicalPrimaryEvenWhenTubeCentreMatches() {
        val saved = pending(roll = 21.0)
        val fresh = pair("3", 102.0, roll = 21.0)
        val rectangle = VerificationField(widthDeg = 2.0, heightDeg = .75)
        assertTrue(saved.checkRemount(fresh, 8900, rectangle).passed)
        assertFalse(saved.checkRemount(pair("4", 102.0, roll = 23.0), 8900, rectangle).passed)
        assertThrows(IllegalArgumentException::class.java) {
            saved.checkRemount(fresh.copy(reference = fresh.reference.copy(acquisitionDeviceId = "otherCamera")), 8900, rectangle)
        }
        assertThrows(IllegalArgumentException::class.java) { saved.checkRemount(pair("5", 102.0), 8900, rectangle) }
    }
}
