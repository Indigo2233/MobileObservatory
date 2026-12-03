package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.*
import com.indigo.mobileobservatory.pointing.GuidanceProximity
import com.indigo.mobileobservatory.pointing.PhoneBrightStarCatalog
import com.indigo.mobileobservatory.pointing.PhoneCatalogStar
import com.indigo.mobileobservatory.pointing.PushToGuidance
import com.indigo.mobileobservatory.pointing.SkyDirection
import com.indigo.mobileobservatory.pointing.SkyVector
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.*

/** Altitude-up, azimuthal equidistant chart. Its great-circle midpoint keeps both ends in view. */
internal class PushChartProjection(currentAlt: Double, currentAz: Double, targetAlt: Double, targetAz: Double,
    minimumSpanDeg: Double = 8.0) {
    private fun horizontal(altDeg: Double, azDeg: Double): SkyVector {
        val alt = Math.toRadians(altDeg)
        val az = Math.toRadians(azDeg)
        return SkyVector(cos(alt) * cos(az), cos(alt) * sin(az), sin(alt))
    }

    private val axis = horizontal(currentAlt, currentAz)
    private val target = horizontal(targetAlt, targetAz)
    val spanDeg = max(minimumSpanDeg, axis.angleDeg(target) * 1.7)
    // Exact antipodes have many midpoints. Increasing azimuth gives a reproducible half-turn.
    private val center = (axis + target).let { sum ->
        if (sum.dot(sum) > 1e-20) sum.unit() else horizontal(0.0, currentAz + 90)
    }
    private val centerAz = if (hypot(center.x, center.y) > 1e-10) atan2(center.y, center.x)
        else Math.toRadians(currentAz)
    private val right = SkyVector(-sin(centerAz), cos(centerAz), 0.0)
    private val up = center.cross(right)

    /** Offsets in sky degrees. A star exactly behind the chart has no unique direction. */
    fun offsets(alt: Double, az: Double): Pair<Double, Double>? {
        val direction = horizontal(alt, az)
        val x = direction.dot(right)
        val y = direction.dot(up)
        val length = hypot(x, y)
        val forward = direction.dot(center)
        if (length < 1e-12) return if (forward > 0) 0.0 to 0.0 else null
        val scale = Math.toDegrees(atan2(length, forward)) / length
        return x * scale to y * scale
    }
}


private data class ChartStar(val position: GuideAxisPoint, val magnitude: Double, val name: String?)

/** One chart for horizontal and equatorial directions. Lowering the displayed span as the
 * target approaches preserves a true angular scale down to the selected eyepiece field. */
