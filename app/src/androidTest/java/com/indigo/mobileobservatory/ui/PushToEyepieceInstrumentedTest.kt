package com.indigo.mobileobservatory.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.camera.PhoneCameraCapability
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.pointing.QuickPushAlignment
import com.indigo.mobileobservatory.pointing.QuickPushAlignmentStore
import com.indigo.mobileobservatory.pointing.SkyDirection
import com.indigo.mobileobservatory.ui.screens.PushToScreen
import com.indigo.mobileobservatory.ui.screens.QuickAxisReading
import com.indigo.mobileobservatory.ui.screens.pushTargetBelowHorizon
import com.indigo.mobileobservatory.ui.screens.rememberEyepieceReply
import java.time.Instant
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PushToEyepieceInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun horizonCheckAllowsUnlocatedTargetsAndTheRefractionMargin() {
        assertFalse(pushTargetBelowHorizon(null))
        assertFalse(pushTargetBelowHorizon(15.0))
        assertFalse(pushTargetBelowHorizon(-1.0))
        assertTrue(pushTargetBelowHorizon(-1.01))
    }

    @Test fun returningFromTheEyepieceKeepsTheAnswerAndExpiresTheArrow() {
        val measurement = QuickAxisReading(SkyDirection(45.0, 20.0), Instant.EPOCH, 1_000L, 5L, "M45 · rear")
        val time = mutableStateOf(2_000L)
        val task = mutableStateOf(measurement.taskSignature)
        val epoch = mutableStateOf(measurement.motionEpoch)
        val near = mutableStateOf(true)
        var feedback = false
        var arrow = false
        compose.setContent {
            val current = measurement.takeIf { it.matches(task.value, epoch.value) }
            arrow = current?.freshAt(time.value) == true
            feedback = rememberEyepieceReply(current, arrow, arrow && near.value)
        }
        compose.runOnIdle { assertTrue(arrow && feedback); time.value += 20_000L }
        compose.runOnIdle { assertFalse(arrow); assertTrue(feedback); epoch.value++ }
        compose.runOnIdle { assertFalse(arrow || feedback); epoch.value--; task.value = "M42 · rear" }
        compose.runOnIdle { assertFalse(arrow || feedback); task.value = measurement.taskSignature }
        // Returning to an old task alone cannot create a new invitation.
        compose.runOnIdle { assertFalse(arrow || feedback); time.value = 3_000L; near.value = false }
        compose.runOnIdle { assertTrue(arrow); assertFalse(feedback); time.value += 20_000L }
        compose.runOnIdle { assertFalse(arrow || feedback) }
    }

    @Test fun grantCameraAgainThenChangeAnUnobservableTargetWithoutRealigning() {
        val base = compose.activity
        var allowed = false
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                if (permission == Manifest.permission.CAMERA) {
                    if (allowed) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
                } else super.checkPermission(permission, pid, uid)
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                super.getSharedPreferences("eyepiece_permission_test_$name", mode)
        }
        val mobile = context.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        val quick = context.getSharedPreferences("quick_push_alignment", Context.MODE_PRIVATE)
        val camera = PhoneCameraCapability.enumerateBackCameras(base).firstOrNull { it.yuvOutputSizes.isNotEmpty() }
        assumeTrue("A rear Camera2 device is needed for lens discovery", camera != null)
        val cameraId = requireNotNull(camera).cameraId
        mobile.edit().clear().putString("push_to_camera_id", cameraId).commit()
        quick.edit().clear().commit()
        PhoneSiteProvider.saveSite(context, ObserverSite(62.0, 20.0))
        val store = QuickPushAlignmentStore(context)
        val alignment = QuickPushAlignment(cameraId, false, 1_000L, cameraId, "test", 100, 100, 50.0, 50.0)
        assertTrue(store.save(alignment, store.revision))
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    assertEquals(Manifest.permission.CAMERA, input)
                    allowed = true
                    dispatchResult(requestCode, true)
                }
            }
        }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalActivityResultRegistryOwner provides owner) {
                    MaterialTheme { PushToScreen(onBack = {}, initialTargetName = "Southern target",
                        targetRaHours = 0.0, targetDecDeg = -89.0) }
                }
            }
            compose.onNodeWithTag("push-restore-camera").assertIsEnabled().performClick()
            compose.onNodeWithTag("push-restore-camera").assertDoesNotExist()
            compose.onNodeWithTag("push-task-target").assertTextEquals("Southern target")
            val change = compose.onNodeWithTag("push-above-horizon-target")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("push-above-horizon-target").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("push-primary-action").assertDoesNotExist()
            change.performClick()
            compose.onNodeWithContentDescription(base.getString(R.string.back)).performClick()
            compose.onNodeWithTag("push-task-target").assertTextEquals("Southern target")
            change.performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("M81")
            val guide = hasText(base.getString(R.string.target_library_guide)) and
                hasAnyAncestor(hasText("M 81 ·", substring = true))
            compose.waitUntil(15_000) { compose.onAllNodes(guide).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(guide).performScrollTo().performClick()
            compose.onNodeWithTag("push-task-target").assertTextContains("M 81", substring = true)
            change.assertDoesNotExist()
            compose.onNodeWithText(base.getString(R.string.sse_mode_quick)).assertExists()
            compose.runOnIdle { assertTrue(allowed); assertEquals(alignment, store.load(cameraId)) }
        } finally {
            mobile.edit().clear().commit()
            quick.edit().clear().commit()
        }
    }
}
