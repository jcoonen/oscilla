package com.jeffcoonen.oscilla.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.camera.Camera2WatchController
import com.jeffcoonen.oscilla.camera.DetectorPhase
import com.jeffcoonen.oscilla.camera.FocusStatus
import com.jeffcoonen.oscilla.camera.OneHzCadenceLocker
import com.jeffcoonen.oscilla.camera.OpticalDiagnosticsLog
import com.jeffcoonen.oscilla.camera.OpticalLiveTelemetry
import com.jeffcoonen.oscilla.data.AtomicSyncSnapshot
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.LcdPolarityOption
import com.jeffcoonen.oscilla.data.WatchCaptureSettings
import com.jeffcoonen.oscilla.ui.components.OffsetBadge
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState
import kotlinx.coroutines.flow.StateFlow

private data class SavedMeasurementSummary(
    val watchId: String,
    val watchName: String,
    val watchDisplayedTime: String,
    val offsetMs: Long
)

@Composable
fun MeasureScreen(
    viewModel: OscillaViewModel,
    onAddWatchClick: () -> Unit,
    watchId: String? = null,
    openedFromDetail: Boolean = false,
    lastMeasuredLabel: String? = null,
    onBack: (() -> Unit)? = null,
    onOpenWatchDetail: ((String) -> Unit)? = null,
    onSelectNextWatch: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val selectedWatchId by viewModel.selectedMeasureWatchId.collectAsStateWithLifecycle()
    val atomicSync by viewModel.atomicSync.collectAsStateWithLifecycle()
    val isSyncingTime by viewModel.isSyncingTime.collectAsStateWithLifecycle()
    val lastAutoSaved by viewModel.lastAutoSaved.collectAsStateWithLifecycle()
    val pendingDraft by viewModel.pendingDraft.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSavingMutation.collectAsStateWithLifecycle()

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val activeWatchId = watchId ?: selectedWatchId
    val activeWatch = watches.firstOrNull { it.id == activeWatchId }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var isPaused by remember { mutableStateOf(false) }
    var pausedAfterMeasurement by remember { mutableStateOf(false) }
    var sessionSavedSummary by remember { mutableStateOf<SavedMeasurementSummary?>(null) }
    var torchEnabled by remember { mutableStateOf(false) }
    val initialCaptureSettings = remember(activeWatchId) {
        viewModel.getWatchCaptureSettings(activeWatchId)
    }
    var torchStrength by remember { mutableFloatStateOf(initialCaptureSettings.torchStrength) }
    var stabilizationEnabled by remember { mutableStateOf(initialCaptureSettings.stabilizationEnabled) }
    var zoomLinear by remember { mutableFloatStateOf(initialCaptureSettings.zoomLinear) }
    var sensitivity by remember { mutableFloatStateOf(initialCaptureSettings.sensitivity) }
    var lcdPolarity by remember { mutableStateOf(initialCaptureSettings.lcdPolarity) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    fun persistCaptureSettings(
        targetWatchId: String? = activeWatchId,
        zoom: Float = zoomLinear,
        sens: Float = sensitivity,
        polarity: LcdPolarityOption = lcdPolarity,
        stabilization: Boolean = stabilizationEnabled,
        torchStr: Float = torchStrength
    ) {
        viewModel.saveWatchCaptureSettings(
            watchId = targetWatchId,
            settings = WatchCaptureSettings(
                zoomLinear = zoom,
                sensitivity = sens,
                lcdPolarity = polarity,
                stabilizationEnabled = stabilization,
                torchStrength = torchStr
            )
        )
    }

    var liveTelemetry by remember {
        mutableStateOf(
            OpticalLiveTelemetry(
                phase = DetectorPhase.SCANNING,
                secondsDelta = 0f,
                anchorMotion = 0f,
                threshold = 0.032f,
                isSteady = false,
                livePreviewDigits = "",
                ticksLocked = 0
            )
        )
    }
    val deltaHistory = remember { mutableStateListOf<Float>() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var surfaceAvailable by remember { mutableStateOf(false) }
    var isCameraRunning by remember { mutableStateOf(false) }

    val isReviewDialogOpen = pendingDraft != null
    val shouldRunCamera = hasCameraPermission && watches.isNotEmpty() && !isReviewDialogOpen && !pausedAfterMeasurement
    val latestShouldRunCamera by rememberUpdatedState(shouldRunCamera)
    val latestIsReviewDialogOpen by rememberUpdatedState(isReviewDialogOpen)
    val latestIsCameraRunning by rememberUpdatedState(isCameraRunning)

    // Always-on native Camera2 optical second-change detector + 7-segment CV reader (zero AI)
    val camera2Controller = remember(context) {
        lateinit var ctrl: Camera2WatchController
        ctrl = Camera2WatchController(
            context = context,
            onTelemetry = { telemetry ->
                mainHandler.post {
                    if (!latestIsReviewDialogOpen) {
                        liveTelemetry = telemetry
                        if (deltaHistory.size >= 48) {
                            deltaHistory.removeAt(0)
                        }
                        deltaHistory.add(telemetry.secondsDelta)
                    }
                }
            },
            onAutomaticCapture = { capture ->
                mainHandler.post {
                    viewModel.onAutomaticCamera2Capture(
                        capture = capture,
                        onResumeCamera = { ctrl.resumeAfterCapture(1400L) }
                    )
                }
            },
            onError = { msg ->
                mainHandler.post {
                    cameraError = msg
                }
            }
        )
        ctrl
    }

    LaunchedEffect(activeWatchId) {
        if (activeWatchId != null) {
            viewModel.selectMeasureWatch(activeWatchId)
        }
        val savedSettings = viewModel.getWatchCaptureSettings(activeWatchId)
        zoomLinear = savedSettings.zoomLinear
        sensitivity = savedSettings.sensitivity
        lcdPolarity = savedSettings.lcdPolarity
        stabilizationEnabled = savedSettings.stabilizationEnabled
        torchStrength = savedSettings.torchStrength
        pausedAfterMeasurement = false
        isPaused = false
        sessionSavedSummary = null
        deltaHistory.clear()
        camera2Controller.setPaused(false)
        camera2Controller.resumeAfterCapture(300L)
    }

    var watchingSinceMs by remember { mutableStateOf<Long?>(null) }
    var watchingSecondsElapsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(liveTelemetry.phase, isPaused) {
        if (liveTelemetry.phase == DetectorPhase.WATCHING && !isPaused) {
            val start = watchingSinceMs ?: System.currentTimeMillis().also { watchingSinceMs = it }
            while (true) {
                watchingSecondsElapsed = ((System.currentTimeMillis() - start) / 1000L).toInt().coerceAtLeast(0)
                kotlinx.coroutines.delay(1000L)
            }
        } else {
            watchingSinceMs = null
            watchingSecondsElapsed = 0
        }
    }

    val rawGuidance = remember(liveTelemetry, isPaused, watchingSecondsElapsed) {
        MeasureGuidance.resolve(
            telemetry = liveTelemetry,
            isPaused = isPaused,
            watchingSecondsElapsed = watchingSecondsElapsed
        )
    }
    var guidance by remember { mutableStateOf(rawGuidance) }
    LaunchedEffect(rawGuidance) {
        if (rawGuidance.instruction == "Hold steadier" && guidance.instruction != "Hold steadier") {
            kotlinx.coroutines.delay(250L)
            guidance = rawGuidance
        } else {
            guidance = rawGuidance
        }
    }

    // Push tuning knobs into Camera2WatchController immediately
    LaunchedEffect(isPaused) { camera2Controller.setPaused(isPaused) }
    LaunchedEffect(sensitivity) { camera2Controller.setSensitivity(sensitivity) }
    LaunchedEffect(zoomLinear) { camera2Controller.setZoomLinear(zoomLinear) }
    LaunchedEffect(torchEnabled) { camera2Controller.setTorch(torchEnabled) }
    LaunchedEffect(torchStrength) { camera2Controller.setTorchStrength(torchStrength) }
    LaunchedEffect(lcdPolarity) { camera2Controller.setInvertLcd(lcdPolarity.forceInvert) }
    LaunchedEffect(stabilizationEnabled) { camera2Controller.setStabilizationEnabled(stabilizationEnabled) }

    LaunchedEffect(shouldRunCamera, surfaceAvailable, textureViewRef) {
        val tv = textureViewRef
        if (shouldRunCamera && surfaceAvailable && tv != null && tv.isAvailable) {
            if (!isCameraRunning) {
                cameraError = null
                camera2Controller.start(tv)
                isCameraRunning = true
            }
        } else if (isCameraRunning) {
            camera2Controller.stop()
            isCameraRunning = false
        }
    }

    // Lifecycle cleanup & automatic resume
    DisposableEffect(lifecycleOwner, hasCameraPermission, watches.isNotEmpty()) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    camera2Controller.stop()
                    isCameraRunning = false
                }
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.syncAtomicTimeIfStale()
                    val tv = textureViewRef
                    if (latestShouldRunCamera && !latestIsCameraRunning && tv != null && tv.isAvailable) {
                        cameraError = null
                        camera2Controller.start(tv)
                        isCameraRunning = true
                    }
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            isCameraRunning = false
            camera2Controller.release()
        }
    }

    if (onBack != null || watchId != null) {
        BackHandler(enabled = onBack != null) {
            onBack?.invoke()
        }
    }

    val colors = OscillaTheme.colors
    val cameraBg = Color(0xFF0E1115)
    val cameraHudFg = Color(0xFFF7F9FA)
    val cameraHudActiveFg = Color(0xFF161B20)

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        if (onBack != null || watchId != null) {
            val watchIndex = watches.indexOfFirst { it.id == activeWatchId }.coerceAtLeast(0)
            val subtitle = if (watches.isNotEmpty()) {
                "Watch ${watchIndex + 1} of ${watches.size}" +
                    if (!lastMeasuredLabel.isNullOrBlank()) " · $lastMeasuredLabel" else ""
            } else {
                lastMeasuredLabel.orEmpty()
            }
            val seriesColor = activeWatch?.let { parseWatchColor(it.colorHex, colors.isDark) } ?: colors.bezelBlue

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onBack?.invoke() },
                    enabled = onBack != null,
                    modifier = Modifier.testTag("measure_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }

                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(seriesColor)
                )

                Spacer(modifier = Modifier.width(8.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeWatch?.displayName ?: "Measure Watch",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = { activeWatchId?.let { onOpenWatchDetail?.invoke(it) } },
                    modifier = Modifier.testTag("measure_open_detail_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ShowChart,
                        contentDescription = "Watch info & graph",
                        tint = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            // Digital bezel pinstripe (cobalt blue + gold + crimson + hairline rule)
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
                        .width(14.dp)
                        .height(2.dp)
                        .background(colors.bezelRed)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            val measureScrollState = rememberScrollState()
            LaunchedEffect(activeWatchId) {
                measureScrollState.scrollTo(0)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .verticalScroll(measureScrollState)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Compact Live Atomic Reference Strip (frozen while confirmation dialog is open)
                CompactAtomicTimeStrip(
                    atomicEpochMsFlow = viewModel.liveAtomicEpochMs,
                    isFrozen = isReviewDialogOpen,
                    syncSnapshot = atomicSync,
                    isSyncing = isSyncingTime,
                    onResyncClick = { viewModel.syncAtomicTime() }
                )

                // Empty Vault Gate
                if (watchesState is UiState.Success && watches.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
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
                                text = stringResource(R.string.measure_no_watches_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.measure_no_watches_body),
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
                                    .testTag("measure_empty_add_watch_btn")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.measure_add_watch_cta))
                            }
                        }
                    }
                    return@Column
                }

                // Fallback Active Watch Selector Strip (only when launched without targeted watch flow)
                if (watchId == null && onBack == null && watches.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        watches.forEach { watch ->
                            val isSelected = watch.id == activeWatchId
                            val seriesColor = parseWatchColor(watch.colorHex, colors.isDark)
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.selectMeasureWatch(watch.id) },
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
                                            .background(seriesColor)
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    selectedContainerColor = seriesColor.copy(alpha = 0.14f),
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isSelected,
                                    borderColor = MaterialTheme.colorScheme.outline,
                                    selectedBorderColor = seriesColor
                                ),
                                modifier = Modifier.testTag("measure_select_watch_${watch.id}")
                            )
                        }
                    }
                }

            // Camera2 Permission Gate or Live Automatic Viewfinder
            if (!hasCameraPermission) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.measure_camera_permission_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.measure_camera_permission_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("grant_camera_permission_btn")
                        ) {
                            Text(stringResource(R.string.measure_grant_camera))
                        }
                    }
                }
            } else {
                // Always-On Live Viewfinder (no manual capture tap required)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(330.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(cameraBg)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                textureViewRef = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(
                                        surface: SurfaceTexture,
                                        width: Int,
                                        height: Int
                                    ) {
                                        surfaceAvailable = true
                                        if (latestShouldRunCamera && !latestIsCameraRunning) {
                                            cameraError = null
                                            camera2Controller.start(this@apply)
                                            isCameraRunning = true
                                        }
                                    }

                                    override fun onSurfaceTextureSizeChanged(
                                        surface: SurfaceTexture,
                                        width: Int,
                                        height: Int
                                    ) {
                                        camera2Controller.onTextureSizeChanged(this@apply)
                                    }

                                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                        surfaceAvailable = false
                                        camera2Controller.stop()
                                        isCameraRunning = false
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                                }
                            }
                        }
                    )

                    // Tap-to-focus visual ring state (fades cleanly after focus settles)
                    var focusTapNorm by remember { mutableStateOf<Offset?>(null) }
                    var focusTapToken by remember { mutableStateOf(0L) }
                    LaunchedEffect(focusTapToken) {
                        if (focusTapToken > 0L) {
                            kotlinx.coroutines.delay(2200L)
                            if (liveTelemetry.focusStatus != FocusStatus.FOCUSING &&
                                liveTelemetry.focusStatus != FocusStatus.TOO_CLOSE
                            ) {
                                focusTapNorm = null
                            }
                        }
                    }

                    // Precision Optical Reticle Overlay + Tap-to-Focus gesture layer
                    OpticalReticleOverlay(
                        phase = liveTelemetry.phase,
                        focusTapNorm = focusTapNorm,
                        focusStatus = liveTelemetry.focusStatus,
                        detectedSecondsRoi = liveTelemetry.detectedSecondsRoi,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(isPaused) {
                                detectTapGestures { offset ->
                                    if (!isPaused && size.width > 0 && size.height > 0) {
                                        val nx = (offset.x / size.width.toFloat()).coerceIn(0.05f, 0.95f)
                                        val ny = (offset.y / size.height.toFloat()).coerceIn(0.05f, 0.95f)
                                        focusTapNorm = Offset(nx, ny)
                                        focusTapToken = System.currentTimeMillis()
                                        camera2Controller.tapToFocus(nx, ny)
                                    }
                                }
                            }
                            .testTag("camera_tap_to_focus_surface")
                    )

                    // Top HUD Row: Action guidance pill + Macro / AF lock chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ActionGuidancePill(
                            guidance = guidance,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        Spacer(modifier = Modifier.width(6.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (liveTelemetry.isMacroActive) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = colors.panelSurface.copy(alpha = 0.94f),
                                    border = BorderStroke(1.dp, colors.bezelBlue.copy(alpha = 0.60f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { camera2Controller.setMacroMode(false) }
                                        .testTag("macro_active_pill")
                                ) {
                                    Text(
                                        text = "MACRO ×",
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.bezelBlue,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            if (liveTelemetry.focusStatus == FocusStatus.LOCKED) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = colors.panelSurface.copy(alpha = 0.94f),
                                    border = BorderStroke(1.dp, colors.signalGreen.copy(alpha = 0.65f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable {
                                            focusTapNorm = null
                                            camera2Controller.resetAutofocus()
                                        }
                                        .testTag("af_status_pill")
                                ) {
                                    Text(
                                        text = "AF LOCK ×",
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.signalGreen,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Bottom HUD Row: Actionable hint + Macro / Pause / Torch
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(cameraBg.copy(alpha = 0.72f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = guidance.detailHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = cameraHudFg,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (liveTelemetry.hasMacroLens) {
                                IconButton(
                                    onClick = { camera2Controller.setMacroMode(!liveTelemetry.isMacroActive) },
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = if (liveTelemetry.isMacroActive) cameraHudFg else cameraHudFg.copy(alpha = 0.16f),
                                        contentColor = if (liveTelemetry.isMacroActive) cameraHudActiveFg else cameraHudFg
                                    ),
                                    modifier = Modifier
                                        .size(44.dp)
                                        .testTag("camera_macro_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CenterFocusStrong,
                                        contentDescription = if (liveTelemetry.isMacroActive) "Disable macro focus" else "Enable macro focus"
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    if (isPaused) {
                                        pausedAfterMeasurement = false
                                        isPaused = false
                                    } else {
                                        pausedAfterMeasurement = false
                                        isPaused = true
                                    }
                                },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = cameraHudFg.copy(alpha = 0.16f),
                                    contentColor = cameraHudFg
                                ),
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("camera_pause_resume_btn")
                            ) {
                                Icon(
                                    imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = stringResource(R.string.measure_pause_desc)
                                )
                            }

                            IconButton(
                                onClick = { torchEnabled = !torchEnabled },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (torchEnabled) cameraHudFg else cameraHudFg.copy(alpha = 0.16f),
                                    contentColor = if (torchEnabled) cameraHudActiveFg else cameraHudFg
                                ),
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("camera_torch_btn")
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                                    contentDescription = stringResource(R.string.measure_torch_desc)
                                )
                            }
                        }
                    }

                    if (isPaused && cameraError == null) {
                        val resumeMeasureSameWatch = {
                            pausedAfterMeasurement = false
                            isPaused = false
                            sessionSavedSummary = null
                            deltaHistory.clear()
                            camera2Controller.setPaused(false)
                            camera2Controller.resumeAfterCapture(300L)
                        }
                        val summary = sessionSavedSummary
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(cameraBg.copy(alpha = 0.62f))
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.panelSurface.copy(alpha = 0.97f),
                                border = BorderStroke(1.dp, colors.rule),
                                modifier = Modifier.widthIn(max = 360.dp)
                            ) {
                                if (pausedAfterMeasurement && summary != null) {
                                    val nextWatch = MeasureGuidance.resolveNextWatch(watches, activeWatchId)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(rememberScrollState())
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = colors.signalGreen,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "SAVED · ${summary.watchName}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.signalGreen,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Text(
                                                text = summary.watchDisplayedTime,
                                                fontFamily = MonoFontFamily,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.ink
                                            )
                                            OffsetBadge(offsetMs = summary.offsetMs, showVerdict = false)
                                        }

                                        Spacer(modifier = Modifier.height(2.dp))

                                        if (openedFromDetail) {
                                            Button(
                                                onClick = { onOpenWatchDetail?.invoke(activeWatchId ?: "") },
                                                shape = RoundedCornerShape(6.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(44.dp)
                                            ) {
                                                Text(
                                                    text = "View Watch & Graph",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (nextWatch != null) {
                                                    OutlinedButton(
                                                        onClick = { onSelectNextWatch?.invoke(nextWatch.id) },
                                                        shape = RoundedCornerShape(6.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(40.dp)
                                                    ) {
                                                        Text(
                                                            text = "Next: ${nextWatch.model}",
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    OutlinedButton(
                                                        onClick = resumeMeasureSameWatch,
                                                        shape = RoundedCornerShape(6.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(40.dp)
                                                            .testTag("measure_again_button")
                                                    ) {
                                                        Text(
                                                            text = "Measure Again",
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                } else {
                                                    OutlinedButton(
                                                        onClick = resumeMeasureSameWatch,
                                                        shape = RoundedCornerShape(6.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(40.dp)
                                                            .testTag("measure_again_button")
                                                    ) {
                                                        Text(
                                                            text = "Measure Again",
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    if (onBack != null) {
                                                        OutlinedButton(
                                                            onClick = onBack,
                                                            shape = RoundedCornerShape(6.dp),
                                                            contentPadding = PaddingValues(horizontal = 8.dp),
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .height(40.dp)
                                                        ) {
                                                            Text(
                                                                text = "Back to List",
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            if (nextWatch != null) {
                                                Button(
                                                    onClick = { onSelectNextWatch?.invoke(nextWatch.id) },
                                                    shape = RoundedCornerShape(6.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(44.dp)
                                                ) {
                                                    Text(
                                                        text = "Next: ${nextWatch.displayName}",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            } else if (onBack != null) {
                                                Button(
                                                    onClick = onBack,
                                                    shape = RoundedCornerShape(6.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(44.dp)
                                                ) {
                                                    Text(
                                                        text = "Done — Back to Watches",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            } else {
                                                Button(
                                                    onClick = resumeMeasureSameWatch,
                                                    shape = RoundedCornerShape(6.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(44.dp)
                                                ) {
                                                    Text(
                                                        text = "Measure Again",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = { activeWatchId?.let { onOpenWatchDetail?.invoke(it) } },
                                                    shape = RoundedCornerShape(6.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(40.dp)
                                                ) {
                                                    Text(
                                                        text = "Watch Info & Graph",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                OutlinedButton(
                                                    onClick = resumeMeasureSameWatch,
                                                    shape = RoundedCornerShape(6.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(40.dp)
                                                        .testTag("measure_again_button")
                                                ) {
                                                    Text(
                                                        text = "Measure Again",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }

                                            if (nextWatch != null && onBack != null) {
                                                TextButton(
                                                    onClick = onBack,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                    modifier = Modifier.height(34.dp)
                                                ) {
                                                    Text("Back to Watch List")
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = "PAUSED",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.ink
                                        )
                                        Button(
                                            onClick = {
                                                pausedAfterMeasurement = false
                                                isPaused = false
                                            },
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("measure_again_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Resume Measuring")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    cameraError?.let { err ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(cameraBg.copy(alpha = 0.86f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cameraHudFg,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    }
                }

                // Real-time Second Pulse Oscilloscope
                OpticalDeltaStrip(
                    history = deltaHistory,
                    threshold = liveTelemetry.threshold,
                    isSteady = liveTelemetry.isSteady,
                    phase = liveTelemetry.phase
                )

                // Last Hands-Free Auto-Saved Confirmation Stamp
                if (!pausedAfterMeasurement) {
                    lastAutoSaved?.let { saved ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, colors.signalGreen.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = colors.signalGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "RECORDED · ${saved.watchName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.signalGreen,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Watch ${saved.watchDisplayedTime} · ${saved.ocrSource}",
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                OffsetBadge(offsetMs = saved.offsetMs, showVerdict = false)
                            }
                        }
                    }
                }

                // Compact Camera Controls (Zoom always visible, secondary options expandable)
                var showMoreOptions by remember { mutableStateOf(false) }
                val currentCaptureSettings = WatchCaptureSettings(
                    zoomLinear = zoomLinear,
                    sensitivity = sensitivity,
                    lcdPolarity = lcdPolarity,
                    stabilizationEnabled = stabilizationEnabled,
                    torchStrength = torchStrength
                )
                val moreOptionsSummary = currentCaptureSettings.moreOptionsSummary()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Zoom (primary framing control)
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.measure_zoom),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${(100 + zoomLinear * 300).toInt()}%",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Slider(
                                value = zoomLinear,
                                onValueChange = { zoomLinear = it },
                                onValueChangeFinished = { persistCaptureSettings() },
                                valueRange = WatchCaptureSettings.MIN_ZOOM_LINEAR..WatchCaptureSettings.MAX_ZOOM_LINEAR,
                                modifier = Modifier.testTag("measure_zoom_slider")
                            )
                        }

                        AnimatedVisibility(
                            visible = torchEnabled && liveTelemetry.supportsTorchStrength,
                            enter = expandVertically(),
                            exit = shrinkVertically()
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Torch Brightness",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "${(torchStrength * 100).toInt()}%",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Slider(
                                    value = torchStrength,
                                    onValueChange = { torchStrength = it },
                                    onValueChangeFinished = { persistCaptureSettings() },
                                    valueRange = WatchCaptureSettings.MIN_TORCH_STRENGTH..WatchCaptureSettings.MAX_TORCH_STRENGTH,
                                    modifier = Modifier.testTag("measure_torch_strength_slider")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showMoreOptions = !showMoreOptions }
                                .padding(vertical = 4.dp)
                                .testTag("measure_more_options_toggle"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "More Options",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (moreOptionsSummary != null) {
                                    Text(
                                        text = moreOptionsSummary,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("measure_more_options_summary")
                                    )
                                }
                                Icon(
                                    imageVector = if (showMoreOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (showMoreOptions) "Collapse options" else "Expand options",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = showMoreOptions,
                            enter = expandVertically(),
                            exit = shrinkVertically()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                // Display Polarity selector
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "DISPLAY TYPE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        LcdPolarityOption.entries.forEach { option ->
                                            FilterChip(
                                                selected = lcdPolarity == option,
                                                onClick = {
                                                    lcdPolarity = option
                                                    persistCaptureSettings(polarity = option)
                                                },
                                                shape = RoundedCornerShape(8.dp),
                                                label = {
                                                    Text(
                                                        text = option.label,
                                                        style = MaterialTheme.typography.labelMedium
                                                    )
                                                },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                                                ),
                                                modifier = Modifier.testTag("lcd_polarity_${option.name.lowercase()}")
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                // Image stabilization switch
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Image stabilization",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (stabilizationEnabled) {
                                                "Reduces hand shake while locking"
                                            } else {
                                                "Off"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Switch(
                                        checked = stabilizationEnabled,
                                        onCheckedChange = {
                                            stabilizationEnabled = it
                                            persistCaptureSettings(stabilization = it)
                                        },
                                        modifier = Modifier.testTag("measure_stabilization_switch")
                                    )
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                // Detection Sensitivity
                                Column {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.measure_sensitivity),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "${(sensitivity * 100).toInt()}%",
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Slider(
                                        value = sensitivity,
                                        onValueChange = { sensitivity = it },
                                        onValueChangeFinished = { persistCaptureSettings() },
                                        valueRange = WatchCaptureSettings.MIN_SENSITIVITY..WatchCaptureSettings.MAX_SENSITIVITY,
                                        modifier = Modifier.testTag("measure_sensitivity_slider")
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Strict (ignores glare)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "High (faint / inverted LCD)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                if (!currentCaptureSettings.isDefault()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        TextButton(
                                            onClick = {
                                                val defaults = WatchCaptureSettings.DEFAULT
                                                zoomLinear = defaults.zoomLinear
                                                sensitivity = defaults.sensitivity
                                                lcdPolarity = defaults.lcdPolarity
                                                stabilizationEnabled = defaults.stabilizationEnabled
                                                torchStrength = defaults.torchStrength
                                                persistCaptureSettings(
                                                    zoom = defaults.zoomLinear,
                                                    sens = defaults.sensitivity,
                                                    polarity = defaults.lcdPolarity,
                                                    stabilization = defaults.stabilizationEnabled,
                                                    torchStr = defaults.torchStrength
                                                )
                                            },
                                            modifier = Modifier.testTag("measure_reset_watch_defaults_btn")
                                        ) {
                                            Text(
                                                text = "Reset watch defaults",
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                // Copy on-device optical & OCR diagnostics log
                                OutlinedButton(
                                    onClick = {
                                        val report = OpticalDiagnosticsLog.formatReport()
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("Oscilla Diagnostics", report))
                                        viewModel.showMessage("Diagnostic log copied to clipboard")
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("copy_diagnostics_log_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Copy Diagnostic Log",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
        }
    }

    // Timing-Locked Verification & Fast Manual Entry Dialog
    val draft = pendingDraft
    if (draft != null) {
        MeasurementReviewDialog(
            draft = draft,
            watch = activeWatch,
            isSaving = isSaving,
            onSetMinuteSecond = { m, s -> viewModel.setDraftMinuteSecond(m, s) },
            onClearTime = { viewModel.clearDraftTime() },
            onAdjustHours = { dh -> viewModel.adjustDraftHours(dh) },
            onAdjustSeconds = { delta -> viewModel.adjustDraftSeconds(delta) },
            onNotesChange = { notes -> viewModel.updateDraftNotes(notes) },
            onResetBaselineChange = { isReset -> viewModel.setDraftResetBaseline(isReset) },
            onSave = {
                val snapshotDraft = draft
                persistCaptureSettings(targetWatchId = snapshotDraft.watchId)
                val summaryWatch = watches.firstOrNull { it.id == snapshotDraft.watchId } ?: activeWatch
                sessionSavedSummary = SavedMeasurementSummary(
                    watchId = snapshotDraft.watchId,
                    watchName = summaryWatch?.displayName ?: "Watch",
                    watchDisplayedTime = snapshotDraft.watchDisplayedTime,
                    offsetMs = snapshotDraft.offsetMs
                )
                viewModel.savePendingMeasurement(
                    onSaved = {
                        pausedAfterMeasurement = true
                        isPaused = true
                        camera2Controller.setPaused(true)
                    }
                )
            },
            onDiscard = {
                viewModel.dismissDraft()
                camera2Controller.resumeAfterCapture(1000L)
            }
        )
    }
}

@Composable
private fun CompactAtomicTimeStrip(
    atomicEpochMsFlow: StateFlow<Long>,
    isFrozen: Boolean,
    syncSnapshot: AtomicSyncSnapshot,
    isSyncing: Boolean,
    onResyncClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val atomicEpochMs = if (!isFrozen) {
        val current by atomicEpochMsFlow.collectAsStateWithLifecycle()
        current
    } else {
        remember { atomicEpochMsFlow.value }
    }
    val colors = OscillaTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (syncSnapshot.synced) colors.signalGreen else colors.signalAmber)
                    )
                    Text(
                        text = "ATOMIC",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.slate,
                        letterSpacing = 1.2.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.lcdBg)
                        .border(1.dp, colors.lcdBorder, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = HorologyFormatter.formatAtomicClockHms(atomicEpochMs),
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = colors.lcdInk
                        )
                        Text(
                            text = HorologyFormatter.formatAtomicClockMillis(atomicEpochMs),
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            color = colors.bezelBlue,
                            modifier = Modifier.padding(start = 1.dp, bottom = 1.dp)
                        )
                    }
                }
            }

            IconButton(
                onClick = onResyncClick,
                enabled = !isSyncing,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("resync_atomic_button")
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 1.8.dp,
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = stringResource(R.string.atomic_sync_retry),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionGuidancePill(
    guidance: MeasureGuidanceState,
    modifier: Modifier = Modifier
) {
    val colors = OscillaTheme.colors
    val toneColor = when (guidance.tone) {
        GuidanceTone.NEUTRAL -> colors.slate
        GuidanceTone.POSITIVE -> colors.signalGreen
        GuidanceTone.ACTIVE -> colors.bezelBlue
        GuidanceTone.CAUTION -> colors.signalAmber
        GuidanceTone.WARNING -> colors.bezelRed
    }
    val borderColor = if (guidance.tone == GuidanceTone.CAUTION || guidance.tone == GuidanceTone.WARNING) {
        toneColor.copy(alpha = 0.65f)
    } else {
        colors.rule
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(4.dp),
        color = colors.panelSurface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(toneColor)
            )
            Text(
                text = guidance.instruction,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (guidance.showProgressDots) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (step in 1..guidance.totalSteps) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (step <= guidance.progressSteps) toneColor else colors.rule)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OpticalReticleOverlay(
    phase: DetectorPhase,
    focusTapNorm: Offset? = null,
    focusStatus: FocusStatus = FocusStatus.CONTINUOUS,
    detectedSecondsRoi: OneHzCadenceLocker.NormalizedRoi? = null,
    modifier: Modifier = Modifier
) {
    val colors = OscillaTheme.colors
    val frameColor = when (phase) {
        DetectorPhase.WATCHING -> colors.signalGreen
        DetectorPhase.CADENCE_LOCKING -> colors.bezelBlue
        DetectorPhase.CAPTURING -> colors.signalGreen
        DetectorPhase.SCANNING -> Color(0xFFF7F9FA)
        DetectorPhase.COOLDOWN -> colors.bezelBlue
        DetectorPhase.PAUSED -> colors.bezelRed
    }
    Canvas(modifier = modifier) {
        val left = size.width * Camera2WatchController.RETICLE_LEFT
        val top = size.height * Camera2WatchController.RETICLE_TOP
        val boxW = size.width * (Camera2WatchController.RETICLE_RIGHT - Camera2WatchController.RETICLE_LEFT)
        val boxH = size.height * (Camera2WatchController.RETICLE_BOTTOM - Camera2WatchController.RETICLE_TOP)

        // Outer watch LCD alignment frame (exact match to Camera2WatchController crop!)
        drawRoundRect(
            color = frameColor.copy(alpha = 0.90f),
            topLeft = Offset(left, top),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(6f, 6f),
            style = Stroke(width = 2.6f)
        )

        // Highlight auto-discovered seconds region directly inside the reticle
        if (detectedSecondsRoi != null) {
            val secLeft = left + detectedSecondsRoi.left.coerceIn(0f, 1f) * boxW
            val secTop = top + detectedSecondsRoi.top.coerceIn(0f, 1f) * boxH
            val secW = ((detectedSecondsRoi.right - detectedSecondsRoi.left).coerceIn(0.05f, 1f)) * boxW
            val secH = ((detectedSecondsRoi.bottom - detectedSecondsRoi.top).coerceIn(0.05f, 1f)) * boxH
            drawRoundRect(
                color = colors.signalGreen.copy(alpha = 0.85f),
                topLeft = Offset(secLeft, secTop),
                size = Size(secW, secH),
                cornerRadius = CornerRadius(4f, 4f),
                style = Stroke(
                    width = 2.2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )
            )
        }

        // Tap-to-focus horological bracket reticle
        if (focusTapNorm != null) {
            val fx = focusTapNorm.x * size.width
            val fy = focusTapNorm.y * size.height
            val half = 28.dp.toPx()
            val corner = 11.dp.toPx()
            val ringColor = when (focusStatus) {
                FocusStatus.LOCKED -> colors.signalGreen
                FocusStatus.TOO_CLOSE -> colors.bezelRed
                else -> colors.signalAmber
            }
            val strokeW = 2.4.dp.toPx()
            // Top-left corner
            drawLine(ringColor, Offset(fx - half, fy - half), Offset(fx - half + corner, fy - half), strokeW)
            drawLine(ringColor, Offset(fx - half, fy - half), Offset(fx - half, fy - half + corner), strokeW)
            // Top-right corner
            drawLine(ringColor, Offset(fx + half, fy - half), Offset(fx + half - corner, fy - half), strokeW)
            drawLine(ringColor, Offset(fx + half, fy - half), Offset(fx + half, fy - half + corner), strokeW)
            // Bottom-left corner
            drawLine(ringColor, Offset(fx - half, fy + half), Offset(fx - half + corner, fy + half), strokeW)
            drawLine(ringColor, Offset(fx - half, fy + half), Offset(fx - half, fy + half - corner), strokeW)
            // Bottom-right corner
            drawLine(ringColor, Offset(fx + half, fy + half), Offset(fx + half - corner, fy + half), strokeW)
            drawLine(ringColor, Offset(fx + half, fy + half), Offset(fx + half, fy + half - corner), strokeW)
            // Center precision dot
            drawCircle(color = ringColor, radius = 2.5.dp.toPx(), center = Offset(fx, fy))
        }
    }
}

@Composable
private fun OpticalDeltaStrip(
    history: List<Float>,
    threshold: Float,
    isSteady: Boolean,
    phase: DetectorPhase
) {
    val colors = OscillaTheme.colors
    val (pulseStatusText, isMotionWarning) = MeasureGuidance.resolvePulseStatus(isSteady, phase)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SECOND PULSE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = pulseStatusText,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isMotionWarning) colors.bezelRed else MaterialTheme.colorScheme.secondary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.lcdBg.copy(alpha = 0.65f))
                    .border(1.dp, colors.lcdBorder.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    val maxScale = maxOf(threshold * 1.8f, 0.06f)
                    val threshY = size.height * (1f - (threshold / maxScale).coerceIn(0.05f, 0.95f))

                    // Dashed trigger threshold line
                    drawLine(
                        color = colors.bezelRed.copy(alpha = 0.72f),
                        start = Offset(0f, threshY),
                        end = Offset(size.width, threshY),
                        strokeWidth = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )

                    if (history.size >= 2) {
                        val stepX = size.width / (history.size - 1).coerceAtLeast(1)
                        val path = Path()
                        history.forEachIndexed { idx, value ->
                            val x = idx * stepX
                            val y = size.height * (1f - (value / maxScale).coerceIn(0f, 1f))
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = colors.lcdInk,
                            style = Stroke(width = 2.4f)
                        )
                    }
                }
            }
        }
    }
}
