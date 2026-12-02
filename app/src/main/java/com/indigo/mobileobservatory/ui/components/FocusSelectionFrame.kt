package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import com.indigo.mobileobservatory.camera.FocusMeter
import com.indigo.mobileobservatory.camera.Roi
import kotlin.math.roundToInt

/** Coordinates are relative to the current camera readout, including any hardware ROI. */
internal fun focusSelectionBox(width: Int, height: Int, cx: Float, cy: Float, sizeIndex: Int): Roi? {
    val shortest = minOf(width, height)
    if (shortest < FocusMeter.MIN_EDGE) return null
    val normal = (shortest / 4).coerceIn(2 * FocusMeter.MIN_EDGE, FocusMeter.MAX_EDGE / 2)
    val side = when (sizeIndex) {
        0 -> normal / 2
        2 -> normal * 2
        else -> normal
    }.coerceAtMost(shortest)
    return Roi((cx * width - side / 2f).roundToInt().coerceIn(0, width - side),
        (cy * height - side / 2f).roundToInt().coerceIn(0, height - side), side, side)
}

internal suspend fun PointerInputScope.positionFocusBox(
    viewport: NativePreviewViewport, width: Int, height: Int, current: () -> Roi?,
    move: (Float, Float) -> Unit
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val box = current() ?: return@awaitEachGesture
        val start = viewport.toImage(down.position)
        if (start.x < 0 || start.x >= width || start.y < 0 || start.y >= height) return@awaitEachGesture
        val grabbed = start.x >= box.x && start.x < box.x + box.width &&
            start.y >= box.y && start.y < box.y + box.height
        val grabOffset = if (grabbed) Offset(box.x + box.width / 2f, box.y + box.height / 2f) - start else Offset.Zero
        down.consume()
        var dragged = false
        do {
            val event = awaitPointerEvent()
            val finger = event.changes.firstOrNull { it.id == down.id } ?: break
            if (finger.isConsumed || event.changes.count { it.pressed } > 1) break
            if ((finger.position - down.position).getDistance() >= viewConfiguration.touchSlop) dragged = true
            if (dragged || !finger.pressed) {
                val point = viewport.toImage(finger.position) + if (dragged) grabOffset else Offset.Zero
                move(point.x.coerceIn(box.width / 2f, width - box.width / 2f) / width,
                    point.y.coerceIn(box.height / 2f, height - box.height / 2f) / height)
            }
            finger.consume()
        } while (finger.pressed)
    }
}
