package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.CalibrationType

/** A named subject is optional for lights and survives a detour to calibration frames. */
data class CaptureSelection(val targetName: String? = null, val calibration: CalibrationType? = null) {
    val imageType: String get() = calibration?.name ?: CaptureTargetNames.LIGHT
    val fileLabel: String get() = (calibration?.name ?: targetName ?: CaptureTargetNames.LIGHT)
        .replace('/', '_').replace('\\', '_')

    fun withTarget(name: String): CaptureSelection {
        val canonical = CaptureTargetNames.canonical(name)
        val oldCalibration = CaptureTargetNames.calibrationCode(canonical)
        return if (oldCalibration != null) copy(calibration = CalibrationType.valueOf(oldCalibration))
        else copy(targetName = canonical.takeUnless { it == CaptureTargetNames.LIGHT })
    }
}

/** Stable internal names used by capture state and generated media names. */
object CaptureTargetNames {
    const val LIGHT = "LIGHT"

    val solarSystemTargets = listOf("Jupiter", "Saturn", "Mars", "Venus", "Mercury", "Moon", "Sun")
    val calibrationTargets = CalibrationType.entries.map { it.name }

    fun calibrationCode(type: String): String? = calibrationTargets.firstOrNull { it.equals(type, ignoreCase = true) }

    fun canonical(value: String): String {
        val trimmed = value.trim()
        return when (trimmed) {
            "" -> LIGHT
            "Pla", "Ju" -> "Jupiter"
            "Sa" -> "Saturn"
            "Ma" -> "Mars"
            "Ve" -> "Venus"
            "Me" -> "Mercury"
            "Mo" -> "Moon"
            "Su" -> "Sun"
            else -> trimmed
        }
    }
}
