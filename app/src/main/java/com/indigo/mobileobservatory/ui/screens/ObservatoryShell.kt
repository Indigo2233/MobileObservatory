package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.indigo.mobileobservatory.BuildConfig
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisAction
import com.indigo.mobileobservatory.assistant.IrisConfigStore
import com.indigo.mobileobservatory.assistant.IrisDraft
import com.indigo.mobileobservatory.assistant.IrisStateScope
import com.indigo.mobileobservatory.assistant.IrisTools
import com.indigo.mobileobservatory.astrometry.PlateSolveOptics
import com.indigo.mobileobservatory.astrometry.SolvedFrameFraming
import com.indigo.mobileobservatory.astro.EquatorialEpoch
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.camera.ConnectionState
import com.indigo.mobileobservatory.pointing.PointingCameraSource
import com.indigo.mobileobservatory.sequence.SequenceFeature
import com.indigo.mobileobservatory.sequence.SequenceDraftOpen
import com.indigo.mobileobservatory.sequence.SequenceRuntime
import com.indigo.mobileobservatory.stacking.StackMode
import com.indigo.mobileobservatory.ui.components.*
import com.indigo.mobileobservatory.ui.viewmodel.CameraViewModel
import com.indigo.mobileobservatory.ui.viewmodel.UpdateViewModel
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val NavigationSaver = listSaver<ObservatoryNavigation, String>(
    save = { it.save() }, restore = { ObservatoryNavigation.restore(it) })
private val TargetSaver = listSaver<StarMapTarget?, String>(
    save = { target -> target?.let { listOf(it.name, it.raHours.toString(), it.decDegrees.toString(), it.frame, it.positionAngleDeg.toString(), it.solarBody?.name.orEmpty()) } ?: emptyList() },
    restore = { if (it.isEmpty()) null else StarMapTarget(it[0], it[1].toDouble(), it[2].toDouble(), it[3], it[4].toDouble(),
        com.indigo.mobileobservatory.astro.PushSolarBody.fromId(it.getOrNull(5))) })
private val SolvedFramingSaver = listSaver<SolvedFrameFraming?, Any>(
    save = { value ->
        value?.let {
            listOf(it.anchor.raHours, it.anchor.decDegrees, requireNotNull(it.field.rectWidthDeg),
                requireNotNull(it.field.rectHeightDeg), it.positionAngleDeg, it.exposureStartedAt?.toString().orEmpty(),
                it.cameraName, it.sensor?.pixelSizeUm ?: 0.0, it.sensor?.widthPx ?: 0, it.sensor?.heightPx ?: 0,
                it.focalLengthMm ?: 0.0)
        }.orEmpty()
    },
    restore = { values ->
        if (values.isEmpty()) null else {
            val cameraName = values[6] as String
            val pitch = values[7] as Double
            SolvedFrameFraming(
                com.indigo.mobileobservatory.astro.FovSkyAnchor(values[0] as Double, values[1] as Double, "J2000"),
                com.indigo.mobileobservatory.astro.FovComputation(com.indigo.mobileobservatory.astro.FovInstrumentMode.SENSOR,
                    rectWidthDeg = values[2] as Double, rectHeightDeg = values[3] as Double),
                values[4] as Double, (values[5] as String).takeIf(String::isNotEmpty)?.let(Instant::parse),
                cameraName, if (pitch > 0) com.indigo.mobileobservatory.astro.SensorSpec("", cameraName, pitch,
                    values[8] as Int, values[9] as Int) else null,
                (values[10] as Double).takeIf { it > 0 }
            )
        }
    })

private fun frozenTaskTarget(target: StarMapTarget?): StarMapTarget? = target?.let {
    if (EquatorialEpoch.isJ2000(it.frame)) it else {
        val fixed = EquatorialEpoch.jnowToJ2000(EquatorialCoordinates(it.raHours * 15.0, it.decDegrees), Instant.now())
        it.copy(raHours = fixed.raDeg / 15.0, decDegrees = fixed.decDeg, frame = "J2000")
    }
}

