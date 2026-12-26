package com.jeffcoonen.oscilla.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.WatchSeriesPalette
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState
import kotlinx.coroutines.launch

private enum class OscillaTab(
    val routeId: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    WATCHES("watches", R.string.nav_watches, Icons.Filled.Watch, Icons.Outlined.Watch),
    GRAPH("drift_graph", R.string.nav_graph, Icons.AutoMirrored.Filled.ShowChart, Icons.AutoMirrored.Outlined.ShowChart)
}

private enum class RootRoute {
    MAIN_TABS,
    MEASURE,
    SETTINGS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OscillaRoot(
    viewModel: OscillaViewModel = viewModel(
        factory = OscillaViewModel.provideFactory()
    )
) {
    val colors = OscillaTheme.colors

    var selectedTab by rememberSaveable { mutableStateOf(OscillaTab.WATCHES) }
    var detailWatchId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailOpenedFromGraph by rememberSaveable { mutableStateOf(false) }
    var measureWatchId by rememberSaveable { mutableStateOf<String?>(null) }
    var measureOpenedFromDetail by rememberSaveable { mutableStateOf(false) }
    var lastMeasureWatchId by rememberSaveable { mutableStateOf<String?>(null) }
    var vaultEntryWatchId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAddWatchDialog by remember { mutableStateOf(false) }

    val watchesListState = rememberLazyListState()
    val graphListState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    BackHandler(
        enabled = !showSettings && measureWatchId == null && detailWatchId == null && selectedTab != OscillaTab.WATCHES
    ) {
        detailOpenedFromGraph = false
        selectedTab = OscillaTab.WATCHES
    }

    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val stats by viewModel.watchDriftStats.collectAsStateWithLifecycle()
    val relativeNowMs by viewModel.relativeNowEpochMs.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSavingMutation.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    fun scrollVaultToWatchIfChanged(returningWatchId: String?) {
        if (returningWatchId != null && returningWatchId != vaultEntryWatchId) {
            val targetIndex = resolveVaultScrollTargetIndex(
                watchIds = stats.map { it.watch.id },
                targetWatchId = returningWatchId
            )
            if (targetIndex != null) {
                coroutineScope.launch {
                    watchesListState.scrollToItem(targetIndex)
                }
            }
        }
        vaultEntryWatchId = null
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val nextColor = WatchSeriesPalette[watches.size % WatchSeriesPalette.size]
    val activeMeasureWatchId = measureWatchId
    if (activeMeasureWatchId != null) {
        lastMeasureWatchId = activeMeasureWatchId
    }
    val rootRoute = when {
        showSettings -> RootRoute.SETTINGS
        activeMeasureWatchId != null -> RootRoute.MEASURE
        else -> RootRoute.MAIN_TABS
    }
    val hideAppChrome = rootRoute != RootRoute.MAIN_TABS
    val activeMeasureStat = stats.firstOrNull { it.watch.id == activeMeasureWatchId }
    val measureLastMeasuredLabel = HorologyFormatter.formatLastMeasuredLabel(
        latestMeasurementEpochMs = activeMeasureStat?.latestMeasurement?.measuredAtEpochMs,
        nowEpochMs = relativeNowMs
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                if (!hideAppChrome) {
                    Column {
                        CenterAlignedTopAppBar(
                            title = {
                                Text(
                                    text = stringResource(R.string.app_name).uppercase(),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 2.2.sp,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                            },
                            actions = {
                                IconButton(
                                    onClick = { showSettings = true },
                                    modifier = Modifier.testTag("open_settings_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Settings,
                                        contentDescription = stringResource(R.string.settings_title),
                                        tint = colors.ink
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background
                            )
                        )
                        // Subtle watch bezel pinstripe (cobalt blue + champagne/gold + crimson + hairline rule)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(2.dp)
                                    .background(colors.bezelBlue)
                            )
                            Box(
                                modifier = Modifier
                                    .width(22.dp)
                                    .height(2.dp)
                                    .background(colors.bezelGold)
                            )
                            Box(
                                modifier = Modifier
                                    .width(18.dp)
                                    .height(2.dp)
                                    .background(colors.bezelRed)
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(1.dp)
                                    .background(colors.rule)
                            )
                        }
                    }
                }
            },
            bottomBar = {
                if (!hideAppChrome && !useNavRail) {
                    Column {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 0.dp
                        ) {
                            OscillaTab.entries.forEach { tab ->
                                val selected = selectedTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        detailOpenedFromGraph = false
                                        if (tab == OscillaTab.WATCHES && selectedTab == OscillaTab.WATCHES) {
                                            val closingId = detailWatchId
                                            detailWatchId = null
                                            if (closingId != null) {
                                                scrollVaultToWatchIfChanged(closingId)
                                            }
                                        }
                                        selectedTab = tab
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(tab.labelRes),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag("nav_tab_${tab.routeId}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (!hideAppChrome && useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        OscillaTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (tab == OscillaTab.WATCHES && selectedTab == OscillaTab.WATCHES) {
                                        val closingId = detailWatchId
                                        detailWatchId = null
                                        if (closingId != null) {
                                            scrollVaultToWatchIfChanged(closingId)
                                        }
                                    }
                                    selectedTab = tab
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_rail_${tab.routeId}")
                            )
                        }
                    }
                    VerticalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }

                Box(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = rootRoute,
                        label = "root_route",
                        transitionSpec = {
                            if (targetState != RootRoute.MAIN_TABS && initialState == RootRoute.MAIN_TABS) {
                                (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { it / 16 })
                                    .togetherWith(fadeOut(tween(120)))
                            } else if (targetState == RootRoute.MAIN_TABS && initialState != RootRoute.MAIN_TABS) {
                                fadeIn(tween(180))
                                    .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(140)) { it / 16 })
                            } else {
                                fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                            }
                        }
                    ) { route ->
                        when (route) {
                            RootRoute.SETTINGS -> SettingsScreen(
                                viewModel = viewModel,
                                onBack = { showSettings = false }
                            )

                            RootRoute.MEASURE -> {
                                val targetWatchId = activeMeasureWatchId ?: lastMeasureWatchId
                                MeasureScreen(
                                    viewModel = viewModel,
                                    onAddWatchClick = { showAddWatchDialog = true },
                                    watchId = targetWatchId,
                                    openedFromDetail = measureOpenedFromDetail,
                                    lastMeasuredLabel = measureLastMeasuredLabel,
                                    onBack = {
                                        val returningWatchId = activeMeasureWatchId ?: lastMeasureWatchId
                                        if (!measureOpenedFromDetail) {
                                            detailWatchId = null
                                            detailOpenedFromGraph = false
                                            measureWatchId = null
                                            scrollVaultToWatchIfChanged(returningWatchId)
                                        } else {
                                            measureWatchId = null
                                        }
                                    },
                                    onOpenWatchDetail = { targetId ->
                                        measureWatchId = null
                                        detailOpenedFromGraph = false
                                        selectedTab = OscillaTab.WATCHES
                                        detailWatchId = targetId
                                    },
                                    onSelectNextWatch = { nextWatchId ->
                                        measureOpenedFromDetail = false
                                        detailOpenedFromGraph = false
                                        detailWatchId = null
                                        measureWatchId = nextWatchId
                                    }
                                )
                            }

                            RootRoute.MAIN_TABS -> AnimatedContent(
                                targetState = selectedTab,
                                label = "main_tab",
                                transitionSpec = {
                                    fadeIn(tween(150)).togetherWith(fadeOut(tween(110)))
                                }
                            ) { tab ->
                                when (tab) {
                                    OscillaTab.GRAPH -> DriftGraphScreen(
                                        viewModel = viewModel,
                                        listState = graphListState,
                                        onWatchClick = { watchId ->
                                            detailOpenedFromGraph = true
                                            vaultEntryWatchId = null
                                            selectedTab = OscillaTab.WATCHES
                                            detailWatchId = watchId
                                        }
                                    )

                                    OscillaTab.WATCHES -> WatchesScreen(
                                        viewModel = viewModel,
                                        onAddWatchClick = { showAddWatchDialog = true },
                                        onMeasureWatchClick = { watchId ->
                                            measureOpenedFromDetail = false
                                            detailOpenedFromGraph = false
                                            detailWatchId = null
                                            vaultEntryWatchId = watchId
                                            measureWatchId = watchId
                                        },
                                        listState = watchesListState,
                                        selectedWatchId = detailWatchId,
                                        onSelectWatch = { watchId ->
                                            if (watchId == null && detailOpenedFromGraph) {
                                                detailOpenedFromGraph = false
                                                detailWatchId = null
                                                vaultEntryWatchId = null
                                                selectedTab = OscillaTab.GRAPH
                                            } else if (watchId == null) {
                                                val closingWatchId = detailWatchId
                                                detailWatchId = null
                                                scrollVaultToWatchIfChanged(closingWatchId)
                                            } else {
                                                detailOpenedFromGraph = false
                                                vaultEntryWatchId = watchId
                                                detailWatchId = watchId
                                            }
                                        },
                                        onMeasureFromDetailClick = { watchId ->
                                            measureOpenedFromDetail = true
                                            detailWatchId = watchId
                                            measureWatchId = watchId
                                        },
                                        onMeasureAllClick = {
                                            watches.firstOrNull()?.let { firstWatch ->
                                                measureOpenedFromDetail = false
                                                detailOpenedFromGraph = false
                                                detailWatchId = null
                                                vaultEntryWatchId = null
                                                measureWatchId = firstWatch.id
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddWatchDialog) {
        AddEditWatchDialog(
            existingWatch = null,
            suggestedColorHex = nextColor,
            isSaving = isSaving,
            onDismiss = { showAddWatchDialog = false },
            onConfirm = { brand, model, notes, colorHex, rated ->
                viewModel.addWatch(
                    brand = brand,
                    model = model,
                    caliberNotes = notes,
                    colorHex = colorHex,
                    ratedSecPerMonth = rated,
                    onCreated = { showAddWatchDialog = false }
                )
            }
        )
    }
}
