package com.indigo.mobileobservatory.assistant

import android.content.res.AssetManager
import android.graphics.Rect
import java.io.IOException
import kotlin.math.roundToInt

/** Atlas coordinates evaluated from the bundled MOC3's individual cel poses. */
internal class IrisModelFrames private constructor(private val uv: FloatArray) {
    fun source(frame: Int, width: Int, height: Int, out: Rect) {
        val i = frame.coerceIn(0, uv.size / 4 - 1) * 4
        out.set((uv[i] * width).roundToInt(), (uv[i + 1] * height).roundToInt(),
            (uv[i + 2] * width).roundToInt(), (uv[i + 3] * height).roundToInt())
    }

    companion object {
        @JvmStatic private external fun nativeEvaluate(bytes: ByteArray): FloatArray?

        fun load(assets: AssetManager): IrisModelFrames? = try {
            System.loadLibrary("iris_model")
            assets.open("iris/iris.moc3").use { stream ->
                nativeEvaluate(stream.readBytes())?.let(::IrisModelFrames)
            }
        } catch (_: IOException) {
            null
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }
}
