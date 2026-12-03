package com.indigo.mobileobservatory.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.TopocentricCoordinates
import com.indigo.mobileobservatory.pointing.PushToGuidance
import com.indigo.mobileobservatory.ui.screens.ExpandedPushGuide
import com.indigo.mobileobservatory.ui.screens.LivePushChart
import com.indigo.mobileobservatory.ui.screens.ManualGuideAxes
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ExpandedPushGuideInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun tallPhoneRetainsChartAndScrollableActions() = checkLayout(320, 450, false)
    @Test fun shortLandscapeAtDoubleFontKeepsRedChartAndActionAccessible() = checkLayout(600, 220, true)

    private fun checkLayout(width: Int, height: Int, red: Boolean) {
        var clicked = false
        val actionLabel = compose.activity.getString(R.string.sse_missed)
        val guidance = PushToGuidance.compute(35.0, 110.0, 45.0, 150.0, 1.5)
        compose.setContent {
            BoxWithConstraints {
                val scale = minOf(constraints.maxWidth.toFloat() / width, constraints.maxHeight.toFloat() / height)
                CompositionLocalProvider(LocalDensity provides Density(scale, 2f)) {
                    MobileObservatoryTheme(redNightMode = red) {
                        ExpandedPushGuide(Modifier.size(width.dp, height.dp), chart = { space ->
                            LivePushChart(TopocentricCoordinates(35.0, 110.0), TopocentricCoordinates(45.0, 150.0),
                                ObserverSite(35.0, 0.0, 0.0), Instant.parse("2026-12-03T00:00:00Z"), 1.5,
                                guidance, false, ManualGuideAxes.ALT_AZ, true, space)
                        }, actions = {
                            Button(onClick = { clicked = true }, modifier = Modifier.testTag("field-action")) {
                                Text(actionLabel)
                            }
                        })
                    }
                }
            }
        }
        val chart = compose.onNodeWithTag("push-live-reticle").assertIsDisplayed()
        if (red) {
            val pixels = chart.captureToImage().toPixelMap()
            var visibleInk = 0
            for (x in 0 until pixels.width step 3) for (y in 0 until pixels.height step 3) {
                val color = pixels[x, y]
                if (color.red > .5f) {
                    visibleInk++
                    assertTrue("Chart ink in night mode must be red", color.green < .05f && color.blue < .05f)
                }
            }
            assertTrue("The guide must contain visible ink", visibleInk > 5)
        }
        compose.onNodeWithTag("field-action").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(clicked) }
    }
}
