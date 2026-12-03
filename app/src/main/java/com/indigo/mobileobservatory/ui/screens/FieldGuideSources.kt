package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.OpticsTrainId
import com.indigo.mobileobservatory.astro.PointingOpticsConfiguration
import com.indigo.mobileobservatory.astro.PointingOpticsSelection
import com.indigo.mobileobservatory.astro.PointingOpticsEndpoint
import com.indigo.mobileobservatory.astro.FovInstrumentMode
import com.indigo.mobileobservatory.astrometry.D50Manager
import com.indigo.mobileobservatory.pointing.OpticalIdentity
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The selected capture path never supplies a telescope position until its own measurement succeeds. */
internal enum class FieldGuideSource(val label: Int) {
    PHONE(R.string.wfc_phone), AUXILIARY(R.string.wfp_source_auxiliary), MAIN(R.string.wfp_main_camera)
}

internal data class FieldGuideAvailability(val mainId: String?, val mainIssue: String?,
    val auxiliaryId: String?, val auxiliaryIssue: String?) {
    fun device(source: FieldGuideSource) = when (source) {
        FieldGuideSource.MAIN -> mainId
        FieldGuideSource.AUXILIARY -> auxiliaryId
        FieldGuideSource.PHONE -> null
    }

    fun issue(source: FieldGuideSource) = when (source) {
        FieldGuideSource.MAIN -> mainIssue
        FieldGuideSource.AUXILIARY -> auxiliaryIssue
        FieldGuideSource.PHONE -> null
    }

    val recommended get() = when {
        mainId != null && mainIssue == null -> FieldGuideSource.MAIN
        auxiliaryId != null && auxiliaryIssue == null -> FieldGuideSource.AUXILIARY
        else -> FieldGuideSource.PHONE
    }

    fun offer(active: FieldGuideSource, preferred: FieldGuideSource?): FieldGuideSource? {
        // Reconnect offers the user's camera first. Plugging in never takes the guide away.
        if (preferred == active) return null
        val next = preferred ?: recommended
        return next.takeIf { it != active && device(it) != null && issue(it) == null }
    }
}

@Composable
internal fun rememberFieldGuideAvailability(vm: CameraViewModel, optics: PointingOpticsConfiguration,
    mainId: String?, auxiliaryId: String?): FieldGuideAvailability {
    val disconnected = stringResource(R.string.sse_source_disconnected)
    val mainIssue = if (mainId == null) disconnected else rememberMainPushBlocker(vm)
    val auxIssue = if (auxiliaryId == null) disconnected else {
        val context = LocalContext.current
        val foreground = rememberPageForeground()
        val database = remember(context) { D50Manager(context.applicationContext) }
        val installed by produceState<Boolean?>(null, database, foreground) {
            if (foreground) value = withContext(Dispatchers.IO) { database.status().installed }
        }
        val relationships by vm.pointingRepository.relationships.collectAsStateWithPageLifecycle()
        val guiding by vm.guideRunning.collectAsStateWithPageLifecycle()
        val calibrating by vm.guideCalibrating.collectAsStateWithPageLifecycle()
        val autoStarting by vm.guideAutoStarting.collectAsStateWithPageLifecycle()
        val writing by vm.guideGainWriteInProgress.collectAsStateWithPageLifecycle()
        val busy by vm.auxiliaryCaptureBusy.collectAsStateWithPageLifecycle()
        val referenceReady by vm.guideReferenceReady.collectAsStateWithPageLifecycle()
        val exposing by vm.guideExposing.collectAsStateWithPageLifecycle()
        val exposure by vm.guideExposureUs.collectAsStateWithPageLifecycle()
        val source = OpticalIdentity(auxiliaryId, "sensor", "secondary")
        val axis = OpticalIdentity("telescope", "axis", "primary")
        val matched = relationships.any { it.valid && it.source == source && it.target == axis }
        val endpoint = if (optics.primary.mode == FovInstrumentMode.EYEPIECE)
            PointingOpticsEndpoint.EYEPIECE else PointingOpticsEndpoint.SENSOR
        val primaryField = optics.verificationField(PointingOpticsSelection(OpticsTrainId.PRIMARY, endpoint))
        val finderConfigured = OpticsTrainId.SECONDARY in optics.confirmedTrains &&
            optics.secondary.focalLengthMm(optics.telescopes)?.let { it.isFinite() && it > 0 } == true &&
            optics.secondaryGeometry?.hasKnownAxis == true
        val reason = when {
            guiding || calibrating || autoStarting -> R.string.sse_source_guiding
            writing || busy -> R.string.sse_source_busy
            !referenceReady -> R.string.wfa_choose_raw
            !exposing -> R.string.wfa_resume_auxiliary
            exposure !in 500_000f..5_000_000f -> R.string.wfa_exposure_range
            installed == false -> R.string.precision_goto_need_d50
            installed == null -> R.string.sse_source_checking
            !finderConfigured -> R.string.wfc_source_optics
            !matched -> R.string.wfa_push_calibrate
            primaryField == null -> R.string.wf_push_field_unknown
            else -> null
        }
        reason?.let { stringResource(it) }
    }
    return FieldGuideAvailability(mainId, mainIssue, auxiliaryId, auxIssue)
}

internal val LocalFieldGuideNotice = compositionLocalOf<@Composable () -> Unit> { {} }

@Composable
internal fun FieldGuideSourceOptions(active: FieldGuideSource, availability: FieldGuideAvailability,
    select: (FieldGuideSource) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("field-guide-sources")) {
        Text(stringResource(R.string.sse_source_current, stringResource(active.label)))
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
    if (!expanded) return
    for (source in FieldGuideSource.entries) {
        val available = availability.device(source) != null || source == FieldGuideSource.PHONE
        val detail = availability.issue(source) ?: if (availability.recommended == source && source != FieldGuideSource.PHONE)
            stringResource(R.string.sse_source_recommended) else null
        val name = stringResource(source.label)
        TextButton(onClick = { select(source); expanded = false }, enabled = available,
            modifier = Modifier.fillMaxWidth().testTag("field-guide-select-${source.name}"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                Text(if (source == active) stringResource(R.string.sse_source_selected, name) else name)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
