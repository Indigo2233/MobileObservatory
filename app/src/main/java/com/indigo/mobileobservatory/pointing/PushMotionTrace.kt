package com.indigo.mobileobservatory.pointing

import kotlin.math.roundToInt

/** Angles in millidegrees from the first sample and from the previous sample, including roll.
 * Timestamps use the same monotonic clock as the capture and motion gates. No magnetic heading. */
internal fun pushMotionTrace(samples: List<AttitudeSnapshot>, fieldDeg: Double): String? {
    val poses = samples.mapNotNull { sample ->
        val time = sample.elapsedMs ?: return@mapNotNull null
        sample.imuPose()?.let { time to it }
    }
    if (poses.size < 2) return null
    val start = poses.first().second
    var previous = start
    return buildString {
        appendLine("field_deg=$fieldDeg elapsed_ms,axis_mdeg,rotation_mdeg,step_mdeg")
        for ((elapsed, pose) in poses) {
            append(elapsed).append(',').append((1000 * start.forward.angleDeg(pose.forward)).roundToInt())
                .append(',').append((1000 * rotationDistanceDeg(start, pose)).roundToInt())
                .append(',').appendLine((1000 * rotationDistanceDeg(previous, pose)).roundToInt())
            previous = pose
        }
    }
}
