package com.indigo.mobileobservatory.camera

import com.indigo.mobileobservatory.util.BayerDemosaic
import com.indigo.mobileobservatory.util.FileLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VulkanPreviewStatus { OFF, WAITING, ACTIVE, CPU_FALLBACK }

/** Only camera display pixels enter this optional backend. The caller owns both arrays. */
internal class VulkanBayerPreview {
    private val mutableStatus = MutableStateFlow(VulkanPreviewStatus.OFF)
    val status = mutableStatus.asStateFlow()
    @Volatile var enabled = false
        private set
    private var handle = 0L
    private var unavailable = false
    private var inUse = false
    private var streamActive = true
    private var revision = 0L
    private var testedWidth = 0
    private var testedHeight = 0
    private var testedMode = -1
    private var rounds = 0
    private val gpuTimes = LongArray(3)
    private val cpuTimes = LongArray(3)

    @Synchronized fun configure(value: Boolean) {
        if (enabled == value) return
        enabled = value
        revision++
        // A slow driver runs on the renderer. Toggling off from the UI never waits
        // for its fence; the renderer then owns cleanup when the dispatch returns.
        interruptOrRelease()
        mutableStatus.value = if (value) VulkanPreviewStatus.WAITING else VulkanPreviewStatus.OFF
    }

    /** A stopped stream or a switch to a non-Bayer display releases this camera's working set. */
    @Synchronized fun idle() {
        if (!enabled || (!inUse && handle == 0L && testedWidth == 0 && !unavailable)) return
        revision++
        interruptOrRelease()
        mutableStatus.value = VulkanPreviewStatus.WAITING
    }

    @Synchronized fun setStreamActive(value: Boolean) {
        streamActive = value
        if (!value) idle()
    }

    /** Called with this monitor held. A renderer creating a device checks revision before dispatch. */
    private fun interruptOrRelease() {
        if (!inUse) resetDevice()
        else if (handle != 0L) VulkanBayerNative.cancel(handle)
    }

    private fun resetDevice() {
        release()
        unavailable = false
        testedWidth = 0
    }

    @Synchronized private fun release() {
        if (handle != 0L) VulkanBayerNative.destroy(handle)
        handle = 0
    }

    fun render(raw: IntArray, w: Int, h: Int, pattern: String, mode: BayerDemosaic.Mode, out: IntArray): Boolean {
        val token = synchronized(this) {
            if (!enabled || !streamActive || inUse || unavailable) return false
            inUse = true
            revision
        }
        return try {
            renderFrame(raw, w, h, pattern, mode, out, token)
        } finally {
            synchronized(this) {
                if (revision != token) {
                    resetDevice()
                    mutableStatus.value = if (enabled) VulkanPreviewStatus.WAITING else VulkanPreviewStatus.OFF
                }
                inUse = false
            }
        }
    }

    private fun renderFrame(raw: IntArray, w: Int, h: Int, pattern: String, mode: BayerDemosaic.Mode,
                            out: IntArray, token: Long): Boolean {
        if (w !in 2..2048 || h !in 2..2048 || w * h < 128 * 128) {
            mutableStatus.value = VulkanPreviewStatus.WAITING
            testedWidth = 0
            return false
        }
        val phase = when (pattern) { "RGGB" -> 0; "GRBG" -> 1; "GBRG" -> 2; "BGGR" -> 3; else -> return false }
        val recipe = phase + if (mode == BayerDemosaic.Mode.DIRECTIONAL) 4 else 0
        if (w != testedWidth || h != testedHeight || recipe != testedMode) {
            testedWidth = w
            testedHeight = h
            testedMode = recipe
            rounds = 0
            mutableStatus.value = VulkanPreviewStatus.WAITING
        }
        if (mutableStatus.value == VulkanPreviewStatus.CPU_FALLBACK) return false
        if (handle == 0L && VulkanBayerNative.loaded) {
            val created = VulkanBayerNative.create()
            synchronized(this) {
                handle = created
                if (revision != token) return false
            }
        }
        if (handle == 0L) return failed("No compatible Vulkan compute device")
        val trial = rounds <= gpuTimes.size
        val start = if (trial) System.nanoTime() else 0L
        if (!VulkanBayerNative.render(handle, raw, out, w, h, recipe)) {
            if (synchronized(this) { revision != token }) return false
            return failed("Vulkan dispatch failed")
        }
        if (!trial) return true
        val gpuTime = System.nanoTime() - start
        val gpuHash = pixelHash(out, w * h)
        val cpuStart = System.nanoTime()
        BayerDemosaic.demosaic8(raw, w, h, pattern, mode, out)
        val cpuTime = System.nanoTime() - cpuStart
        if (pixelHash(out, w * h) != gpuHash) {
            failed("Preview differed from CPU")
            return true // The verified CPU output is already in out.
        }
        if (rounds > 0) {
            gpuTimes[rounds - 1] = gpuTime
            cpuTimes[rounds - 1] = cpuTime
        }
        rounds++
        if (rounds > gpuTimes.size) {
            gpuTimes.sort()
            cpuTimes.sort()
            val faster = gpuTimes[1] < cpuTimes[1] * .8
            mutableStatus.value = if (faster) VulkanPreviewStatus.ACTIVE else VulkanPreviewStatus.CPU_FALLBACK
            val device = VulkanBayerNative.deviceName(handle)
            if (!faster) release()
            FileLogger.i("BayerPreview", "Vulkan trial ${w}x${h} on $device recipe=$recipe gpuNs=${gpuTimes[1]} cpuNs=${cpuTimes[1]} gpuUsed=$faster")
        }
        return true
    }

    private fun failed(reason: String): Boolean {
        release()
        unavailable = true
        mutableStatus.value = VulkanPreviewStatus.CPU_FALLBACK
        FileLogger.i("BayerPreview", reason)
        return false
    }

    private fun pixelHash(pixels: IntArray, size: Int): Long {
        var hash = -3750763034362895579L
        for (i in 0 until size) hash = (hash xor pixels[i].toLong()) * 1099511628211L
        return hash
    }
}

internal object VulkanBayerNative {
    val loaded = try {
        System.loadLibrary("vulkan_bayer")
        true
    } catch (_: UnsatisfiedLinkError) { false }
    external fun create(): Long
    external fun cancel(handle: Long)
    external fun deviceName(handle: Long): String
    external fun render(handle: Long, raw: IntArray, out: IntArray, width: Int, height: Int, recipe: Int): Boolean
    external fun destroy(handle: Long)
}
