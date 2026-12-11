package com.indigo.mobileobservatory.ui.components

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisModelFrames
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** Only a foreground request may repeat an authored clip. The pose returns to frame 6 at rest. */
internal class IrisPlayback(initialClips: IrisMotionClips? = null) {
    var clips by mutableStateOf(initialClips)
        private set
    private var step by mutableIntStateOf(0)
    var motion by mutableStateOf(IrisMotion.IDLE)
        private set
    private val currentClip get() = clips?.get(motion)
    private val beat get() = currentClip?.beats?.getOrNull(step)
    val frame get() = beat?.frame ?: 6
    val frameMillis get() = beat?.millis ?: 0L
    var paused by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set

    fun play(next: IrisMotion) {
        motion = next
        step = 0
        paused = false
        generation++
    }

    fun togglePause() {
        if (motion != IrisMotion.IDLE) paused = !paused
    }

    fun advance(requestInFlight: Boolean = false) {
        if (paused || motion == IrisMotion.IDLE) return
        val clip = currentClip
        when {
            clip == null -> play(IrisMotion.IDLE)
            step + 1 < clip.beats.size -> step++
            motion == IrisMotion.THINK && requestInFlight && clip.loop -> step = 0
            else -> play(IrisMotion.IDLE)
        }
    }

    fun installClips(value: IrisMotionClips) { clips = value }
}

@Composable
private fun systemMotionScale(): () -> Float {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) } }
}

@Composable
internal fun IrisPlaybackClock(player: IrisPlayback, requestInFlight: () -> Boolean = { false },
                              motionScale: () -> Float = systemMotionScale()) {
    val owner = LocalLifecycleOwner.current
    val assets = LocalContext.current.assets
    val requestIsActive by rememberUpdatedState(requestInFlight)
    LaunchedEffect(assets, player) {
        if (player.clips == null) player.installClips(withContext(Dispatchers.IO) { IrisMotionClips.load(assets) })
    }
    DisposableEffect(owner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) player.play(IrisMotion.IDLE)
            if (event == Lifecycle.Event.ON_RESUME && requestIsActive() && player.motion == IrisMotion.IDLE) {
                player.play(IrisMotion.THINK)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            player.play(IrisMotion.IDLE)
        }
    }
    val thinkingRequest = player.motion == IrisMotion.THINK && requestInFlight()
    LaunchedEffect(owner, player, player.clips, player.generation, player.paused, thinkingRequest) {
        if (player.motion == IrisMotion.IDLE || player.clips == null) return@LaunchedEffect
        if (player.motion == IrisMotion.THINK && !thinkingRequest) {
            player.play(IrisMotion.IDLE)
            return@LaunchedEffect
        }
        if (player.paused) return@LaunchedEffect
        val scale = motionScale()
        if (player.frameMillis <= 0L || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            player.play(IrisMotion.IDLE)
            return@LaunchedEffect
        }
        if (scale <= 0f) {
            if (!thinkingRequest) player.play(IrisMotion.IDLE)
            return@LaunchedEffect
        }
        val generation = player.generation
        while (player.motion != IrisMotion.IDLE && !player.paused && player.generation == generation) {
            delay((player.frameMillis * scale).roundToLong().coerceAtLeast(1L))
            if (player.generation == generation) {
                if (player.motion == IrisMotion.THINK && !requestIsActive()) player.play(IrisMotion.IDLE)
                else player.advance(requestInFlight = thinkingRequest)
            }
        }
    }
}

internal enum class IrisArtSource { POSTER, ORIGINAL_FRAMES, MODEL }
internal val IrisArtSourceKey = SemanticsPropertyKey<IrisArtSource>("IrisArtSource")

private class IrisModelArt(val texture: Bitmap, val model: IrisModelFrames?) {
    fun source(frame: Int, out: Rect) {
        if (model != null) {
            model.source(frame, texture.width, texture.height, out)
        } else {
            // The original frames share the model's texture. Keep them usable on a runtime failure.
            val width = texture.width / 9
            val height = texture.height / 5
            val x = frame % 9 * width
            val y = frame / 9 * height
            out.set(x, y, x + width, y + height)
        }
    }
}

@Composable
private fun rememberIrisModelArt(assets: AssetManager): IrisModelArt? {
    val art by produceState<IrisModelArt?>(null, assets) {
        value = withContext(Dispatchers.IO) {
            val texture = try {
                assets.open("iris/iris.png").use { BitmapFactory.decodeStream(it) }
            } catch (_: IOException) { null }
            texture?.let { IrisModelArt(it, IrisModelFrames.load(assets)) }
        }
    }
    return art
}

@Composable
internal fun IrisPortrait(red: Boolean, modifier: Modifier, description: String? = null,
                         playback: IrisPlayback? = null) {
    val context = LocalContext.current
    val poster = remember(context.resources) {
        BitmapFactory.decodeResource(context.resources, R.drawable.iris_pixel)
    }
    val art = if (playback != null) rememberIrisModelArt(context.assets) else null
    val sprite = art?.texture ?: poster
    val src = remember { Rect() }
    val dst = remember { RectF() }
    val paint = remember(red) {
        Paint().apply {
            isFilterBitmap = false
            if (red) colorFilter = ColorMatrixColorFilter(floatArrayOf(
                .26f, .53f, .09f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f
            ))
        }
    }
    Canvas(modifier.semantics {
        if (description != null) contentDescription = description
        this[IrisArtSourceKey] = when {
            art == null -> IrisArtSource.POSTER
            art.model == null -> IrisArtSource.ORIGINAL_FRAMES
            else -> IrisArtSource.MODEL
        }
    }) {
        if (playback == null) {
            // A head-and-shoulders crop remains legible in the existing 32dp status slot.
            src.set(0, 0, sprite.width, minOf(sprite.width, sprite.height))
        } else if (art != null) art.source(playback.frame, src)
        else src.set(0, 0, sprite.width, sprite.height)
        val scale = minOf(size.width / src.width(), size.height / src.height())
        val width = src.width() * scale
        val height = src.height() * scale
        val x = (size.width - width) / 2f
        val y = (size.height - height) / 2f
        dst.set(x, y, x + width, y + height)
        drawIntoCanvas { it.nativeCanvas.drawBitmap(sprite, src, dst, paint) }
    }
}

@Composable
internal fun IrisPuppetButton(player: IrisPlayback, redNightMode: Boolean) {
    IconButton(onClick = { player.play(if (player.motion == IrisMotion.THINK) IrisMotion.THINK else IrisMotion.GREET) },
        modifier = Modifier.testTag("iris-puppet")) {
        Box(Modifier.size(44.dp)) {
            val label = if (player.motion == IrisMotion.THINK) R.string.iris_replay_thinking else R.string.iris_greet
            IrisPortrait(redNightMode, Modifier.size(44.dp), stringResource(label), player)
            if (player.motion == IrisMotion.IDLE) {
                Icon(Icons.Default.PlayArrow, null, modifier = Modifier.align(Alignment.BottomEnd).size(12.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun IrisPlaybackControl(player: IrisPlayback) {
    if (player.motion != IrisMotion.IDLE) {
        IconButton(onClick = player::togglePause, modifier = Modifier.testTag("iris-motion-pause")) {
            Icon(if (player.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                stringResource(if (player.paused) R.string.iris_resume_motion else R.string.iris_pause_motion))
        }
    }
}
