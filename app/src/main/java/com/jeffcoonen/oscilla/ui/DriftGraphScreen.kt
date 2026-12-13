package com.jeffcoonen.oscilla.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.ChartTimeRange
import com.jeffcoonen.oscilla.data.CsvExporter
import com.jeffcoonen.oscilla.data.DetectionMethod
import com.jeffcoonen.oscilla.data.DriftChartImageExporter
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.data.WatchDriftStats
import com.jeffcoonen.oscilla.ui.components.InteractiveDriftChart
import com.jeffcoonen.oscilla.ui.components.OffsetBadge
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.WatchSeriesPalette
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DriftGraphScreen(
    viewModel: OscillaViewModel,
    listState: LazyListState = rememberLazyListState(),
    onWatchClick: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val measurementsState by viewModel.measurementsState.collectAsStateWithLifecycle()
    val hiddenWatchIds by viewModel.hiddenChartWatchIds.collectAsStateWithLifecycle()
    val timeRange by viewModel.chartTimeRange.collectAsStateWithLifecycle()
    val stats by viewModel.watchDriftStats.collectAsStateWithLifecycle()

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val allMeasurements = (measurementsState as? UiState.Success)?.data.orEmpty()
    val watchById = remember(watches) { watches.associateBy { it.id } }

    val visibleWatches = remember(watches, hiddenWatchIds) {
        watches.filter { it.id !in hiddenWatchIds }
    }
    val filteredMeasurements = remember(allMeasurements, timeRange, hiddenWatchIds) {
        val cutoff = timeRange.durationMs?.let { System.currentTimeMillis() - it }
        allMeasurements.filter { m ->
            m.watchId !in hiddenWatchIds && (cutoff == null || m.measuredAtEpochMs >= cutoff)
        }
    }
    val sortedFilteredMeasurements = remember(filteredMeasurements) {
        filteredMeasurements.sortedByDescending { it.measuredAtEpochMs }
    }

    val colors = OscillaTheme.colors
    val coroutineScope = rememberCoroutineScope()
    var exportMenuExpanded by remember { mutableStateOf(false) }
    var isExportingGraph by remember { mutableStateOf(false) }
    val shareGraphChooserTitle = stringResource(R.string.graph_share_image_chooser)

    val saveGraphPngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
        if (uri != null && !isExportingGraph) {
            isExportingGraph = true
            coroutineScope.launch {
                try {
                    val exportResult = withContext(Dispatchers.Default) {
                        val bmp = DriftChartImageExporter.renderBitmap(
                            watches = visibleWatches,
                            measurements = filteredMeasurements,
                            isDark = colors.isDark,
                            timeRangeLabel = timeRange.label
                        )
                        try {
                            withContext(Dispatchers.IO) {
                                DriftChartImageExporter.writePngToUri(context, uri, bmp)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                    exportResult.onSuccess {
                        viewModel.showMessage("Saved high-res drift graph PNG.")
                    }.onFailure { err ->
                        viewModel.showMessage(err.localizedMessage ?: "Failed to save graph image.")
                    }
                } finally {
                    isExportingGraph = false
                }
            }
        }
    }

    fun launchShareGraphImage() {
        if (isExportingGraph || filteredMeasurements.isEmpty()) return
        isExportingGraph = true
        coroutineScope.launch {
            try {
                val shareIntent = withContext(Dispatchers.Default) {
                    val bmp = DriftChartImageExporter.renderBitmap(
                        watches = visibleWatches,
                        measurements = filteredMeasurements,
                        isDark = colors.isDark,
                        timeRangeLabel = timeRange.label
                    )
                    try {
                        withContext(Dispatchers.IO) {
                            DriftChartImageExporter.createSharePngIntent(
                                context = context,
                                fileName = DriftChartImageExporter.defaultFileName(timeRange.label),
                                bitmap = bmp
                            )
                        }
                    } finally {
                        bmp.recycle()
                    }
                }
                context.startActivity(Intent.createChooser(shareIntent, shareGraphChooserTitle))
            } catch (e: Exception) {
                viewModel.showMessage(e.localizedMessage ?: "Unable to share graph image.")
            } finally {
                isExportingGraph = false
            }
        }
    }

    val saveCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            val csv = CsvExporter.buildCsv(watches, allMeasurements)
            CsvExporter.writeToUri(context, uri, csv).onSuccess {
                viewModel.showMessage("CSV exported (${allMeasurements.size} measurements)")
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Failed to save CSV.")
            }
        }
    }

    val openCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            CsvExporter.readFromUri(context, uri).onSuccess { csvText ->
                viewModel.importCsvText(csvText, WatchSeriesPalette)
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Failed to read CSV file.")
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Header + CSV Export Action
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.graph_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "${allMeasurements.size} readings · ${watches.size} watches",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { launchShareGraphImage() },
                            enabled = filteredMeasurements.isNotEmpty() && !isExportingGraph,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("share_graph_image_button")
                        ) {
                            if (isExportingGraph) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.graph_share_image),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        Box {
                            OutlinedButton(
                                onClick = { exportMenuExpanded = true },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("export_csv_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.graph_csv_menu),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            DropdownMenu(
                                expanded = exportMenuExpanded,
                                onDismissRequest = { exportMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.graph_share_image)) },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    enabled = filteredMeasurements.isNotEmpty() && !isExportingGraph,
                                    onClick = {
                                        exportMenuExpanded = false
                                        launchShareGraphImage()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.graph_save_image_device)) },
                                    leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                                    enabled = filteredMeasurements.isNotEmpty() && !isExportingGraph,
                                    onClick = {
                                        exportMenuExpanded = false
                                        saveGraphPngLauncher.launch(
                                            DriftChartImageExporter.defaultFileName(timeRange.label)
                                        )
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.graph_import_csv)) },
                                    leadingIcon = { Icon(Icons.Default.UploadFile, contentDescription = null) },
                                    onClick = {
                                        exportMenuExpanded = false
                                        openCsvLauncher.launch(
                                            arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")
                                        )
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.graph_save_csv_device)) },
                                    leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                    enabled = allMeasurements.isNotEmpty(),
                                    onClick = {
                                        exportMenuExpanded = false
                                        saveCsvLauncher.launch(CsvExporter.defaultFileName())
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.graph_share_csv)) },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    enabled = allMeasurements.isNotEmpty(),
                                    onClick = {
                                        exportMenuExpanded = false
                                        try {
                                            val csv = CsvExporter.buildCsv(watches, allMeasurements)
                                            val shareIntent = CsvExporter.createShareIntent(
                                                context = context,
                                                fileName = CsvExporter.defaultFileName(),
                                                csvContent = csv
                                            )
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Share Oscilla CSV")
                                            )
                                        } catch (e: Exception) {
                                            viewModel.showMessage(e.localizedMessage ?: "Unable to share CSV.")
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (watchesState is UiState.Loading || measurementsState is UiState.Loading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp)
                    }
                }
                return@LazyColumn
            }

            val errorMsg = (watchesState as? UiState.Error)?.message
                ?: (measurementsState as? UiState.Error)?.message
            if (errorMsg != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                return@LazyColumn
            }

            if (allMeasurements.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ShowChart,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = stringResource(R.string.graph_empty_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.graph_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                return@LazyColumn
            }

            // Time Range Selector Pills
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChartTimeRange.entries.forEach { range ->
                        FilterChip(
                            selected = timeRange == range,
                            onClick = { viewModel.setChartTimeRange(range) },
                            shape = RoundedCornerShape(8.dp),
                            label = {
                                Text(
                                    text = range.label,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Medium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = timeRange == range,
                                borderColor = MaterialTheme.colorScheme.outline,
                                selectedBorderColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("chart_range_${range.label}")
                        )
                    }
                }
            }

            // Multi-Watch Comparison Legend / Toggle Chips
            if (watches.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        watches.forEach { watch ->
                            val isVisible = watch.id !in hiddenWatchIds
                            val color = parseWatchColor(watch.colorHex, OscillaTheme.colors.isDark)
                            FilterChip(
                                selected = isVisible,
                                onClick = { viewModel.toggleWatchOnChart(watch.id) },
                                shape = RoundedCornerShape(8.dp),
                                label = {
                                    Text(
                                        text = watch.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(if (isVisible) color else color.copy(alpha = 0.28f))
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    selectedContainerColor = color.copy(alpha = 0.12f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isVisible,
                                    borderColor = MaterialTheme.colorScheme.outline,
                                    selectedBorderColor = color.copy(alpha = 0.55f)
                                ),
                                modifier = Modifier.testTag("graph_toggle_watch_${watch.id}")
                            )
                        }
                    }
                }
            }

            // Main Multi-Watch Interactive Drift Chart
            item {
                InteractiveDriftChart(
                    watches = visibleWatches,
                    measurements = filteredMeasurements
                )
            }

            // Per-Watch Drift Analytics Summary Cards
            if (stats.any { it.measurementCount > 0 }) {
                item {
                    Text(
                        text = "DRIFT TELEMETRY BY WATCH",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                items(stats.filter { it.measurementCount > 0 }, key = { "stat_${it.watch.id}" }) { stat ->
                    WatchDriftStatCard(
                        stat = stat,
                        onClick = onWatchClick?.let { callback -> { callback(stat.watch.id) } }
                    )
                }
            }

            // Recent Measurements Ledger
            item {
                Text(
                    text = "MEASUREMENT LEDGER",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            items(
                items = sortedFilteredMeasurements,
                key = { it.id }
            ) { measurement ->
                val watch = watchById[measurement.watchId]
                MeasurementHistoryRow(
                    measurement = measurement,
                    watch = watch,
                    onDelete = { viewModel.deleteMeasurement(measurement.id) },
                    onToggleReset = { viewModel.toggleMeasurementResetBaseline(measurement) }
                )
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun WatchDriftStatCard(
    stat: WatchDriftStats,
    onClick: (() -> Unit)? = null
) {
    val color = parseWatchColor(stat.watch.colorHex, OscillaTheme.colors.isDark)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .testTag("drift_stat_card_${stat.watch.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(color)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stat.watch.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                stat.latestMeasurement?.let { latest ->
                    OffsetBadge(offsetMs = latest.offsetMs, showVerdict = false)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetricMiniColumn(
                    label = "DAILY DRIFT",
                    value = stat.driftSecPerDay?.let { HorologyFormatter.formatDriftRate(it) } ?: "Need 2+ pts"
                )
                MetricMiniColumn(
                    label = "EST. MONTHLY",
                    value = stat.driftSecPerMonth?.let { HorologyFormatter.formatMonthlyDrift(it) } ?: "—"
                )
                MetricMiniColumn(
                    label = "READINGS",
                    value = "${stat.measurementCount}"
                )
                stat.watch.ratedSecPerMonth?.let { spec ->
                    MetricMiniColumn(
                        label = "RATED SPEC",
                        value = "±${spec.toInt()} s/mo"
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricMiniColumn(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun MeasurementHistoryRow(
    measurement: Measurement,
    watch: Watch?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleReset: (() -> Unit)? = null
) {
    val colors = OscillaTheme.colors
    val color = parseWatchColor(watch?.colorHex ?: "#28516E", colors.isDark)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (measurement.isResetBaseline) colors.signalAmber.copy(alpha = 0.50f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(color)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = watch?.displayName ?: "Watch",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = if (measurement.method == DetectionMethod.CAMERA_AUTO) {
                                Icons.Default.CameraAlt
                            } else {
                                Icons.Default.TouchApp
                            },
                            contentDescription = measurement.detectionMethod,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp)
                        )
                        if (measurement.isResetBaseline) {
                            Surface(
                                shape = RoundedCornerShape(3.dp),
                                color = colors.signalAmber.copy(alpha = 0.16f),
                                border = BorderStroke(0.75.dp, colors.signalAmber.copy(alpha = 0.5f))
                            ) {
                                Text(
                                    text = "RESET",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = "${HorologyFormatter.formatShortDateTime(measurement.measuredAtEpochMs)} · ${measurement.watchDisplayedTime}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!measurement.notes.isNullOrBlank()) {
                        Text(
                            text = measurement.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OffsetBadge(offsetMs = measurement.offsetMs, showVerdict = false)
                if (onToggleReset != null) {
                    IconButton(
                        onClick = onToggleReset,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("toggle_reset_${measurement.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = "Toggle post-reset baseline",
                            tint = if (measurement.isResetBaseline) {
                                colors.signalAmber
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                            }
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("delete_measurement_${measurement.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
