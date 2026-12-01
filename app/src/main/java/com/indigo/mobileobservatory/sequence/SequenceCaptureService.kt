package com.indigo.mobileobservatory.sequence

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import com.indigo.mobileobservatory.MainActivity
import com.indigo.mobileobservatory.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Keeps a user-started device session visible. All hardware commands stay with the runtime. */
class SequenceCaptureService : Service() {
    private class Run(val stop: () -> Unit) {
        val token: String = UUID.randomUUID().toString()
        val ready = CompletableDeferred<SequenceCaptureService>()
        val disconnected = CompletableDeferred<Unit>()
    }

    private var attached: Run? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val run = owner
        val token = intent?.data?.schemeSpecificPart
        if (intent?.action == STOP) {
            if (run != null && run.token == token) run.stop()
            if (run == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action != START || token == null) {
            if (run == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL,
                getString(R.string.sequence_bg_channel), NotificationManager.IMPORTANCE_LOW))
            // Even a start cancelled before delivery must satisfy Android's promotion deadline.
            startForeground(NOTIFICATION, notification(run?.token ?: token, paused = false, saved = 0))
            if (run == null) stopSelfResult(startId)
            else if (run.token == token) {
                attached = run
                run.ready.complete(this)
            }
        } catch (failure: RuntimeException) {
            if (run?.token == token) run.ready.completeExceptionally(failure)
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        attached?.disconnected?.complete(Unit)
        attached = null
        super.onDestroy()
    }

    private fun notification(token: String, paused: Boolean, saved: Int): Notification {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = command(this, STOP, token)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(getString(if (paused) R.string.sequence_bg_paused else R.string.sequence_bg_running))
            .setContentText(getString(R.string.sequence_bg_saved, saved))
            .setContentIntent(PendingIntent.getActivity(this, 0, open, immutable))
            .addAction(Notification.Action.Builder(null, getString(R.string.sequence_stop),
                PendingIntent.getService(this, 0, stop, immutable)).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "sequence_capture"
        private const val NOTIFICATION = 3401
        private const val START = "com.indigo.mobileobservatory.sequence.START"
        private const val STOP = "com.indigo.mobileobservatory.sequence.STOP"
        private const val LOCK_MS = 10 * 60_000L
        // Only accessed on the main thread. A recreated process has no owner to replay.
        private var owner: Run? = null
        private val _active = MutableStateFlow(false)
        internal val active = _active.asStateFlow()

        private fun command(context: Context, action: String, token: String) =
            Intent(context, SequenceCaptureService::class.java).setAction(action)
                .setData(Uri.fromParts("indigo-sequence", token, null))

        internal suspend fun protect(
            context: Context,
            state: StateFlow<SequenceRunState>,
            stop: () -> Unit,
            work: suspend () -> Unit
        ): Unit = withContext(Dispatchers.Main.immediate) {
            check(owner == null) { context.getString(R.string.sequence_bg_busy) }
            val run = Run(stop)
            owner = run
            try {
                val service = try {
                    context.startForegroundService(command(context, START, run.token))
                    withTimeoutOrNull(10_000) { run.ready.await() }
                        ?: error(context.getString(R.string.sequence_bg_unavailable))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: RuntimeException) {
                    throw IllegalStateException(context.getString(R.string.sequence_bg_unavailable), failure)
                }
                _active.value = true
                val power = context.getSystemService(PowerManager::class.java)
                val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IndigoObservatory:sequence")
                lock.setReferenceCounted(false)
                coroutineScope {
                    val watch = launch {
                        run.disconnected.await()
                        throw SequenceRunInterrupted(context.getString(R.string.sequence_bg_lost))
                    }
                    val awake = launch {
                        while (true) {
                            lock.acquire(LOCK_MS)
                            delay(LOCK_MS / 2)
                        }
                    }
                    val progress = launch {
                        state.map { (it.phase == SequencePhase.Paused) to it.framesDone }
                            .distinctUntilChanged().conflate().collect { (paused, saved) ->
                                val manager = service.getSystemService(NotificationManager::class.java)
                                if (manager.areNotificationsEnabled()) {
                                    manager.notify(NOTIFICATION, service.notification(run.token, paused, saved))
                                }
                                delay(1_000)
                            }
                    }
                    try {
                        work()
                    } finally {
                        watch.cancel()
                        awake.cancel()
                        progress.cancel()
                        if (lock.isHeld) lock.release()
                    }
                }
            } finally {
                owner = null
                _active.value = false
                if (run.ready.isCompleted) context.stopService(command(context, START, run.token))
            }
        }
    }
}
