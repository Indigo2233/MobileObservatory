package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.stacking.PixelTraits
import org.junit.Assert.*
import org.junit.Test

class FocusAssistSamplerTest {
    private val region = Roi(6, 8, 24, 24)
    private val frame = FrameData(ByteArray(40 * 40), 40, 40, PixelFormat.MONO8, 1, 1)
    private val interval = 250_000_000L

    @Test fun samplesAreTimedBoundedAndCanRestartFromTheLatestReading() {
        val sampler = FocusAssistSampler()
        sampler.apply(40, 40, region, FocusTarget.STAR)
        val selected = checkNotNull(sampler.selection)
        assertTrue(sampler.observe(selected, frame, null, 40, 40, 0))
        assertFalse(sampler.observe(selected, frame, null, 40, 40, interval - 1))
        repeat(FocusTrace.MAX_SAMPLES + 4) { step ->
            assertTrue(sampler.observe(selected, frame, null, 40, 40, (step + 1L) * interval))
        }
        val full = sampler.state.value.samples
        assertEquals(FocusTrace.MAX_SAMPLES, full.size)
        assertEquals(FocusIssue.NO_SIGNAL, full.last().issue)
        sampler.resetHistory()
        assertEquals(listOf(full.last()), sampler.state.value.samples)
        assertSame(selected, sampler.selection)
        sampler.clear()
        assertFalse(sampler.observe(selected, frame, null, 40, 40, 100 * interval))
        assertEquals(FocusTrace(), sampler.state.value)
    }

    @Test fun skipsBinnedAndBoundarySamplesAndDropsSelectionOnRoiMoves() {
        val sampler = FocusAssistSampler()
        sampler.apply(40, 40, region, FocusTarget.PLANET)
        val selected = checkNotNull(sampler.selection)
        assertFalse(sampler.observe(selected, frame.copy(width = 20, height = 20), null, 40, 40, 0))
        assertFalse(sampler.observe(selected, frame.copy(previewOnly = true), null, 40, 40, 0))
        assertTrue(sampler.state.value.samples.isEmpty())
        assertTrue(sampler.observe(selected, frame, PixelTraits(roiX = 100), 40, 40, 0))
        assertFalse(sampler.observe(selected, frame, PixelTraits(roiX = 102), 40, 40, interval))
        assertNull(sampler.selection)
        sampler.apply(40, 40, region, FocusTarget.PLANET)
        assertFalse(sampler.observe(selected, frame, null, 40, 40, interval))
        assertTrue(sampler.state.value.samples.isEmpty())
    }
}
