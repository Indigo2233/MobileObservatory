package com.indigo.mobileobservatory.pointing

import android.content.Context
import android.content.SharedPreferences
import com.indigo.mobileobservatory.camera.PhoneSkyCaptureResult
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlin.math.tan
import org.json.JSONObject

/** Sensor identity and capture time, without retaining the full night image in a pointing estimate. */
data class QuickPushFrame(
    val cameraId: String,
    val physicalLensId: String,
    val geometry: CameraGeometry,
    val observedElapsedMs: Long
)

/** One landmark identifies an axis on the image, without proving the installation accuracy or roll. */
data class QuickPushAlignment internal constructor(
    val cameraId: String,
    val mirrored: Boolean,
    val recordedUtcMs: Long,
    internal val physicalLensId: String,
    private val intrinsics: String,
    private val width: Int,
    private val height: Int,
    private val x: Double,
    private val y: Double
) {
    init {
        require(cameraId.isNotBlank() && physicalLensId.isNotBlank() && intrinsics.isNotBlank())
        require(recordedUtcMs > 0 && width > 0 && height > 0 && x.isFinite() && y.isFinite())
    }

    fun matches(frame: QuickPushFrame): Boolean =
        cameraId == frame.cameraId && physicalLensId == frame.physicalLensId &&
            frame.geometry.width == width && frame.geometry.height == height &&
            frame.geometry.parity == (if (mirrored) ImageParity.MIRRORED else ImageParity.NORMAL) &&
            frame.geometry.intrinsicsFingerprint == intrinsics

    internal fun matchesHandEye(calibration: HandEyeCalibration): Boolean = calibration.valid &&
        calibration.source.deviceId == "phone" && matches(QuickPushFrame(cameraId,
            calibration.source.physicalLensId, calibration.geometry, 0L))

    /** Same camera ray convention as WideFieldSolver: left, up, forward after parity correction. */
    fun project(result: PhoneSkySolveResult, nowElapsedMs: Long): SkyDirection? {
        val frame = result.quickFrame ?: return null
        val solution = result.skySolution ?: return null
        if (!matches(frame) || !result.success || !solution.success || !solution.quality.supportsQuickPointing() || result.inputFrameCount != 1 ||
            nowElapsedMs - frame.observedElapsedMs !in 0L until MAX_AGE_MS ||
            result.exposureMotionDeg?.let { !it.isFinite() || it > 0.05 } == true) return null
        val fovX = solution.fovWidthDeg?.takeIf { it > 0 && it < 180 } ?: return null
        val fovY = solution.fovHeightDeg?.takeIf { it > 0 && it < 180 } ?: return null
        val ra = solution.raDeg?.takeIf { it.isFinite() } ?: return null
        val dec = solution.decDeg?.takeIf { it in -90.0..90.0 } ?: return null
        val roll = solution.rotationDeg?.takeIf { it.isFinite() } ?: return null
        val pixelX = if (mirrored) width - 1.0 - x else x
        val left = (1.0 - (pixelX + 0.5) * 2 / width) * tan(Math.toRadians(fovX / 2))
        val up = (1.0 - (y + 0.5) * 2 / height) * tan(Math.toRadians(fovY / 2))
        return SkyPose.fromSolution(SkyDirection(ra, dec), roll).project(SkyVector(left, up, 1.0)).direction()
    }

    internal fun encode(): String = JSONObject()
        .put("schema", 1).put("camera", cameraId).put("mirrored", mirrored).put("utc", recordedUtcMs)
        .put("lens", physicalLensId).put("geometry", intrinsics).put("w", width).put("h", height)
        .put("x", x).put("y", y).toString()

    companion object {
        const val MAX_AGE_MS = 10_000L

        /** x and y refer to the frozen capture before display rotation, zoom or screen mirroring. */
        fun fromCapture(
            capture: PhoneSkyCaptureResult, x: Double, y: Double, mirrored: Boolean
        ): QuickPushAlignment? {
            if (!capture.hasIdentifiableLens) return null
            val width = capture.frame.width
            val height = capture.frame.height
            if (x !in 0.0..(width - 1.0) || y !in 0.0..(height - 1.0)) return null
            val metadata = capture.metadata
            val calibration = capture.frameCalibration()
            val point = if (calibration == null) x to y else
                StarCoordinateUndistorter.correctPosition(x, y, calibration) { cx, cy -> cx to cy }
            if (!point.first.isFinite() || !point.second.isFinite()) return null
            return QuickPushAlignment(capture.capability.cameraId, mirrored, System.currentTimeMillis(),
                metadata.pointingIdentity(0, 0).physicalLensId,
                metadata.pointingGeometry(width, height, capture.usedRaw, mirrored).intrinsicsFingerprint,
                width, height, point.first, point.second)
        }

        internal fun decode(value: String): QuickPushAlignment? = runCatching {
            val json = JSONObject(value)
            require(json.getInt("schema") == 1)
            QuickPushAlignment(json.getString("camera"), json.getBoolean("mirrored"), json.getLong("utc"),
                json.getString("lens"), json.getString("geometry"), json.getInt("w"), json.getInt("h"),
                json.getDouble("x"), json.getDouble("y"))
        }.getOrNull()
    }
}

class QuickPushAlignmentStore(context: Context) {
    private val prefs = context.getSharedPreferences("quick_push_alignment", Context.MODE_PRIVATE)
    val revision: Long get() = prefs.getLong(REVISION, 0)

    private fun key(cameraId: String) = "camera/$cameraId"

    fun load(cameraId: String): QuickPushAlignment? =
        prefs.getString(key(cameraId), null)?.let(QuickPushAlignment::decode)?.takeIf { it.cameraId == cameraId }

    fun observe(cameraId: String): Flow<QuickPushAlignment?> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed == REVISION || changed == key(cameraId)) trySend(load(cameraId))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(load(cameraId))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    /** Capture the expected revision when the user starts centering the eyepiece. */
    fun save(alignment: QuickPushAlignment, expectedRevision: Long): Boolean = synchronized(lock) {
        if (expectedRevision != revision) return false
        prefs.edit().putString(key(alignment.cameraId), alignment.encode()).apply()
        true
    }

    internal fun invalidateInstallation() = synchronized(lock) {
        prefs.edit().clear().putLong(REVISION, revision + 1).apply()
    }

    /** A newly verified relationship supersedes quick alignments for the same physical lens. */
    internal fun supersedeLens(physicalLensId: String) = synchronized(lock) {
        val edit = prefs.edit().putLong(REVISION, revision + 1)
        prefs.all.forEach { (key, value) ->
            if (key.startsWith("camera/") && value is String &&
                QuickPushAlignment.decode(value)?.physicalLensId == physicalLensId) edit.remove(key)
        }
        edit.apply()
    }

    private companion object {
        const val REVISION = "installationRevision"
        // The wizard and the precision repository can own different instances of this store.
        val lock = Any()
    }
}
