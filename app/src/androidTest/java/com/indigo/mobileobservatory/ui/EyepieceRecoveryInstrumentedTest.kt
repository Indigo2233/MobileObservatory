package com.indigo.mobileobservatory.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.OpticsTrainId
import com.indigo.mobileobservatory.astro.PointingOpticsConfiguration
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.pointing.*
import com.indigo.mobileobservatory.ui.screens.CalibrationWizardScreen
import com.indigo.mobileobservatory.ui.screens.LocalObservatoryPageVisible
import com.indigo.mobileobservatory.ui.screens.EyepieceRecoveryPanel
import com.indigo.mobileobservatory.ui.screens.EyepieceFixState
import com.indigo.mobileobservatory.ui.screens.eyepieceFixState
import com.indigo.mobileobservatory.ui.screens.PushToScreen
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EyepieceRecoveryInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun isolatedContext(): Context {
        val base = compose.activity
        val directory = File(base.cacheDir, "recovery-${System.nanoTime()}").apply { mkdirs() }
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
            // Changing the eyepiece and reopening a saved check must also work before camera permission.
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                if (permission == android.Manifest.permission.CAMERA) android.content.pm.PackageManager.PERMISSION_DENIED
                else super.checkPermission(permission, pid, uid)
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences("${directory.name}-$name", mode)
        }
    }

    @Test fun configuredEyepieceOpensTheEquipmentEditorAndKeepsItsQuickAlignment() {
        val ctx = isolatedContext()
        val lens = "0"
        val prefs = ctx.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        prefs.edit().putString("pointing_camera_lens_id", lens).putString("star_map_fov_mode", "EYEPIECE")
            .putBoolean(PointingOpticsConfiguration.confirmationKey(OpticsTrainId.PRIMARY), true).commit()
        val store = QuickPushAlignmentStore(ctx)
        val original = QuickPushAlignment(lens, false, 1000, "$lens/$lens", "test", 32, 32, 15.5, 15.5)
        assertTrue(store.save(original, store.revision))
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) {
            MaterialTheme { PushToScreen(onBack = {}, initialTargetName = "M 33") }
        } }
        compose.onNodeWithTag("push-settings").performClick()
        compose.onNodeWithText(ctx.getString(R.string.sse_missed)).performScrollTo().performClick()
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_first)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_field)).performScrollTo().performClick()
        compose.onNodeWithTag("push-field-width").assertDoesNotExist()
        compose.onNodeWithText("40 mm · 68°").performScrollTo().performClick()
        compose.onNodeWithText(ctx.getString(R.string.wf_optics_use_setup)).performScrollTo().performClick()
        compose.onNodeWithTag("push-task-target").assertTextContains("M 33")
        compose.runOnIdle {
            assertEquals("ep_40_68", prefs.getString("star_map_eyepiece_id", null))
            assertEquals(original, store.load(lens))
        }
    }

    @Test fun anOpenCalibrationResumesWithoutChangingTheBracketOrStartingAnotherTask() {
        val ctx = isolatedContext()
        val prefs = ctx.getSharedPreferences("mobile_observatory", Context.MODE_PRIVATE)
        prefs.edit().putString("pointing_camera_lens_id", "0").commit()
        val store = QuickPushAlignmentStore(ctx)
        val original = QuickPushAlignment("0", false, 1000, "0/0", "test", 32, 32, 15.5, 15.5)
        assertTrue(store.save(original, store.revision))
        var resumes = 0
        compose.setContent { CompositionLocalProvider(LocalContext provides ctx) {
            MaterialTheme { PushToScreen(onBack = {}, initialTargetName = "M 33", calibrationPageOpen = true,
                onCalibration = { resumes++ }, onRemountCheck = { _, _ -> error("Existing task must be preserved") }) }
        } }
        compose.onNodeWithTag("push-settings").performClick()
        compose.onNodeWithText(ctx.getString(R.string.sse_missed)).performScrollTo().performClick()
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_resume_calibration)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, resumes)
            assertEquals(original, store.load("0"))
        }
    }

    @Test fun bumpedPhoneEntersTheExistingHoldoutAndBackKeepsItSuspended() {
        val ctx = isolatedContext()
        val app = object : Application() { init { attachBaseContext(ctx) } }
        val models = ViewModelStore()
        try {
            val vm = compose.runOnUiThread {
                ViewModelProvider(models, ViewModelProvider.AndroidViewModelFactory(app))[CameraViewModel::class.java]
            }
            fun pair(id: String, ra: Double): CalibrationPair {
                val sky = SkyDirection(ra, 15.0)
                val stamp = ObservationStamp(1_700_000_000_000, 6000, 1000, 2)
                val phone = OpticalObservation("phone-$id", OpticalIdentity("phone", "0/0", "phone"), stamp,
                    sky, SkyPose.fromSolution(sky, 0.0),
                    CameraGeometry(256, 256, parity = ImageParity.NORMAL, intrinsicsFingerprint = "test/rear-image-axes-v2"),
                    .01, OpticalObservationKind.PHONE_PLATE)
                val reference = OpticalObservation("star-$id", OpticalIdentity("telescope", "axis", "primary"),
                    stamp, sky, null, null, .02, OpticalObservationKind.CENTERED_STAR)
                return CalibrationPair(phone, reference)
            }
            val samples = listOf(pair("one", 20.0), pair("two", 50.0))
            val relation = OpticalCalibrationFitter.fit(samples.first(), samples.last())
            val repository = vm.pointingRepository
            repository.saveValidated(relation, samples)
            val visible = mutableStateOf(false)
            var exits = 0
            compose.setContent { MaterialTheme { CompositionLocalProvider(LocalObservatoryPageVisible provides visible.value) {
                CalibrationWizardScreen(vm, onBack = { exits++ }, remountRelationId = relation.remountKey, remountCameraId = "0")
            } } }
            compose.runOnIdle {
                assertTrue(repository.relationships.value.single().valid)
                visible.value = true
            }
            compose.onNodeWithText(ctx.getString(R.string.sse_p2_remount_star)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("pointing-begin").assertDoesNotExist()
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.runOnIdle {
                assertEquals(1, exits)
                assertEquals(PHONE_REMOUNT_PENDING, repository.relationships.value.single().invalidReason)
            }
        } finally { compose.runOnUiThread { models.clear() } }
    }

    @Test fun expiredPositionOffersANewMeasurementAndKeepsFieldAndAlignmentReachable() {
        val ctx = compose.activity
        val ready = mutableStateOf(false)
        var choice = ""
        compose.setContent {
            MaterialTheme {
                EyepieceRecoveryPanel("M 33", null, fixState = EyepieceFixState.EXPIRED, canMeasure = ready.value,
                    onMeasure = { choice = "measure" }, onChangeField = { choice = "field" },
                    onRealign = { choice = "align" }, onCheckStar = null, onClose = { choice = "back" })
            }
        }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_expired)).assertIsDisplayed()
        val refresh = compose.onNodeWithText(ctx.getString(R.string.sse_refresh_fix))
        refresh.assertIsNotEnabled()
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_field)).performClick()
        compose.runOnIdle { assertEquals("field", choice) }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_align)).performClick()
        compose.runOnIdle { assertEquals("align", choice); ready.value = true }
        refresh.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("measure", choice) }
    }

    @Test fun aVisibleFaintTargetOffersAnActualNamedStarFromTheOfflineCatalog() {
        val ctx = compose.activity
        val gmst = Math.toDegrees(com.indigo.mobileobservatory.astro.AstroTime.greenwichMeanSiderealTime(java.time.Instant.now()))
        val site = ObserverSite(35.0, (60.0 - gmst + 540.0) % 360.0 - 180.0)
        var choice = ""
        compose.setContent { MaterialTheme {
            EyepieceRecoveryPanel("NGC 1435", site, fixState = EyepieceFixState.AT_EYEPIECE, canMeasure = true, onMeasure = {},
                onChangeField = null, onRealign = {}, onCheckStar = { choice = it.name }, onClose = {})
        } }
        val prefix = ctx.getString(R.string.sse_recovery_bright, "__star__").substringBefore("__star__")
        val actual = hasText(prefix, substring = true) and hasClickAction()
        compose.waitUntil(20_000) { compose.onAllNodes(actual).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(actual).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(choice.isNotBlank()) }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_field)).assertDoesNotExist()
    }

    @Test fun guidingOutsideTheEyepieceIsFreshAndABumpedPreciseBracketOffersTheHoldout() {
        val ctx = compose.activity
        val measured = mutableStateOf<Long?>(null)
        val now = mutableStateOf(10_000L)
        var checked = false
        compose.setContent { MaterialTheme {
            EyepieceRecoveryPanel("M 33", null, eyepieceFixState(measured.value, now.value,
                guiding = measured.value != null, atEyepiece = false), canMeasure = true, onMeasure = {},
                onChangeField = {}, onRealign = { error("Must use saved precision alignment") },
                onCheckStar = null, onClose = {}, onCheckRemount = { checked = true })
        } }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_first)).assertIsDisplayed()
        compose.runOnIdle { measured.value = now.value }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_guiding)).assertIsDisplayed()
        compose.runOnIdle { now.value += 10_000 }
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_expired)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.sse_recovery_check_mount)).performScrollTo().performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(checked) }
    }
}
