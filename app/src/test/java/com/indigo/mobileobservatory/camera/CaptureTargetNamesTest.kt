package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.CalibrationType
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureTargetNamesTest {
    @Test
    fun `legacy placeholders and abbreviations become complete internal names`() {
        assertEquals("Jupiter", CaptureTargetNames.canonical("Pla"))
        assertEquals("Jupiter", CaptureTargetNames.canonical("Ju"))
        assertEquals("Saturn", CaptureTargetNames.canonical("Sa"))
        assertEquals("Mars", CaptureTargetNames.canonical("Ma"))
        assertEquals("Venus", CaptureTargetNames.canonical("Ve"))
        assertEquals("Mercury", CaptureTargetNames.canonical("Me"))
        assertEquals("Moon", CaptureTargetNames.canonical("Mo"))
        assertEquals("Sun", CaptureTargetNames.canonical("Su"))
    }

    @Test
    fun `blank defaults while catalog targets remain intact`() {
        assertEquals("LIGHT", CaptureTargetNames.canonical("  "))
        assertEquals("M42 · Orion Nebula", CaptureTargetNames.canonical(" M42 · Orion Nebula "))
    }

    @Test
    fun `untargeted lights and calibration detours keep distinct file labels`() {
        val fresh = CaptureSelection()
        assertEquals(null, fresh.targetName)
        assertEquals("LIGHT", fresh.fileLabel)
        val jupiter = fresh.withTarget("Ju")
        for (type in CalibrationType.entries) {
            val calibration = jupiter.copy(calibration = type)
            assertEquals(type.name, calibration.fileLabel)
            assertEquals(type.name, calibration.imageType)
            assertEquals(calibration, jupiter.withTarget(type.name.lowercase()))
            assertEquals("Jupiter", calibration.copy(calibration = null).fileLabel)
            val renamed = calibration.withTarget("M 42")
            assertEquals(type, renamed.calibration)
            assertEquals("M 42", renamed.copy(calibration = null).fileLabel)
        }
        assertEquals("C_2026", fresh.withTarget("C/2026").fileLabel)
    }

    @Test
    fun `calibration target codes are valid generated capture names`() {
        assertEquals("BIAS", CaptureTargetNames.calibrationCode("bias"))
        assertEquals("DARK", CaptureTargetNames.calibrationCode("Dark"))
        assertEquals("FLAT", CaptureTargetNames.calibrationCode("FLAT"))
        assertEquals(null, CaptureTargetNames.calibrationCode("Jupiter"))
        CaptureTargetNames.calibrationTargets.forEach {
            assertEquals(it, CaptureTargetNames.canonical(it))
        }
    }
}
