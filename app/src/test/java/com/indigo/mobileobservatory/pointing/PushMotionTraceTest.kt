package com.indigo.mobileobservatory.pointing

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushMotionTraceTest {
    private fun snapshot(at: Long, rollDeg: Double): AttitudeSnapshot {
        val angle = Math.toRadians(rollDeg)
        return AttitudeSnapshot(at, Direction3(0.0, 1.0, 0.0),
            Direction3(sin(angle), 0.0, cos(angle)), at)
    }

    @Test fun exportsRollSeparatelyFromAxisMotionAndExcludesOldAndFutureSamples() {
        val timeline = AttitudeTimeline()
        for (t in listOf(10L, 20_050L, 20_060L, 50_000L))
            timeline.add(snapshot(t, if (t == 20_060L) 1.0 else 0.0))
        val trace = pushMotionTrace(timeline.recentMotionSamples(20_065L), 1.5)
        assertEquals(listOf("20050,0,0,0", "20060,0,1000,1000"), trace?.trim()?.lines()?.drop(1))
    }

    @Test fun needsTwoSamplesWithUsablePoses() {
        val first = snapshot(1, 0.0)
        assertNull(pushMotionTrace(listOf(first, first.copy(imageUp = null)), 1.0))
    }
}
