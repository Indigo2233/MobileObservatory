package com.indigo.mobileobservatory.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.FocusIssue
import com.indigo.mobileobservatory.camera.FocusReading
import com.indigo.mobileobservatory.camera.FocusTarget
import com.indigo.mobileobservatory.camera.FocusTrace
import com.indigo.mobileobservatory.camera.Roi
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme

@Composable
internal fun FocusAssistOverlay(
    bitmap: Bitmap?,
    sourceWidth: Int,
    sourceHeight: Int,
    region: Roi?,
    target: FocusTarget,
    measuring: Boolean,
    samples: List<FocusReading>,
    onTargetChange: (FocusTarget) -> Unit,
    onApply: () -> Unit,
    onReselect: () -> Unit,
    onResetScale: () -> Unit,
    onDismiss: () -> Unit,
    onChangeSize: () -> Unit,
    modifier: Modifier = Modifier,
    autoExposure: Boolean = false
) {
    var collapsed by rememberSaveable(measuring) { mutableStateOf(false) }
    var showDialog by rememberSaveable(measuring) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val validFrame = bitmap != null && sourceWidth > 0 && sourceHeight > 0 && region != null
    BoxWithConstraints(modifier.widthIn(max = 300.dp)) {
        val panelWidth = maxWidth
        val compact = panelWidth < 220.dp || maxHeight < 200.dp
        Surface(shape = shape, color = colors.surface.copy(alpha = .94f)) {
            if (!measuring) {
                FocusSelectionBar(target, region, validFrame, panelWidth < 245.dp, panelWidth < 155.dp,
                    onTargetChange, onChangeSize, onApply, onDismiss)
            } else if (compact || collapsed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (compact) showDialog = true else collapsed = false },
                        modifier = Modifier.testTag("focus-show-curves"),
                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(stringResource(R.string.focus_curves))
                    }
                    if (panelWidth >= 140.dp) CloseFocus(onDismiss)
                }
            } else {
                FocusReadout(target, samples, autoExposure, onReselect, onResetScale, onDismiss,
                    onCollapse = { collapsed = true })
            }
        }
    }
    if (measuring && showDialog) {
        Dialog(onDismissRequest = { showDialog = false }) {
            Surface(shape = shape) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FocusReadout(target, samples, autoExposure,
                        onReselect = { showDialog = false; onReselect() }, onReset = onResetScale,
                        onDismiss = { showDialog = false }, onCollapse = null)
                    TextButton(onClick = { showDialog = false; onDismiss() },
                        modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.focus_finish))
                    }
                }
            }
        }
    }
}

@Composable
private fun CloseFocus(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(18.dp))
    }
}

