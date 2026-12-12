package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.camera.ExposureLimits
import com.indigo.mobileobservatory.util.ImageUtils
import kotlin.math.exp
import kotlin.math.ln
import androidx.compose.ui.res.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExposureSlider(
    exposureUs: Float,
    minUs: Float = 100f,
    maxUs: Float = 1_000_000f,
    longExposure: Boolean = false,
    enabled: Boolean = true,
    onExposureChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val safeMin = minUs.coerceAtLeast(1f)
    val safeMax = maxUs.coerceAtLeast(safeMin + 1f)
    val logMin = ln(safeMin)
    val logMax = ln(safeMax)
    val logCurrent = ln(exposureUs.coerceIn(safeMin, safeMax))
    var sliderPos by remember(exposureUs, safeMin, safeMax) {
        mutableFloatStateOf(((logCurrent - logMin) / (logMax - logMin)).coerceIn(0f, 1f))
    }

    var textValue by remember(exposureUs) { mutableStateOf(ImageUtils.formatExposure(exposureUs)) }

    fun commitText() {
        val parsed = ImageUtils.parseExposureUs(textValue) ?: run {
            textValue = ImageUtils.formatExposure(exposureUs)
            return
        }
        val clamped = parsed.coerceIn(safeMin, safeMax)
        textValue = ImageUtils.formatExposure(clamped)
        onExposureChange(clamped)
    }

    val presets = ExposureLimits.presets(longExposure, safeMax).filter { it >= safeMin }
    val label = stringResource(R.string.exposure)
    Column(modifier = modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.align(Alignment.CenterVertically))
            CameraNumberField(label, textValue, enabled, { textValue = it }, ::commitText,
                Modifier.width(56.dp + 72.dp * LocalDensity.current.fontScale).testTag("exposure_input"),
                keyboardType = KeyboardType.Ascii)
        }
        Slider(
            value = sliderPos,
            onValueChange = { pos ->
                sliderPos = pos
                val logVal = logMin + pos * (logMax - logMin)
                textValue = ImageUtils.formatExposure(exp(logVal))
            },
            onValueChangeFinished = {
                val logVal = logMin + sliderPos * (logMax - logMin)
                onExposureChange(exp(logVal))
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            colors = cameraSliderColors()
        )
        CameraPresets(presets.map(ImageUtils::formatExposure), presets.indexOf(exposureUs), enabled) {
            onExposureChange(presets[it])
        }
    }
}
