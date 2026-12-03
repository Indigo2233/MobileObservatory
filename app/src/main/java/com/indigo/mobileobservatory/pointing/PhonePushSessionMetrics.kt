package com.indigo.mobileobservatory.pointing

/** Elapsed time is supplied by callers. Count a physical capture-and-solve once, including failures.
 * Foreground and Camera2 request-to-release intervals exclude time spent looking at another page. */
internal class PhonePushSessionMetrics {
    data class Reading(val attempts: Int, val successes: Int, val firstFixMs: Long?, val lastRefixMs: Long?,
        val foregroundMs: Long, val cameraMs: Long, val batteryStartPercent: Int?, val batteryEndPercent: Int?)

    private var foregroundSince: Long? = null
    private var cameraSince: Long? = null
    private var foregroundMs = 0L
    private var cameraMs = 0L
    private var attempts = 0
    private var activeAttempt: Int? = null
    private var successes = 0
    private var sequenceStarted: Long? = null
    private var firstFixMs: Long? = null
    private var lastRefixMs: Long? = null
    private var firstBattery: Int? = null
    private var lastBattery: Int? = null

    @Synchronized fun foreground(active: Boolean, now: Long, batteryPercent: Int?) {
        batteryPercent?.takeIf { it in 0..100 }?.let {
            if (firstBattery == null) firstBattery = it
            lastBattery = it
        }
        if (active && foregroundSince == null) foregroundSince = now
        if (!active) {
            closeCameraInterval(now)
            activeAttempt = null
            foregroundSince?.let { foregroundMs += (now - it).coerceAtLeast(0) }
            foregroundSince = null
            sequenceStarted = null
        }
    }

    private fun closeCameraInterval(now: Long) {
        cameraSince?.let { cameraMs += (now - it).coerceAtLeast(0) }
        cameraSince = null
    }

    @Synchronized fun camera(attempt: Int?, active: Boolean, now: Long) {
        if (attempt == null || attempt != activeAttempt) return
        if (active) {
            if (cameraSince == null) cameraSince = now
        } else closeCameraInterval(now)
    }

    @Synchronized fun begin(now: Long): Int? {
        if (foregroundSince == null) return null
        closeCameraInterval(now)
        if (sequenceStarted == null) sequenceStarted = now
        attempts++
        activeAttempt = attempts
        return activeAttempt
    }

    @Synchronized fun finish(attempt: Int?, success: Boolean, now: Long) {
        if (attempt == null || attempt != activeAttempt) return
        closeCameraInterval(now)
        activeAttempt = null
        val started = sequenceStarted ?: return
        if (success) {
            val interval = (now - started).coerceAtLeast(0)
            if (successes == 0) firstFixMs = interval else lastRefixMs = interval
            successes++
            sequenceStarted = null
        }
    }

    @Synchronized fun reading(now: Long) = Reading(attempts, successes, firstFixMs, lastRefixMs,
        foregroundMs + (foregroundSince?.let { now - it } ?: 0),
        cameraMs + (cameraSince?.let { now - it } ?: 0), firstBattery, lastBattery)
}
