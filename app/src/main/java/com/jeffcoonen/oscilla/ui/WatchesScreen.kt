package com.jeffcoonen.oscilla.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.CsvExporter
import com.jeffcoonen.oscilla.data.DriftChartImageExporter
import com.jeffcoonen.oscilla.data.HorologyAnalytics
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.data.WatchDriftStats
import com.jeffcoonen.oscilla.ui.components.AtomicClockBanner
import com.jeffcoonen.oscilla.ui.components.InteractiveDriftChart
import com.jeffcoonen.oscilla.ui.components.OffsetBadge
import com.jeffcoonen.oscilla.ui.components.WatchFaceHeroImage
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.WatchSeriesPalette
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import com.jeffcoonen.oscilla.viewmodel.FacePhotoStatus
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WatchesSubView {
    VAULT,
    DETAIL,
    REORDER
}

@Composable
private fun LiveAtomicClockBannerItem(
    viewModel: OscillaViewModel,
    modifier: Modifier = Modifier
) {
    val atomicSync by viewModel.atomicSync.collectAsStateWithLifecycle()
    val isSyncingTime by viewModel.isSyncingTime.collectAsStateWithLifecycle()
    val liveAtomicEpochMs by viewModel.liveAtomicEpochMs.collectAsStateWithLifecycle()

    AtomicClockBanner(
        atomicEpochMs = liveAtomicEpochMs,
        syncSnapshot = atomicSync,
        isSyncing = isSyncingTime,
        onResyncClick = { viewModel.syncAtomicTime() },
        showWatchSettingHelpers = true,
        modifier = modifier
    )
}

