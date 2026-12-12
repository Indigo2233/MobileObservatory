package com.indigo.mobileobservatory.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.PhoneCameraCapability
import com.indigo.mobileobservatory.camera.PhoneSkyCapture
import com.indigo.mobileobservatory.camera.PhoneSkyCaptureResult
import com.indigo.mobileobservatory.pointing.QuickPushAlignment
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

internal data class QuickAlignmentImage(val capture: PhoneSkyCaptureResult, val bitmap: Bitmap)

@Composable
internal fun QuickAlignmentScreen(
    camera: PhoneCameraCapability,
    preferRaw: Boolean,
    initiallyMirrored: Boolean,
    alternatives: List<PhoneCameraCapability>,
    onChooseLens: (PhoneCameraCapability) -> Unit,
    onCancel: () -> Unit,
    onAdvanced: () -> Unit,
    onAligned: (QuickPushAlignment) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val preview = remember(context, camera.cameraId, preferRaw) {
        flow {
            PhoneSkyCapture(context).alignmentPreview(camera.cameraId, preferRaw) { capture ->
                emit(QuickAlignmentImage(capture, renderPhoneSkyFrame(capture.frame, null, 0, 800)))
                delay(250)
            }
        }.buffer(0).flowOn(Dispatchers.Default)
    }
    key(camera.cameraId, preferRaw) {
        var choosingLens by remember { mutableStateOf(false) }
        QuickAlignmentSteps(preview, initiallyMirrored, onCancel, onAdvanced, onAligned,
            onSwitchLens = if (alternatives.isEmpty()) null else ({ choosingLens = true }))
        if (choosingLens) AlertDialog(
            onDismissRequest = { choosingLens = false },
            title = { Text(stringResource(R.string.sse_switch_lens)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    alternatives.sortedBy { it.isLogicalMultiCamera }.forEach { candidate ->
                        TextButton(onClick = { choosingLens = false; onChooseLens(candidate) },
                            modifier = Modifier.testTag("quick-lens-${candidate.cameraId}")) {
                            Text("${localizedCameraLabel(candidate)} · #${candidate.cameraId}")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingLens = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickAlignmentSteps(
    preview: Flow<QuickAlignmentImage>,
    initiallyMirrored: Boolean,
    onCancel: () -> Unit,
    onAdvanced: () -> Unit,
    onAligned: (QuickPushAlignment) -> Unit,
    onSwitchLens: (() -> Unit)? = null
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var mirrored by rememberSaveable { mutableStateOf(initiallyMirrored) }
    var live by remember { mutableStateOf<QuickAlignmentImage?>(null) }
    var frozen by remember { mutableStateOf<QuickAlignmentImage?>(null) }
    var point by remember { mutableStateOf<Offset?>(null) }
    var failure by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var previewJob by remember { mutableStateOf<Job?>(null) }

    fun retake() {
        point = null
        frozen = null
        live = null
        failure = 0
        retry++
    }

    val visibility = rememberPushCaptureVisibility {
        previewJob?.cancel()
        retake()
    }
    val foreground = visibility.visible

    fun back() {
        if (picking) {
            picking = false
            retake()
        } else onCancel()
    }
    BackHandler(enabled = foreground, onBack = ::back)

    val streaming = foreground && frozen == null && failure == 0
    LaunchedEffect(streaming, preview, retry, visibility.generation) {
        if (!streaming || !visibility.visible) return@LaunchedEffect
        val collecting = coroutineContext[Job]
        previewJob = collecting
        try {
            preview.collect { if (visibility.visible) live = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            failure = R.string.sse_quick_permission
        } catch (_: Exception) {
            failure = R.string.sse_quick_camera_error
        } finally {
            if (previewJob === collecting) previewJob = null
        }
    }
    LaunchedEffect(streaming, live?.capture?.frame?.frameId, retry) {
        if (streaming) {
            delay(15_000)
            failure = R.string.sse_quick_camera_error
        }
    }
    // Expand the exact frozen still, including its metadata, instead of taking a new zoomed shot.
    var detail by remember(frozen) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(frozen) {
        val frame = frozen ?: return@LaunchedEffect
        detail = withContext(Dispatchers.Default) { renderPhoneSkyFrame(frame.capture.frame, null, 0) }
    }
    val scene = frozen ?: live
    val ambiguousLens = scene?.capture?.hasIdentifiableLens == false
    val canAdvance = scene != null && !ambiguousLens && failure == 0 && (!picking || point != null && frozen != null)
    val context = LocalContext.current
    IrisPageHelp(priority = 1) {
        val next = when {
            failure != 0 -> context.getString(failure) + " / " + context.getString(R.string.retry)
            ambiguousLens -> context.getString(if (onSwitchLens == null) R.string.sse_no_identifiable_lens else R.string.sse_switch_lens)
            scene == null -> "waiting for phone preview"
            !picking -> context.getString(R.string.sse_quick_center_hint)
            canAdvance -> context.getString(R.string.sse_quick_confirm)
            else -> context.getString(R.string.sse_quick_pick_hint)
        }
        "SSE quick alignment step=${if (picking) 2 else 1}/2; frozen=${frozen != null}; " +
            "pointSelected=${point != null}; advanceEnabled=$canAdvance; next=$next"
    }
    val rotation = phonePreviewRotation(scene?.capture?.metadata?.sensorOrientation ?: 0)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::back) {
                Icon(Icons.Default.ArrowBack, stringResource(R.string.back), tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(stringResource(if (picking) R.string.sse_quick_step_two else R.string.sse_quick_step_one),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        val image: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.background(if (scene == null) MaterialTheme.colorScheme.surfaceVariant else Color.Black),
                contentAlignment = Alignment.Center) {
                if (scene != null && failure == 0) {
                    QuickAlignmentCanvas(scene, detail ?: scene.bitmap, rotation, mirrored, picking && !ambiguousLens, point,
                        onFreeze = { if (frozen == null) frozen = it },
                        onPoint = { point = it })
                    if (picking && !ambiguousLens) {
                        FilledTonalButton(
                            onClick = { if (frozen == null) frozen = scene else retake() },
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).testTag("quick-freeze"),
                            contentPadding = PaddingValues(horizontal = 12.dp)
                        ) {
                            Text(stringResource(if (frozen == null) R.string.sse_quick_freeze else R.string.sse_quick_retake))
                        }
                    }
                } else if (failure == 0) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                        Text(stringResource(failure), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = ::retake) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (ambiguousLens || (failure != 0 && onSwitchLens != null)) {
                    if (ambiguousLens) Text(stringResource(if (onSwitchLens == null) R.string.sse_no_identifiable_lens
                        else R.string.sse_quick_choose_physical), style = MaterialTheme.typography.bodyMedium)
                    if (onSwitchLens != null) Button(onClick = onSwitchLens,
                        modifier = Modifier.fillMaxWidth().testTag("quick-switch-lens")) {
                        Text(stringResource(R.string.sse_switch_lens))
                    }
                    TextButton(onClick = onAdvanced) { Text(stringResource(R.string.sse_other_source)) }
                } else {
                    Text(stringResource(if (picking) R.string.sse_quick_pick_hint else R.string.sse_quick_center_hint),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                    if (!picking) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(!mirrored, { mirrored = false }, label = { Text(stringResource(R.string.sse_quick_direct)) })
                            FilterChip(mirrored, { mirrored = true }, label = { Text(stringResource(R.string.sse_quick_mirror)) })
                        }
                    }
                    Button(onClick = {
                        if (!picking) picking = true
                        else {
                            val selected = point
                            val capture = frozen?.capture
                            if (selected != null && capture != null) {
                                val alignment = QuickPushAlignment.fromCapture(capture, selected.x.toDouble(), selected.y.toDouble(), mirrored)
                                if (alignment != null) onAligned(alignment)
                                else failure = if (capture.hasIdentifiableLens) R.string.sse_quick_geometry_error else R.string.sse_quick_choose_physical
                            }
                        }
                    }, enabled = canAdvance,
                        modifier = Modifier.fillMaxWidth().testTag("quick-next")) {
                        Text(stringResource(if (picking) R.string.sse_quick_confirm else R.string.sse_quick_centered))
                    }
                    TextButton(onClick = onAdvanced) { Text(stringResource(R.string.sse_quick_other_method)) }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val controlsHeight = maxHeight * .55f
            if (maxWidth > maxHeight * 1.35f) {
                Row(Modifier.fillMaxSize()) {
                    image(Modifier.weight(1.5f).fillMaxHeight())
                    controls(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    image(Modifier.fillMaxWidth().weight(1f))
                    controls(Modifier.fillMaxWidth().heightIn(max = controlsHeight))
                }
            }
        }
    }
}

@Composable
private fun QuickAlignmentCanvas(
    scene: QuickAlignmentImage, bitmap: Bitmap, rotation: Int, mirrored: Boolean, picking: Boolean,
    point: Offset?, onFreeze: (QuickAlignmentImage) -> Unit, onPoint: (Offset) -> Unit
) {
    val width = scene.capture.frame.width
    val height = scene.capture.frame.height
    var zoom by remember(width, height, rotation, picking) { mutableFloatStateOf(1f) }
    var pan by remember(width, height, rotation, picking) { mutableStateOf(Offset.Zero) }
    val currentScene by rememberUpdatedState(scene)
    val freeze by rememberUpdatedState(onFreeze)
    val select by rememberUpdatedState(onPoint)
    val description = stringResource(R.string.sse_quick_view)
    val ink = if (ObservatoryTheme.redNight) Color.Red else Color(0xFFFFDA63)
    val nightFilter = if (ObservatoryTheme.redNight) ColorFilter.tint(Color.Red, BlendMode.Modulate) else null
    val nativeImage = remember(bitmap) { bitmap.asImageBitmap() }

    fun view(size: Size) = QuickAlignmentViewport(width, height, rotation, mirrored, size, zoom, pan)

    Canvas(Modifier.fillMaxSize().clipToBounds().testTag("quick-actual-image")
        .semantics { contentDescription = description }
        .pointerInput(width, height, rotation, mirrored, picking) {
            if (!picking) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                val viewport = Size(size.width.toFloat(), size.height.toFloat())
                var focus = view(viewport).sensorPoint(down.position)
                var multiTouch = false
                if (focus != null) freeze(currentScene)
                down.consume()
                do {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.filter { it.pressed }
                    if (fingers.size >= 2) {
                        if (!multiTouch) freeze(currentScene)
                        multiTouch = true
                        val oldCenter = event.calculateCentroid(useCurrent = false)
                        val newCenter = event.calculateCentroid(useCurrent = true)
                        if (oldCenter.isSpecified && newCenter.isSpecified) {
                            val oldView = view(viewport)
                            val nextZoom = (zoom * event.calculateZoom()).coerceIn(1f, 8f)
                            val ratio = nextZoom / zoom
                            pan = newCenter - Offset(viewport.width / 2, viewport.height / 2) -
                                (oldCenter - oldView.origin) * ratio
                            zoom = nextZoom
                            pan = view(viewport).pan
                        }
                    } else if (!multiTouch && focus != null) {
                        val position = event.changes.first().position
                        view(viewport).sensorPoint(position)?.let {
                            focus = it
                            select(it)
                        }
                    }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }) {
        val v = view(size)
        withTransform({
            translate(v.origin.x, v.origin.y)
            scale(v.scale, v.scale, Offset.Zero)
            rotate(rotation.toFloat(), Offset.Zero)
            scale(if (mirrored) -1f else 1f, 1f, Offset.Zero)
            translate(-width / 2f, -height / 2f)
        }) { drawImage(nativeImage, dstSize = IntSize(width, height), colorFilter = nightFilter) }
        if (picking) {
            val p = point?.let(v::screenPoint) ?: v.origin
            val stroke = 2.dp.toPx()
            val gap = 5.dp.toPx()
            val length = 17.dp.toPx()
            for (axis in arrayOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
                drawLine(Color.Black, p + axis * gap, p + axis * length, stroke + 2.dp.toPx())
                drawLine(ink.copy(alpha = if (point == null) .55f else 1f), p + axis * gap, p + axis * length, stroke)
            }
        }
    }
}
