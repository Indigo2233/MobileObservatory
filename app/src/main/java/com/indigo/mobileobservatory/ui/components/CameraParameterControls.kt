package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer

/** Keep units and digits together. The editable area grows with the system type size. */
@Composable
internal fun CameraNumberField(
    label: String, value: String, enabled: Boolean, onChange: (String) -> Unit,
    onCommit: () -> Unit, modifier: Modifier, suffix: String? = null,
    keyboardType: KeyboardType = KeyboardType.Decimal
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    val tint = if (enabled) colors.primary else colors.onSurfaceVariant
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value = value,
        onValueChange = { changed = true; onChange(it) },
        enabled = enabled,
        singleLine = true,
        textStyle = MaterialTheme.typography.titleSmall.copy(
            fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, color = tint
        ),
        cursorBrush = SolidColor(tint),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = modifier
            .semantics { contentDescription = label }
            .onFocusChanged {
                if (focused && !it.isFocused && changed) {
                    changed = false
                    if (enabled) onCommit()
                }
                focused = it.isFocused
            }
            .heightIn(min = 44.dp)
            .background(tint.copy(alpha = if (focused) .16f else .09f), shape)
            .then(if (focused) Modifier.border(1.dp, tint, shape) else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        decorationBox = { field ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f)) { field() }
                if (!suffix.isNullOrBlank()) Text(suffix, style = MaterialTheme.typography.labelSmall, color = tint)
                if (enabled) Icon(Icons.Default.Edit, null, Modifier.size(14.dp), tint = tint)
            }
        }
    )
}

@Composable
internal fun cameraSliderColors() = SliderDefaults.colors(
    inactiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .38f)
)

/** Measure the widest value once and balance rows instead of leaving the final preset on its own. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraPresets(labels: List<String>, selected: Int, enabled: Boolean, onClick: (Int) -> Unit) {
    if (labels.isEmpty()) return
    val style = MaterialTheme.typography.labelMedium
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val cell = remember(labels, style, measure, density) {
        val pixels = labels.maxOf { measure.measure(it, style, maxLines = 1).size.width }
        maxOf(48.dp, with(density) { pixels.toDp() } + 16.dp)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 5.dp
        val capacity = ((maxWidth + gap) / (cell + gap)).toInt().coerceAtLeast(1)
        val rows = (labels.size + capacity - 1) / capacity
        FlowRow(
            Modifier.fillMaxWidth(),
            maxItemsInEachRow = (labels.size + rows - 1) / rows,
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            labels.forEachIndexed { index, label ->
                CameraPreset(label, selected == index, enabled, Modifier.weight(1f)) { onClick(index) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CameraPreset(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier, selected = selected, enabled = enabled, onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) colors.primaryContainer else colors.onSurface.copy(alpha = .05f),
        contentColor = when {
            !enabled -> colors.onSurface.copy(alpha = .45f)
            selected -> colors.onPrimaryContainer
            else -> colors.onSurfaceVariant
        }
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 34.dp).padding(horizontal = 7.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}