/** One owner for workspaces, child pages and return sources. Device work stays in the VM. */
@Composable
fun CameraScreen(viewModel: CameraViewModel, redNightMode: Boolean = false,
                 onRedNightModeChange: (Boolean) -> Unit = {},
                 mediaNavigationRequest: com.indigo.mobileobservatory.media.MediaNavigationRequest? = null,
                 onMediaNavigationConsumed: (Long) -> Unit = {}) {
    var navigation by rememberSaveable(stateSaver = NavigationSaver) { mutableStateOf(ObservatoryNavigation()) }
    var target by rememberSaveable(stateSaver = TargetSaver) { mutableStateOf<StarMapTarget?>(null) }
    var solvedFraming by rememberSaveable(stateSaver = SolvedFramingSaver) { mutableStateOf<SolvedFrameFraming?>(null) }
    var quickDevice by rememberSaveable { mutableStateOf<String?>(null) }
    var playerFile by rememberSaveable { mutableStateOf<String?>(null) }
    var playerCategory by rememberSaveable { mutableStateOf(MediaCategory.RECENT) }
    var stackMode by rememberSaveable { mutableStateOf(StackMode.LIVE) }
    var pendingOpen by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val savedScreens = rememberSaveableStateHolder()
    val settingsExits = remember { SettingsExitRegistry() }
    val immersion = remember { ObservatoryImmersion() }
    val stackDestination by viewModel.stacking.destination.collectAsStateWithPageLifecycle()
    val playerRequested by viewModel.showPlayer.collectAsStateWithPageLifecycle()
    val motion by viewModel.mountMotionState.collectAsStateWithPageLifecycle()
    LaunchedEffect(motion.isActive) { if (motion.isActive) viewModel.pointingRepository.invalidateCurrentDirections() }
    val primaryConnection by viewModel.connectionState.collectAsStateWithPageLifecycle()
    val auxiliaryConnection by viewModel.guideConnectionState.collectAsStateWithPageLifecycle()
    LaunchedEffect(viewModel, primaryConnection) {
        val id = viewModel.primaryReferenceCameraId().takeIf { primaryConnection is ConnectionState.Connected }
        if (id != null) viewModel.pointingRepository.observeConnectedCamera("primary", id)
        else viewModel.pointingRepository.clearOpticalPathDirection("primary")
    }
    LaunchedEffect(viewModel, auxiliaryConnection) {
        val id = viewModel.auxiliaryReferenceCameraId().takeIf { auxiliaryConnection is ConnectionState.Connected }
        if (id != null) viewModel.pointingRepository.observeConnectedCamera("secondary", id)
        else viewModel.pointingRepository.clearOpticalPathDirection("secondary")
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val solarScanViewModel: com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel = viewModel()
    val context = LocalContext.current
    val irisStore = remember(context) { IrisConfigStore.get(context) }
    val irisEnabled by irisStore.enabled.collectAsState()
    var irisExpanded by remember { mutableStateOf(false) }
    val irisPage = if (irisEnabled) remember { IrisPageContext() } else null
    val workspace = navigation.workspace
    val pageId = navigation.pages.lastOrNull()?.id
    var openingDetail by remember(irisPage, navigation.workspace, pageId) { mutableStateOf("") }
    var openedAt by remember(irisPage) { mutableLongStateOf(0L) }
    val workArea = if (irisEnabled) remember { mutableStateOf(Rect.Zero) } else null
    val windowView = LocalView.current
    LaunchedEffect(irisEnabled, navigation.workspace, pageId, quickDevice, immersion.pictureFullScreen) {
        irisExpanded = false
    }
    val focus = LocalFocusManager.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            var host = context
            while (host is android.content.ContextWrapper && host !is android.app.Activity) host = host.baseContext
            if (event == Lifecycle.Event.ON_STOP &&
                (host as? android.app.Activity)?.isChangingConfigurations != true
            ) {
                viewModel.stacking.onBackground()
                solarScanViewModel.cancel()
            }
            if (event == Lifecycle.Event.ON_START) viewModel.stacking.onForeground()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    fun performOpen(destination: ObservatoryDestination, argument: String?, category: String?) {
        if (destination == ObservatoryDestination.GUIDE) {
            com.indigo.mobileobservatory.util.FileLogger.i("GuideUI",
                "Opening from=${navigation.workspace} camera=${viewModel.guideConnectionState.value.javaClass.simpleName} " +
                    "exposing=${viewModel.guideExposing.value} running=${viewModel.guideRunning.value}")
        }
        focus.clearFocus()
        val previousPages = navigation.allPages
        navigation = navigation.open(destination, argument, category)
        if (navigation.current == ObservatoryDestination.STACK) {
            navigation.pages.last().argument?.takeIf { it != viewModel.stacking.destination.value?.name }
                ?.let { viewModel.stacking.open(StackMode.valueOf(it)) }
        }
        previousPages.filter { old -> navigation.allPages.none { it.id == old.id } }
            .forEach { savedScreens.removeState("page-${it.id}") }
    }
    fun requestOpen(destination: ObservatoryDestination, argument: String?, category: String?) {
        if (navigation.open(destination, argument, category).workspace != navigation.workspace) {
            pendingOpen = listOf(destination.name, argument.orEmpty(), category.orEmpty())
            settingsExits.request("open-${destination.name}") { performOpen(destination, argument, category); pendingOpen = null }
        } else performOpen(destination, argument, category)
    }
    val open: (ObservatoryDestination) -> Unit = { destination ->
        val argument = when (destination) {
            ObservatoryDestination.STACK -> viewModel.stacking.destination.value?.name ?: stackMode.name
            ObservatoryDestination.PLAYER -> playerFile
            else -> null
        }
        val category = if (destination == ObservatoryDestination.PLAYER) playerCategory.name else null
        requestOpen(destination, argument, category)
    }
    val back: () -> Unit = {
        val old = navigation.pages.lastOrNull()
        val parent = navigation.back()
        if (old?.destination == ObservatoryDestination.STACK && parent.allPages.none { it.destination == ObservatoryDestination.STACK }) viewModel.stacking.leave()
        if (parent.current == ObservatoryDestination.STACK) {
            parent.pages.last().argument?.let { viewModel.stacking.open(StackMode.valueOf(it)) }
        }
        navigation = parent
        if (old?.destination == ObservatoryDestination.SOLVED_FRAMING) solvedFraming = null
        old?.takeIf { page -> parent.allPages.none { it.id == page.id } }
            ?.let { savedScreens.removeState("page-${it.id}") }
    }
    val selectNow: (ObservatoryWorkspace) -> Unit = { workspace ->
        focus.clearFocus()
        if (workspace == ObservatoryWorkspace.CAPTURE && navigation.current == ObservatoryDestination.SOLVED_FRAMING) {
            val previousPages = navigation.allPages
            navigation = navigation.returnFromSolvedFramingToPreview()
            solvedFraming = null
            previousPages.filter { old -> navigation.allPages.none { it.id == old.id } }
                .forEach { savedScreens.removeState("page-${it.id}") }
        } else navigation = navigation.select(workspace)
        if (navigation.current == ObservatoryDestination.STACK) {
            navigation.pages.last().argument?.takeIf { it != viewModel.stacking.destination.value?.name }
                ?.let { viewModel.stacking.open(StackMode.valueOf(it)) }
        } else viewModel.stacking.leave()
    }
    SideEffect {
        ObservatoryWorkspace.entries.forEach { workspace ->
            settingsExits.registerAction("workspace-${workspace.name}") { selectNow(workspace) }
        }
        ObservatoryDestination.entries.forEach { destination ->
            settingsExits.registerAction("open-${destination.name}") {
                pendingOpen?.takeIf { it.firstOrNull() == destination.name }?.let { value ->
                    performOpen(destination, value[1].ifEmpty { null }, value[2].ifEmpty { null }); pendingOpen = null
                }
            }
        }
    }
    val select: (ObservatoryWorkspace) -> Unit = { workspace ->
        if (workspace != navigation.workspace) settingsExits.request("workspace-${workspace.name}") { selectNow(workspace) }
    }
    LaunchedEffect(mediaNavigationRequest?.id) {
        mediaNavigationRequest?.let { request ->
            playerFile = request.filePath
            playerCategory = MediaCategory.RECENT
            if (request.filePath == null && navigation.current == null) select(ObservatoryWorkspace.MEDIA)
            else open(ObservatoryDestination.PLAYER)
            onMediaNavigationConsumed(request.id)
        }
    }
    // Legacy capture controls publish requests; they now use the same destination as media/EAA.
    LaunchedEffect(playerRequested) {
        if (playerRequested) {
            playerFile = null; playerCategory = MediaCategory.RECENT
            open(ObservatoryDestination.PLAYER)
            viewModel.closePlayer()
        }
    }
    LaunchedEffect(stackDestination) {
        stackDestination?.let { mode ->
            stackMode = mode
            if (navigation.allPages.none { it.destination == ObservatoryDestination.STACK && it.argument == mode.name }) open(ObservatoryDestination.STACK)
        }
    }
    val openStack: (StackMode) -> Unit = { mode ->
        stackMode = mode; viewModel.stacking.open(mode); open(ObservatoryDestination.STACK)
    }
    val chooseTarget: (StarMapTarget) -> Unit = { selected ->
        target = selected
        // Browsing targets must not rename an active acquisition or rewrite its task target.
        val coordinates = EquatorialCoordinates(selected.raHours * 15.0, selected.decDegrees)
        val catalogDirection = if (EquatorialEpoch.isJ2000(selected.frame)) coordinates else EquatorialEpoch.jnowToJ2000(coordinates)
        viewModel.rememberSequenceSkyTarget(selected.name, catalogDirection.raDeg / 15.0, catalogDirection.decDeg, selected.positionAngleDeg)
        viewModel.setTargetName(selected.name)
    }
    val pushTo: (StarMapTarget) -> Unit = { selected -> chooseTarget(selected); open(ObservatoryDestination.PUSH_TO) }
    val showRoot = navigation.current == null || navigation.current == ObservatoryDestination.SOLVED_FRAMING
    // Registered before child handlers: inner cards, modes, editors and drawers win first.
    BackHandler(enabled = navigation.canGoBack) { back() }
    val updateViewModel: UpdateViewModel = viewModel()
    val updateState by updateViewModel.state.collectAsStateWithPageLifecycle()
    UpdateAvailableDialog(updateState, updateViewModel::downloadAndInstall,
        updateViewModel::installOrRequestPermission, updateViewModel::dismissPrompt,
        updateViewModel::openInstallPermissionSettings)
    // The picture carries only the save notice. Every other device message reaches
    // the user as a short toast, so nothing covers the live view.
    StatusMessageToast(viewModel)

    CompositionLocalProvider(LocalSettingsExitRegistry provides settingsExits, LocalObservatoryImmersion provides immersion,
        LocalPushCaptureCovered provides (quickDevice != null || (irisEnabled && irisExpanded) ||
            (updateState.promptVisible && updateState.manifest != null))) {
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("observatory-shell")) {
        // Classify the capture workspace and the shell from the same measured window on rotation.
        val portrait = maxWidth < maxHeight
        // A full-screen picture covers the navigation as well, the rail included.
        val rail = !immersion.active && !immersion.pictureFullScreen &&
            (maxWidth >= 600.dp || (maxWidth >= 520.dp && maxWidth > maxHeight))
        val railLabels = maxWidth >= 600.dp
        val entries = listOf(
            ObservatoryNavEntry("STAR_MAP", stringResource(R.string.star_map), Icons.Default.Star),
            ObservatoryNavEntry("CAPTURE", stringResource(R.string.wf_capture), Icons.Default.CameraAlt),
            ObservatoryNavEntry("MEDIA", stringResource(R.string.wf_media), Icons.Default.PhotoLibrary),
            ObservatoryNavEntry("EQUIPMENT", stringResource(R.string.wf_equipment), Icons.Default.Build),
            ObservatoryNavEntry("TOOLS", stringResource(R.string.cockpit_tab_tools), Icons.Default.Widgets))
        val selectKey: (String) -> Unit = { select(ObservatoryWorkspace.valueOf(it)) }
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Vertical))) {
            if (rail) ObservatoryNavRail(entries, navigation.workspace.name, selectKey, showLabels = railLabels,
                contentInsets = WindowInsets.displayCutout.only(WindowInsetsSides.Start))
            Column(Modifier.weight(1f).fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(
                if (rail) WindowInsetsSides.End else WindowInsetsSides.Horizontal))) {
                // A full-screen picture covers the whole screen, the device bar
                // included. The picture has no settings entry of its own.
                if (!immersion.pictureFullScreen) {
                    ObservatoryDeviceBar(viewModel, redNightMode, onRedNightModeChange,
                        onSettings = { open(ObservatoryDestination.SETTINGS) },
                        onAssistant = irisPage?.let { page -> {
                            if (!irisExpanded) {
                                // Showing chat can pause push-to and clear its most recent optical evidence.
                                openingDetail = page.snapshot()
                                openedAt = android.os.SystemClock.elapsedRealtime()
                            }
                            irisExpanded = !irisExpanded
                        } },
                        onDevice = { key -> if (key == "guide") open(ObservatoryDestination.GUIDE) else quickDevice = key })
                }
                ObservatorySequenceSummary(viewModel, navigation.current, open)
                SolarScanSummary(solarScanViewModel, navigation.current, open)
                if (navigation.workspace != ObservatoryWorkspace.CAPTURE || navigation.current != null) {
                    VirtualObservationBar(viewModel)
                }
                val measureWorkArea = if (workArea == null) Modifier else
                    Modifier.onGloballyPositioned { workArea.value = it.boundsInWindow() }
                Box(Modifier.weight(1f).fillMaxWidth().then(measureWorkArea).testTag("observatory-workspace-content")) {
                    val workspaceStacks = navigation.workspaceStacks
                    ObservatoryWorkspace.entries.filter { it in workspaceStacks }.forEach { owner ->
                    key(owner) {
                    val stack = workspaceStacks.getValue(owner)
                    val retainedPages = listOf<ObservatoryPage?>(null) + stack.filterNot {
                        it.destination == ObservatoryDestination.SOLVED_FRAMING ||
                            it.destination == ObservatoryDestination.WORKSPACE_ROOT
                    }
                    retainedPages.forEach { page ->
                        val screenKey = page?.let { "page-${it.id}" } ?: "workspace-${owner.name}"
                        key(screenKey) {
                            val pageNavigation = navigation.copy(workspace = owner,
                                pages = if (page == null) emptyList() else stack.takeWhile { it.id != page.id } + page,
                                suspendedPages = navigation.workspaceStacks - owner)
                            val showFraming = owner == ObservatoryWorkspace.STAR_MAP && page == null &&
                                stack.lastOrNull()?.destination == ObservatoryDestination.SOLVED_FRAMING
                            val visible = owner == navigation.workspace && (showFraming ||
                                if (page == null) navigation.current == null else page == navigation.pages.lastOrNull())
                            ObservatoryPageHost(visible, irisPage) {
                                savedScreens.SaveableStateProvider(screenKey) {
                                    ObservatoryContent(viewModel, solarScanViewModel, pageNavigation, portrait, target,
                                        if (page?.destination == ObservatoryDestination.STACK) page.argument?.let(StackMode::valueOf) ?: stackMode else stackMode,
                                        if (page?.destination == ObservatoryDestination.PLAYER) page.argument else null,
                                        if (page?.destination == ObservatoryDestination.PLAYER) page.category?.let(MediaCategory::valueOf) ?: MediaCategory.RECENT else MediaCategory.RECENT,
                                        redNightMode, open, back, select, chooseTarget, pushTo, openStack,
                                        openRemountCheck = { relationship, lens ->
                                            requestOpen(ObservatoryDestination.POINTING_SETUP, relationship, lens)
                                        },
                                        openSolar = { tab -> requestOpen(ObservatoryDestination.SOLAR_SCAN, null, tab.name) },
                                        onSolarTabSelected = { tab ->
                                            val current = navigation.pages.lastOrNull()
                                            if (current != null && current.id == page?.id) {
                                                navigation = navigation.copy(
                                                    pages = navigation.pages.dropLast(1) + current.copy(category = tab.name)
                                                )
                                            }
                                        },
                                        onCurrentFrameSolve = { file ->
                                            performOpen(ObservatoryDestination.PLATE_SOLVE, file.absolutePath, "current-frame")
                                        },
                                        solvedFraming = solvedFraming.takeIf { showFraming },
                                        onViewFraming = { framing ->
                                            solvedFraming = framing
                                            val prior = navigation.allPages
                                            navigation = navigation.viewSolvedFraming()
                                            prior.filter { old -> navigation.allPages.none { it.id == old.id } }
                                                .forEach { savedScreens.removeState("page-${it.id}") }
                                        },
                                        onPlayer = { file, category -> playerFile = file?.absolutePath; playerCategory = category; open(ObservatoryDestination.PLAYER) },
                                        onDeviceControl = { key -> quickDevice = key })
                                }
                            }
                        }
                    }
                    }
                    }
                    if (irisEnabled && !immersion.pictureFullScreen && quickDevice == null) {
                        val locales = LocalConfiguration.current.locales.toLanguageTags()
                        val tools = remember(context, viewModel, irisPage, locales) {
                            IrisTools(context, readState = { scope ->
                                withContext(Dispatchers.Main.immediate) {
                                    val state = irisObservatoryContext(navigation, viewModel, solarScanViewModel, scope)
                                    if (scope == IrisStateScope.PAGE) {
                                        val detail = irisPage?.snapshot().orEmpty()
                                        if (detail.isEmpty()) state else "$state\nPage while chat is open: $detail"
                                    } else state
                                }
                            }) {
                                com.indigo.mobileobservatory.pointing.PhoneSiteProvider.savedSite(context)?.site
                                    ?: viewModel.mountSite.value?.let {
                                        com.indigo.mobileobservatory.astro.ObserverSite(it.latitudeDeg, it.longitudeDeg)
                                    }
                            }
                        }
                        val openDraft = if (SequenceFeature.ENABLED) irisSequenceOpener(viewModel.sequenceRuntime,
                            stillEnabled = { irisStore.enabled.value },
                            onOpen = { performOpen(ObservatoryDestination.SEQUENCE, null, null) }) else null
                        IrisAssistantOverlay(tools = tools,
                            screen = entries.first { it.key == navigation.workspace.name }.label,
                            stateContext = {
                                buildString {
                                    append(irisObservatoryContext(navigation, viewModel, solarScanViewModel))
                                    if (workspace == ObservatoryWorkspace.STAR_MAP && navigation.current == null) {
                                        target?.let { append(" selectedSkyTarget=").append(org.json.JSONObject.quote(it.name.singleLineTarget())) }
                                    }
                                    if (openingDetail.isNotEmpty()) {
                                        val age = (android.os.SystemClock.elapsedRealtime() - openedAt) / 1000
                                        append("\nVisible page before chat opened (${age}s ago): ").append(openingDetail)
                                    }
                                }
                            },
                            captureScreen = if (navigation.current == ObservatoryDestination.SETTINGS) null else ({
                                fun samePage() = irisStore.enabled.value && irisExpanded && quickDevice == null &&
                                    !immersion.pictureFullScreen && navigation.workspace == workspace &&
                                    navigation.current != ObservatoryDestination.SETTINGS && pageId == navigation.pages.lastOrNull()?.id
                                val area = workArea?.value
                                if (area == null || !samePage()) null
                                else captureIrisWorkspace(windowView, area)?.takeIf { samePage() }
                            }),
                            redNightMode = redNightMode, expanded = irisExpanded,
                            onOpenDraft = openDraft?.let { showDraft -> { draft ->
                                irisExpanded = false
                                settingsExits.request("iris-open-draft") { if (irisStore.enabled.value) showDraft(draft) }
                            } },
                            onDismiss = { irisExpanded = false }, onAction = { action ->
                                irisExpanded = false
                                settingsExits.request("iris-action") {
                                    if (irisStore.enabled.value) {
                                        when (action) {
                                            is IrisAction.OpenFeature -> performOpen(action.destination, action.argument, null)
                                            is IrisAction.OpenWorkspace -> {
                                                focus.clearFocus()
                                                navigation = navigation.visitRoot(action.workspace)
                                                viewModel.stacking.leave()
                                            }
                                            is IrisAction.Citation -> Unit // Opened directly by the source link.
                                            is IrisAction.ShowPosition -> {
                                                val mark = action.position
                                                if (mark.current(java.time.Instant.now())) {
                                                    focus.clearFocus()
                                                    chooseTarget(StarMapTarget(mark.title, mark.raHours, mark.decDeg, "J2000"))
                                                    navigation = navigation.visitRoot(ObservatoryWorkspace.STAR_MAP)
                                                    viewModel.stacking.leave()
                                                } else {
                                                    android.widget.Toast.makeText(context, R.string.iris_expired_position,
                                                        android.widget.Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                            is IrisAction.PushTarget -> {
                                                val obj = action.target
                                                val selected = StarMapTarget(obj.pointingTitle, obj.raHours, obj.decDeg, "J2000",
                                                    solarBody = obj.solarBody)
                                                chooseTarget(selected)
                                                val previous = navigation.allPages
                                                navigation = navigation.guideCatalogTarget(obj.id)
                                                previous.filter { old -> navigation.allPages.none { it.id == old.id } }
                                                    .forEach { savedScreens.removeState("page-${it.id}") }
                                            }
                                        }
                                    }
                                }
                            })
                    }
                }
                if (!immersion.active && !immersion.pictureFullScreen && !rail) {
                    ObservatoryBottomBar(entries, navigation.workspace.name, selectKey)
                }
            }
        }
    }
    // Keep emergency motion control above every full-screen task and device sheet.
    if (!(showRoot && navigation.workspace == ObservatoryWorkspace.STAR_MAP && BuildConfig.STELLARIUM_ENABLED) ||
        quickDevice != null || (irisEnabled && irisExpanded)) {
        MountMotionStopPopup(motion, viewModel::stopMountMotion)
    }
    quickDevice?.let { key ->
        DeviceQuickControlSheet(viewModel, key, onDismiss = { quickDevice = null },
            onOpenCamera = { quickDevice = null; select(ObservatoryWorkspace.CAPTURE) })
    }
    }
}