@Composable
fun WatchesScreen(
    viewModel: OscillaViewModel,
    onAddWatchClick: () -> Unit,
    onMeasureWatchClick: (String) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    selectedWatchId: String? = null,
    onSelectWatch: ((String?) -> Unit)? = null,
    onMeasureFromDetailClick: ((String) -> Unit)? = null,
    onMeasureAllClick: (() -> Unit)? = null,
    onOpenTickRateLabClick: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val measurementsState by viewModel.measurementsState.collectAsStateWithLifecycle()
    val stats by viewModel.watchDriftStats.collectAsStateWithLifecycle()
    val faceStatuses by viewModel.facePhotoStatuses.collectAsStateWithLifecycle()
    val cacheVersion by viewModel.faceImageCacheVersion.collectAsStateWithLifecycle()
    val relativeNowMs by viewModel.relativeNowEpochMs.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.syncAtomicTimeIfStale()
    }

    var internalSelectedWatchId by remember { mutableStateOf<String?>(null) }
    val activeSelectedWatchId = if (onSelectWatch != null) selectedWatchId else internalSelectedWatchId
    val updateSelectedWatchId: (String?) -> Unit = { id ->
        if (onSelectWatch != null) {
            onSelectWatch(id)
        } else {
            internalSelectedWatchId = id
        }
    }
    var editingWatch by remember { mutableStateOf<Watch?>(null) }
    var photoTargetWatchId by remember { mutableStateOf<String?>(null) }
    var isReorderMode by remember { mutableStateOf(false) }
    var reorderDraftIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val haptic = LocalHapticFeedback.current
    val isSaving by viewModel.isSavingMutation.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val cardPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val targetId = photoTargetWatchId
        photoTargetWatchId = null
        if (uri != null && targetId != null) {
            viewModel.setWatchFaceFromPhotoUri(targetId, uri)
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

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val measurements = (measurementsState as? UiState.Success)?.data.orEmpty()
    val detailWatch = watches.firstOrNull { it.id == activeSelectedWatchId }
    var cachedDetailWatch by remember { mutableStateOf<Watch?>(null) }
    if (detailWatch != null) {
        cachedDetailWatch = detailWatch
    }

    fun enterReorderMode() {
        if (watches.size >= 2) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            reorderDraftIds = stats.map { it.watch.id }
            isReorderMode = true
        }
    }

    BackHandler(enabled = isReorderMode && detailWatch == null) {
        isReorderMode = false
    }

    val subView = when {
        detailWatch != null -> WatchesSubView.DETAIL
        isReorderMode -> WatchesSubView.REORDER
        else -> WatchesSubView.VAULT
    }

    AnimatedContent(
        targetState = subView,
        label = "watches_sub_view",
        transitionSpec = {
            if (initialState == WatchesSubView.VAULT && targetState == WatchesSubView.DETAIL) {
                (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { it / 14 })
                    .togetherWith(fadeOut(tween(120)))
            } else if (initialState == WatchesSubView.DETAIL && targetState == WatchesSubView.VAULT) {
                (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { -it / 16 })
                    .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(140)) { it / 14 })
            } else {
                fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
            }
        }
    ) { targetSubView ->
        when (targetSubView) {
            WatchesSubView.DETAIL -> {
                val shownWatch = detailWatch ?: cachedDetailWatch
                if (shownWatch != null) {
                    WatchDetailScreen(
                        watch = shownWatch,
                        measurements = measurements.filter { it.watchId == shownWatch.id },
                        relativeNowMs = relativeNowMs,
                        viewModel = viewModel,
                        photoStatus = faceStatuses[shownWatch.id] ?: FacePhotoStatus.Idle,
                        cacheVersion = cacheVersion,
                        onBack = { updateSelectedWatchId(null) },
                        onEdit = { editingWatch = shownWatch },
                        onMeasureNow = {
                            if (onMeasureFromDetailClick != null) {
                                onMeasureFromDetailClick(shownWatch.id)
                            } else {
                                updateSelectedWatchId(null)
                                onMeasureWatchClick(shownWatch.id)
                            }
                        },
                        onOpenTickRateLab = onOpenTickRateLabClick?.let { callback ->
                            { callback(shownWatch.id) }
                        }
                    )
                }
            }

            WatchesSubView.REORDER -> WatchVaultReorderView(
                watches = watches,
                orderedIds = reorderDraftIds,
                isSaving = isSaving,
                onOrderedIdsChange = { reorderDraftIds = it },
                onCancel = { isReorderMode = false },
                onConfirm = {
                    viewModel.reorderWatches(reorderDraftIds) {
                        isReorderMode = false
                    }
                },
                modifier = modifier
            )

            WatchesSubView.VAULT -> Box(
                modifier = modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    LiveAtomicClockBannerItem(
                        viewModel = viewModel,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.watches_title),
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "${watches.size} timepiece${if (watches.size == 1) "" else "s"} registered",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (watches.size >= 2) {
                            OutlinedButton(
                                onClick = {
                                    onMeasureAllClick?.invoke() ?: onMeasureWatchClick(watches.first().id)
                                },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .height(40.dp)
                                    .testTag("watches_measure_all_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Measure All",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }

                when (val state = watchesState) {
                    is UiState.Loading -> {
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
                    }

                    is UiState.Error -> {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = state.message,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    }

                    is UiState.Success -> {
                        if (watches.isEmpty()) {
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
                                            imageVector = Icons.Default.Watch,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(44.dp)
                                        )
                                        Spacer(modifier = Modifier.height(14.dp))
                                        Text(
                                            text = stringResource(R.string.watches_empty_title),
                                            style = MaterialTheme.typography.titleLarge,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = stringResource(R.string.watches_empty_body),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center
                                        )
                                        Spacer(modifier = Modifier.height(18.dp))
                                        Button(
                                            onClick = onAddWatchClick,
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("empty_vault_add_watch_button")
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.watches_add_fab))
                                        }
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedButton(
                                            onClick = {
                                                openCsvLauncher.launch(
                                                    arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")
                                                )
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                            modifier = Modifier
                                                .height(44.dp)
                                                .testTag("empty_vault_import_csv_btn")
                                        ) {
                                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.watches_import_csv))
                                        }
                                    }
                                }
                            }
                        } else {
                            items(stats, key = { it.watch.id }) { stat ->
                                WatchVaultCard(
                                    stat = stat,
                                    relativeNowMs = relativeNowMs,
                                    viewModel = viewModel,
                                    photoStatus = faceStatuses[stat.watch.id] ?: FacePhotoStatus.Idle,
                                    cacheVersion = cacheVersion,
                                    onCardClick = { updateSelectedWatchId(stat.watch.id) },
                                    onCardLongClick = { enterReorderMode() },
                                    onPickPhotoClick = {
                                        photoTargetWatchId = stat.watch.id
                                        cardPhotoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onMeasureClick = { onMeasureWatchClick(stat.watch.id) }
                                )
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(84.dp)) }
            }

            FloatingActionButton(
                onClick = onAddWatchClick,
                shape = RoundedCornerShape(8.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(20.dp)
                    .testTag("watches_add_fab")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.watches_add_fab)
                )
            }
        }
        }
    }

    val watchToEdit = editingWatch
    if (watchToEdit != null) {
        AddEditWatchDialog(
            existingWatch = watchToEdit,
            suggestedColorHex = watchToEdit.colorHex,
            isSaving = isSaving,
            onDismiss = { editingWatch = null },
            onConfirm = { brand, model, notes, colorHex, rated ->
                viewModel.updateWatch(
                    watchId = watchToEdit.id,
                    brand = brand,
                    model = model,
                    caliberNotes = notes,
                    colorHex = colorHex,
                    ratedSecPerMonth = rated,
                    onUpdated = { editingWatch = null }
                )
            }
        )
    }
}

