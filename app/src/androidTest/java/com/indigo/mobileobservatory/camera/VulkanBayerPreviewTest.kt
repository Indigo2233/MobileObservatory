package com.indigo.mobileobservatory.camera

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.indigo.mobileobservatory.util.BayerDemosaic
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VulkanBayerPreviewTest {
    @Test fun computeMatchesCpuIncludingOddSizesAndStripeHalos() {
        assertTrue("Missing packaged JNI library", VulkanBayerNative.loaded)
        val device = VulkanBayerNative.create()
        assumeTrue("No compatible Vulkan compute queue or coherent storage memory", device != 0L)
        try {
            for ((w, h) in listOf(1 to 1, 1 to 257, 127 to 1, 35 to 257, 640 to 480)) {
                val raw = IntArray(w * h) { i -> (i * 77 + (i / w) * (i % w) * 11) and 255 }
                val out = IntArray(raw.size)
                for ((phase, pattern) in listOf("RGGB", "GRBG", "GBRG", "BGGR").withIndex()) {
                    for (mode in BayerDemosaic.Mode.values()) {
                        val recipe = phase + if (mode == BayerDemosaic.Mode.DIRECTIONAL) 4 else 0
                        assertTrue(VulkanBayerNative.render(device, raw, out, w, h, recipe))
                        assertArrayEquals("$pattern $mode ${w}x${h}", BayerDemosaic.demosaic8(raw, w, h, pattern, mode), out)
                    }
                }
            }
            assertFalse(VulkanBayerNative.render(device, IntArray(2), IntArray(4), 2, 2, 0))
            VulkanBayerNative.cancel(device)
            assertFalse(VulkanBayerNative.render(device, IntArray(4), IntArray(4), 2, 2, 0))
        } finally { VulkanBayerNative.destroy(device) }
    }

    @Test fun previewDefaultsOffAndOptInAlwaysProducesCpuEquivalentPixels() {
        val preview = VulkanBayerPreview()
        assertFalse(preview.enabled)
        val raw = IntArray(256 * 256) { (it * 13) and 255 }
        val reference = BayerDemosaic.demosaic8(raw, 256, 256, "BGGR", BayerDemosaic.Mode.DIRECTIONAL)
        val out = IntArray(raw.size)
        try {
            preview.configure(true)
            repeat(6) {
                if (!preview.render(raw, 256, 256, "BGGR", BayerDemosaic.Mode.DIRECTIONAL, out)) {
                    BayerDemosaic.demosaic8(raw, 256, 256, "BGGR", BayerDemosaic.Mode.DIRECTIONAL, out)
                }
                assertArrayEquals(reference, out)
            }
            assertTrue(preview.status.value in setOf(VulkanPreviewStatus.ACTIVE, VulkanPreviewStatus.CPU_FALLBACK))
            preview.setStreamActive(false)
            assertFalse(preview.render(raw, 256, 256, "BGGR", BayerDemosaic.Mode.DIRECTIONAL, out))
            assertEquals(VulkanPreviewStatus.WAITING, preview.status.value)
        } finally { preview.configure(false) }
        preview.setStreamActive(true)
        assertFalse(preview.render(raw, 256, 256, "BGGR", BayerDemosaic.Mode.DIRECTIONAL, out))
        assertEquals(VulkanPreviewStatus.OFF, preview.status.value)
    }
}
