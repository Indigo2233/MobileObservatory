package com.indigo.mobileobservatory.ui

import android.app.Application
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.mount.MountAccessMode
import com.indigo.mobileobservatory.pointing.*
import com.indigo.mobileobservatory.ui.screens.FieldMountControls
import com.indigo.mobileobservatory.ui.screens.StarMapTarget
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class FieldMountControlsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<WorkflowTestActivity>()

    @Test fun comparisonIsReadOnlyUntilMainMeasurementAndUserApprovesSpecificSync() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val store = ViewModelStore()
        val vm = compose.runOnUiThread { ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java] }
        val previousMode = vm.mountAccessMode.value
        try {
            compose.runOnUiThread { vm.setMountAccessMode(MountAccessMode.READ_WRITE); vm.startVirtualObservation() }
            compose.waitUntil(15_000) { vm.virtualObservation.value != null && vm.mountCoordinates.value != null }
            val reference = mutableStateOf<OpticalObservation?>(null)
            compose.setContent { MaterialTheme {
                FieldMountControls(vm, StarMapTarget("M45", 3.79, 24.1, "J2000"), reference.value)
            } }
            compose.onNodeWithTag("field-mount").assertExists()
            compose.onNodeWithTag("field-mount-center").assertDoesNotExist()
            compose.runOnIdle {
                reference.value = OpticalObservation("sample", OpticalIdentity("telescope", "axis", "primary"),
                    ObservationStamp(System.currentTimeMillis(), SystemClock.elapsedRealtime(), 100, 50),
                    SkyDirection(10.0, 22.0), null, null, .01, OpticalObservationKind.MAIN_PLATE)
            }
            compose.onNodeWithTag("field-mount-center").performClick()
            compose.onNodeWithText("M45", substring = true).assertExists()
            compose.onNodeWithTag("field-mount-reference").assertTextContains("J2000", substring = true)
            compose.onNodeWithTag("field-mount-destination").assertTextContains("JNOW", substring = true)
            compose.onNodeWithText(app.getString(R.string.field_mount_sync_center)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.field_mount_initialized)).performClick()
            compose.onAllNodesWithText(app.getString(R.string.field_mount_sync_center)).assertCountEquals(2)
            compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
            assertFalse(vm.mountMotionState.value.isActive)
            compose.runOnIdle { vm.setMountAccessMode(MountAccessMode.READ_ONLY) }
            compose.onNodeWithTag("field-mount").assertExists()
            compose.onNodeWithTag("field-mount-center").assertDoesNotExist()
        } finally {
            compose.runOnUiThread { vm.stopVirtualObservation(); vm.setMountAccessMode(previousMode); store.clear() }
        }
    }
}