@Composable
private fun WatchVaultReorderView(
    watches: List<Watch>,
    orderedIds: List<String>,
    isSaving: Boolean,
    onOrderedIdsChange: (List<String>) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val watchById = remember(watches) { watches.associateBy { it.id } }
    val orderedWatches = remember(orderedIds, watchById) {
        orderedIds.mapNotNull { watchById[it] }
    }
    val reorderListState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val latestOrderedIds by rememberUpdatedState(orderedIds)
    val latestOnOrderedIdsChange by rememberUpdatedState(onOrderedIdsChange)
    var draggedWatchId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.watches_reorder_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.watches_reorder_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            state = reorderListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { Spacer(modifier = Modifier.height(6.dp)) }

            itemsIndexed(orderedWatches, key = { _, w -> w.id }) { index, watch ->
                val isDragging = draggedWatchId == watch.id
                val seriesColor = parseWatchColor(watch.colorHex, OscillaTheme.colors.isDark)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isDragging) {
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    shadowElevation = if (isDragging) 6.dp else 0.dp,
                    border = BorderStroke(
                        width = if (isDragging) 1.5.dp else 1.dp,
                        color = if (isDragging) OscillaTheme.colors.bezelBlue else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .then(if (isDragging) Modifier else Modifier.animateItem())
                        .graphicsLayer {
                            translationY = if (isDragging) dragOffsetY else 0f
                        }
                        .testTag("reorder_row_${watch.id}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .pointerInput(watch.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggedWatchId = watch.id
                                            dragOffsetY = 0f
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragOffsetY += dragAmount.y
                                            val currentList = latestOrderedIds
                                            val currentIdx = currentList.indexOf(watch.id)
                                            if (currentIdx < 0) return@detectDragGestures
                                            val visible = reorderListState.layoutInfo.visibleItemsInfo
                                            val draggedInfo = visible.firstOrNull { it.key == watch.id }
                                                ?: return@detectDragGestures
                                            val draggedCenter = draggedInfo.offset + dragOffsetY + draggedInfo.size / 2f

                                            if (currentIdx + 1 < currentList.size) {
                                                val nextId = currentList[currentIdx + 1]
                                                val nextInfo = visible.firstOrNull { it.key == nextId }
                                                if (nextInfo != null && draggedCenter > nextInfo.offset + nextInfo.size / 2f) {
                                                    val delta = nextInfo.offset - draggedInfo.offset
                                                    val mutable = currentList.toMutableList()
                                                    mutable[currentIdx] = nextId
                                                    mutable[currentIdx + 1] = watch.id
                                                    latestOnOrderedIdsChange(mutable)
                                                    dragOffsetY -= delta.toFloat()
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    return@detectDragGestures
                                                }
                                            }

                                            if (currentIdx - 1 >= 0) {
                                                val prevId = currentList[currentIdx - 1]
                                                val prevInfo = visible.firstOrNull { it.key == prevId }
                                                if (prevInfo != null && draggedCenter < prevInfo.offset + prevInfo.size / 2f) {
                                                    val delta = prevInfo.offset - draggedInfo.offset
                                                    val mutable = currentList.toMutableList()
                                                    mutable[currentIdx] = prevId
                                                    mutable[currentIdx - 1] = watch.id
                                                    latestOnOrderedIdsChange(mutable)
                                                    dragOffsetY -= delta.toFloat()
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            draggedWatchId = null
                                            dragOffsetY = 0f
                                        },
                                        onDragCancel = {
                                            draggedWatchId = null
                                            dragOffsetY = 0f
                                        }
                                    )
                                }
                        ) {
                            Icon(
                                imageVector = Icons.Default.DragHandle,
                                contentDescription = stringResource(R.string.watches_reorder_drag_desc),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(seriesColor)
                        )
                        Spacer(modifier = Modifier.width(10.dp))

                        Text(
                            text = "#${index + 1}",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.width(28.dp)
                        )

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = watch.brand.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = watch.model,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = {
                                if (index > 0) {
                                    val mutable = orderedIds.toMutableList()
                                    val prev = mutable[index - 1]
                                    mutable[index - 1] = mutable[index]
                                    mutable[index] = prev
                                    onOrderedIdsChange(mutable)
                                }
                            },
                            enabled = index > 0 && !isSaving,
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("reorder_up_${watch.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = stringResource(R.string.watches_reorder_move_up)
                            )
                        }

                        IconButton(
                            onClick = {
                                if (index < orderedWatches.lastIndex) {
                                    val mutable = orderedIds.toMutableList()
                                    val next = mutable[index + 1]
                                    mutable[index + 1] = mutable[index]
                                    mutable[index] = next
                                    onOrderedIdsChange(mutable)
                                }
                            },
                            enabled = index < orderedWatches.lastIndex && !isSaving,
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("reorder_down_${watch.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.watches_reorder_move_down)
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !isSaving,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("watches_reorder_cancel_btn")
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = onConfirm,
                    enabled = !isSaving,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("watches_reorder_confirm_btn")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.watches_reorder_confirm))
                    }
                }
            }
        }
    }
}

