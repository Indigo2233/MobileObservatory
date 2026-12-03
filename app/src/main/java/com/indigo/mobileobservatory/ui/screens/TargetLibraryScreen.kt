package com.indigo.mobileobservatory.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.catalog.AssetDeepSkyCatalog
import com.indigo.mobileobservatory.catalog.CatalogBrowseFilter
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.camera.CaptureTargetNames
import com.indigo.mobileobservatory.pointing.PhoneSiteProvider
import com.indigo.mobileobservatory.ui.components.captureTargetDisplayName
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Target library. Same [AssetDeepSkyCatalog] index the star map search uses.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetLibraryScreen(
    onBack: () -> Unit,
    onGuideTo: (CatalogObject) -> Unit = {},
    onSelectTarget: ((CatalogObject) -> Unit)? = null,
    onAddToSequence: (CatalogObject) -> Unit = {},
    showSequenceActions: Boolean = true,
    onSelectSolarSystemTarget: ((String) -> Unit)? = null,
    captureTargetName: String? = null,
    onGuideSolarSystemTarget: ((String, String) -> Unit)? = null
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (onSelectSolarSystemTarget != null || onGuideSolarSystemTarget != null) R.string.wf_choose_target else R.string.target_library_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, stringResource(R.string.back))
                    }
                }
            )
        }
    ) { padding ->
        TargetLibraryContent(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            onGuideTo = onGuideTo,
            onSelectTarget = onSelectTarget,
            onAddToSequence = onAddToSequence,
            showSequenceActions = showSequenceActions,
            onSelectSolarSystemTarget = onSelectSolarSystemTarget,
            captureTargetName = captureTargetName, onGuideSolarSystemTarget = onGuideSolarSystemTarget
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TargetLibraryContent(
    onGuideTo: (CatalogObject) -> Unit,
    onSelectTarget: ((CatalogObject) -> Unit)? = null,
    onAddToSequence: (CatalogObject) -> Unit = {},
    showSequenceActions: Boolean = true,
    modifier: Modifier = Modifier,
    onSelectSolarSystemTarget: ((String) -> Unit)? = null,
    captureTargetName: String? = null,
    onGuideSolarSystemTarget: ((String, String) -> Unit)? = null
) {
    val context = LocalContext.current
    val catalog = remember { AssetDeepSkyCatalog(context.applicationContext) }
    val focusManager = LocalFocusManager.current
    var catalogQuery by rememberSaveable { mutableStateOf("") }
    var solarQuery by rememberSaveable { mutableStateOf("") }
    val hasSolarTab = onSelectSolarSystemTarget != null || onGuideSolarSystemTarget != null
    // A fresh visit opens the fixed-coordinate catalog. Null selects moving solar-system targets.
    var filter by rememberSaveable(hasSolarTab) { mutableStateOf<CatalogBrowseFilter?>(CatalogBrowseFilter.ALL) }
    val isSolar = filter == null && hasSolarTab
    val query = if (isSolar) solarQuery else catalogQuery
    var site by remember { mutableStateOf<ObserverSite?>(null) }
    var results by remember(catalogQuery, filter, site) { mutableStateOf<List<CatalogObject>?>(null) }
    val search = query.trim()
    val solarTargets = if (isSolar) {
        val choices = if (onGuideSolarSystemTarget != null) PushSolarBody.entries.map { it.name }
            else CaptureTargetNames.solarSystemTargets
        choices.map { it to captureTargetDisplayName(it) }.filter { (name, label) ->
            name.contains(search, ignoreCase = true) || label.contains(search, ignoreCase = true)
        }
    } else emptyList()

    LaunchedEffect(Unit) {
        if (!PhoneSiteProvider.canResolveSite(context)) return@LaunchedEffect
        site = runCatching {
            withContext(Dispatchers.Default) { PhoneSiteProvider.currentSite(context) }
        }.getOrNull()
    }

    LaunchedEffect(catalogQuery, filter, site) {
        val category = filter ?: return@LaunchedEffect
        results = withContext(Dispatchers.Default) {
            if (query.isBlank()) {
                catalog.suggest(site, Instant.now(), filter = category)
            } else {
                catalog.search(query).filter(category::matches)
            }
        }
    }

    val filterScroll = rememberScrollState()
    val listState = key(query, filter) { rememberLazyListState() }
    val filters: @Composable (Modifier) -> Unit = { space ->
        Column(space, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!hasSolarTab) Text(
                stringResource(
                    if (query.isBlank() && site != null) R.string.target_library_tonight_banner
                    else R.string.target_library_shell_banner
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            OutlinedTextField(
                value = query,
                onValueChange = { if (isSolar) solarQuery = it else catalogQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                label = { Text(stringResource(R.string.target_library_search)) }
            )
            Row(Modifier.horizontalScroll(filterScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasSolarTab) {
                    FilterChip(selected = isSolar, onClick = { filter = null },
                        label = { Text(stringResource(R.string.target_library_solar_system)) })
                }
                CatalogBrowseFilter.entries.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = { Text(stringResource(if (option == CatalogBrowseFilter.ALL && hasSolarTab)
                            R.string.target_library_all_deep_sky else option.labelRes)) }
                    )
                }
            }
        }
    }
    BoxWithConstraints(modifier) {
        // The shell, simulation banner and system bars can leave less height than the filters.
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val sideBySide = maxWidth >= 400.dp && maxWidth > maxHeight && maxHeight < 220.dp * fontScale
        val filterWidth = minOf(200.dp, maxWidth * .34f)
        val listWidth = if (sideBySide) maxWidth - filterWidth - 12.dp else maxWidth
        // Keep at least half the inner row available for reading and selecting the target.
        val actionWidth = ((listWidth - 28.dp) * .5f).coerceAtLeast(0.dp)
        val actionsPerLine = if (listWidth < 520.dp * fontScale) 1 else 2
        val list: @Composable (Modifier) -> Unit = { space ->
            val noResults = if (isSolar) solarTargets.isEmpty() else results?.isEmpty() == true
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(if (actionsPerLine == 1 && showSequenceActions && !isSolar) 4.dp else 8.dp),
                modifier = space.testTag("target-results")
            ) {
                if (noResults) item {
                    Text(stringResource(R.string.target_library_no_results), style = MaterialTheme.typography.bodyMedium)
                }
                if (isSolar) {
                    items(solarTargets, key = { "solar:${it.first}" }) { (name, label) ->
                        TargetResultCard(
                            title = label,
                            type = stringResource(when (name) {
                                "Moon" -> R.string.target_library_satellite
                                "Sun" -> R.string.target_library_star
                                "Pluto" -> R.string.target_library_dwarf_planet
                                else -> R.string.target_library_planet
                            }),
                            selected = captureTargetName == name,
                            onClick = { if (onGuideSolarSystemTarget != null) onGuideSolarSystemTarget(name, label)
                                else onSelectSolarSystemTarget?.invoke(name) }
                        )
                    }
                } else if (results == null) {
                    item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                } else {
                    items(results.orEmpty(), key = { "catalog:${it.id}" }) { obj ->
                        val title = "${obj.id} · ${obj.name}"
                        TargetResultCard(
                            title = title,
                            type = catalogTypeLabel(obj.type),
                            details = stringResource(R.string.target_library_meta,
                                obj.magnitude?.let { "%.1f".format(it) } ?: "—", obj.raHours, obj.decDeg),
                            selected = captureTargetName == title,
                            onClick = { (onSelectTarget ?: onGuideTo)(obj) }
                        ) {
                            FlowRow(Modifier.widthIn(max = actionWidth).testTag("target-result-actions"),
                                maxItemsInEachRow = actionsPerLine,
                                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)) {
                                TextButton(onClick = { onGuideTo(obj) }, modifier = Modifier.heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp)) {
                                    Text(stringResource(R.string.target_library_guide))
                                }
                                if (showSequenceActions) TextButton(onClick = { onAddToSequence(obj) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp)) {
                                    Text(stringResource(R.string.sequence_add_from_star_map))
                                }
                            }
                        }
                    }
                }
            }
        }
        if (sideBySide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                filters(Modifier.width(filterWidth).verticalScroll(rememberScrollState()))
                list(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                filters(Modifier.fillMaxWidth())
                list(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TargetResultCard(
    title: String,
    type: String,
    details: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
    actions: @Composable () -> Unit = {}
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp).testTag("target-result-details")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, Modifier.alignByBaseline(), style = MaterialTheme.typography.titleSmall)
                        Text(type, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (selected) Icon(Icons.Default.Check, stringResource(R.string.selected_target), Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary)
                }
                if (details != null) Text(details, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            actions()
        }
    }
}

@Composable
private fun catalogTypeLabel(type: String): String {
    val label = when (type) {
        "Star" -> R.string.target_library_star
        "Double Star" -> R.string.catalog_type_double_star
        "Open Cluster" -> R.string.catalog_type_open_cluster
        "Globular Cluster" -> R.string.catalog_type_globular_cluster
        "Cluster" -> R.string.catalog_type_cluster
        "Star Association" -> R.string.catalog_type_association
        "Nebula" -> R.string.catalog_type_nebula
        "Planetary Nebula" -> R.string.catalog_type_planetary_nebula
        "Emission Nebula" -> R.string.catalog_type_emission_nebula
        "Reflection Nebula" -> R.string.catalog_type_reflection_nebula
        "Dark Nebula" -> R.string.catalog_type_dark_nebula
        "Cluster + Nebula" -> R.string.catalog_type_cluster_nebula
        "HII Region" -> R.string.catalog_type_hii_region
        "Supernova Remnant" -> R.string.catalog_type_supernova_remnant
        "Nova" -> R.string.catalog_type_nova
        "Galaxy" -> R.string.catalog_type_galaxy
        "Galaxy Pair" -> R.string.catalog_type_galaxy_pair
        "Galaxy Triplet" -> R.string.catalog_type_galaxy_triplet
        "Galaxy Group" -> R.string.catalog_type_galaxy_group
        "Other" -> R.string.catalog_type_other
        else -> return type
    }
    return stringResource(label)
}

private val CatalogBrowseFilter.labelRes: Int
    get() = when (this) {
        CatalogBrowseFilter.ALL -> R.string.target_library_filter_all
        CatalogBrowseFilter.STAR -> R.string.target_library_filter_star
        CatalogBrowseFilter.CLUSTER -> R.string.target_library_filter_cluster
        CatalogBrowseFilter.NEBULA -> R.string.target_library_filter_nebula
        CatalogBrowseFilter.GALAXY -> R.string.target_library_filter_galaxy
    }
