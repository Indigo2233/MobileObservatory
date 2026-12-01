package com.indigo.mobileobservatory.camera.toupcam

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ToupcamFrameSignalTest {
    @Test fun pendingEventsCoalesceAndOldEventsCannotCrossARestart() {
        val signal = ToupcamFrameSignal()
        signal.start()
        repeat(3) { signal.imageReady() }
        assertTrue(signal.awaitImage(0))
        assertFalse(signal.awaitImage(0))
        signal.imageReady()
        signal.stop()
        signal.imageReady()
        signal.start()
        assertFalse(signal.awaitImage(100_000))
    }

    @Test fun bothImageDeliveryAndStopWakeTheCaptureThread() {
        for (deliver in listOf(true, false)) {
            val signal = ToupcamFrameSignal()
            signal.start()
            val started = CountDownLatch(1)
            val waiting = FutureTask {
                started.countDown()
                signal.awaitImage(TimeUnit.SECONDS.toNanos(30))
            }
            Thread(waiting).apply { isDaemon = true; start() }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            if (deliver) signal.imageReady() else signal.stop()
            assertEquals(deliver, waiting.get(2, TimeUnit.SECONDS))
        }
    }
}