/** The assistant only loads a saved plan into the native editor. Start remains a native action. */
@Composable
private fun irisSequenceOpener(runtime: SequenceRuntime, stillEnabled: () -> Boolean, onOpen: () -> Unit): (IrisDraft) -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var replacement by remember { mutableStateOf<IrisDraft?>(null) }
    fun open(draft: IrisDraft, replace: Boolean) {
        scope.launch {
            // A cold start may have a recoverable run even when the runtime currently reports Idle.
            try {
                runtime.restoreInterruptedSession()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                android.widget.Toast.makeText(context, R.string.iris_sequence_recovery_error, android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!stillEnabled()) return@launch
            when (runtime.openSavedDraft(draft.simpleDraft(), replace)) {
                SequenceDraftOpen.Opened -> onOpen()
                SequenceDraftOpen.NeedsConfirmation -> replacement = draft
                SequenceDraftOpen.Busy -> {
                    android.widget.Toast.makeText(context, R.string.iris_sequence_editor_busy, android.widget.Toast.LENGTH_LONG).show()
                    onOpen()
                }
            }
        }
    }
    replacement?.let { draft ->
        AlertDialog(onDismissRequest = { replacement = null },
            title = { Text(stringResource(R.string.iris_sequence_replace_title)) },
            text = { Text(stringResource(R.string.iris_sequence_replace_detail, draft.targetId)) },
            confirmButton = { TextButton(onClick = { replacement = null; open(draft, replace = true) }) {
                Text(stringResource(R.string.iris_sequence_replace_confirm))
            } },
            dismissButton = { TextButton(onClick = { replacement = null }) { Text(stringResource(R.string.cancel)) } })
    }
    return { draft -> open(draft, replace = false) }
}

