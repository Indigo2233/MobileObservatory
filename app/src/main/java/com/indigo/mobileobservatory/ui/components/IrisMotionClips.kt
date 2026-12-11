package com.indigo.mobileobservatory.ui.components

import android.content.res.AssetManager
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.math.roundToLong

internal enum class IrisMotion { IDLE, GREET, THINK, REPLY, ERROR }

internal data class IrisBeat(val frame: Int, val millis: Long)
internal data class IrisClip(val beats: List<IrisBeat>, val loop: Boolean)

/** Only the bundled puppet's stepped ParamIrisFrame curve is needed for its drawn poses. */
internal class IrisMotionClips private constructor(private val clips: Map<IrisMotion, IrisClip>) {
    operator fun get(motion: IrisMotion): IrisClip? = clips[motion]

    companion object {
        fun load(assets: AssetManager): IrisMotionClips {
            val clips = mutableMapOf<IrisMotion, IrisClip>()
            for (motion in IrisMotion.entries) {
                val path = "iris/motions/${motion.name.lowercase()}.motion3.json"
                try {
                    val data = assets.open(path).bufferedReader().use { it.readText() }
                    clips[motion] = readSteppedCurve(JSONObject(data))
                } catch (_: IOException) {
                    // An unavailable clip leaves the portrait at rest; other clips still work.
                } catch (_: JSONException) {
                } catch (_: IllegalArgumentException) {
                }
            }
            return IrisMotionClips(clips)
        }

        private fun readSteppedCurve(document: JSONObject): IrisClip {
            require(document.getInt("Version") == 3)
            val curves = document.getJSONArray("Curves")
            val curve = requireNotNull((0 until curves.length()).asSequence().map { curves.getJSONObject(it) }.singleOrNull {
                it.optString("Target") == "Parameter" && it.optString("Id") == "ParamIrisFrame"
            })
            val values = curve.getJSONArray("Segments")
            require(values.length() >= 5 && (values.length() - 2) % 3 == 0 && values.getDouble(0) == 0.0)
            var frame = values.getInt(1)
            var at = 0L
            val beats = mutableListOf<IrisBeat>()
            for (i in 2 until values.length() step 3) {
                require(values.getInt(i) == 2 && frame in 0..41)
                val next = (values.getDouble(i + 1) * 1000.0).roundToLong()
                require(next > at)
                beats += IrisBeat(frame, next - at)
                at = next
                frame = values.getInt(i + 2)
            }
            val meta = document.getJSONObject("Meta")
            require(at == (meta.getDouble("Duration") * 1000.0).roundToLong())
            return IrisClip(beats, meta.getBoolean("Loop"))
        }
    }
}
