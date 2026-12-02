package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BurstMode
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.solar.SolarScanTaskRecord
import com.indigo.mobileobservatory.solar.SolarSlitMode
import com.indigo.mobileobservatory.ui.viewmodel.SolarScanUiState
import com.indigo.mobileobservatory.ui.viewmodel.SolarHistoryAction
import java.io.File

@Composable
internal fun SolarHistoryTab(
    state: SolarScanUiState,
    onOpenResult: (File) -> Unit,
    onUpdate: (ids: List<String>, action: SolarHistoryAction) -> Unit
) {
    var showTrash by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmEmpty by rememberSaveable { mutableStateOf(false) }
    val runs = if (showTrash) state.trashedRuns else state.runs
    val groups = remember(runs) { runs.groupBy { it.batchId ?: it.id } }
    val canUpdate = !state.busy && !state.historyUpdating
    val historyScroll = rememberLazyListState()
    val trashScroll = rememberLazyListState()
    val foreground = rememberPageForeground()
    BackHandler(enabled = showTrash && foreground) { showTrash = false }

    Column(Modifier.fillMaxSize().testTag("solar-history-list")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (showTrash) {
                IconButton(onClick = { showTrash = false }) {
                    Icon(Icons.Default.ArrowBack, stringResource(R.string.back))
                }
                Text(stringResource(R.string.trash), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                MediaActionsMenu(stringResource(R.string.media_more_actions),
                    Modifier.testTag("solar-trash-more"), enabled = canUpdate && runs.isNotEmpty()) { close ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.restore_all)) }, onClick = {
                        close()
                        onUpdate(runs.map { it.id }, SolarHistoryAction.RESTORE)
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.empty_trash)) }, onClick = {
                        close()
                        pending = runs.map { it.id }
                        confirmEmpty = true
                    })
                }
            } else {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { selected = null; showTrash = true }) { Text(stringResource(R.string.trash)) }
            }
        }
        if (showTrash) Text(stringResource(R.string.solar_history_retention), Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        state.historyMessage?.let { message ->
            Text(message, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
        }
        if (groups.isEmpty()) {
            Text(stringResource(if (showTrash) R.string.solar_history_trash_empty else R.string.solar_scan_no_runs),
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            state = if (showTrash) trashScroll else historyScroll
        ) {
            items(groups.values.toList(), key = { it.first().batchId ?: it.first().id }) { group ->
                val latest = group.first()
                val id = latest.batchId ?: latest.id
                val title = if (latest.batchId == null) latest.title else stringResource(R.string.solar_hardware_auto)
                val summary = stringResource(R.string.solar_scan_run_summary, group.sumOf { it.legs.size },
                    group.sumOf { run -> run.legs.sumOf { it.recordingFrames } })
                val date = formatInstant(latest.completedAtUtc ?: latest.createdAtUtc)
                MediaListRow(
                    icon = if (latest.batchId == null) Icons.Default.Image else Icons.Default.BurstMode,
                    title = title, subtitle = "$date · $summary", note = null,
                    enabled = !state.historyUpdating, onClick = if (showTrash) null else ({ selected = id })
                ) {
                    if (showTrash) IconButton(enabled = canUpdate, onClick = {
                        onUpdate(group.map { it.id }, SolarHistoryAction.RESTORE)
                    }) {
                        Icon(Icons.Default.Restore, stringResource(R.string.restore))
                    }
                    MediaActionsMenu(stringResource(R.string.media_file_actions, title),
                        Modifier.testTag("solar-history-menu-$id"), enabled = canUpdate) { close ->
                        DropdownMenuItem(
                            text = { Text(stringResource(if (showTrash) R.string.solar_history_delete else R.string.media_move_to_trash)) },
                            onClick = { close(); pending = group.map { it.id } }
                        )
                    }
                }
                Divider(Modifier.padding(start = 52.dp))
            }
        }
    }

    groups[selected]?.let { results ->
        SolarResultsDialog(
            records = results,
            onDismiss = { selected = null },
            onTrashRun = if (canUpdate && results.size > 1) { id ->
                selected = null
                pending = listOf(id)
            } else null,
            onOpenResult = { file ->
                selected = null
                onOpenResult(file)
            }
        )
    }
    if (pending.isNotEmpty()) {
        val action = if (showTrash) SolarHistoryAction.DELETE else SolarHistoryAction.TRASH
        val title = when {
            confirmEmpty -> R.string.empty_trash
            showTrash -> R.string.solar_history_delete
            else -> R.string.media_move_to_trash
        }
        val dismiss = { pending = emptyList<String>(); confirmEmpty = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(title)) },
            text = { Text(pluralStringResource(
                if (showTrash) R.plurals.solar_history_delete_confirm else R.plurals.solar_history_trash_confirm,
                pending.size, pending.size
            )) },
            confirmButton = {
                TextButton(enabled = canUpdate, modifier = Modifier.testTag("solar-history-confirm-${action.name.lowercase()}"),
                    onClick = { onUpdate(pending, action); dismiss() }) {
                    Text(stringResource(title), color = if (showTrash) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@Composable
internal fun SolarResultsDialog(
    records: List<SolarScanTaskRecord>,
    onDismiss: () -> Unit,
    onTrashRun: ((String) -> Unit)? = null,
    onOpenResult: (File) -> Unit
) {
    val first = records.firstOrNull() ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (first.batchId == null) first.title else stringResource(R.string.solar_hardware_auto)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(records.sortedBy { it.legs.firstOrNull()?.number }, key = { it.id }) { run ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (run.batchId != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(run.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                if (onTrashRun != null) TextButton(onClick = { onTrashRun(run.id) }) {
                                    Text(stringResource(R.string.media_move_to_trash))
                                }
                            }
                        }
                        run.legs.forEach { leg ->
                            leg.coverage?.let { coverage ->
                                Text(stringResource(R.string.solar_scan_coverage_report, coverage.startBlankArcsec,
                                    coverage.endBlankArcsec, coverage.stableCoverageFraction * 100.0),
                                    style = MaterialTheme.typography.bodySmall)
                                if (coverage.accelerationOverlapsDisk || coverage.decelerationOverlapsDisk) {
                                    Text(stringResource(R.string.solar_scan_coverage_warning), color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (leg.slitReports.isNotEmpty() ||
                                leg.slitTracking.requested != SolarSlitMode.OFF
                            ) {
                                SolarSlitRunMode(leg.slitTracking, leg.slitReports.lastOrNull()?.status)
                                SolarSlitDiagnostics(leg.slitReports)
                            }
                            SolarResultProducts(leg, onOpenResult)
                        }
                        run.warnings.forEach { warning ->
                            Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}