@Composable
private fun ObservatoryContent(
    vm: CameraViewModel,
    solarScanViewModel: com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel,
    navigation: ObservatoryNavigation, portrait: Boolean, target: StarMapTarget?, stackMode: StackMode,
    playerFile: String?, playerCategory: MediaCategory, redNightMode: Boolean,
    open: (ObservatoryDestination) -> Unit, back: () -> Unit, select: (ObservatoryWorkspace) -> Unit,
    chooseTarget: (StarMapTarget) -> Unit, pushTo: (StarMapTarget) -> Unit, openStack: (StackMode) -> Unit,
    openRemountCheck: (String, String) -> Unit,
    openSolar: (SolarTab) -> Unit,
    onSolarTabSelected: (SolarTab) -> Unit,
    onCurrentFrameSolve: (File) -> Unit,
    solvedFraming: SolvedFrameFraming?,
    onViewFraming: (SolvedFrameFraming) -> Unit,
    onPlayer: (File?, MediaCategory) -> Unit,
    onDeviceControl: (String) -> Unit
) {
    val context = LocalContext.current
    val pointingPreferences = remember(context) { context.getSharedPreferences("mobile_observatory", android.content.Context.MODE_PRIVATE) }
    var preferredPointingSource by remember {
        mutableStateOf(pointingPreferences.getString("pointing_camera_source", null)?.let {
            FieldGuideSource.entries.find { source -> source.name == it }
        })
    }
    DisposableEffect(pointingPreferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "pointing_camera_source") preferredPointingSource = prefs.getString(key, null)?.let {
                FieldGuideSource.entries.find { source -> source.name == it }
            }
        }
        pointingPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pointingPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val coordinates by vm.mountCoordinates.collectAsStateWithPageLifecycle()
    val connection by vm.connectionState.collectAsStateWithPageLifecycle()
    val guideConnection by vm.guideConnectionState.collectAsStateWithPageLifecycle()
    val guideGeometry by vm.guideCameraGeometry.collectAsStateWithPageLifecycle()
    val opticsRevision by vm.pointingOpticsRevision.collectAsStateWithPageLifecycle()
    val roi by vm.roi.collectAsStateWithPageLifecycle()
    val binning by vm.binning.collectAsStateWithPageLifecycle()
    val opticsConfiguration = remember(opticsRevision, connection, guideConnection, guideGeometry, roi, binning) { vm.pointingOpticsConfiguration() }
    val cameraInfo = (connection as? ConnectionState.Connected)?.info
    val cameraFrameHints = remember(connection, roi, binning) {
        PlateSolveOptics.cameraHints(cameraInfo, roi, vm.cameraManager.activeCamera?.roiSensorScale ?: 1, binning)
    }
    val pointingEstimate by vm.pointingRepository.estimate.collectAsStateWithPageLifecycle()
    val directObservations by vm.pointingRepository.directObservations.collectAsStateWithPageLifecycle()
    val pointingSources = remember(pointingEstimate, directObservations) { listOfNotNull(pointingEstimate?.let { value ->
        com.indigo.mobileobservatory.astro.FovPointingCandidate(value.opticalPathId,
            com.indigo.mobileobservatory.astro.FovSkyAnchor(value.direction.raDeg / 15.0, value.direction.decDeg, "J2000"),
            value.source.name, if (value.propagated) com.indigo.mobileobservatory.astro.FovPointingKind.PROPAGATED
                else com.indigo.mobileobservatory.astro.FovPointingKind.CALIBRATED_OPTICAL,
            value.absoluteUtcMs, value.estimateUtcMs, value.uncertaintyDeg, true,
            value.relationshipVersion?.toString(), value.observationIds.sorted().joinToString(","), value.imageUpPositionAngleDeg)
    }) + directObservations.map { observation ->
        val pose = observation.pose
        val base = com.indigo.mobileobservatory.pointing.SkyPose.fromSolution(observation.direction, 0.0)
        val pa = pose?.let { Math.toDegrees(kotlin.math.atan2(it.up.dot(base.right), it.up.dot(base.up))) }
        com.indigo.mobileobservatory.astro.FovPointingCandidate(observation.identity.opticalPathId,
            com.indigo.mobileobservatory.astro.FovSkyAnchor(observation.direction.raDeg / 15.0, observation.direction.decDeg, "J2000"),
            observation.acquisitionDeviceId, com.indigo.mobileobservatory.astro.FovPointingKind.DIRECT_OPTICAL,
            observation.stamp.utcMidpointMs, observation.stamp.utcMidpointMs, observation.uncertaintyDeg,
            true, observationId = observation.id, positionAngleDeg = pa)
    } }
    when (navigation.current) {
        ObservatoryDestination.SETTINGS -> SettingsScreen(vm, back)
        ObservatoryDestination.PREPARATION -> ObservingPreparationScreen(open, back)
        ObservatoryDestination.POINTING_SETUP -> CalibrationWizardScreen(viewModel = vm, onBack = back,
            opticsConfiguration = opticsConfiguration,
            remountRelationId = navigation.pages.last().argument, remountCameraId = navigation.pages.last().category,
            initialSource = if (navigation.pages.last().argument == null && preferredPointingSource == FieldGuideSource.AUXILIARY)
                PointingCameraSource.AUXILIARY else PointingCameraSource.PHONE,
            onPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) }, onDeviceControl = onDeviceControl,
            onGuide = { open(ObservatoryDestination.GUIDE) })
        ObservatoryDestination.AUXILIARY_CALIBRATION -> CalibrationWizardScreen(viewModel = vm, onBack = back,
            opticsConfiguration = opticsConfiguration, initialSource = PointingCameraSource.AUXILIARY,
            onPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) }, onDeviceControl = onDeviceControl,
            onGuide = { open(ObservatoryDestination.GUIDE) })
        ObservatoryDestination.PLATE_SOLVE -> PlateSolveScreen(
            initialFile = navigation.pages.lastOrNull()?.argument?.let(::File),
            autoSolve = navigation.pages.lastOrNull()?.category == "current-frame",
            mountCoordinates = coordinates,
            cameraInfo = cameraInfo,
            cameraFrameHints = cameraFrameHints,
            onSolved = vm::recordPlateSolveResult,
            recordingsDir = vm.getRecordingsDir(),
            capturesDir = vm.getCapturesDir(),
            excludeFile = vm.getActiveRecordingFile(),
            onViewFraming = onViewFraming.takeIf { navigation.pages.lastOrNull()?.category == "current-frame" },
            onBack = back
        )
        ObservatoryDestination.POLAR_ALIGNMENT -> {
            val virtual by vm.virtualObservation.collectAsStateWithHostLifecycle()
            val site by vm.mountSite.collectAsStateWithHostLifecycle()
            val busy by vm.mountBusy.collectAsStateWithHostLifecycle()
            val moveStatus by vm.mountMoveStatus.collectAsStateWithHostLifecycle()
            val stopSignal by vm.mountStopSignal.collectAsStateWithHostLifecycle()
            val polarCoordinates by vm.mountCoordinates.collectAsStateWithHostLifecycle()
            val polarConnection by vm.connectionState.collectAsStateWithHostLifecycle()
            val polarRoi by vm.roi.collectAsStateWithHostLifecycle()
            val polarBinning by vm.binning.collectAsStateWithHostLifecycle()
            val preview by vm.previewBitmap.collectAsStateWithPageLifecycle()
            val exposure by vm.exposureUs.collectAsStateWithHostLifecycle()
            val camera = vm.cameraManager.activeCamera
            val polarCameraInfo = (polarConnection as? ConnectionState.Connected)?.info
            val polarFrameHints = remember(polarConnection, polarRoi, polarBinning) {
                PlateSolveOptics.cameraHints(polarCameraInfo, polarRoi, camera?.roiSensorScale ?: 1, polarBinning)
            }
            key(virtual) { PolarAlignmentScreen(mountCoordinates = polarCoordinates, mountSite = site, mountBusy = busy,
                mountMoveStatus = moveStatus, mountStopSignal = stopSignal, cameraInfo = polarCameraInfo,
                cameraFrameHints = polarFrameHints,
                cameraConnected = polarConnection is ConnectionState.Connected, cameraPreviewBitmap = preview,
                cameraExposureUs = exposure, cameraExposureMinUs = camera?.exposureRange?.min ?: 1000f,
                cameraExposureMaxUs = camera?.hwExposureMaxUs ?: 30_000_000f,
                cameraPreviewSettings = vm.cameraPreviewSettings(),
                solver = virtual, simulation = virtual != null,
                onReadMountSite = vm::readMountSite, onSyncPhoneSiteToMount = vm::syncPhoneSiteToMount,
                onMoveMountRaBy = vm::moveMountRaBy, onStopMountRaMove = vm::stopMountRaMove,
                onEnsureMountTracking = vm::ensureMountTracking,
                onCaptureFits = { requested -> vm.captureTempFitsForPlateSolve(requested) }, onBack = back) }
        }
        ObservatoryDestination.GUIDE -> GuideScreen(vm, back)
        ObservatoryDestination.TARGETS -> TargetLibraryScreen(onBack = back,
            captureTargetName = if (navigation.workspace == ObservatoryWorkspace.CAPTURE)
                vm.captureSelection.collectAsStateWithPageLifecycle().value.targetName else null,
            onGuideTo = { obj -> pushTo(StarMapTarget("${obj.id} · ${obj.name}", obj.raHours, obj.decDeg, "J2000")) },
            onSelectTarget = { obj -> chooseTarget(StarMapTarget("${obj.id} · ${obj.name}", obj.raHours, obj.decDeg, "J2000")); back() },
            onSelectSolarSystemTarget = if (navigation.workspace == ObservatoryWorkspace.CAPTURE) { name ->
                // Capture presets identify the subject only; pointing requires an observed sky position.
                vm.setTargetName(name)
                back()
            } else null,
            onAddToSequence = { obj -> vm.addSequenceSkyTarget("${obj.id} · ${obj.name}", obj.raHours, obj.decDeg) },
            showSequenceActions = SequenceFeature.ENABLED)
        ObservatoryDestination.PUSH_TO, ObservatoryDestination.PUSH_TO_AUXILIARY -> {
            // Freeze the chosen object's identity. The guide resolves moving bodies at observation time.
            var taskTarget by rememberSaveable(stateSaver = TargetSaver) { mutableStateOf(frozenTaskTarget(target)) }
            // Checking a bright star borrows the guide. The observing target and active tasks keep their identity.
            var checkStar by rememberSaveable(stateSaver = TargetSaver) { mutableStateOf<StarMapTarget?>(null) }
            val guideBack: () -> Unit = { if (checkStar != null) checkStar = null else back() }
            val checkWithStar: ((com.indigo.mobileobservatory.catalog.CatalogObject) -> Unit)? =
                if (checkStar != null || taskTarget == null) null else { star ->
                    checkStar = StarMapTarget(star.name, star.raHours, star.decDeg, "J2000")
                }
            val legacyAuxiliary = navigation.current == ObservatoryDestination.PUSH_TO_AUXILIARY
            val available = rememberFieldGuideAvailability(vm, opticsConfiguration,
                vm.primaryReferenceCameraId().takeIf { connection is ConnectionState.Connected },
                vm.auxiliaryReferenceCameraId().takeIf { guideConnection is ConnectionState.Connected })
            var selected by rememberSaveable { mutableStateOf(
                if (legacyAuxiliary) FieldGuideSource.AUXILIARY else preferredPointingSource
                    ?.takeIf { available.device(it) != null } ?: FieldGuideSource.PHONE) }
            var selectedDevice by rememberSaveable { mutableStateOf(available.device(selected)) }
            var previousPreference by rememberSaveable { mutableStateOf(preferredPointingSource) }
            var lostSource by rememberSaveable { mutableStateOf<FieldGuideSource?>(null) }
            LaunchedEffect(preferredPointingSource) {
                val preference = preferredPointingSource
                if (preference != previousPreference && preference != null) {
                    selected = preference
                    selectedDevice = available.device(preference)
                    lostSource = null
                }
                previousPreference = preference
            }
            val device = available.device(selected)
            val lost = selectedDevice != null && selectedDevice != device
            val source = if (lost) FieldGuideSource.PHONE else selected
            LaunchedEffect(selected, device) {
                if (lost) {
                    lostSource = selected
                    selected = FieldGuideSource.PHONE
                    selectedDevice = null
                } else selectedDevice = device
            }
            fun chooseSource(value: FieldGuideSource) {
                selected = value
                selectedDevice = available.device(value)
                lostSource = null
                previousPreference = value
                preferredPointingSource = value
                pointingPreferences.edit().putString("pointing_camera_source", value.name).apply()
            }
            val changeTarget: (com.indigo.mobileobservatory.catalog.CatalogObject) -> Unit = { obj ->
                checkStar = null
                val chosen = StarMapTarget(obj.pointingTitle, obj.raHours, obj.decDeg, "J2000", solarBody = obj.solarBody)
                taskTarget = chosen
                chooseTarget(chosen)
            }
            val chosen = checkStar ?: taskTarget
            val returnTargetName = taskTarget?.name?.takeIf { checkStar != null }
            val direction = chosen?.let { com.indigo.mobileobservatory.pointing.SkyDirection(it.raHours * 15.0, it.decDegrees) }
            val options: @Composable () -> Unit = {
                FieldGuideSourceOptions(source, available, ::chooseSource)
                if (source != FieldGuideSource.MAIN) FieldMountControls(vm, chosen)
            }
            val offer = available.offer(source, preferredPointingSource)
            CompositionLocalProvider(LocalFieldGuideNotice provides {
                val lostCamera = lostSource
                if (offer != null) TextButton(onClick = { chooseSource(offer) },
                    modifier = Modifier.testTag("field-guide-offer")) {
                    Text(stringResource(R.string.sse_source_use, stringResource(offer.label)))
                } else if (lostCamera != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sse_source_lost, stringResource(lostCamera.label)),
                        Modifier.weight(1f).padding(start = 16.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { lostSource = null }) { Text(stringResource(R.string.sse_source_dismiss)) }
                }
            }) {
                when (source) {
                    FieldGuideSource.MAIN -> MainCameraPushToScreen(vm, direction, chosen?.name.orEmpty(), guideBack,
                        changeTarget, solarBody = chosen?.solarBody, settingsContent = options,
                        mountControls = { reference -> FieldMountControls(vm, chosen, reference) },
                        blocker = available.mainIssue, onPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) },
                        returnTargetName = returnTargetName)
                    FieldGuideSource.AUXILIARY -> AuxiliaryPushToScreen(vm, direction, chosen?.name.orEmpty(), guideBack,
                        solarBody = chosen?.solarBody, onCalibration = { open(ObservatoryDestination.AUXILIARY_CALIBRATION) },
                        opticsConfiguration = opticsConfiguration, sourceOptions = options,
                        onTargetChanged = changeTarget, onCheckStar = checkWithStar, returnTargetName = returnTargetName)
                    FieldGuideSource.PHONE -> PushToScreen(onBack = guideBack, pointingRepository = vm.pointingRepository,
                        onRemountCheck = openRemountCheck,
                        calibrationPageOpen = navigation.allPages.any { it.destination == ObservatoryDestination.POINTING_SETUP ||
                            it.destination == ObservatoryDestination.AUXILIARY_CALIBRATION },
                        opticsConfiguration = opticsConfiguration, onCalibration = { open(ObservatoryDestination.POINTING_SETUP) },
                        sourceOptions = options, initialTargetName = chosen?.name, initialSolarBody = chosen?.solarBody,
                        targetRaHours = chosen?.raHours ?: 0.0, targetDecDeg = chosen?.decDegrees ?: 0.0,
                        onTargetChanged = changeTarget, onCheckStar = checkWithStar, returnTargetName = returnTargetName)
                }
            }
        }
        ObservatoryDestination.PHONE_DEBUG -> PhoneCameraDebugScreen(back)
        ObservatoryDestination.SEQUENCE -> if (SequenceFeature.ENABLED) SequenceScreen(vm, redNightMode,
            onOpenGuiding = { open(ObservatoryDestination.GUIDE) }, onOpenAccessories = { select(ObservatoryWorkspace.EQUIPMENT) })
        ObservatoryDestination.STACK -> StackingScreen(vm, stackMode, onBack = back,
            onCamera = { select(ObservatoryWorkspace.CAPTURE) },
            onOpenResult = { onPlayer(it, MediaCategory.STACK_RESULTS) })
        ObservatoryDestination.PLAYER -> PlayerScreen(vm.getRecordingsDir(), vm.getCapturesDir(), coordinates,
            onStackFile = { file -> vm.openPlanetaryStack(file); open(ObservatoryDestination.STACK) },
            onSolarScanFile = { file -> solarScanViewModel.selectSource(file); openSolar(SolarTab.RECONSTRUCT) },
            initialFile = playerFile?.let(::File), initialCategory = playerCategory,
            excludeFile = vm.getActiveRecordingFile(), onBack = back,
            onFramesEdited = vm.stacking::refreshEditedSource,
            isRecordingFile = { it.absoluteFile == vm.getActiveRecordingFile()?.absoluteFile })
        ObservatoryDestination.SOLAR_SCAN -> {
            SolarScanScreen(
                viewModel = solarScanViewModel,
                camera = vm,
                onBack = back,
                onOpenResult = { file ->
                    onPlayer(file, MediaCategory.RECENT)
                },
                busySource = vm.getActiveRecordingFile(),
                selectedTab = SolarTab.entries.firstOrNull { it.name == navigation.pages.lastOrNull()?.category },
                onTabSelected = onSolarTabSelected
            )
        }
        ObservatoryDestination.SOLVED_FRAMING, ObservatoryDestination.WORKSPACE_ROOT -> Unit // Reuse the composed root.
        null -> when (navigation.workspace) {
            ObservatoryWorkspace.CAPTURE -> CaptureWorkspaceScreen(vm, portrait,
                onPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) },
                onFindWithScope = { open(ObservatoryDestination.PUSH_TO) },
                onTargets = { open(ObservatoryDestination.TARGETS) },
                onSequence = { open(ObservatoryDestination.SEQUENCE) },
                onSolarScan = { openSolar(SolarTab.HARDWARE) },
                onSolarReconstruction = { openSolar(SolarTab.RECONSTRUCT) },
                onCurrentFrameSolve = onCurrentFrameSolve)
            ObservatoryWorkspace.STAR_MAP -> SkyWorkspaceScreen(vm, target, redNightMode,
                onTargets = { open(ObservatoryDestination.TARGETS) },
                onPreparation = { open(ObservatoryDestination.PREPARATION) }, onPushTo = pushTo,
                onOpenPushTo = { open(ObservatoryDestination.PUSH_TO) },
                onTargetSelected = chooseTarget, onBack = back, pointingSources = pointingSources,
                solvedFraming = solvedFraming,
                onReturnToCameraPreview = { select(ObservatoryWorkspace.CAPTURE) },
                opticalPathIds = mapOf(com.indigo.mobileobservatory.astro.OpticsTrainId.PRIMARY to "primary",
                    com.indigo.mobileobservatory.astro.OpticsTrainId.SECONDARY to "secondary"),
                onOpticalPathInvalidated = { train, reason -> vm.pointingRepository.invalidateOpticalPath(train.prefValue(), reason.name) })
            ObservatoryWorkspace.MEDIA -> PlayerScreen(vm.getRecordingsDir(), vm.getCapturesDir(), coordinates,
                onStackFile = { file -> vm.openPlanetaryStack(file); open(ObservatoryDestination.STACK) },
                onSolarScanFile = { file -> solarScanViewModel.selectSource(file); openSolar(SolarTab.RECONSTRUCT) },
                initialCategory = MediaCategory.RECENT, excludeFile = vm.getActiveRecordingFile(),
                isWorkspace = true, onCamera = { select(ObservatoryWorkspace.CAPTURE) },
                onFramesEdited = vm.stacking::refreshEditedSource,
                isRecordingFile = { it.absoluteFile == vm.getActiveRecordingFile()?.absoluteFile },
                onPostStack = { openStack(StackMode.PLANETARY) },
                onPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) }, onBack = back)
            ObservatoryWorkspace.EQUIPMENT -> AccessoriesScreen(vm,
                onOpenCamera = { select(ObservatoryWorkspace.CAPTURE) }, onBack = back)
            ObservatoryWorkspace.TOOLS -> BoxWithConstraints(Modifier.fillMaxSize()) {
                ToolsScreen(
                    onOpenPlateSolve = { open(ObservatoryDestination.PLATE_SOLVE) },
                    onOpenPolarAlignment = { open(ObservatoryDestination.POLAR_ALIGNMENT) },
                    onOpenGuide = { open(ObservatoryDestination.GUIDE) },
                    onOpenPlayer = { onPlayer(null, MediaCategory.RECENT) },
                    showSequenceEntry = SequenceFeature.ENABLED,
                    onOpenSequence = { open(ObservatoryDestination.SEQUENCE) },
                    onOpenStacking = { openStack(StackMode.PLANETARY) },
                    onOpenLiveStacking = { openStack(StackMode.LIVE) },
                    onOpenSolarScan = { open(ObservatoryDestination.SOLAR_SCAN) },
                    wideLayout = maxWidth >= 600.dp
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ObservingPreparationScreen(open: (ObservatoryDestination) -> Unit, onBack: () -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.wf_preparation)) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, stringResource(R.string.back)) } }) }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { open(ObservatoryDestination.PUSH_TO) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.sse_find_with_scope))
            }
            OutlinedButton(onClick = { open(ObservatoryDestination.PLATE_SOLVE) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.solve_and_offline_database))
            }
            OutlinedButton(onClick = { open(ObservatoryDestination.POLAR_ALIGNMENT) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.polar_alignment))
            }
            OutlinedButton(onClick = { open(ObservatoryDestination.POINTING_SETUP) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.wf_pointing_setup))
            }
        }
    }
}

