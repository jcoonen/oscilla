package com.jeffcoonen.oscilla.ui

import android.Manifest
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.jeffcoonen.oscilla.camera.CaptureMode
import com.jeffcoonen.oscilla.camera.DetectorPhase
import com.jeffcoonen.oscilla.camera.FocusStatus
import com.jeffcoonen.oscilla.camera.HistoricalComparisonVerdict
import com.jeffcoonen.oscilla.camera.OneHzCadenceLocker
import com.jeffcoonen.oscilla.camera.OpticalLiveTelemetry
import com.jeffcoonen.oscilla.camera.TickRateAnalysis
import com.jeffcoonen.oscilla.camera.TickRatePhase
import com.jeffcoonen.oscilla.camera.TickRateSnapshot
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class LabLcdPolarityOption(val label: String, val forceInvert: Boolean?) {
    AUTO("Auto", null),
    LIGHT("Light", false),
    DARK("Dark", true)
}

@Composable
fun TickRateLabScreen(
    viewModel: OscillaViewModel,
    watchId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val stats by viewModel.watchDriftStats.collectAsStateWithLifecycle()

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val watch = watches.firstOrNull { it.id == watchId }
    val watchStat = stats.firstOrNull { it.watch.id == watchId }
    val historicalDriftSecPerDay = watchStat?.driftSecPerDay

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
    var torchEnabled by remember { mutableStateOf(false) }
    var torchStrength by remember { mutableFloatStateOf(0.25f) }
    var zoomLinear by remember { mutableFloatStateOf(0.30f) }
    var sensitivity by remember { mutableFloatStateOf(0.65f) }
    var lcdPolarity by remember { mutableStateOf(LabLcdPolarityOption.AUTO) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var showPhysicsInfo by remember { mutableStateOf(false) }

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
    var tickSnapshot by remember {
        mutableStateOf(
            TickRateSnapshot(
                phase = TickRatePhase.ACQUIRING_LOCK,
                detectedSecondsRoi = null,
                lockProgressTicks = 0,
                elapsedSeconds = 0.0,
                acceptedTicks = 0,
                droppedTicks = 0,
                measuredFps = 0f,
                analysis = null
            )
        )
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    val camera2Controller = remember(context) {
        Camera2WatchController(
            context = context,
            onTelemetry = { telemetry ->
                mainHandler.post { liveTelemetry = telemetry }
            },
            onAutomaticCapture = { },
            onError = { msg ->
                mainHandler.post { cameraError = msg }
            },
            onTickRateUpdate = { snap ->
                mainHandler.post { tickSnapshot = snap }
            }
        ).apply {
            setCaptureMode(CaptureMode.CONTINUOUS_TICK_RATE)
        }
    }

    LaunchedEffect(historicalDriftSecPerDay) {
        camera2Controller.setHistoricalDriftSecPerDay(historicalDriftSecPerDay)
    }
    LaunchedEffect(isPaused) { camera2Controller.setPaused(isPaused) }
    LaunchedEffect(sensitivity) { camera2Controller.setSensitivity(sensitivity) }
    LaunchedEffect(zoomLinear) { camera2Controller.setZoomLinear(zoomLinear) }
    LaunchedEffect(torchEnabled) { camera2Controller.setTorch(torchEnabled) }
    LaunchedEffect(torchStrength) { camera2Controller.setTorchStrength(torchStrength) }
    LaunchedEffect(lcdPolarity) { camera2Controller.setInvertLcd(lcdPolarity.forceInvert) }

    DisposableEffect(lifecycleOwner, hasCameraPermission) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> camera2Controller.stop()
                Lifecycle.Event.ON_RESUME -> {
                    val tv = textureViewRef
                    if (hasCameraPermission && tv != null && tv.isAvailable) {
                        cameraError = null
                        camera2Controller.start(tv)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            camera2Controller.release()
        }
    }

    val colors = OscillaTheme.colors
    val cameraBg = Color(0xFF0E1115)
    val cameraHudFg = Color(0xFFF7F9FA)
    val cameraHudActiveFg = Color(0xFF161B20)

    Column(modifier = modifier.fillMaxSize()) {
        // Focused Top Header
        val seriesColor = watch?.let { parseWatchColor(it.colorHex, colors.isDark) } ?: colors.bezelBlue
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("tick_rate_back_button")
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = watch?.displayName ?: "Tick Rate Lab",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.signalAmber.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, colors.signalAmber.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "EXPERIMENTAL",
                            fontFamily = MonoFontFamily,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.signalAmber,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = "TICK RATE LAB · LIVE SECOND INTERVAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = {
                    isPaused = false
                    camera2Controller.setPaused(false)
                    camera2Controller.resetTickRateExperiment()
                    tickSnapshot = TickRateSnapshot(
                        phase = TickRatePhase.ACQUIRING_LOCK,
                        detectedSecondsRoi = null,
                        lockProgressTicks = 0,
                        elapsedSeconds = 0.0,
                        acceptedTicks = 0,
                        droppedTicks = 0,
                        measuredFps = tickSnapshot.measuredFps,
                        analysis = null
                    )
                },
                modifier = Modifier.testTag("tick_rate_reset_btn")
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = "Reset experiment",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // Digital bezel pinstripe
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
        ) {
            Box(modifier = Modifier.width(64.dp).height(2.dp).background(colors.bezelBlue))
            Box(modifier = Modifier.width(22.dp).height(2.dp).background(colors.bezelGold))
            Box(modifier = Modifier.width(14.dp).height(2.dp).background(colors.bezelRed))
            Box(modifier = Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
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
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Grant camera access to continuously time each tick on the watch display.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text(stringResource(R.string.measure_grant_camera))
                            }
                        }
                    }
                    return@Column
                }

                // Compact Live Viewfinder (215.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(215.dp)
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
                                        cameraError = null
                                        camera2Controller.start(this@apply)
                                    }

                                    override fun onSurfaceTextureSizeChanged(
                                        surface: SurfaceTexture,
                                        width: Int,
                                        height: Int
                                    ) {
                                        camera2Controller.onTextureSizeChanged(this@apply)
                                    }

                                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                        camera2Controller.stop()
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                                }
                            }
                        }
                    )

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

                    LabReticleCanvas(
                        focusTapNorm = focusTapNorm,
                        focusStatus = liveTelemetry.focusStatus,
                        detectedSecondsRoi = tickSnapshot.detectedSecondsRoi ?: liveTelemetry.detectedSecondsRoi,
                        isTracking = tickSnapshot.phase == TickRatePhase.TRACKING,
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
                    )

                    // Top HUD: Status Pill + Macro / AF Lock badges
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val (pillDot, pillText) = when {
                            isPaused -> colors.bezelRed to "Paused"
                            liveTelemetry.focusStatus == FocusStatus.TOO_CLOSE -> colors.bezelRed to "Move slightly back"
                            !liveTelemetry.isSteady -> colors.signalAmber to "Hold steadier"
                            tickSnapshot.phase == TickRatePhase.TRACKING ->
                                colors.signalGreen to "Tracking · ${tickSnapshot.acceptedTicks} ticks (${tickSnapshot.elapsedSeconds.toInt()}s)"
                            else -> colors.bezelBlue to "Hold still — finding seconds"
                        }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = colors.panelSurface.copy(alpha = 0.94f),
                            border = BorderStroke(1.dp, colors.rule)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(pillDot)
                                )
                                Text(
                                    text = pillText,
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.ink
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (liveTelemetry.isMacroActive) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = colors.panelSurface.copy(alpha = 0.94f),
                                    border = BorderStroke(1.dp, colors.bezelBlue.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { camera2Controller.setMacroMode(false) }
                                ) {
                                    Text(
                                        text = "MACRO ×",
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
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
                                ) {
                                    Text(
                                        text = "AF LOCK ×",
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
                                        color = colors.signalGreen,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Bottom Viewfinder Bar: Macro, Pause, Torch
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(cameraBg.copy(alpha = 0.72f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (tickSnapshot.measuredFps > 0f) {
                                "Prop phone steady · ${String.format(Locale.US, "%.0f", tickSnapshot.measuredFps)} fps · Tap to focus"
                            } else {
                                "Prop phone steady · Tap display to focus"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = cameraHudFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (liveTelemetry.hasMacroLens) {
                                IconButton(
                                    onClick = { camera2Controller.setMacroMode(!liveTelemetry.isMacroActive) },
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = if (liveTelemetry.isMacroActive) cameraHudFg else cameraHudFg.copy(alpha = 0.16f),
                                        contentColor = if (liveTelemetry.isMacroActive) cameraHudActiveFg else cameraHudFg
                                    ),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CenterFocusStrong,
                                        contentDescription = "Toggle macro",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { isPaused = !isPaused },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = cameraHudFg.copy(alpha = 0.16f),
                                    contentColor = cameraHudFg
                                ),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (isPaused) "Resume" else "Pause",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { torchEnabled = !torchEnabled },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (torchEnabled) cameraHudFg else cameraHudFg.copy(alpha = 0.16f),
                                    contentColor = if (torchEnabled) cameraHudActiveFg else cameraHudFg
                                ),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                                    contentDescription = "Toggle flashlight",
                                    modifier = Modifier.size(18.dp)
                                )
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
                                modifier = Modifier.padding(20.dp)
                            )
                        }
                    }
                }

                // Live Tick Rate Readout & Historical Comparison Card
                val analysis = tickSnapshot.analysis
                TickRateReadoutCard(
                    snapshot = tickSnapshot,
                    analysis = analysis,
                    historicalDriftSecPerDay = historicalDriftSecPerDay,
                    historicalTrueSecPerWatchSec = watchStat?.trueSecondsPerWatchSecond
                )

                // Live Tick Deviation Trend Graph
                if (analysis != null && analysis.observations.size >= 3) {
                    TickDeviationChartCard(analysis = analysis)
                }

                // Camera Controls + Physics Explanation Card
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
                                valueRange = 0f..1f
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
                                    valueRange = 0.05f..1.0f
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "DISPLAY TYPE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LabLcdPolarityOption.entries.forEach { option ->
                                    FilterChip(
                                        selected = lcdPolarity == option,
                                        onClick = { lcdPolarity = option },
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
                                        )
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showPhysicsInfo = !showPhysicsInfo }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Why is there a ± margin?",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Icon(
                                imageVector = if (showPhysicsInfo) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(
                            visible = showPhysicsInfo,
                            enter = expandVertically(),
                            exit = shrinkVertically()
                        ) {
                            Text(
                                text = "A quartz watch drifting +0.5 s/day differs from 1.000000 s by only ~5.8 microseconds per tick, while a 60 fps camera has 16.7 ms frames and LCD segments take ~1–3 ms to switch. Sub-frame interpolation fits hundreds of consecutive ticks so uncertainty drops as T^(-3/2): ~±15 s/day at 15 s, ~±2–3 s/day at 60 s, and ~±0.4 s/day at 3 minutes. Above ~1 minute, accuracy is bounded by your phone's own quartz crystal (~5–20 ppm, or ±0.4–1.7 s/day).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun TickRateReadoutCard(
    snapshot: TickRateSnapshot,
    analysis: TickRateAnalysis?,
    historicalDriftSecPerDay: Double?,
    historicalTrueSecPerWatchSec: Double?
) {
    val colors = OscillaTheme.colors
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LIVE TICK RATE ESTIMATE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (snapshot.measuredFps > 0f) {
                    Text(
                        text = "${String.format(Locale.US, "%.0f", snapshot.measuredFps)} fps",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            if (analysis == null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.lcdBg,
                    border = BorderStroke(1.dp, colors.lcdBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (snapshot.phase == TickRatePhase.ACQUIRING_LOCK) {
                                "Finding seconds digit (${snapshot.lockProgressTicks.coerceIn(0, 3)}/3 ticks)…"
                            } else {
                                "Collecting first ticks (${snapshot.acceptedTicks}/3)…"
                            },
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.lcdInk
                        )
                        Text(
                            text = "Tip: Prop your phone steady on a mug or stand — longer runs dramatically tighten the ± margin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.lcdInk.copy(alpha = 0.72f)
                        )
                    }
                }
            } else {
                // Recessed LCD Readout
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.lcdBg,
                    border = BorderStroke(1.dp, colors.lcdBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val driftSign = if (analysis.impliedDriftSecPerDay >= 0.0) "+" else "-"
                        val ppmSign = if (analysis.impliedPpm >= 0.0) "+" else "-"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%s%.2f ± %.2f s/day",
                                    driftSign,
                                    abs(analysis.impliedDriftSecPerDay),
                                    analysis.driftMargin95SecPerDay
                                ),
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 20.sp,
                                color = colors.lcdInk
                            )
                            Text(
                                text = String.format(Locale.US, "%s%.1f ppm", ppmSign, abs(analysis.impliedPpm)),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.bezelBlue
                            )
                        }

                        Text(
                            text = String.format(
                                Locale.US,
                                "Tick period: %.3f ± %.3f ms (%.6f Hz)",
                                analysis.periodMs,
                                analysis.periodStdErrMs,
                                analysis.tickRateHz
                            ),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.lcdInk.copy(alpha = 0.78f)
                        )

                        HorizontalDivider(color = colors.lcdBorder.copy(alpha = 0.5f))

                        Text(
                            text = "1 watch s = ${HorologyFormatter.formatSecondEquivalence(analysis.trueSecondsPerWatchSecond)} true s",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.lcdInk
                        )
                        Text(
                            text = "1 true s = ${HorologyFormatter.formatSecondEquivalence(analysis.watchSecondsPerTrueSecond)} watch s",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.lcdInk
                        )

                        Text(
                            text = buildString {
                                append("${analysis.tickCount} ticks · ${String.format(Locale.US, "%.0f", analysis.spanSeconds)}s")
                                append(" · ${String.format(Locale.US, "%.1f", analysis.rmsJitterMs)} ms jitter")
                                if (snapshot.droppedTicks > 0) {
                                    append(" · ${snapshot.droppedTicks} skipped")
                                }
                            },
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.lcdInk.copy(alpha = 0.65f)
                        )
                    }
                }

                // Comparison vs Watch History
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val (badgeLabel, badgeColor, explanation) = when (analysis.comparisonVerdict) {
                    HistoricalComparisonVerdict.NO_HISTORICAL_DATA -> Triple(
                        "NO HISTORY YET",
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        "Record 2+ accuracy measurements over time to compare."
                    )
                    HistoricalComparisonVerdict.CONVERGING -> Triple(
                        "CONVERGING",
                        colors.bezelBlue,
                        "Keep holding steady — margin narrows rapidly after 30–60s."
                    )
                    HistoricalComparisonVerdict.MATCHES_HISTORICAL -> Triple(
                        "MATCHES HISTORY",
                        colors.signalGreen,
                        "Measured tick rate agrees with historical drift within 95% confidence."
                    )
                    HistoricalComparisonVerdict.DIVERGES_FROM_HISTORICAL -> {
                        val delta = analysis.deltaFromHistoricalSecPerDay ?: 0.0
                        val sign = if (delta >= 0.0) "+" else "-"
                        Triple(
                            "DIVERGES ($sign${String.format(Locale.US, "%.1f", abs(delta))} s/d)",
                            colors.signalAmber,
                            "Outside 95% margin vs history — keep steady longer or check temperature/crystal drift."
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "VS DRIFT HISTORY",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = badgeColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = badgeLabel,
                            fontFamily = MonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LIVE TICK RATE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = HorologyFormatter.formatDriftRate(analysis.impliedDriftSecPerDay),
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "1s = ${HorologyFormatter.formatSecondEquivalence(analysis.trueSecondsPerWatchSecond)}s",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SAVED HISTORY",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = historicalDriftSecPerDay?.let { HorologyFormatter.formatDriftRate(it) } ?: "Need 2+ pts",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (historicalTrueSecPerWatchSec != null) {
                            Text(
                                text = "1s = ${HorologyFormatter.formatSecondEquivalence(historicalTrueSecPerWatchSec)}s",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TickDeviationChartCard(analysis: TickRateAnalysis) {
    val colors = OscillaTheme.colors
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "TICK TIMING DEVIATION (ms)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "— Fitted",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.bezelBlue
                    )
                    if (analysis.historicalDriftSecPerDay != null) {
                        Text(
                            text = "--- History",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalGreen
                        )
                    }
                }
            }

            val lcdTop = if (colors.isDark) Color(0xFF1A2721) else Color(0xFFDCE5D4)
            val lcdBottom = if (colors.isDark) Color(0xFF131D18) else Color(0xFFCFD9C5)
            val lcdInnerBezel = if (colors.isDark) Color(0x40050907) else Color(0x24101812)
            val lcdShadow = if (colors.isDark) Color(0x45040806) else Color(0x36141D16)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(Brush.verticalGradient(listOf(lcdTop, lcdBottom)))
                    .border(1.5.dp, colors.lcdBorder, RoundedCornerShape(4.dp))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Brush.verticalGradient(listOf(lcdInnerBezel, Color.Transparent)))
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .padding(10.dp)
                ) {
                    val obs = analysis.observations
                    if (obs.size < 2) return@Canvas
                    val firstK = obs.first().tickIndex
                    val lastK = obs.last().tickIndex
                    val maxK = max(1, lastK - firstK).toFloat()

                    val fitSlopeMsPerTick = analysis.periodMs - 1000.0
                    val histSlopeMsPerTick = analysis.historicalDriftSecPerDay?.let { d ->
                        -(d / 86_400.0) * 1000.0 // negative deviation = watch arrives earlier when fast
                    }

                    var minY = -8.0
                    var maxY = 8.0
                    for (o in obs) {
                        minY = min(minY, o.deviationFromNominalMs)
                        maxY = max(maxY, o.deviationFromNominalMs)
                    }
                    val padY = max(3.0, (maxY - minY) * 0.16)
                    val yLow = (minY - padY).toFloat()
                    val yHigh = (maxY + padY).toFloat()
                    val ySpan = (yHigh - yLow).coerceAtLeast(1f)

                    fun mapX(kRel: Float): Float = (kRel / maxK).coerceIn(0f, 1f) * size.width
                    fun mapY(ms: Float): Float = size.height * (1f - ((ms - yLow) / ySpan).coerceIn(0f, 1f))

                    // Faint LCD horizontal dashed guide
                    val gridDash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)
                    for (step in listOf(0.25f, 0.75f)) {
                        drawLine(
                            color = colors.lcdInk.copy(alpha = 0.12f),
                            start = Offset(0f, size.height * step),
                            end = Offset(size.width, size.height * step),
                            strokeWidth = 1f,
                            pathEffect = gridDash
                        )
                    }

                    // Nominal 0.000 ms horizontal baseline
                    val zeroY = mapY(0f)
                    drawLine(
                        color = colors.lcdInk.copy(alpha = 0.34f),
                        start = Offset(0f, zeroY),
                        end = Offset(size.width, zeroY),
                        strokeWidth = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )

                    val shadowShift = Offset(2f, 2.8f)

                    // Historical expected drift line
                    if (histSlopeMsPerTick != null) {
                        val endHistY = mapY((histSlopeMsPerTick * maxK).toFloat())
                        drawLine(
                            color = lcdShadow,
                            start = Offset(shadowShift.x, zeroY + shadowShift.y),
                            end = Offset(size.width + shadowShift.x, endHistY + shadowShift.y),
                            strokeWidth = 2.4f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                        )
                        drawLine(
                            color = colors.signalGreen.copy(alpha = 0.88f),
                            start = Offset(0f, zeroY),
                            end = Offset(size.width, endHistY),
                            strokeWidth = 2.4f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                        )
                    }

                    // Fitted OLS trend line
                    val endFitY = mapY((fitSlopeMsPerTick * maxK).toFloat())
                    drawLine(
                        color = lcdShadow,
                        start = Offset(shadowShift.x, zeroY + shadowShift.y),
                        end = Offset(size.width + shadowShift.x, endFitY + shadowShift.y),
                        strokeWidth = 3f
                    )
                    drawLine(
                        color = colors.bezelBlue,
                        start = Offset(0f, zeroY),
                        end = Offset(size.width, endFitY),
                        strokeWidth = 3f
                    )

                    // Observed LCD square tick pixels with subtle drop shadow
                    for (o in obs) {
                        val x = mapX((o.tickIndex - firstK).toFloat())
                        val y = mapY(o.deviationFromNominalMs.toFloat())
                        drawRect(
                            color = lcdShadow,
                            topLeft = Offset(x - 3f + shadowShift.x, y - 3f + shadowShift.y),
                            size = Size(6f, 6f)
                        )
                        drawRect(
                            color = colors.lcdInk.copy(alpha = 0.88f),
                            topLeft = Offset(x - 3f, y - 3f),
                            size = Size(6f, 6f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LabReticleCanvas(
    focusTapNorm: Offset?,
    focusStatus: FocusStatus,
    detectedSecondsRoi: OneHzCadenceLocker.NormalizedRoi?,
    isTracking: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = OscillaTheme.colors
    val frameColor = if (isTracking) colors.signalGreen else Color(0xFFF7F9FA)
    Canvas(modifier = modifier) {
        val left = size.width * Camera2WatchController.RETICLE_LEFT
        val top = size.height * Camera2WatchController.RETICLE_TOP
        val boxW = size.width * (Camera2WatchController.RETICLE_RIGHT - Camera2WatchController.RETICLE_LEFT)
        val boxH = size.height * (Camera2WatchController.RETICLE_BOTTOM - Camera2WatchController.RETICLE_TOP)

        drawRoundRect(
            color = frameColor.copy(alpha = 0.90f),
            topLeft = Offset(left, top),
            size = Size(boxW, boxH),
            cornerRadius = CornerRadius(6f, 6f),
            style = Stroke(width = 2.4f)
        )

        if (detectedSecondsRoi != null) {
            val secLeft = left + detectedSecondsRoi.left.coerceIn(0f, 1f) * boxW
            val secTop = top + detectedSecondsRoi.top.coerceIn(0f, 1f) * boxH
            val secW = ((detectedSecondsRoi.right - detectedSecondsRoi.left).coerceIn(0.05f, 1f)) * boxW
            val secH = ((detectedSecondsRoi.bottom - detectedSecondsRoi.top).coerceIn(0.05f, 1f)) * boxH
            drawRoundRect(
                color = colors.signalGreen.copy(alpha = 0.90f),
                topLeft = Offset(secLeft, secTop),
                size = Size(secW, secH),
                cornerRadius = CornerRadius(4f, 4f),
                style = Stroke(
                    width = 2.2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )
            )
        }

        if (focusTapNorm != null) {
            val fx = focusTapNorm.x * size.width
            val fy = focusTapNorm.y * size.height
            val half = 24.dp.toPx()
            val corner = 9.dp.toPx()
            val ringColor = when (focusStatus) {
                FocusStatus.LOCKED -> colors.signalGreen
                FocusStatus.TOO_CLOSE -> colors.bezelRed
                else -> colors.signalAmber
            }
            val strokeW = 2.2.dp.toPx()
            drawLine(ringColor, Offset(fx - half, fy - half), Offset(fx - half + corner, fy - half), strokeW)
            drawLine(ringColor, Offset(fx - half, fy - half), Offset(fx - half, fy - half + corner), strokeW)
            drawLine(ringColor, Offset(fx + half, fy - half), Offset(fx + half - corner, fy - half), strokeW)
            drawLine(ringColor, Offset(fx + half, fy - half), Offset(fx + half, fy - half + corner), strokeW)
            drawLine(ringColor, Offset(fx - half, fy + half), Offset(fx - half + corner, fy + half), strokeW)
            drawLine(ringColor, Offset(fx - half, fy + half), Offset(fx - half, fy + half - corner), strokeW)
            drawLine(ringColor, Offset(fx + half, fy + half), Offset(fx + half - corner, fy + half), strokeW)
            drawLine(ringColor, Offset(fx + half, fy + half), Offset(fx + half, fy + half - corner), strokeW)
            drawCircle(color = ringColor, radius = 2.2.dp.toPx(), center = Offset(fx, fy))
        }
    }
}
