package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.catalog.CatalogObject

/** Each optical source owns its capture session inside the same target and navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PushToTaskScaffold(
    title: String,
    onBack: () -> Unit,
    onChooseTarget: (() -> Unit)?,
    onSettings: () -> Unit,
    changeTargetLabel: Int = R.string.push_to_change_target,
    content: @Composable (PaddingValues) -> Unit
) {
    val background = MaterialTheme.colorScheme.background
    val foreground = MaterialTheme.colorScheme.onBackground
    Scaffold(containerColor = background, topBar = {
        Column {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = background, titleContentColor = foreground,
                    navigationIconContentColor = foreground, actionIconContentColor = foreground),
                title = { Text(title, maxLines = 1, fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("push-task-target")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, stringResource(R.string.back)) }
                },
                actions = {
                    if (onChooseTarget != null) TextButton(onClick = onChooseTarget) {
                        Text(stringResource(changeTargetLabel), color = foreground)
                    }
                    IconButton(onClick = onSettings, modifier = Modifier.testTag("push-settings")) {
                        Icon(Icons.Default.Settings, stringResource(R.string.settings))
                    }
                }
            )
            LocalFieldGuideNotice.current()
        }
    }, content = content)
}

@Composable
internal fun PushToTargetPicker(onDismiss: () -> Unit, onSelected: (CatalogObject) -> Unit) {
    BackHandler(enabled = rememberPageForeground(), onBack = onDismiss)
    TargetLibraryScreen(onBack = onDismiss, onGuideTo = onSelected, onSelectTarget = onSelected, showSequenceActions = false,
        onGuideSolarSystemTarget = { id, label ->
            val body = requireNotNull(PushSolarBody.fromId(id))
            val snapshot = body.position(java.time.Instant.now(), null)
            val type = when (body) {
                PushSolarBody.Moon -> "Moon"
                PushSolarBody.Pluto -> "Dwarf Planet"
                else -> "Planet"
            }
            onSelected(CatalogObject(id, label, type,
                snapshot.raDeg / 15.0, snapshot.decDeg, null, solarBody = body))
        })
}