@Composable
private fun FocusSelectionBar(
    target: FocusTarget, region: Roi?, canApply: Boolean, compact: Boolean, narrow: Boolean,
    onTarget: (FocusTarget) -> Unit, onSize: () -> Unit, onApply: () -> Unit, onDismiss: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val targetLabel = stringResource(if (target == FocusTarget.STAR) R.string.focus_select_star else R.string.focus_select_planet)
    val sizeLabel = region?.let { stringResource(R.string.focus_region_size, it.width, it.height) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
        Box {
            if (narrow) {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp).testTag("focus-target")) {
                    Icon(Icons.Default.Tune, targetLabel, Modifier.size(18.dp))
                }
            } else {
                TextButton(onClick = { menu = true }, modifier = Modifier.testTag("focus-target"),
                    contentPadding = PaddingValues(horizontal = 5.dp)) {
                    Text(targetLabel, style = MaterialTheme.typography.labelMedium)
                    Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (choice in FocusTarget.entries) {
                    val label = stringResource(if (choice == FocusTarget.STAR) R.string.focus_star else R.string.focus_planet)
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onTarget(choice) },
                        trailingIcon = { if (choice == target) Icon(Icons.Default.Check, null) })
                }
                if (compact && sizeLabel != null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.focus_resize, sizeLabel)) },
                        onClick = { menu = false; onSize() }, modifier = Modifier.testTag("focus-size"))
                }
                if (narrow) DropdownMenuItem(text = { Text(stringResource(R.string.focus_finish)) },
                    onClick = { menu = false; onDismiss() })
            }
        }
        if (!compact && sizeLabel != null) {
            TextButton(onClick = onSize, modifier = Modifier.testTag("focus-size"),
                contentPadding = PaddingValues(horizontal = 3.dp)) {
                Text(sizeLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (narrow) {
            FilledTonalIconButton(onClick = onApply, enabled = canApply,
                modifier = Modifier.size(36.dp).testTag("focus-apply")) {
                Icon(Icons.Default.Check, stringResource(R.string.focus_apply), Modifier.size(18.dp))
            }
        } else {
            FilledTonalButton(onClick = onApply, enabled = canApply, modifier = Modifier.testTag("focus-apply"),
                contentPadding = PaddingValues(horizontal = 8.dp)) { Text(stringResource(R.string.focus_apply)) }
            CloseFocus(onDismiss)
        }
    }
}

@Composable
private fun FocusReadout(
    target: FocusTarget, samples: List<FocusReading>, autoExposure: Boolean, onReselect: () -> Unit, onReset: () -> Unit,
    onDismiss: () -> Unit, onCollapse: (() -> Unit)?
) {
    Column(Modifier.widthIn(max = 340.dp).padding(start = 8.dp, end = 4.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReselect, modifier = Modifier.testTag("focus-reselect"),
                contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(R.string.focus_reselect)) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onReset, enabled = samples.isNotEmpty(), modifier = Modifier.testTag("focus-reset"),
                contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(R.string.focus_reset_curves)) }
            if (onCollapse != null) {
                IconButton(onClick = onCollapse, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ExpandMore, stringResource(R.string.focus_hide_curves), Modifier.size(18.dp))
                }
            }
            CloseFocus(onDismiss)
        }
        val star = target == FocusTarget.STAR
        val detail = remember(samples) { samples.map { it.detail } }
        val brightness = remember(samples) { samples.map { it.brightnessPercent } }
        FocusCurve(detail, stringResource(if (star) R.string.focus_hfd else R.string.focus_sharpness),
            if (star) " px" else "", false, ObservatoryTheme.colors.status.ready,
            onReset, Modifier.testTag("focus-detail-curve"))
        FocusCurve(brightness, stringResource(R.string.focus_peak), "%", true,
            MaterialTheme.colorScheme.primary, onReset, Modifier.testTag("focus-brightness-curve"))
        val issue = samples.lastOrNull()?.issue
        val hint = when (issue) {
            FocusIssue.NO_SIGNAL -> if (target == FocusTarget.STAR) R.string.focus_missing_star else R.string.focus_missing_detail
            FocusIssue.SATURATED -> R.string.focus_saturated
            FocusIssue.INVALID_FRAME -> R.string.focus_bad_frame
            null -> when {
                samples.isEmpty() -> R.string.focus_wait
                autoExposure && samples.last().brightnessPercent != null -> R.string.focus_auto_exposure
                else -> null
            }
        }
        Text(hint?.let { stringResource(it) } ?: stringResource(R.string.focus_chart_window, FocusTrace.MAX_SAMPLES),
            style = MaterialTheme.typography.labelSmall,
            color = if (issue == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun FocusCurve(
    values: List<Float?>, label: String, unit: String, percent: Boolean, color: Color,
    onReset: () -> Unit, modifier: Modifier
) {
    val range = remember(values, percent) { focusPlotRange(values, percent) }
    val value = values.lastOrNull()?.takeIf(Float::isFinite)
    val reset = stringResource(R.string.focus_reset_curves)
    Column(modifier.fillMaxWidth().clickable(enabled = values.isNotEmpty(), onClickLabel = reset, onClick = onReset)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = color)
            Text(value?.let { "%.2f".format(it) + unit } ?: "—", style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            val guide = MaterialTheme.colorScheme.outlineVariant
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 3.dp, vertical = 3.dp)) {
                drawLine(guide, Offset.Zero, Offset(size.width, 0f))
                drawLine(guide, Offset(0f, size.height), Offset(size.width, size.height))
                if (range == null) return@Canvas
                val stride = size.width / (FocusTrace.MAX_SAMPLES - 1)
                var previous: Offset? = null
                values.forEachIndexed { index, sample ->
                    if (sample == null || !sample.isFinite()) {
                        previous = null
                    } else {
                        val x = size.width - (values.lastIndex - index) * stride
                        val y = size.height * (range.endInclusive - sample) / (range.endInclusive - range.start)
                        val point = Offset(x, y)
                        previous?.let { drawLine(color, it, point, 1.5.dp.toPx()) }
                        if (previous == null || index == values.lastIndex) drawCircle(color, 1.7.dp.toPx(), point)
                        previous = point
                    }
                }
            }
            if (range != null) {
                Column(Modifier.padding(horizontal = 3.dp), verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End) {
                    Text("%.2f".format(range.endInclusive), style = MaterialTheme.typography.labelSmall)
                    Text("%.2f".format(range.start), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
