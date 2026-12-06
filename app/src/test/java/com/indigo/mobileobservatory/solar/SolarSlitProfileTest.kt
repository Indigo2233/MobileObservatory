package com.indigo.mobileobservatory.solar

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.FrameData
import com.indigo.mobileobservatory.camera.PixelFormat
import com.indigo.mobileobservatory.mount.SolarSweepFailure
import com.indigo.mobileobservatory.recording.SERWriter
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SolarSlitProfileTest {
    @get:Rule val files = TemporaryFolder()

    // Slit tilt changes the center during a sweep, and the visible chord grows
    // towards disk center; comparison must remove both phase-dependent effects.
    private val reference = SolarSlitProfile(List(7) { phase ->
        val half = 38.0 - 3 * kotlin.math.abs(phase - 3)
        val center = 100.0 + 1.5 * phase
        SolarSlitSample(center - half, center + half, null)
    }, 220)

    @Test fun translatedBothEdgesProducesSignedOffset() {
        for (shift in listOf(-4.0, 0.0, 2.5)) {
            val actual = reference.copy(phases = reference.phases.map {
                SolarSlitSample(it.left!! + shift, it.right!! + shift, null)
            })
            assertEquals(SolarSlitComparison(shift, 7, null), actual.compare(reference))
        }
    }

    @Test fun rejectsSingleEdgeMotionClippingAndInconsistentDisplacement() {
        val onlyLeft = reference.copy(phases = reference.phases.map { it.copy(left = it.left!! + 9) })
        assertEquals(SolarSlitIssue.UNSTABLE, onlyLeft.compare(reference).issue)
        // A physical slit stop 200 px inside a wide ROI is not sensor clipping.
        val wide = SolarSlitProfile(List(7) { SolarSlitSample(200.0, 1800.0, null) }, 2000)
        val pinnedLeft = wide.copy(phases = wide.phases.map { it.copy(right = it.right!! + 8) })
        assertEquals(SolarSlitIssue.UNSTABLE, pinnedLeft.compare(wide).issue)
        val clipped = reference.copy(phases = reference.phases.toMutableList().apply {
            this[5] = SolarSlitSample(null, null, SolarSlitIssue.CLIPPED)
        })
        assertEquals(SolarSlitIssue.CLIPPED, clipped.compare(reference).issue)
        val inconsistent = reference.copy(phases = reference.phases.mapIndexed { index, sample ->
            val shift = if (index < 3) 6 else -6
            sample.copy(left = sample.left!! + shift, right = sample.right!! + shift)
        })
        assertEquals(SolarSlitIssue.UNSTABLE, inconsistent.compare(reference).issue)
    }

    @Test fun sealedSerMeasuresSignedDriftAgainstItsOwnDirectionThroughJni() {
        val east = simulatedProfile(0, reverse = false)
        val west = simulatedProfile(0, reverse = true)
        val eastResult = simulatedProfile(4, reverse = false).compare(east)
        assertEquals(4.0, eastResult.offsetPx!!, 0.05)
        assertEquals(7, eastResult.matchingSamples)
        val westResult = simulatedProfile(-3, reverse = true).compare(west)
        assertEquals(-3.0, westResult.offsetPx!!, 0.05)
        assertEquals(SolarSlitIssue.UNSTABLE, east.compare(west).issue)
        assertEquals(SolarSlitIssue.CLIPPED, simulatedProfile(-38, reverse = false).compare(east).issue)
    }

    @Test fun reportsTheFirstMissingFrameAndLengthOfAnInDiskSignalGapThroughJni() {
        val source = simulatedSweep(shift = 0, reverse = false, missingFrame = 52)
        val failure = assertThrows(SolarSweepFailure::class.java) {
            SolarScanNative.trialCoverage(source, observer)
        }
        assertEquals(R.string.solar_trial_signal_gap, failure.messageRes)
        assertEquals(listOf(53, 1), failure.details.toList())
        val coverage = SolarScanNative.trialCoverage(source, observer, briefGapFrames = 1)
        assertEquals(1, coverage.weakFrames)
        assertEquals(15, coverage.firstDiskFrame)
        assertEquals(85, coverage.endDiskFrame)
    }

    @Test fun liveChordMeasuresTheSpatialCenterAndRejectsAClippedProfile() {
        fun frame(left: Int, right: Int): SolarSlitSample {
            val source = files.newFile("chord-$left.ser")
            val width = 128
            val height = 12
            val writer = SERWriter(source)
            writer.open(width, height, PixelFormat.MONO8)
            try {
                val data = ByteArray(width * height) { index ->
                    (if (index % width in left..right) 140 else 9).toByte()
                }
                writer.writeFrame(FrameData(data, width, height, PixelFormat.MONO8, 0, 0))
            } finally { writer.close() }
            return SolarScanNative.liveChord(source)
        }
        assertEquals(63.5, frame(28, 99).center!!, 0.001)
        assertEquals(SolarSlitIssue.CLIPPED, frame(0, 99).issue)
    }

    private val observer = object : SolarNativeObserver {
        override fun isCancelled() = false
        override fun onProgress(value: Float) = Unit
    }

    private fun simulatedProfile(shift: Int, reverse: Boolean): SolarSlitProfile {
        val source = simulatedSweep(shift, reverse)
        val coverage = SolarScanNative.trialCoverage(source, observer)
        return SolarScanNative.slitProfile(source, coverage, observer)
    }

    private fun simulatedSweep(shift: Int, reverse: Boolean, missingFrame: Int? = null): File {
        val width = 128
        val height = 12
        val source = files.newFile("sweep-${shift}-${reverse}.ser")
        val writer = SERWriter(source)
        try {
            writer.open(width, height, PixelFormat.MONO8)
            repeat(100) { frame ->
                val position = (if (reverse) 99 - frame else frame) - 50
                val halfChord = 34 - abs(position) / 2
                val center = 64 + position / 4 + shift
                val bytes = ByteArray(width * height) { i ->
                    val lit = frame != missingFrame && frame in 15..84 && abs(i % width - center) <= halfChord
                    // Change wavelength independently of the spatial displacement.
                    val intensity = if (!lit) 9 else if (i / width == (3 + abs(shift)) % height) 45 else 140
                    intensity.toByte()
                }
                writer.writeFrame(FrameData(bytes, width, height, PixelFormat.MONO8, frame.toLong(), frame.toLong()))
            }
        } finally {
            writer.close()
        }
        return source
    }
}
