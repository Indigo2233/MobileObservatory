package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.pointing.PhoneBrightStarCatalog
import com.indigo.mobileobservatory.pointing.SkyDirection
import com.indigo.mobileobservatory.pointing.SkyPose
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.tan

@Composable
internal fun PushToPreparation(
    modifier: Modifier, target: SkyDirection?, controls: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val chartHeight = (maxHeight * 0.29f).coerceIn(112.dp, 222.dp)
        val wide = maxWidth >= 520.dp && maxWidth > maxHeight
        val card: @Composable (Modifier) -> Unit = { bounds ->
            val scheme = MaterialTheme.colorScheme
            Surface(modifier = bounds, color = scheme.surface, contentColor = scheme.onSurface,
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant)) {
                controls()
            }
        }
        if (wide && target != null) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp).testTag("push-layout-idle"),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    PushToReferenceField(target, chartHeight)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { card(Modifier.fillMaxWidth()) }
            }
        } else {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("push-layout-idle")
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (target != null) PushToReferenceField(target, chartHeight)
                card(Modifier.fillMaxWidth())
            }
        }
    }
}

private data class FieldStar(val x: Float, val y: Float, val magnitude: Float)

/** A J2000 finder chart can be read before either the site or telescope axis is known. */
@Composable
private fun PushToReferenceField(target: SkyDirection, chartHeight: Dp) {
    val context = LocalContext.current.applicationContext
    val stars by produceState<List<FieldStar>?>(null, context, target) {
        value = null
        value = withContext(Dispatchers.Default) {
            val basis = SkyPose.fromSolution(target, 0.0)
            val halfWidth = tan(Math.toRadians(12.0))
            val catalog = try { PhoneBrightStarCatalog.load(context) } catch (_: java.io.IOException) { return@withContext emptyList() }
            catalog.stars.mapNotNull { star ->
                val ray = basis.unproject(SkyDirection(star.raDeg, star.decDeg).vector())
                if (ray.z <= 0) return@mapNotNull null
                val x = -ray.x / ray.z / halfWidth
                val y = -ray.y / ray.z / halfWidth
                if (abs(x) > 1.0 || abs(y) > 2.0) null else FieldStar(x.toFloat(), y.toFloat(), star.magnitude.toFloat())
            }
        }
    }
    val red = ObservatoryTheme.redNight
    val ink = if (red) Color(0xFFFF7060) else Color(0xFFDDE8FF)
    val marker = if (red) Color(0xFFFF9880) else Color(0xFFA9BBFF)
    val grid = if (red) Color(0xFF5C2422) else Color(0xFF394859)
    val background = if (red) Color(0xFF140404) else Color(0xFF111C29)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(background).border(1.dp, grid, shape)) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp)) {
            Text(stringResource(R.string.sse_reference_field), style = MaterialTheme.typography.titleSmall, color = ink)
            Text(stringResource(R.string.sse_reference_orientation), style = MaterialTheme.typography.labelSmall, color = marker)
        }
        Box(Modifier.fillMaxWidth().height(chartHeight), contentAlignment = Alignment.Center) {
            val field = stars
            if (!field.isNullOrEmpty()) Canvas(Modifier.fillMaxSize().testTag("push-catalog-field")) {
                val scale = size.width * 0.5f
                val stroke = 1.dp.toPx()
                drawLine(grid, Offset(0f, center.y), Offset(size.width, center.y), stroke * 0.6f)
                drawLine(grid, Offset(center.x, 0f), Offset(center.x, size.height), stroke * 0.6f)
                for (star in field) {
                    val position = center + Offset(star.x * scale, star.y * scale)
                    if (position.y !in 0f..size.height) continue
                    val brightness = ((6.5f - star.magnitude) / 7f).coerceIn(0f, 1f)
                    drawCircle(ink.copy(alpha = 0.48f + 0.52f * brightness),
                        (0.65f + 1.7f * brightness).dp.toPx(), position)
                }
                val radius = 11.dp.toPx()
                drawCircle(marker, radius, style = Stroke(1.4.dp.toPx()))
                for (direction in listOf(Offset(0f, 1f), Offset(1f, 0f), Offset(0f, -1f), Offset(-1f, 0f))) {
                    drawLine(marker, center + direction * (radius + 2 * stroke),
                        center + direction * (radius + 6 * stroke), 1.4.dp.toPx())
                }
            } else if (field == null) {
                CircularProgressIndicator(Modifier.size(22.dp), color = ink, strokeWidth = 2.dp)
            } else {
                Text(stringResource(R.string.sse_reference_unavailable), color = ink)
            }
        }
    }
}
