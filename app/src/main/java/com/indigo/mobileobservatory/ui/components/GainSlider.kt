package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.GainCapability
import com.indigo.mobileobservatory.camera.GainHelperKind
import com.indigo.mobileobservatory.camera.GainValueNormalizer
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GainControl(
    capability: GainCapability,
    gain: Float,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    writeInProgress: Boolean = false
) {
    val allowedValues = remember(capability) {
        capability.allowedValues
            .asSequence()
            .filter { it.isFinite() && it in minOf(capability.min, capability.max)..maxOf(capability.min, capability.max) }
            .distinct()
            .sorted()
            .toList()
    }
    val interactive = enabled && !writeInProgress && !capability.isReadOnly
    var editingText by remember { mutableStateOf(false) }
    var inputInvalid by remember { mutableStateOf(false) }
    var draftValue by remember(capability, gain) {
        mutableFloatStateOf(GainValueNormalizer.normalize(capability, gain))
    }
    var inputText by remember(capability, gain) {
        mutableStateOf(GainValueNormalizer.displayValue(capability, gain))
    }

    LaunchedEffect(capability, gain) {
        if (!editingText) {
            draftValue = GainValueNormalizer.normalize(capability, gain)
            inputText = GainValueNormalizer.displayValue(capability, gain)
            inputInvalid = false
        }
    }

    fun updateDraft(value: Float) {
        draftValue = GainValueNormalizer.normalize(capability, value)
        inputText = GainValueNormalizer.displayValue(capability, draftValue)
        inputInvalid = false
    }

    fun commit(value: Float) {
        updateDraft(value)
        editingText = false
        onGainChange(draftValue)
    }

    fun commitFromText() {
        val parsed = GainValueNormalizer.parseInput(inputText)
        if (parsed == null) {
            inputInvalid = true
            inputText = GainValueNormalizer.displayValue(capability, gain)
            editingText = false
            return
        }
        commit(parsed)
    }

    val sliderPosition = if (allowedValues.isNotEmpty()) {
        val index = allowedValues.indices.minByOrNull { index ->
            kotlin.math.abs(allowedValues[index] - draftValue)
        } ?: 0
        if (allowedValues.lastIndex > 0) index.toFloat() / allowedValues.lastIndex else 0f
    } else {
        val lower = minOf(capability.min, capability.max)
        val range = (maxOf(capability.min, capability.max) - lower).takeIf { it > 0f } ?: 1f
        ((draftValue - lower) / range).coerceIn(0f, 1f)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(capability.label, style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.align(Alignment.CenterVertically))
            if (writeInProgress) CircularProgressIndicator(
                modifier = Modifier.size(18.dp).align(Alignment.CenterVertically).testTag("gain_write_busy"),
                strokeWidth = 2.dp
            )
            CameraNumberField(
                capability.label, inputText, interactive,
                { editingText = true; inputInvalid = false; inputText = it },
                ::commitFromText,
                Modifier.width(56.dp + 72.dp * LocalDensity.current.fontScale).testTag("gain_input"),
                suffix = capability.unit,
                keyboardType = if (capability.decimalPlaces == 0) KeyboardType.Number else KeyboardType.Decimal
            )
        }
        if (inputInvalid) Text(stringResource(R.string.gain_input_invalid), color = MaterialTheme.colorScheme.error)
        if (capability.helperKind == GainHelperKind.VENDOR_NATIVE) {
            Text(stringResource(R.string.gain_vendor_native_hint), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = sliderPosition,
            onValueChange = { position ->
                val value = if (allowedValues.isNotEmpty()) {
                    val index = (position * allowedValues.lastIndex).roundToInt()
                        .coerceIn(allowedValues.indices)
                    allowedValues[index]
                } else {
                    minOf(capability.min, capability.max) + position * kotlin.math.abs(capability.max - capability.min)
                }
                updateDraft(value)
            },
            onValueChangeFinished = { commit(draftValue) },
            enabled = interactive,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("gain_slider"),
            colors = cameraSliderColors()
        )
        val presets = remember(capability) { GainValueNormalizer.filteredPresets(capability) }
        val labels = remember(presets, capability) {
            presets.map { "${it.label} ${GainValueNormalizer.displayValue(capability, it.value)}" }
        }
        CameraPresets(labels, presets.indexOfFirst { it.value == draftValue }, interactive) {
            commit(presets[it].value)
        }
    }
}
