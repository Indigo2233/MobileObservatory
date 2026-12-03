package com.indigo.mobileobservatory.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.ui.screens.PushToTargetPicker
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PushMovingTargetInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectingMoonFromGuidePreservesBodyIdentityAndLocalizedName() {
        var chosen: CatalogObject? = null
        compose.setContent { MaterialTheme { PushToTargetPicker(onDismiss = {}, onSelected = { chosen = it }) } }
        compose.onNodeWithText(compose.activity.getString(R.string.target_library_all_deep_sky)).assertIsSelected()
        compose.onNodeWithText(compose.activity.getString(R.string.target_library_solar_system)).performClick()
        val moonName = compose.activity.getString(R.string.capture_target_moon)
        compose.onNodeWithTag("target-results").performScrollToNode(hasText(moonName))
        compose.onNodeWithText(moonName).performClick()
        compose.runOnIdle {
            assertEquals(PushSolarBody.Moon, chosen?.solarBody)
            assertEquals(moonName, chosen?.pointingTitle)
            assertTrue(requireNotNull(chosen).raHours in 0.0..24.0)
        }
    }
}
