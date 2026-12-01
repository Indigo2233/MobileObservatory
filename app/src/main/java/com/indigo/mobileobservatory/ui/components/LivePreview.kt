package com.indigo.mobileobservatory.ui.components

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.camera.NativePreviewTile
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


internal object PreviewCenterMarker {
    /** Medium circle, sized in image pixels so it tracks the frame when zooming. */
    fun radiusPx(imageWidth: Float, imageHeight: Float): Float =
        min(imageWidth, imageHeight) * 0.18f

    fun strokePx(displayScale: Float): Float =
        2f / max(displayScale, 0.25f)
}

@Composable
fun LivePreview(
    bitmap: Bitmap?,
    flipH: Boolean = false,
    flipV: Boolean = false,
    rotationDeg: Int = 0,
    resetTrigger: Int = 0,
    showCenterMarker: Boolean = false,
    proposedRoi: Roi? = null,
    sourceRoi: Roi? = null,
    modifier: Modifier = Modifier,
    preferFullWidth: Boolean = false,
    nativeTrigger: Int = 0,
    nativeSourceSize: IntSize? = null,
    nativeTile: NativePreviewTile? = null,
    onNativeRegionChanged: ((width: Int, height: Int, region: Roi?, sampleStep: Int) -> Unit)? = null,
    trackingWindow: Roi? = null,
    trackingCenter: Offset? = null
) {
    val offsetSaver = remember {
        Saver<Offset, List<Float>>(save = { listOf(it.x, it.y) }, restore = { Offset(it[0], it[1]) })
    }
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    var offset by rememberSaveable(stateSaver = offsetSaver) { mutableStateOf(Offset.Zero) }
    var lastBitmapWidth by rememberSaveable { mutableIntStateOf(0) }
    var lastBitmapHeight by rememberSaveable { mutableIntStateOf(0) }
    var lastResetTrigger by rememberSaveable { mutableIntStateOf(resetTrigger) }
    var lastNativeTrigger by rememberSaveable { mutableIntStateOf(nativeTrigger) }
    var actualPixels by rememberSaveable { mutableStateOf(false) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val resetView: () -> Unit = { scale = 1f; offset = Offset.Zero; actualPixels = false }

    if (resetTrigger != lastResetTrigger) {
        lastResetTrigger = resetTrigger
        resetView()
    }

    val bmpW = bitmap?.width ?: 0
    val bmpH = bitmap?.height ?: 0
    val sourceSize = nativeSourceSize ?: IntSize(bmpW, bmpH)
    if (sourceSize.width > 0 && sourceSize.height > 0 &&
        (sourceSize.width != lastBitmapWidth || sourceSize.height != lastBitmapHeight)) {
        lastBitmapWidth = sourceSize.width
        lastBitmapHeight = sourceSize.height
        resetView()
    }
    if (nativeTrigger != lastNativeTrigger) {
        lastNativeTrigger = nativeTrigger
        resetView()
        actualPixels = true
    }

    val fit = if (sourceSize.width > 0 && sourceSize.height > 0 &&
        viewportSize.width > 0 && viewportSize.height > 0) {
        previewFitScale(viewportSize, sourceSize, rotationDeg, preferFullWidth)
    } else 0f
    val nativeScale = if (actualPixels) 1f else fit * scale
    val nativeViewport = if (fit > 0f && (actualPixels || (onNativeRegionChanged != null && scale > 1f))) {
        NativePreviewViewport(viewportSize, sourceSize, rotationDeg, flipH, flipV, offset, nativeScale)
    } else null
    val visibleNativeRegion = nativeViewport?.visibleRegion()
    val sampleStep = visibleNativeRegion?.let { nativePreviewSampleStep(nativeScale, it) } ?: 1
    val updateRegion by rememberUpdatedState(onNativeRegionChanged)
    LaunchedEffect(sourceSize, visibleNativeRegion, sampleStep) {
        updateRegion?.invoke(sourceSize.width, sourceSize.height, visibleNativeRegion, sampleStep)
    }
    DisposableEffect(Unit) { onDispose { updateRegion?.invoke(0, 0, null, 1) } }

    val transformed = bitmap != null && (actualPixels || scale != 1f || offset != Offset.Zero)
    BackHandler(enabled = transformed, onBack = resetView)
    val zoomDescription = if (actualPixels) stringResource(R.string.preview_actual_pixels)
        else stringResource(R.string.wf_preview_zoom, (scale * 100).roundToInt())
    val imageDescription = stringResource(R.string.image_desc)
    val resetDescription = stringResource(R.string.fit_to_view)
    val trackingColor = ObservatoryTheme.colors.status.active
    val roiStrokeWidthPx = with(LocalDensity.current) { 1.25.dp.toPx() }

    val imageBitmapCache = remember { IdentityHashMap<Bitmap, androidx.compose.ui.graphics.ImageBitmap>() }
    val imageBitmap = bitmap?.let { current ->
        imageBitmapCache[current] ?: current.asImageBitmap().also { converted ->
            if (imageBitmapCache.size >= 4) imageBitmapCache.clear()
            imageBitmapCache[current] = converted
        }
    }
    val tileBitmap = nativeTile?.bitmap
    val nativeImage = remember(tileBitmap) { tileBitmap?.asImageBitmap() }
    val currentFit by rememberUpdatedState(fit)
    val currentSourceSize by rememberUpdatedState(sourceSize)
    val currentRotation by rememberUpdatedState(rotationDeg)
    val currentFlipH by rememberUpdatedState(flipH)
    val currentFlipV by rememberUpdatedState(flipV)
    val canRequestDetail by rememberUpdatedState(onNativeRegionChanged != null)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .semantics {
                contentDescription = imageDescription
                stateDescription = zoomDescription
                if (transformed) customActions = listOf(
                    CustomAccessibilityAction(resetDescription) { resetView(); true }
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val sourceFit = currentFit
                    if (canRequestDetail && sourceFit > 0f) {
                        val before = if (actualPixels) 1f else scale * sourceFit
                        val useSourceViewport = actualPixels || scale > 1f
                        if (zoom != 1f) {
                            val oneToOne = 1f / sourceFit
                            scale = (before * zoom / sourceFit).coerceIn(minOf(0.5f, oneToOne), maxOf(10f, 2f * oneToOne))
                            actualPixels = false
                        }
                        val after = if (actualPixels) 1f else scale * sourceFit
                        val viewportCenter = Offset(size.width / 2f, size.height / 2f)
                        val oldCenter = if (useSourceViewport)
                            NativePreviewViewport(size, currentSourceSize, currentRotation, currentFlipH,
                                currentFlipV, offset, before).center else viewportCenter + offset
                        val nextOffset = centroid + (oldCenter - centroid) * (after / before) + pan - viewportCenter
                        offset = NativePreviewViewport(size, currentSourceSize, currentRotation, currentFlipH,
                            currentFlipV, nextOffset, after).pan
                    } else {
                        scale = (scale * zoom).coerceIn(0.5f, 10f)
                        offset += pan
                    }
                }
            }
    ) {
        val bmp = bitmap ?: return@Canvas
        val image = imageBitmap ?: return@Canvas

        val canvasW = size.width
        val canvasH = size.height
        val imgW = if (nativeViewport != null) sourceSize.width.toFloat() else bmp.width.toFloat()
        val imgH = if (nativeViewport != null) sourceSize.height.toFloat() else bmp.height.toFloat()

        val swapped = rotationDeg == 90 || rotationDeg == 270
        val effectiveW = if (swapped) imgH else imgW
        val effectiveH = if (swapped) imgW else imgH
        val fitScale = if (preferFullWidth) canvasW / effectiveW else minOf(canvasW / effectiveW, canvasH / effectiveH)

        val center = nativeViewport?.center
        val centerX = center?.x ?: (canvasW / 2f + offset.x)
        val centerY = center?.y ?: (canvasH / 2f + offset.y)
        val displayScale = if (nativeViewport != null) nativeScale else fitScale * scale

        val drawTransformed: DrawScope.() -> Unit = {
            withTransform({
                translate(centerX, centerY)
                scale(
                    displayScale * if (flipH) -1f else 1f,
                    displayScale * if (flipV) -1f else 1f,
                    pivot = Offset.Zero
                )
                rotate(rotationDeg.toFloat(), pivot = Offset.Zero)
                translate(-imgW / 2f, -imgH / 2f)
            }) {
                if (nativeViewport == null) {
                    drawImage(image)
                } else {
                    clipRect(0f, 0f, imgW, imgH) {
                        val tile = nativeTile?.takeIf { nativeImage != null }
                        if (visibleNativeRegion == null || tile?.covers(visibleNativeRegion) != true) {
                            val overviewFilter = if (bmpW == sourceSize.width && bmpH == sourceSize.height && nativeScale >= 1f)
                                FilterQuality.None else FilterQuality.Low
                            drawImage(image, dstSize = sourceSize, filterQuality = overviewFilter)
                        }
                        if (tile != null && nativeImage != null) {
                            clipRect(tile.region.x.toFloat(), tile.region.y.toFloat(),
                                (tile.region.x + tile.region.width).toFloat(), (tile.region.y + tile.region.height).toFloat()) {
                                drawImage(nativeImage, dstOffset = IntOffset(tile.region.x, tile.region.y),
                                    dstSize = IntSize(nativeImage.width * tile.sampleStep, nativeImage.height * tile.sampleStep),
                                    filterQuality = if (nativeScale >= 1f && tile.sampleStep == 1) FilterQuality.None else FilterQuality.Low)
                            }
                        }
                    }
                }
                val roiRect = proposedRoi?.let { proposed ->
                    sourceRoi?.let { source ->
                        RoiEditing.previewRect(proposed, source, imgW, imgH)
                    }
                }
                if (roiRect != null) {
                    val strokeWidth = (roiStrokeWidthPx / displayScale).coerceAtLeast(0.25f)
                    val outline = RoiEditing.insetStrokeRect(roiRect, strokeWidth)
                    val shade = Color(0x28000000)
                    clipRect(0f, 0f, imgW, imgH) {
                        drawRect(shade, Offset.Zero, androidx.compose.ui.geometry.Size(imgW, roiRect.top))
                        drawRect(
                            shade,
                            Offset(0f, roiRect.bottom),
                            androidx.compose.ui.geometry.Size(imgW, imgH - roiRect.bottom)
                        )
                        drawRect(
                            shade,
                            Offset(0f, roiRect.top),
                            androidx.compose.ui.geometry.Size(roiRect.left, roiRect.height)
                        )
                        drawRect(
                            shade,
                            Offset(roiRect.right, roiRect.top),
                            androidx.compose.ui.geometry.Size(imgW - roiRect.right, roiRect.height)
                        )
                        drawRect(
                            color = Color(0x996AD8FF),
                            topLeft = outline.topLeft,
                            size = outline.size,
                            style = Stroke(width = strokeWidth)
                        )
                    }
                }
                if (trackingWindow != null && sourceSize.width > 0 && sourceSize.height > 0) {
                    val sx = imgW / sourceSize.width
                    val sy = imgH / sourceSize.height
                    val stroke = (roiStrokeWidthPx / displayScale).coerceAtLeast(0.25f)
                    drawRect(trackingColor, Offset(trackingWindow.x * sx, trackingWindow.y * sy),
                        androidx.compose.ui.geometry.Size(trackingWindow.width * sx, trackingWindow.height * sy),
                        style = Stroke(stroke))
                    trackingCenter?.let { point ->
                        drawCircle(trackingColor, stroke * 3, Offset(point.x * sx, point.y * sy), style = Stroke(stroke))
                    }
                }
                if (showCenterMarker) {
                    val cx = imgW / 2f
                    val cy = imgH / 2f
                    val stroke = Stroke(width = PreviewCenterMarker.strokePx(displayScale))
                    val color = Color(0xE600E5FF)
                    drawLine(color, Offset(0f, cy), Offset(imgW, cy), stroke.width)
                    drawLine(color, Offset(cx, 0f), Offset(cx, imgH), stroke.width)
                    drawCircle(
                        color = color,
                        radius = PreviewCenterMarker.radiusPx(imgW, imgH),
                        center = Offset(cx, cy),
                        style = stroke
                    )
                }
            }
        }
        clipRect { drawTransformed() }
    }
}