@Composable
internal fun PushToNightChart(
    currentAltDeg: Double,
    currentAzDeg: Double,
    targetAltDeg: Double,
    targetAzDeg: Double,
    site: ObserverSite,
    instant: Instant,
    modifier: Modifier = Modifier,
    showAxis: Boolean = true,
    axes: ManualGuideAxes = ManualGuideAxes.ALT_AZ,
    fieldDeg: Double = 1.0,
    showCircularField: Boolean = false,
    stage: GuidanceProximity = GuidanceProximity.FAR
) {
    val targetLabel = stringResource(R.string.push_to_chart_target)
    val fieldLabel = stringResource(if (axes == ManualGuideAxes.EQUATORIAL) R.string.sse_chart_eq_scale
        else R.string.sse_chart_alt_scale)
    val red = ObservatoryTheme.redNight
    val label = pushChartLabel
    val ink = if (red) Color(0xFFFFACA0) else Color(0xFFE8F0FE)
    val accent = if (red) Color(0xFFFF635D) else when (stage) {
        GuidanceProximity.FAR -> Color(0xFFFFA17E)
        GuidanceProximity.MEDIUM -> Color(0xFFFFD879)
        GuidanceProximity.NEAR -> Color(0xFF99DFFF)
        GuidanceProximity.ON_TARGET -> Color(0xFF82E6B3)
    }
    val current = axes.project(TopocentricCoordinates(currentAltDeg, currentAzDeg), site.latitudeDeg)
    val target = axes.project(TopocentricCoordinates(targetAltDeg, targetAzDeg), site.latitudeDeg)
    val projection = remember(current, target, fieldDeg, showAxis) {
        PushChartProjection(current.latitudeDeg, current.longitudeDeg, target.latitudeDeg, target.longitudeDeg,
            if (showAxis) (fieldDeg * 2.0).coerceAtLeast(.1) else 16.0)
    }

    val context = LocalContext.current.applicationContext
    // Keep bright landmarks across the sky, and more stars within ~15° of the target.
    // Cells prevent catalog scans while the sky drifts. Positions are reduced off the UI thread.
    val latCell = floor(targetAltDeg / 3).toInt()
    val azCell = floor(targetAzDeg / 3).toInt()
    val stars by produceState<List<PhoneCatalogStar>>(emptyList(), site, latCell, azCell, instant.epochSecond / 120) {
        value = withContext(Dispatchers.Default) {
            val center = CoordinateTransform.topocentricToJ2000(TopocentricCoordinates(targetAltDeg, targetAzDeg), instant, site, null)
            val ray = SkyDirection(center.raDeg, center.decDeg).vector()
            val limit = cos(Math.toRadians(18.0))
            try {
                PhoneBrightStarCatalog.load(context).stars.filter { star -> star.magnitude <= 2.25 ||
                    ray.dot(SkyDirection(star.raDeg, star.decDeg).vector()) > limit }
            } catch (_: java.io.IOException) { emptyList() }
        }
    }
    // Only the background stars are cached. Limit sky drift to about 1% of the
    // displayed span; a narrow field still needs a more frequent update.
    val starIntervalSeconds = (projection.spanDeg * .01 / .0042).toLong().coerceIn(1, 4)
    val starTime = instant.epochSecond / starIntervalSeconds
    val landmarks by produceState<List<ChartStar>>(emptyList(), site, axes, stars, starTime) {
        value = withContext(Dispatchers.Default) {
            val projectField = CoordinateTransform.fieldProjector(instant, site)
            stars.map { star ->
                val sky = projectField(EquatorialCoordinates(star.raDeg, star.decDeg))
                ChartStar(axes.project(sky, site.latitudeDeg), star.magnitude, star.name)
            }
        }
    }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Column(modifier.then(if (showAxis) Modifier.testTag("push-live-reticle") else Modifier)
        .pushNightTint(red).background(PushChartBackground)) {
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val scale = size.minDimension / projection.spanDeg
            fun project(p: GuideAxisPoint): Offset? = projection.offsets(p.latitudeDeg, p.longitudeDeg)?.let { (right, up) ->
                Offset(center.x + (right * scale).toFloat(), center.y - (up * scale).toFloat())
            }
            val grid = if (red) Color(0xFF55252B) else Color(0xFF334251)
            val thin = 1.dp.toPx()
            drawLine(grid, Offset(0f, center.y), Offset(size.width, center.y), thin)
            drawLine(grid, Offset(center.x, 0f), Offset(center.x, size.height), thin)
            val labelSize = 12.sp.toPx()
            paint.textSize = labelSize
            paint.color = label.toArgb()
            for (star in landmarks) {
                if (projection.spanDeg > 30 && star.magnitude > 3.5) continue
                val point = project(star.position) ?: continue
                if (point.x !in 0f..size.width || point.y !in 0f..size.height) continue
                val bright = ((6.5 - star.magnitude) / 7.0).coerceIn(0.0, 1.0).toFloat()
                val radius = (.6f + 1.7f * bright).dp.toPx()
                drawCircle(ink.copy(alpha = .45f + .55f * bright), radius, point)
                if (star.magnitude < .8 && star.name != null) {
                    drawContext.canvas.nativeCanvas.drawText(star.name, point.x + radius + thin, point.y - radius, paint)
                }
            }
            val goal = project(target) ?: return@Canvas
            val axis = project(current) ?: return@Canvas
            val marker = 9.dp.toPx()
            if (showAxis) {
                val rim = (fieldDeg * .5 * scale).toFloat()
                if (showCircularField && rim > marker) drawCircle(ink.copy(alpha = .55f), rim, axis, style = Stroke(thin))
                val delta = goal - axis
                val length = delta.getDistance()
                if (length > thin && stage != GuidanceProximity.ON_TARGET) {
                    val unit = delta / length
                    // When the symbols overlap, put the chevron outside the crosshair
                    // on the target side. Keep the measured marker positions intact.
                    val tip = if (length > 3 * marker) {
                        (goal - unit * (marker + 2 * thin)).also {
                            drawLine(accent, axis + unit * marker, it, 2 * thin, StrokeCap.Round)
                        }
                    } else {
                        axis + unit * (marker * 2)
                    }
                    val wing = Offset(-unit.y, unit.x) * (marker * .47f)
                    val base = tip - unit * (marker * .7f)
                    drawLine(accent, base + wing, tip, 2 * thin, StrokeCap.Round)
                    drawLine(accent, base - wing, tip, 2 * thin, StrokeCap.Round)
                }
                drawLine(ink, axis - Offset(marker, 0f), axis + Offset(marker, 0f), 2 * thin)
                drawLine(ink, axis - Offset(0f, marker), axis + Offset(0f, marker), 2 * thin)
            }
            drawCircle(accent, marker, goal, style = Stroke(2 * thin))
            if (showAxis && stage == GuidanceProximity.ON_TARGET) drawCircle(accent, marker * 1.45f, goal, style = Stroke(thin))
            paint.color = accent.toArgb()
            val x = (goal.x + marker + 4 * thin).coerceIn(0f, (size.width - paint.measureText(targetLabel)).coerceAtLeast(0f))
            drawContext.canvas.nativeCanvas.drawText(targetLabel, x, (goal.y - marker).coerceAtLeast(labelSize), paint)
        }
        Text("$fieldLabel ${PushToGuidance.formatDegrees(projection.spanDeg)}", color = label,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}