@Composable
private fun lastMeasuredFreshnessColor(
    latestMeasurementEpochMs: Long?,
    nowEpochMs: Long
): Color {
    val colors = OscillaTheme.colors
    if (latestMeasurementEpochMs == null) return colors.signalAmber
    val elapsedMs = (nowEpochMs - latestMeasurementEpochMs).coerceAtLeast(0L)
    return when {
        elapsedMs < 86_400_000L -> colors.signalGreen
        elapsedMs < 7L * 86_400_000L -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> colors.signalAmber
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchVaultCard(
    stat: WatchDriftStats,
    relativeNowMs: Long,
    viewModel: OscillaViewModel,
    photoStatus: FacePhotoStatus,
    cacheVersion: Int,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPickPhotoClick: () -> Unit,
    onMeasureClick: () -> Unit
) {
    val watch = stat.watch
    val color = parseWatchColor(watch.colorHex, OscillaTheme.colors.isDark)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = onCardClick,
                onLongClick = onCardLongClick
            )
            .testTag("watch_card_${watch.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            WatchFaceHeroImage(
                watch = watch,
                watchImageStore = viewModel.watchImageStore,
                cacheVersion = cacheVersion,
                photoStatus = photoStatus,
                onPickPhotoClick = onPickPhotoClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(225.dp)
            )

            Spacer(modifier = Modifier.height(14.dp))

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
                    Column {
                        Text(
                            text = watch.brand.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = watch.model,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                stat.latestMeasurement?.let { latest ->
                    OffsetBadge(offsetMs = latest.offsetMs, showVerdict = false)
                }
            }

            if (!watch.caliberNotes.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = watch.caliberNotes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val lastMeasuredEpochMs = stat.latestMeasurement?.measuredAtEpochMs
                    val freshnessColor = lastMeasuredFreshnessColor(lastMeasuredEpochMs, relativeNowMs)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = freshnessColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = HorologyFormatter.formatLastMeasuredLabel(lastMeasuredEpochMs, relativeNowMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = freshnessColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Text(
                        text = stat.driftSecPerDay?.let {
                            "${HorologyFormatter.formatDriftRate(it)} (${HorologyFormatter.formatMonthlyDrift(stat.driftSecPerMonth ?: 0.0)})"
                        } ?: "${stat.measurementCount} reading${if (stat.measurementCount == 1) "" else "s"}",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onMeasureClick,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("measure_watch_btn_${watch.id}")
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Measure", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun WatchDetailScreen(
    watch: Watch,
    measurements: List<Measurement>,
    relativeNowMs: Long,
    viewModel: OscillaViewModel,
    photoStatus: FacePhotoStatus,
    cacheVersion: Int,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onMeasureNow: () -> Unit,
    onOpenTickRateLab: (() -> Unit)? = null
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val colors = OscillaTheme.colors
    val coroutineScope = rememberCoroutineScope()
    val detailListState = rememberLazyListState()
    LaunchedEffect(watch.id) {
        detailListState.scrollToItem(0)
    }
    val stats = remember(watch, measurements) { HorologyAnalytics.computeStats(watch, measurements) }
    val sortedMeasurements = remember(measurements) {
        measurements.sortedByDescending { it.measuredAtEpochMs }
    }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var isSharingGraph by remember { mutableStateOf(false) }
    val shareGraphChooserTitle = stringResource(R.string.graph_share_image_chooser)

    fun launchShareWatchGraph() {
        if (isSharingGraph || measurements.isEmpty()) return
        isSharingGraph = true
        coroutineScope.launch {
            try {
                val shareIntent = withContext(Dispatchers.Default) {
                    val bmp = DriftChartImageExporter.renderBitmap(
                        watches = listOf(watch),
                        measurements = measurements,
                        isDark = colors.isDark,
                        title = watch.displayName,
                        timeRangeLabel = "ALL"
                    )
                    try {
                        withContext(Dispatchers.IO) {
                            DriftChartImageExporter.createSharePngIntent(
                                context = context,
                                fileName = DriftChartImageExporter.defaultFileName(watch.displayName),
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
                isSharingGraph = false
            }
        }
    }

    // Zero-permission Android Photo Picker
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.setWatchFaceFromPhotoUri(watch.id, uri)
        }
    }

    val saveCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            val csv = CsvExporter.buildCsv(listOf(watch), measurements)
            CsvExporter.writeToUri(context, uri, csv).onSuccess {
                viewModel.showMessage("Exported ${measurements.size} readings for ${watch.displayName}")
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "CSV export failed.")
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = detailListState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("watch_detail_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back)
                            )
                        }
                        Column {
                            Text(
                                text = watch.brand.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = watch.model,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row {
                        IconButton(
                            onClick = onEdit,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("watch_detail_edit_button")
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.action_edit))
                        }
                        IconButton(
                            onClick = { showDeleteConfirm = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("watch_detail_delete_button")
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            // Watch Face Photo
            item {
                WatchFaceHeroImage(
                    watch = watch,
                    watchImageStore = viewModel.watchImageStore,
                    cacheVersion = cacheVersion,
                    photoStatus = photoStatus,
                    onPickPhotoClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(310.dp)
                )
            }

            // Direct Photo Upload Picker
            item {
                OutlinedButton(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = photoStatus !is FacePhotoStatus.Fetching,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("detail_pick_photo_btn")
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.watches_pick_photo),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            // Measure Now + Export Watch CSV
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onMeasureNow,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("detail_measure_now_btn")
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Measure Watch", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = {
                            saveCsvLauncher.launch(CsvExporter.defaultFileName(watch.displayName))
                        },
                        enabled = measurements.isNotEmpty(),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("detail_export_csv_btn")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("CSV", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Watch Reset Epoch Control
            item {
                val colors = OscillaTheme.colors
                if (watch.resetPendingAtMs != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.signalAmber.copy(alpha = if (colors.isDark) 0.16f else 0.11f),
                        border = BorderStroke(1.dp, colors.signalAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("watch_reset_pending_banner")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.RestartAlt,
                                contentDescription = null,
                                tint = colors.signalAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.watch_reset_pending_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.ink,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { viewModel.clearWatchResetPending(watch.id) },
                                modifier = Modifier.testTag("watch_reset_undo_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.watch_reset_undo),
                                    color = colors.signalAmber
                                )
                            }
                        }
                    }
                } else if (measurements.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { showResetConfirm = true },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("watch_log_reset_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.watch_reset_action),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            // Watch Specs & Drift Summary Sheet
            item {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("LATEST OFFSET", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = stats.latestMeasurement?.let { HorologyFormatter.formatOffsetSeconds(it.offsetMs) } ?: "—",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Medium,
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            Column {
                                Text("DRIFT / DAY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = stats.driftSecPerDay?.let { HorologyFormatter.formatDriftRate(it) } ?: "—",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Medium,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                if (stats.runCount > 1) {
                                    Text(
                                        text = "${stats.runCount} runs pooled",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            Column {
                                Text("EST. / MONTH", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = stats.driftSecPerMonth?.let { HorologyFormatter.formatMonthlyDrift(it) } ?: "—",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Medium,
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                        val trueSecPerWatchSec = stats.trueSecondsPerWatchSecond
                        val watchSecPerTrueSec = stats.watchSecondsPerTrueSecond
                        val colors = OscillaTheme.colors
                        if (trueSecPerWatchSec != null && watchSecPerTrueSec != null) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            colors = if (colors.isDark) {
                                                listOf(Color(0xFF1A2721), Color(0xFF141E19))
                                            } else {
                                                listOf(Color(0xFFDCE5D4), Color(0xFFCFD9C5))
                                            }
                                        )
                                    )
                                    .border(1.dp, colors.lcdBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "SECOND EQUIVALENCE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.lcdInk.copy(alpha = 0.68f),
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = buildAnnotatedString {
                                        append("1 second on this watch is equal to ")
                                        withStyle(
                                            SpanStyle(
                                                fontFamily = MonoFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.bezelBlue
                                            )
                                        ) {
                                            append(HorologyFormatter.formatSecondEquivalence(trueSecPerWatchSec))
                                        }
                                        append(" true seconds")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.lcdInk
                                )
                                Text(
                                    text = buildAnnotatedString {
                                        append("1 true second is equal to ")
                                        withStyle(
                                            SpanStyle(
                                                fontFamily = MonoFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.bezelBlue
                                            )
                                        ) {
                                            append(HorologyFormatter.formatSecondEquivalence(watchSecPerTrueSec))
                                        }
                                        append(" seconds on this watch")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.lcdInk
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val latest = stats.latestMeasurement
                        val freshnessColor = lastMeasuredFreshnessColor(latest?.measuredAtEpochMs, relativeNowMs)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "LAST MEASURED",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Schedule,
                                    contentDescription = null,
                                    tint = freshnessColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (latest != null) {
                                        "${HorologyFormatter.formatLastMeasuredLabel(latest.measuredAtEpochMs, relativeNowMs)} (${HorologyFormatter.formatShortDateTime(latest.measuredAtEpochMs)})"
                                    } else {
                                        HorologyFormatter.formatLastMeasuredLabel(null, relativeNowMs)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = freshnessColor
                                )
                            }
                        }
                        if (!watch.caliberNotes.isNullOrBlank()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(
                                text = watch.caliberNotes,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (onOpenTickRateLab != null) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onOpenTickRateLab)
                            .testTag("detail_tick_rate_lab_btn")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = OscillaTheme.colors.bezelBlue,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Tick Rate Lab",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = OscillaTheme.colors.signalAmber.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, OscillaTheme.colors.signalAmber.copy(alpha = 0.45f))
                                    ) {
                                        Text(
                                            text = "EXPERIMENTAL",
                                            fontFamily = MonoFontFamily,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.6.sp,
                                            color = OscillaTheme.colors.signalAmber,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Measure live tick interval & compare against drift history",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (measurements.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DRIFT GRAPH",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { launchShareWatchGraph() },
                            enabled = !isSharingGraph,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier
                                .height(36.dp)
                                .testTag("detail_share_graph_btn")
                        ) {
                            if (isSharingGraph) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 1.8.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.graph_share_image),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                item {
                    InteractiveDriftChart(
                        watches = listOf(watch),
                        measurements = measurements
                    )
                }

                item {
                    Text(
                        text = "HISTORY (${measurements.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                items(
                    items = sortedMeasurements,
                    key = { it.id }
                ) { m ->
                    MeasurementHistoryRow(
                        measurement = m,
                        watch = watch,
                        onDelete = { viewModel.deleteMeasurement(m.id) },
                        onToggleReset = { viewModel.toggleMeasurementResetBaseline(m) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(28.dp)) }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text(stringResource(R.string.watches_delete_confirm_title)) },
            text = { Text(stringResource(R.string.watches_delete_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteWatch(watch.id, onDeleted = onBack)
                    }
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text(stringResource(R.string.watch_reset_confirm_title)) },
            text = { Text(stringResource(R.string.watch_reset_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirm = false
                        viewModel.markWatchReset(watch.id)
                    }
                ) {
                    Text("Mark Reset")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
fun AddEditWatchDialog(
    existingWatch: Watch?,
    suggestedColorHex: String,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?
    ) -> Unit
) {
    var brand by remember(existingWatch) { mutableStateOf(existingWatch?.brand ?: "") }
    var model by remember(existingWatch) { mutableStateOf(existingWatch?.model ?: "") }
    var caliberNotes by remember(existingWatch) { mutableStateOf(existingWatch?.caliberNotes ?: "") }
    var ratedSpecText by remember(existingWatch) {
        mutableStateOf(existingWatch?.ratedSecPerMonth?.toInt()?.toString() ?: "15")
    }
    var selectedColor by remember(existingWatch) {
        mutableStateOf(existingWatch?.colorHex ?: suggestedColorHex)
    }

    val canSubmit = brand.trim().isNotEmpty() && model.trim().isNotEmpty() && !isSaving

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(
                text = if (existingWatch == null) "Add Watch" else "Edit Watch",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = brand,
                    onValueChange = { brand = it.take(60) },
                    label = { Text("Brand") },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("watch_brand_input")
                )

                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it.take(80) },
                    label = { Text("Model") },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("watch_model_input")
                )

                OutlinedTextField(
                    value = caliberNotes,
                    onValueChange = { caliberNotes = it.take(200) },
                    label = { Text("Notes (optional)") },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("watch_notes_input")
                )

                OutlinedTextField(
                    value = ratedSpecText,
                    onValueChange = { input ->
                        ratedSpecText = input.filter { it.isDigit() || it == '.' }.take(6)
                    },
                    label = { Text("Rated accuracy ± s/month (optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "GRAPH INK COLOR",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        WatchSeriesPalette.forEach { hex ->
                            val isSelected = selectedColor.equals(hex, ignoreCase = true)
                            val swatch = parseWatchColor(hex, OscillaTheme.colors.isDark)
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (isSelected) 2.5.dp else 0.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable { selectedColor = hex },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected color",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val ratedVal = ratedSpecText.toDoubleOrNull()?.takeIf { it in 0.0..300.0 }
                    onConfirm(
                        brand.trim(),
                        model.trim(),
                        caliberNotes.trim().takeIf { it.isNotEmpty() },
                        selectedColor,
                        ratedVal
                    )
                },
                enabled = canSubmit,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("confirm_save_watch_button")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(stringResource(R.string.action_save))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSaving,
                modifier = Modifier.height(48.dp)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
