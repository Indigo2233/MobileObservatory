package com.indigo.mobileobservatory.ui.screens

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.TopocentricCoordinates
import com.indigo.mobileobservatory.pointing.GuidanceCommand
import com.indigo.mobileobservatory.pointing.GuidanceProximity
import com.indigo.mobileobservatory.pointing.PushToGuidance
import java.time.Instant

internal class GuideDisplayPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
    var axes by mutableStateOf(if (prefs.getBoolean("push_display_equatorial", false)) ManualGuideAxes.EQUATORIAL else ManualGuideAxes.ALT_AZ)
        private set
    var haptics by mutableStateOf(prefs.getBoolean("push_display_haptics", true))
        private set
    fun selectAxes(value: ManualGuideAxes) {
        axes = value
        prefs.edit().putBoolean("push_display_equatorial", value == ManualGuideAxes.EQUATORIAL).apply()
    }
    fun enableHaptics(value: Boolean) {
        haptics = value
        prefs.edit().putBoolean("push_display_haptics", value).apply()
    }
}

@Composable
internal fun rememberGuideDisplayPreferences(): GuideDisplayPreferences {
    val context = LocalContext.current
    return remember(context) { GuideDisplayPreferences(context) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun GuideDisplayOptions(prefs: GuideDisplayPreferences) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.sse_guide_axes), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (axis in ManualGuideAxes.entries) FilterChip(prefs.axes == axis, { prefs.selectAxes(axis) },
                label = { Text(stringResource(if (axis == ManualGuideAxes.ALT_AZ) R.string.sse_guide_dob else R.string.sse_guide_eq)) })
        }
        if (prefs.axes == ManualGuideAxes.EQUATORIAL) Text(stringResource(R.string.sse_eq_mount_hint),
            style = MaterialTheme.typography.bodySmall, color = pushSecondaryText)
        Row(Modifier.fillMaxWidth().toggleable(prefs.haptics, role = Role.Switch, onValueChange = prefs::enableHaptics)
            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.sse_guide_vibrate), modifier = Modifier.weight(1f))
            Switch(prefs.haptics, null)
        }
    }
}

/** Fire once on entering fine adjustment or independent confirmation. Sensor-only and
 * quick-aligned directions never generate the confirmation pulse. */
@Composable
internal fun GuideHaptics(enabled: Boolean, stage: GuidanceProximity?) {
    val view = LocalView.current
    LaunchedEffect(enabled, stage) {
        if (enabled) when (stage) {
            GuidanceProximity.NEAR -> view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            GuidanceProximity.ON_TARGET -> view.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
            else -> Unit
        }
    }
}

@Composable
internal fun GuideExpandAction(expand: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface) {
        IconButton(onClick = expand, modifier = Modifier.testTag("push-expand-chart")) {
            Icon(Icons.Default.Fullscreen, stringResource(R.string.sse_guide_full))
        }
    }
}

@Composable
internal fun LivePushChart(
    measured: TopocentricCoordinates, target: TopocentricCoordinates, site: ObserverSite, time: Instant,
    field: Double, guidance: GuidanceCommand, eyePrompt: Boolean, axes: ManualGuideAxes, showCircularField: Boolean,
    chartModifier: Modifier, onExpand: (() -> Unit)? = null
) {
    // Entering/leaving the eyepiece or a different proof stage immediately discards the held point.
    var last by remember(site, field, axes, guidance.proximity, eyePrompt) { mutableStateOf<TopocentricCoordinates?>(null) }
    val display = displayedGuideAxis(last, measured, target, field)
    SideEffect { last = display }
    val first = axes.project(display, site.latitudeDeg)
    val second = axes.project(target, site.latitudeDeg)
    val direction = PushToGuidance.compute(first.latitudeDeg, first.longitudeDeg, second.latitudeDeg, second.longitudeDeg, field)
    val label = when {
        guidance.proximity == GuidanceProximity.ON_TARGET -> R.string.wf_push_verified
        eyePrompt -> R.string.sse_guide_check_eyepiece
        guidance.proximity == GuidanceProximity.NEAR || guidance.proximity == GuidanceProximity.MEDIUM -> R.string.sse_guide_fine
        else -> R.string.sse_guide_coarse
    }
    Box(chartModifier) {
        PushToNightChart(display.altitudeDeg, display.azimuthDeg, target.altitudeDeg, target.azimuthDeg, site, time,
            Modifier.fillMaxSize(), axes = axes, fieldDeg = field, showCircularField = showCircularField, stage = guidance.proximity)
        Text(stringResource(label), color = pushChartLabel, style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 10.dp, end = if (onExpand == null) 10.dp else 54.dp))
        if (onExpand != null) GuideExpandAction(onExpand, Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
    if (!eyePrompt && guidance.proximity != GuidanceProximity.ON_TARGET) {
        val textInset = if (onExpand == null) Modifier.padding(horizontal = 16.dp) else Modifier
        for (move in PushToGuidance.moveTokens(direction.copy(proximity = guidance.proximity))) {
            val (id, distance) = when (move) {
                "up" -> (if (axes == ManualGuideAxes.EQUATORIAL) R.string.sse_axis_dec_n else R.string.push_to_raise_tube) to direction.deltaAltDeg
                "down" -> (if (axes == ManualGuideAxes.EQUATORIAL) R.string.sse_axis_dec_s else R.string.push_to_lower_tube) to direction.deltaAltDeg
                "right" -> (if (axes == ManualGuideAxes.EQUATORIAL) R.string.sse_axis_ra_e else R.string.push_to_yaw_right) to direction.deltaAzDeg
                "left" -> (if (axes == ManualGuideAxes.EQUATORIAL) R.string.sse_axis_ra_w else R.string.push_to_yaw_left) to direction.deltaAzDeg
                else -> continue
            }
            Text(stringResource(id, PushToGuidance.formatDegrees(distance)), modifier = textInset,
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        val axisHint = when (axes) {
            ManualGuideAxes.ALT_AZ -> R.string.push_to_zenith_warn.takeIf { direction.zenithDegenerate }
            ManualGuideAxes.EQUATORIAL -> R.string.sse_guide_pole.takeIf {
                maxOf(kotlin.math.abs(first.latitudeDeg), kotlin.math.abs(second.latitudeDeg)) >= PushToGuidance.ZENITH_DEGENERATE_ALT_DEG
            }
        }
        if (axisHint != null) Text(stringResource(axisHint),
            modifier = textInset, style = MaterialTheme.typography.bodySmall, color = pushSecondaryText)
        Text(stringResource(R.string.push_to_distance_remaining, PushToGuidance.formatDegrees(guidance.separationDeg)),
            modifier = textInset, style = MaterialTheme.typography.bodySmall, color = pushSecondaryText)
    }
}

/** Fills this observing task's workspace. The shell still owns its global STOP and device strip.
 * Keep the action dock usable at large font scales and on short landscape devices. */
@Composable
internal fun ExpandedPushGuide(modifier: Modifier, chart: @Composable (Modifier) -> Unit, actions: @Composable () -> Unit) {
    BoxWithConstraints(modifier.testTag("push-expanded-guide")) {
        val wide = maxWidth >= 520.dp && maxWidth > maxHeight
        val chartHeight = (maxHeight * if (wide) .70f else .65f).coerceAtLeast(128.dp)
        if (wide) Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(2f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)) { chart(Modifier.fillMaxWidth().height(chartHeight)) }
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) { actions() }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            chart(Modifier.fillMaxWidth().height(chartHeight))
            actions()
        }
    }
}
