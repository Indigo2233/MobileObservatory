package com.indigo.mobileobservatory.solar

import org.json.JSONArray
import org.json.JSONObject

enum class SolarSlitMode { OFF, MONITOR, AUTO }

enum class SolarSlitStatus {
    REFERENCE, PROBING, CALIBRATED, MONITORING, IN_DEADBAND, CORRECTED, FINAL,
    INSUFFICIENT, CLIPPED, LOW_SIGNAL, UNSTABLE, RESPONSE_UNCERTAIN, RETURN_UNCONFIRMED, TRACK_LOST, LIMIT, NO_IMPROVEMENT
}

/** Mode during capture. A downgrade at leg N takes effect after that leg (0 means before the first capture). */
data class SolarSlitModeRecord(
    val requested: SolarSlitMode = SolarSlitMode.OFF,
    val effective: SolarSlitMode? = requested,
    val downgradedAtLeg: Int? = null,
    val downgradeReason: SolarSlitStatus? = null
) {
    internal fun writeTo(leg: JSONObject) {
        if (requested == SolarSlitMode.OFF) return
        // Legacy AUTO records have no evidence of which mode actually ran. Preserve them on rewrite.
        leg.put("slitMode", (effective ?: requested).name)
        if (effective != null) leg.put("slitRequestedMode", requested.name)
        downgradedAtLeg?.let { leg.put("slitDowngradedAtLeg", it) }
        downgradeReason?.let { leg.put("slitDowngradeReason", it.name) }
    }

    internal companion object {
        fun fromLeg(leg: JSONObject): SolarSlitModeRecord {
            val mode = SolarSlitMode.entries.find { it.name == leg.optString("slitMode") }
            val requested = SolarSlitMode.entries.find { it.name == leg.optString("slitRequestedMode") }
            if (requested == null) {
                val legacy = mode ?: SolarSlitMode.OFF
                return SolarSlitModeRecord(legacy, legacy.takeUnless { it == SolarSlitMode.AUTO })
            }
            return SolarSlitModeRecord(requested, mode,
                leg.optInt("slitDowngradedAtLeg", -1).takeIf { it >= 0 },
                SolarSlitStatus.entries.find { it.name == leg.optString("slitDowngradeReason") })
        }
    }
}

/** Offset is measured minus reference in sensor pixels. Positive mount travel means north. */
data class SolarSlitReport(
    val leg: Int,
    val direction: SolarScanDirection,
    val status: SolarSlitStatus,
    val offsetPx: Double? = null,
    val samples: Int = 0,
    val northArcsec: Double? = null,
    val referencePx: List<Double?> = emptyList(),
    val measuredPx: List<Double?> = emptyList(),
    val sourceName: String? = null
) {
    internal fun json() = JSONObject().apply {
        put("leg", leg)
        put("direction", direction.name)
        put("status", status.name)
        put("samples", samples)
        offsetPx?.let { put("offsetPx", it) }
        northArcsec?.let { put("northArcsec", it) }
        put("referencePx", JSONArray(referencePx))
        put("measuredPx", JSONArray(measuredPx))
        sourceName?.let { put("sourceName", it) }
    }

    internal companion object {
        fun fromJson(json: JSONObject): SolarSlitReport? {
            val direction = SolarScanDirection.entries.find { it.name == json.optString("direction") } ?: return null
            val status = SolarSlitStatus.entries.find { it.name == json.optString("status") } ?: return null
            fun series(key: String): List<Double?> = json.optJSONArray(key)?.let { values ->
                List(values.length()) { i -> values.optDouble(i).takeIf(Double::isFinite) }
            }.orEmpty()
            return SolarSlitReport(json.optInt("leg"), direction, status,
                json.optDouble("offsetPx").takeIf(Double::isFinite), json.optInt("samples"),
                json.optDouble("northArcsec").takeIf(Double::isFinite), series("referencePx"), series("measuredPx"),
                json.optString("sourceName").takeIf(String::isNotEmpty))
        }
    }
}
