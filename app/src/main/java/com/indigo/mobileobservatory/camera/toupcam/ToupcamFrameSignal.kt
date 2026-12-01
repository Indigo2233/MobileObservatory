package com.indigo.mobileobservatory.camera.toupcam

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The SDK signals image availability, including before the consumer starts waiting. */
internal class ToupcamFrameSignal {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var pending = false
    private var stopped = true

    fun start() = lock.withLock {
        pending = false
        stopped = false
    }

    fun imageReady() = lock.withLock {
        if (!pending && !stopped) {
            pending = true
            changed.signal()
        }
    }

    fun stop() = lock.withLock {
        stopped = true
        pending = false
        changed.signalAll()
    }

    fun awaitImage(timeoutNs: Long): Boolean = lock.withLock {
        var remaining = timeoutNs
        while (!pending && !stopped && remaining > 0) remaining = changed.awaitNanos(remaining)
        val ready = pending
        pending = false
        ready
    }
}
