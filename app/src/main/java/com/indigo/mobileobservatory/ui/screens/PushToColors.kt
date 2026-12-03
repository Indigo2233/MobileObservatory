package com.indigo.mobileobservatory.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme

internal val pushVerifiedText: Color
    @Composable get() = when {
        ObservatoryTheme.redNight -> MaterialTheme.colorScheme.primary
        MaterialTheme.colorScheme.background.luminance() > 0.5f -> Color(0xFF00664F)
        else -> ObservatoryTheme.colors.status.ready
    }

internal val pushSecondaryText: Color
    @Composable get() = if (ObservatoryTheme.redNight) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant

// The chart is an image surface even when the surrounding page uses a light theme.
internal val PushChartBackground = Color(0xFF0B1018)
internal val pushChartLabel: Color
    @Composable get() = if (ObservatoryTheme.redNight) Color.Red else Color(0xFFBAC7D9)

/** Apply the monochrome night filter to bitmap/canvas content only. */
internal fun Modifier.pushNightTint(enabled: Boolean): Modifier = if (enabled)
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(Color.Red, blendMode = BlendMode.Modulate)
    } else this
