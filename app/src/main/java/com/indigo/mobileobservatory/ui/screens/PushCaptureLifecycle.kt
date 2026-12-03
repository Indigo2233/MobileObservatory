package com.indigo.mobileobservatory.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

internal val LocalPushCaptureCovered = staticCompositionLocalOf { false }

internal class PushCaptureVisibility {
    var visible by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set

    fun update(active: Boolean, onInactive: () -> Unit) {
        if (active == visible) return
        visible = active
        if (active) generation++ else onInactive()
    }
}

/** The recomposer can sleep through both STOP and START. Revoke evidence and cancel camera work
 * from the foreground event itself; the generation restarts the display after such a round trip. */
@Composable
internal fun rememberPushCaptureVisibility(onInactive: () -> Unit): PushCaptureVisibility {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    val available = LocalObservatoryPageVisible.current && !LocalPushCaptureCovered.current
    val visibility = remember(owner) { PushCaptureVisibility() }
    val inactive by rememberUpdatedState(onInactive)
    DisposableEffect(owner, context, available) {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        var interactive = power.isInteractive
        fun update() {
            visibility.update(available && interactive && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), inactive)
        }
        val lifecycle = LifecycleEventObserver { _, _ -> update() }
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                interactive = intent.action != Intent.ACTION_SCREEN_OFF && power.isInteractive
                update()
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        ContextCompat.registerReceiver(context, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        owner.lifecycle.addObserver(lifecycle)
        update()
        onDispose {
            owner.lifecycle.removeObserver(lifecycle)
            context.unregisterReceiver(screen)
            visibility.update(false, inactive)
        }
    }
    return visibility
}