@Composable
private fun ObservatorySequenceSummary(vm: CameraViewModel, current: ObservatoryDestination?,
                                       open: (ObservatoryDestination) -> Unit) {
    if (!SequenceFeature.ENABLED) return
    val state by vm.sequenceRuntime.state.collectAsStateWithPageLifecycle()
    val paused = state.phase == com.indigo.mobileobservatory.sequence.SequencePhase.Paused
    if (current != ObservatoryDestination.SEQUENCE && (paused || state.phase == com.indigo.mobileobservatory.sequence.SequencePhase.Running)) {
        SequenceProgressStrip(title = state.currentClassName ?: stringResource(R.string.tab_sequence),
            detail = sequenceFrameProgress(state.framesDone, vm.sequenceRuntime.plannedFrameCount()), paused = paused,
            canResume = !vm.sequenceRuntime.control.requiresSkip,
            onOpen = { open(ObservatoryDestination.SEQUENCE) }, onPause = vm.sequenceRuntime::pause,
            onResume = vm.sequenceRuntime::resume, onStop = vm.sequenceRuntime::stop)
    }
}

@Composable
internal fun sequenceFrameProgress(done: Int, planned: Int?): String =
    if (planned == null) stringResource(R.string.sequence_frames_saved, done)
    else stringResource(R.string.sequence_progress, done, planned)

@Composable
private fun SolarScanSummary(
    vm: com.indigo.mobileobservatory.ui.viewmodel.SolarScanViewModel,
    current: ObservatoryDestination?,
    open: (ObservatoryDestination) -> Unit
) {
    val state by vm.state.collectAsStateWithPageLifecycle()
    if (!state.busy || current == ObservatoryDestination.SOLAR_SCAN) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { open(ObservatoryDestination.SOLAR_SCAN) }) {
                Text(
                    stringResource(
                        R.string.solar_scan_global_status,
                        state.currentLeg.coerceAtLeast(1),
                        state.totalLegs.coerceAtLeast(1)
                    )
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = vm::cancel) { Text(stringResource(R.string.solar_scan_stop)) }
        }
    }
}
