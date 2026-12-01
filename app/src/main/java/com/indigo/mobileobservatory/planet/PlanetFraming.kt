package com.indigo.mobileobservatory.planet

import com.indigo.mobileobservatory.camera.Roi
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PlanetTrackingMode { OFF, SOFTWARE, CONTINUOUS, EDGE }

/** Image coordinates in the current hardware ROI and binning, before any display transform. */
data class PlanetObservation(
    val x: Double,
    val y: Double,
    val radius: Double,
    val halfWidth: Double = radius,
    val halfHeight: Double = radius
)

data class PlanetAim(val x: Double, val y: Double)

object PlanetFraming {
    /** Output geometry stays fixed for the whole recording. Even offsets preserve the CFA phase. */
    fun size(width: Int, height: Int, fraction: Double, outputBin: Int = 1): Roi {
        require(fraction.isFinite() && fraction > 0 && fraction <= 1)
        require(outputBin in 1..Int.MAX_VALUE / 2)
        val step = 2 * outputBin
        fun side(full: Int): Int = if (full < step) 0 else
            (full * fraction).roundToInt().coerceIn(step, full) / step * step
        return Roi(0, 0, side(width), side(height))
    }

    /** Pixel centers have integer coordinates. The first pixel starts half a pixel before its center. */
    fun fits(crop: Roi, target: PlanetObservation): Boolean =
        target.x - target.halfWidth >= crop.x - .5 + 2 &&
            target.y - target.halfHeight >= crop.y - .5 + 2 &&
            target.x + target.halfWidth <= crop.x + crop.width - .5 - 2 &&
            target.y + target.halfHeight <= crop.y + crop.height - .5 - 2

    fun crop(width: Int, height: Int, cropWidth: Int, cropHeight: Int, target: PlanetObservation,
             outputBin: Int = 1): Roi {
        require(outputBin in 1..Int.MAX_VALUE / 2)
        val step = 2 * outputBin
        require(cropWidth in step..width && cropHeight in step..height && cropWidth % step == 0 && cropHeight % step == 0)
        fun offset(center: Double, size: Int, full: Int): Int =
            ((center - (size - 1) / 2.0) / step).roundToInt().coerceIn(0, (full - size) / step) * step
        return Roi(offset(target.x, cropWidth, width), offset(target.y, cropHeight, height), cropWidth, cropHeight)
    }

    /** The caller retains an edge target until motion and optical settling both finish. */
    fun correction(mode: PlanetTrackingMode, width: Int, height: Int, target: PlanetObservation, crop: Roi? = null): PlanetAim? {
        if (mode != PlanetTrackingMode.CONTINUOUS && mode != PlanetTrackingMode.EDGE) return null
        if (crop != null && !fits(crop, target)) return null
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        if (mode == PlanetTrackingMode.CONTINUOUS) {
            return if (abs(target.x - cx) > maxOf(3.0, width * .05) ||
                abs(target.y - cy) > maxOf(3.0, height * .05)) PlanetAim(cx, cy) else null
        }
        // At the destination both the measured disk and the cutout fit with spare travel.
        fun opposite(position: Double, center: Double, disk: Double, window: Int): Double {
            val diskTravel = center - disk - 3
            val windowTravel = center - (window - 1) / 2.0
            // Full-readout recording keeps the output fixed; use the space between the planet
            // and the readout edge on that axis, even when the software crop cannot move.
            val travel = if (windowTravel < 4) diskTravel else minOf(diskTravel, windowTravel)
            if (travel < 4 || abs(position - center) < .85 * travel) return position
            return center + (if (position < center) 1 else -1) * .70 * travel
        }
        val x = opposite(target.x, cx, target.halfWidth, crop?.width ?: 0)
        val y = opposite(target.y, cy, target.halfHeight, crop?.height ?: 0)
        return if (x != target.x || y != target.y) PlanetAim(x, y) else null
    }
}
