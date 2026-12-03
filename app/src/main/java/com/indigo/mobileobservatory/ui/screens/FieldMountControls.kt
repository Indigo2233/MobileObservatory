package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.EquatorialEpoch
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.mount.*
import com.indigo.mobileobservatory.pointing.OpticalObservation
import com.indigo.mobileobservatory.pointing.OpticalObservationKind
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import java.time.Instant
import java.text.DateFormat
import java.util.Date

private data class FieldMountConfirmation(val action: FieldMountAction, val reference: OpticalObservation)

/** A readback is useful with any source. Only direct main-camera evidence opens motor actions. */
@Composable
internal fun FieldMountControls(viewModel: CameraViewModel, target: StarMapTarget?, measured: OpticalObservation? = null) {
    val reference = measured?.takeIf { it.kind == OpticalObservationKind.MAIN_PLATE && it.identity.opticalPathId == "primary" }
    val capabilities by viewModel.mountPointingCapabilities.collectAsStateWithPageLifecycle()
    val connection by viewModel.mountConnectionState.collectAsStateWithPageLifecycle()
    if (!capabilities.readCoordinates || connection != MountConnectionState.Connected) return
    val mount by viewModel.mountCoordinates.collectAsStateWithPageLifecycle()
    val readback = mount ?: return
    val revision by viewModel.mountModelRevision.collectAsStateWithPageLifecycle()
    val syncFields by viewModel.fieldMountSyncFields.collectAsStateWithPageLifecycle()
    val progress by viewModel.precisionGotoProgress.collectAsStateWithPageLifecycle()
    val motion by viewModel.mountMotionState.collectAsStateWithPageLifecycle()
    val guiding by viewModel.guideRunning.collectAsStateWithPageLifecycle()
    val calibrating by viewModel.guideCalibrating.collectAsStateWithPageLifecycle()
    val recording by viewModel.isRecording.collectAsStateWithPageLifecycle()
    val mountSite by viewModel.mountSite.collectAsStateWithPageLifecycle()
    val context = LocalContext.current
    val site = PhoneSiteProvider.savedSite(context)?.site ?: mountSite?.let { ObserverSite(it.latitudeDeg, it.longitudeDeg) }
    val fields = syncFields?.takeIf { it.revision == revision }
    val position = target?.fieldMountCoordinates(site)
    val canCheck = fields != null && target != null && position != null && fields.independent(target.name, position)
    // A model change, disconnect or target switch withdraws any pending confirmation.
    val foreground = rememberPageForeground()
    var pending by remember(revision, target, foreground) { mutableStateOf<FieldMountConfirmation?>(null) }
    val ready = foreground && !guiding && !calibrating && !recording && !motion.isActive
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("field-mount")) {
        Text(stringResource(R.string.field_mount_readback, readback.raHours, readback.decDeg),
            style = MaterialTheme.typography.bodySmall)
        if (reference != null) {
            val measured = EquatorialEpoch.j2000DegToJnowHours(reference.direction.raDeg, reference.direction.decDeg)
            val distance = PrecisionGotoMath.angularSeparationDeg(MountCoordinates(measured.first, measured.second), readback)
            Text(stringResource(R.string.field_mount_difference, distance * 60.0), style = MaterialTheme.typography.bodySmall)
        }
        if (target != null && progress.targetName == target.name && progress.message.isNotBlank()) {
            Text(progress.message, style = MaterialTheme.typography.bodySmall)
        }
        if (capabilities.goto && target != null && position != null && reference != null) {
            if (guiding || calibrating || recording) {
                Text(stringResource(R.string.field_mount_equipment_busy), style = MaterialTheme.typography.bodySmall)
            } else {
                if (canCheck) OutlinedButton(onClick = { pending = FieldMountConfirmation(FieldMountAction.CHECK_POINTING, reference) }, enabled = ready,
                    modifier = Modifier.testTag("field-mount-check")) { Text(stringResource(R.string.field_mount_verify)) }
                TextButton(onClick = { pending = FieldMountConfirmation(FieldMountAction.OFFSET_CENTER, reference) }, enabled = ready,
                    modifier = Modifier.testTag("field-mount-center")) { Text(stringResource(R.string.field_mount_center)) }
            }
        }
        if (fields != null && !canCheck && !motion.isActive) {
            Text(stringResource(R.string.field_mount_another), style = MaterialTheme.typography.bodySmall)
        }
    }
    val confirmation = pending ?: return
    var initialized by remember(confirmation) { mutableStateOf(false) }
    val proposed = confirmation.action
    val shown = confirmation.reference
    if (target == null || position == null) return
    val action = if (proposed == FieldMountAction.OFFSET_CENTER && initialized && capabilities.sync)
        FieldMountAction.SYNC_CENTER else proposed
    val label = when (action) {
        FieldMountAction.OFFSET_CENTER -> R.string.field_mount_center
        FieldMountAction.SYNC_CENTER -> R.string.field_mount_sync_center
        FieldMountAction.CHECK_POINTING -> R.string.field_mount_verify
    }
    AlertDialog(onDismissRequest = { pending = null },
        title = { Text(stringResource(label)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(when (action) {
                    FieldMountAction.OFFSET_CENTER -> R.string.field_mount_confirm_offset
                    FieldMountAction.SYNC_CENTER -> R.string.field_mount_confirm_sync
                    FieldMountAction.CHECK_POINTING -> R.string.field_mount_confirm_check
                }, target.name))
                val capturedAt = DateFormat.getTimeInstance().format(Date(shown.stamp.utcMidpointMs))
                Text(stringResource(R.string.field_mount_reference, capturedAt, shown.direction.raDeg / 15.0, shown.direction.decDeg),
                    modifier = Modifier.testTag("field-mount-reference"), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.field_mount_destination, position.raHours, position.decDeg),
                    modifier = Modifier.testTag("field-mount-destination"), style = MaterialTheme.typography.bodySmall)
                if (capabilities.sync && proposed != FieldMountAction.CHECK_POINTING) {
                    Row(Modifier.fillMaxWidth().toggleable(initialized, role = Role.Checkbox,
                        onValueChange = { initialized = it }), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(initialized, onCheckedChange = null)
                        Text(stringResource(R.string.field_mount_initialized), Modifier.padding(8.dp))
                    }
                }
                if (!ready) Text(stringResource(R.string.field_mount_equipment_busy), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Button(enabled = ready, onClick = {
            val now = target.fieldMountCoordinates(site) ?: return@Button
            pending = null
            viewModel.startPrecisionGoto(name = target.name, raHours = now.raHours, decDeg = now.decDeg, frame = "JNOW",
                fieldRequest = FieldMountRequest(action, revision, initialized,
                    movingTarget = target.solarBody?.let { FieldMountMovingTarget(it, requireNotNull(site)) }), fieldReference = shown)
        }) { Text(stringResource(label)) } },
        dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } })
}

private fun StarMapTarget.fieldMountCoordinates(site: ObserverSite?): MountCoordinates? {
    val at = Instant.now()
    if (solarBody != null) return FieldMountMovingTarget(solarBody, site ?: return null).at(at.toEpochMilli())
    val position = EquatorialEpoch.toJnowHours(raHours, decDegrees, frame, at)
    return MountCoordinates(position.first, position.second)
}
