package com.jeffcoonen.oscilla.ui.components

import android.graphics.Bitmap
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.AtomicSyncSnapshot
import com.jeffcoonen.oscilla.data.HorologyAnalytics
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.OffsetSeverity
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.data.WatchImageStore
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.parseWatchColor
import com.jeffcoonen.oscilla.viewmodel.FacePhotoStatus
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

@Composable
fun AtomicClockBanner(
    atomicEpochMs: Long,
    syncSnapshot: AtomicSyncSnapshot,
    isSyncing: Boolean,
    onResyncClick: () -> Unit,
    modifier: Modifier = Modifier,
    showWatchSettingHelpers: Boolean = false
) {
    val context = LocalContext.current
    val is24Hour = DateFormat.is24HourFormat(context)
    val clockParts = HorologyFormatter.formatAtomicClockParts(atomicEpochMs, is24Hour)
    val subSecondFrac = (((atomicEpochMs % 1000L) + 1000L) % 1000L) / 1000f
    val colors = OscillaTheme.colors

    val outerBezelShape = CutCornerShape(10.dp)
    val faceplateShape = CutCornerShape(8.dp)
    val lcdShape = CutCornerShape(5.dp)

    val outerBezelBrush = if (colors.isDark) {
        Brush.verticalGradient(listOf(Color(0xFF252A32), Color(0xFF161A20)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFFF3F6F9), Color(0xFFC8D1DA)))
    }
    val outerBezelBorderColor = if (colors.isDark) Color(0xFF363E4A) else Color(0xFFA7B2BE)

    val faceplateBrush = if (colors.isDark) {
        Brush.verticalGradient(listOf(Color(0xFF15191F), Color(0xFF11151B)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFFD8DDE2), Color(0xFFC2C9D0)))
    }
    val faceplateRingColor = if (colors.isDark) colors.bezelBlue else Color(0xFF282E35)
    val faceplateBrandInk = if (colors.isDark) Color(0xFFECEFF4) else Color(0xFF181D23)
    val faceplateAccentInk = if (colors.isDark) colors.bezelGold else Color(0xFF343E49)
    val faceplateFooterInk = if (colors.isDark) Color(0xFFA2ACB8) else Color(0xFF343E49)
    val syncBtnBorder = if (colors.isDark) colors.bezelRed else colors.bezelBlue
    val syncBtnBg = syncBtnBorder.copy(alpha = if (colors.isDark) 0.14f else 0.09f)
    val syncBtnInk = if (colors.isDark) Color(0xFFECEFF4) else colors.bezelBlue

    val lcdTop = if (colors.isDark) Color(0xFF1A2721) else Color(0xFFDCE5D4)
    val lcdBottom = if (colors.isDark) Color(0xFF131D18) else Color(0xFFCFD9C5)
    val lcdFrameBorder = if (colors.isDark) colors.lcdBorder else Color(0xFF4B534D)
    val lcdShadowColor = if (colors.isDark) Color(0x45040806) else Color(0x22141D16)
    val lcdInnerBezel = if (colors.isDark) Color(0x40050907) else Color(0x24101812)

    // Outer watch case bezel
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerBezelShape)
            .background(outerBezelBrush)
            .border(1.dp, outerBezelBorderColor, outerBezelShape)
            .padding(5.dp)
    ) {
        // Chamfered faceplate with octagonal perimeter pinstripe
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(faceplateShape)
                .background(faceplateBrush)
                .border(1.5.dp, faceplateRingColor, faceplateShape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Top silkscreen row: brand title left, instrument tag + crimson accent right
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.app_name).uppercase(Locale.US),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 2.0.sp,
                        color = faceplateBrandInk,
                        maxLines = 1
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.atomic_time_label),
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                            letterSpacing = 1.1.sp,
                            color = faceplateAccentInk,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .width(10.dp)
                                .height(3.dp)
                                .background(colors.bezelRed)
                        )
                    }
                }

                // Recessed LCD readout glass well
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(lcdShape)
                        .background(Brush.verticalGradient(listOf(lcdTop, lcdBottom)))
                        .border(1.5.dp, lcdFrameBorder, lcdShape)
                ) {
                    // Subtle top inner bezel shadow
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(lcdInnerBezel)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            // Top-left PM LCD indicator (only shown in 12H mode during afternoon)
                            if (!clockParts.is24Hour && clockParts.isPm) {
                                Text(
                                    text = "PM",
                                    style = TextStyle(
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        letterSpacing = 0.6.sp,
                                        color = colors.lcdInk.copy(alpha = 0.90f),
                                        shadow = Shadow(
                                            color = lcdShadowColor,
                                            offset = Offset(1.2f, 1.8f),
                                            blurRadius = 1f
                                        )
                                    ),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(top = 1.dp)
                                )
                            }

                            // Centered chonky 7-segment numerals
                            val readableTime = if (clockParts.is24Hour) {
                                clockParts.hms.trim()
                            } else {
                                "${clockParts.hms.trim()} ${if (clockParts.isPm) "PM" else "AM"}"
                            }
                            SevenSegmentClockDisplay(
                                hms = clockParts.hms,
                                accessibleTime = readableTime,
                                activeColor = colors.lcdInk,
                                ghostColor = colors.lcdInk.copy(alpha = if (colors.isDark) 0.06f else 0.045f),
                                shadowColor = lcdShadowColor,
                                isDark = colors.isDark,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, bottom = 1.dp)
                            )
                        }

                        if (showWatchSettingHelpers) {
                            Spacer(modifier = Modifier.height(6.dp))
                            // 10-segment LCD sub-second bar for visual sync cadence
                            val totalSegments = 10
                            val activeSegments = ((subSecondFrac * totalSegments).toInt() + 1)
                                .coerceIn(1, totalSegments)
                            val activeBarColor = when {
                                subSecondFrac < 0.14f -> colors.signalGreen
                                subSecondFrac >= 0.80f -> colors.signalAmber
                                else -> colors.bezelBlue
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                for (seg in 0 until totalSegments) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(3.dp)
                                            .clip(RoundedCornerShape(1.dp))
                                            .background(
                                                if (seg < activeSegments) {
                                                    activeBarColor
                                                } else {
                                                    colors.lcdInk.copy(alpha = if (colors.isDark) 0.09f else 0.10f)
                                                }
                                            )
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom silkscreen footer: NTP status dot + source left, framed SYNC micro-button right
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (syncSnapshot.synced) colors.signalGreen else colors.signalAmber)
                        )
                        Text(
                            text = if (isSyncing) {
                                stringResource(R.string.atomic_syncing)
                            } else if (syncSnapshot.synced) {
                                stringResource(R.string.atomic_synced_fmt, syncSnapshot.source, syncSnapshot.rttMs)
                            } else {
                                stringResource(R.string.atomic_fallback_device)
                            },
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = faceplateFooterInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(3.dp),
                        color = syncBtnBg,
                        border = BorderStroke(1.dp, syncBtnBorder),
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .clickable(
                                enabled = !isSyncing,
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.atomic_sync_retry),
                                onClick = onResyncClick
                            )
                            .testTag("resync_atomic_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.6.dp,
                                    color = syncBtnInk
                                )
                            } else {
                                Text(
                                    text = "SYNC",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 10.sp,
                                    letterSpacing = 0.8.sp,
                                    color = syncBtnInk
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun OffsetBadge(
    offsetMs: Long,
    modifier: Modifier = Modifier,
    showVerdict: Boolean = true
) {
    val colors = OscillaTheme.colors
    val accent = when (HorologyFormatter.classifyOffsetSeverity(offsetMs)) {
        OffsetSeverity.GOOD -> colors.signalGreen
        OffsetSeverity.MODERATE -> colors.signalAmber
        OffsetSeverity.LARGE -> colors.bezelRed
    }
    val text = buildString {
        append(HorologyFormatter.formatOffsetSeconds(offsetMs))
        if (showVerdict) {
            append("  ")
            append(HorologyFormatter.formatOffsetVerdict(offsetMs))
        }
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(4.dp),
        color = accent.copy(alpha = if (colors.isDark) 0.16f else 0.09f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (colors.isDark) 0.45f else 0.35f))
    ) {
        Text(
            text = text,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            color = accent,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun WatchFaceHeroImage(
    watch: Watch,
    watchImageStore: WatchImageStore,
    cacheVersion: Int,
    photoStatus: FacePhotoStatus,
    onPickPhotoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(watch.id, cacheVersion) {
        mutableStateOf(watchImageStore.getCachedBitmap(watch.id))
    }

    LaunchedEffect(watch.id, watch.faceImageUpdatedAtMs, cacheVersion) {
        bitmap = watchImageStore.getCachedBitmap(watch.id) ?: watchImageStore.loadLocalBitmap(watch.id)
    }
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }

    val seriesColor = parseWatchColor(watch.colorHex, OscillaTheme.colors.isDark)

    // Neutral chassis backing so transparent watch photos sit naturally on the card
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "${watch.displayName} watch face",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                contentScale = ContentScale.Fit
            )
        } else if (photoStatus !is FacePhotoStatus.Fetching && photoStatus !is FacePhotoStatus.Error) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Watch,
                        contentDescription = null,
                        tint = seriesColor.copy(alpha = 0.8f),
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = watch.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onPickPhotoClick,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("pick_photo_btn_${watch.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Add Photo",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }

        when (photoStatus) {
            is FacePhotoStatus.Fetching -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.90f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Loading watch photo…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            is FacePhotoStatus.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(18.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = photoStatus.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onPickPhotoClick,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(
                                Icons.Default.PhotoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.watches_pick_photo))
                        }
                    }
                }
            }

            FacePhotoStatus.Idle -> Unit
        }
    }
}

data class InspectedPoint(
    val watch: Watch,
    val measurement: Measurement
)

/**
 * Multi-watch comparative accuracy chart styled like fine archival graph paper:
 * X-axis = Date/Time, Y-axis = Measured Offset (+/- seconds vs atomic reference 0.000s).
 */
@Composable
fun InteractiveDriftChart(
    watches: List<Watch>,
    measurements: List<Measurement>,
    modifier: Modifier = Modifier
) {
    val watchById = remember(watches) { watches.associateBy { it.id } }
    val grouped = remember(watches, measurements) {
        val visibleIds = watches.map { it.id }.toSet()
        measurements
            .filter { it.watchId in visibleIds }
            .sortedBy { it.measuredAtEpochMs }
            .groupBy { it.watchId }
    }
    val allPoints = remember(grouped) { grouped.values.flatten().sortedBy { it.measuredAtEpochMs } }

    var inspected by remember(allPoints) { mutableStateOf<InspectedPoint?>(null) }

    if (allPoints.isEmpty()) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .height(220.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(24.dp)) {
                Text(
                    text = stringResource(R.string.graph_empty_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val minTime = allPoints.first().measuredAtEpochMs
    val maxTime = allPoints.last().measuredAtEpochMs
    val rawSpan = maxTime - minTime
    val timePad = if (rawSpan == 0L) 3_600_000L else (rawSpan * 0.06).toLong().coerceAtLeast(1000L)
    val xMin = minTime - timePad
    val xMax = maxTime + timePad
    val xSpan = (xMax - xMin).coerceAtLeast(1L)

    val rawMinY = min(0.0, allPoints.minOf { it.offsetSeconds })
    val rawMaxY = max(0.0, allPoints.maxOf { it.offsetSeconds })
    val yAmplitude = max(rawMaxY - rawMinY, 1.0)
    val yMin = rawMinY - yAmplitude * 0.16
    val yMax = rawMaxY + yAmplitude * 0.16
    val ySpan = (yMax - yMin).coerceAtLeast(0.2)

    val colors = OscillaTheme.colors
    val lcdTop = if (colors.isDark) Color(0xFF1A2721) else Color(0xFFDCE5D4)
    val lcdBottom = if (colors.isDark) Color(0xFF131D18) else Color(0xFFCFD9C5)
    val lcdWellMid = if (colors.isDark) Color(0xFF16221C) else Color(0xFFD5DFCA)
    val lcdAxisColor = colors.lcdInk.copy(alpha = 0.72f)
    val lcdGridColor = colors.lcdInk.copy(alpha = 0.14f)
    val lcdZeroLineColor = colors.lcdInk.copy(alpha = 0.38f)
    val lcdDropShadowColor = if (colors.isDark) Color(0x45040806) else Color(0x36141D16)
    val lcdInnerBezel = if (colors.isDark) Color(0x40050907) else Color(0x24101812)
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainer

    var plottedHits by remember { mutableStateOf<List<Pair<Offset, InspectedPoint>>>(emptyList()) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = surfaceBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            val activeInspect = inspected
            if (activeInspect != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(parseWatchColor(activeInspect.watch.colorHex, colors.isDark))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = activeInspect.watch.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (activeInspect.measurement.isResetBaseline) {
                                    Text(
                                        text = "RESET",
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 9.sp,
                                        color = colors.signalAmber
                                    )
                                }
                            }
                            Text(
                                text = HorologyFormatter.formatShortDateTime(activeInspect.measurement.measuredAtEpochMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OffsetBadge(offsetMs = activeInspect.measurement.offsetMs, showVerdict = true)
                }
                Spacer(modifier = Modifier.height(10.dp))
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "OFFSET (+/- SEC) VS DATE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "0.000s dashed · tap dot",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Recessed Digital LCD Graph Well
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(Brush.verticalGradient(listOf(lcdTop, lcdBottom)))
                    .border(1.5.dp, colors.lcdBorder, RoundedCornerShape(4.dp))
            ) {
                // Top & left inner bezel shadows for recessed glass depth
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(lcdInnerBezel, Color.Transparent)
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(236.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(lcdInnerBezel, Color.Transparent)
                            )
                        )
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(236.dp)
                        .padding(start = 8.dp, end = 10.dp, top = 10.dp, bottom = 8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(50.dp)
                            .fillMaxSize()
                            .padding(top = 6.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End
                    ) {
                        val topLabel = String.format(Locale.US, "%+.1fs", yMax)
                        val midVal = (yMax + yMin) / 2.0
                        val midLabel = String.format(Locale.US, "%+.1fs", midVal)
                        val botLabel = String.format(Locale.US, "%+.1fs", yMin)
                        Text(topLabel, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = lcdAxisColor)
                        Text(midLabel, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = lcdAxisColor)
                        Text(botLabel, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = lcdAxisColor)
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .pointerInput(plottedHits) {
                                    detectTapGestures { tapOffset ->
                                        val nearest = plottedHits.minByOrNull { (pos, _) ->
                                            hypot(pos.x - tapOffset.x, pos.y - tapOffset.y)
                                        }
                                        if (nearest != null &&
                                            hypot(nearest.first.x - tapOffset.x, nearest.first.y - tapOffset.y) < 72f
                                        ) {
                                            inspected = nearest.second
                                        } else {
                                            inspected = null
                                        }
                                    }
                                }
                        ) {
                            val padH = 12f
                            val padV = 14f
                            val plotW = (size.width - padH * 2).coerceAtLeast(1f)
                            val plotH = (size.height - padV * 2).coerceAtLeast(1f)
                            val shadowShift = Offset(2.5f, 3.5f)

                            fun toX(epochMs: Long): Float {
                                val frac = (epochMs - xMin).toDouble() / xSpan.toDouble()
                                return (padH + frac * plotW).toFloat()
                            }

                            fun toY(offsetSec: Double): Float {
                                val frac = (yMax - offsetSec) / ySpan
                                return (padV + frac * plotH).toFloat()
                            }

                            // LCD horizontal dashed lines & dot-matrix intersection pips
                            val gridDash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)
                            for (i in 0..4) {
                                val y = padV + plotH * (i / 4f)
                                drawLine(
                                    color = lcdGridColor,
                                    start = Offset(padH, y),
                                    end = Offset(size.width - padH, y),
                                    strokeWidth = 1f,
                                    pathEffect = gridDash
                                )
                                for (j in 0..3) {
                                    val x = padH + plotW * (j / 3f)
                                    drawRect(
                                        color = colors.lcdInk.copy(alpha = 0.20f),
                                        topLeft = Offset(x - 1.25f, y - 1.25f),
                                        size = Size(2.5f, 2.5f)
                                    )
                                }
                            }

                            // Vertical hairline guides
                            for (i in 0..3) {
                                val x = padH + plotW * (i / 3f)
                                drawLine(
                                    color = lcdGridColor.copy(alpha = 0.45f),
                                    start = Offset(x, padV),
                                    end = Offset(x, size.height - padV),
                                    strokeWidth = 1f,
                                    pathEffect = gridDash
                                )
                            }

                            // Atomic Zero Reference Line (0.000 s)
                            val zeroY = toY(0.0).coerceIn(padV, size.height - padV)
                            drawLine(
                                color = lcdZeroLineColor,
                                start = Offset(padH, zeroY),
                                end = Offset(size.width - padH, zeroY),
                                strokeWidth = 1.8f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
                            )

                            val hits = mutableListOf<Pair<Offset, InspectedPoint>>()

                            for ((watchId, series) in grouped) {
                                val watch = watchById[watchId] ?: continue
                                val color = parseWatchColor(watch.colorHex, colors.isDark)
                                val runs = HorologyAnalytics.splitIntoRuns(series)

                                runs.forEachIndexed { runIndex, run ->
                                    if (run.size >= 2) {
                                        val path = Path()
                                        val shadowPath = Path()
                                        run.forEachIndexed { index, m ->
                                            val px = toX(m.measuredAtEpochMs)
                                            val py = toY(m.offsetSeconds)
                                            if (index == 0) {
                                                path.moveTo(px, py)
                                                shadowPath.moveTo(px + shadowShift.x, py + shadowShift.y)
                                            } else {
                                                path.lineTo(px, py)
                                                shadowPath.lineTo(px + shadowShift.x, py + shadowShift.y)
                                            }
                                        }
                                        // LCD segment drop shadow (or soft backlit glow in dark mode)
                                        drawPath(
                                            path = shadowPath,
                                            color = lcdDropShadowColor,
                                            style = Stroke(
                                                width = 4.0f,
                                                cap = StrokeCap.Square,
                                                join = StrokeJoin.Miter
                                            )
                                        )
                                        if (colors.isDark) {
                                            drawPath(
                                                path = path,
                                                color = color.copy(alpha = 0.22f),
                                                style = Stroke(
                                                    width = 7.5f,
                                                    cap = StrokeCap.Square,
                                                    join = StrokeJoin.Miter
                                                )
                                            )
                                        }
                                        drawPath(
                                            path = path,
                                            color = color,
                                            style = Stroke(
                                                width = 3.6f,
                                                cap = StrokeCap.Square,
                                                join = StrokeJoin.Miter
                                            )
                                        )
                                    }

                                    run.forEachIndexed { ptIndex, m ->
                                        val pt = Offset(toX(m.measuredAtEpochMs), toY(m.offsetSeconds))
                                        hits.add(pt to InspectedPoint(watch, m))
                                        val isSelected = inspected?.measurement?.id == m.id
                                        val isResetMarker = runIndex > 0 && ptIndex == 0 && m.isResetBaseline

                                        if (isResetMarker) {
                                            drawLine(
                                                color = colors.signalAmber.copy(alpha = 0.60f),
                                                start = Offset(pt.x, padV),
                                                end = Offset(pt.x, size.height - padV),
                                                strokeWidth = 1.4f,
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f), 0f)
                                            )
                                        }

                                        if (isSelected) {
                                            drawLine(
                                                color = colors.lcdInk.copy(alpha = 0.40f),
                                                start = Offset(pt.x, padV),
                                                end = Offset(pt.x, size.height - padV),
                                                strokeWidth = 1.4f,
                                                pathEffect = gridDash
                                            )
                                            drawLine(
                                                color = colors.lcdInk.copy(alpha = 0.30f),
                                                start = Offset(padH, pt.y),
                                                end = Offset(size.width - padH, pt.y),
                                                strokeWidth = 1.2f,
                                                pathEffect = gridDash
                                            )
                                        }

                                        if (isResetMarker) {
                                            val r = if (isSelected) 7.5f else 6f
                                            fun diamondPath(center: Offset, radius: Float): Path {
                                                return Path().apply {
                                                    moveTo(center.x, center.y - radius)
                                                    lineTo(center.x + radius, center.y)
                                                    lineTo(center.x, center.y + radius)
                                                    lineTo(center.x - radius, center.y)
                                                    close()
                                                }
                                            }
                                            drawPath(
                                                path = diamondPath(pt + shadowShift, r),
                                                color = lcdDropShadowColor
                                            )
                                            drawPath(
                                                path = diamondPath(pt, r + 1.5f),
                                                color = lcdWellMid
                                            )
                                            drawPath(
                                                path = diamondPath(pt, r),
                                                color = colors.signalAmber
                                            )
                                        } else {
                                            val dotHalf = if (isSelected) 5.5f else 4.2f
                                            // Drop shadow square
                                            drawRect(
                                                color = lcdDropShadowColor,
                                                topLeft = Offset(
                                                    pt.x - dotHalf + shadowShift.x,
                                                    pt.y - dotHalf + shadowShift.y
                                                ),
                                                size = Size(dotHalf * 2f, dotHalf * 2f)
                                            )
                                            if (isSelected) {
                                                val haloHalf = dotHalf + 3f
                                                drawRect(
                                                    color = color.copy(alpha = 0.35f),
                                                    topLeft = Offset(pt.x - haloHalf, pt.y - haloHalf),
                                                    size = Size(haloHalf * 2f, haloHalf * 2f),
                                                    style = Stroke(width = 1.8f)
                                                )
                                            }
                                            // Crisp LCD backing margin & foreground pixel dot
                                            val marginHalf = dotHalf + 1.4f
                                            drawRect(
                                                color = lcdWellMid,
                                                topLeft = Offset(pt.x - marginHalf, pt.y - marginHalf),
                                                size = Size(marginHalf * 2f, marginHalf * 2f)
                                            )
                                            drawRect(
                                                color = color,
                                                topLeft = Offset(pt.x - dotHalf, pt.y - dotHalf),
                                                size = Size(dotHalf * 2f, dotHalf * 2f)
                                            )
                                        }
                                    }
                                }
                            }

                            plottedHits = hits
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val midTime = xMin + xSpan / 2L
                            Text(
                                text = HorologyFormatter.formatDateAxis(xMin, xSpan),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = lcdAxisColor
                            )
                            Text(
                                text = HorologyFormatter.formatDateAxis(midTime, xSpan),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = lcdAxisColor
                            )
                            Text(
                                text = HorologyFormatter.formatDateAxis(xMax, xSpan),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = lcdAxisColor
                            )
                        }
                    }
                }
            }
        }
    }
}

// Segment order: bit 0=a (top), 1=b (top-right), 2=c (bottom-right),
// 3=d (bottom), 4=e (bottom-left), 5=f (top-left), 6=g (middle)
private val SEVEN_SEGMENT_DIGIT_MASKS = intArrayOf(
    0x3F, // 0
    0x06, // 1
    0x5B, // 2
    0x4F, // 3
    0x66, // 4
    0x6D, // 5
    0x7D, // 6
    0x07, // 7
    0x7F, // 8
    0x6F  // 9
)

@Composable
fun SevenSegmentClockDisplay(
    hms: String,
    activeColor: Color,
    ghostColor: Color,
    shadowColor: Color,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    accessibleTime: String = hms.trim()
) {
    val scratchPath = remember { Path() }
    val hmsDigits = remember(hms) {
        hms.filter { it == ' ' || it in '0'..'9' }
            .map { if (it in '0'..'9') it - '0' else null }
    }

    Canvas(
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = accessibleTime }
    ) {
        val idealDigitH = 44.dp.toPx()
        val idealDigitW = 24.5.dp.toPx()
        val idealDigitGap = 4.5.dp.toPx()
        val idealColonSlot = 13.dp.toPx()
        val idealShearDx = idealDigitH * 0.09f
        val idealTotalW = idealDigitW * 6f + idealDigitGap * 3f + idealColonSlot * 2f + idealShearDx + 2.dp.toPx()

        val minLeftReserve = 18.dp.toPx()
        val availableForCentered = (size.width - 2.dp.toPx()).coerceAtLeast(1f)
        val scale = min(1f, availableForCentered / idealTotalW)
        val digitH = idealDigitH * scale
        val digitW = idealDigitW * scale
        val digitGap = idealDigitGap * scale
        val colonSlot = idealColonSlot * scale
        val topY = (size.height - digitH) * 0.5f - 0.5.dp.toPx() * scale
        val thickness = digitH * 0.19f
        val segGap = (digitH * 0.012f).coerceIn(1.0f, 1.8f)
        val shearDx = digitH * 0.09f
        val shadowShift = Offset(1.4f * scale, 2.0f * scale)
        val blockW = digitW * 6f + digitGap * 3f + colonSlot * 2f + shearDx

        // Center within the LCD well while keeping left clearance away from top-left PM/24H badge on narrow widths
        val centeredStart = ((size.width - blockW) * 0.5f).coerceAtLeast(0f)
        val startX = if (centeredStart < minLeftReserve && size.width >= blockW + minLeftReserve) {
            minLeftReserve
        } else {
            centeredStart
        }

        val colonPositions = FloatArray(2)
        val mainXs = FloatArray(6)
        var cursorX = startX
        for (i in 0 until 6) {
            mainXs[i] = cursorX
            cursorX += digitW
            when (i) {
                0, 2, 4 -> cursorX += digitGap
                1 -> {
                    colonPositions[0] = cursorX + colonSlot * 0.5f
                    cursorX += colonSlot
                }
                3 -> {
                    colonPositions[1] = cursorX + colonSlot * 0.5f
                    cursorX += colonSlot
                }
                5 -> Unit
            }
        }

        // Pass 1: Ghosted unlit segments (authentic reflective LCD matrix background)
        for (i in 0 until 6) {
            drawSevenSegmentDigit(
                path = scratchPath,
                mask = 0x7F,
                x0 = mainXs[i],
                y0 = topY,
                w = digitW,
                h = digitH,
                t = thickness,
                gap = segGap,
                shearDx = shearDx,
                color = ghostColor
            )
        }

        // Colon pips helper (slightly skewed along the vertical axis to match italic digits)
        val colonUpperY = topY + digitH * 0.32f
        val colonLowerY = topY + digitH * 0.68f
        val colonPipSize = thickness * 0.70f
        val upperColonShear = (1f - 0.32f) * shearDx
        val lowerColonShear = (1f - 0.68f) * shearDx

        // Pass 2: Subtle reflector drop shadow beneath active segments & colons
        for (i in 0 until minOf(6, hmsDigits.size)) {
            val digit = hmsDigits[i] ?: continue
            drawSevenSegmentDigit(
                path = scratchPath,
                mask = SEVEN_SEGMENT_DIGIT_MASKS[digit],
                x0 = mainXs[i] + shadowShift.x,
                y0 = topY + shadowShift.y,
                w = digitW,
                h = digitH,
                t = thickness,
                gap = segGap,
                shearDx = shearDx,
                color = shadowColor
            )
        }
        for (cx in colonPositions) {
            drawRect(
                color = shadowColor,
                topLeft = Offset(
                    cx - colonPipSize * 0.5f + upperColonShear + shadowShift.x,
                    colonUpperY - colonPipSize * 0.5f + shadowShift.y
                ),
                size = Size(colonPipSize, colonPipSize)
            )
            drawRect(
                color = shadowColor,
                topLeft = Offset(
                    cx - colonPipSize * 0.5f + lowerColonShear + shadowShift.x,
                    colonLowerY - colonPipSize * 0.5f + shadowShift.y
                ),
                size = Size(colonPipSize, colonPipSize)
            )
        }

        // Pass 3: Soft backlit glow in dark mode for crisp legibility
        if (isDark) {
            val mainGlow = activeColor.copy(alpha = 0.16f)
            for (i in 0 until minOf(6, hmsDigits.size)) {
                val digit = hmsDigits[i] ?: continue
                drawSevenSegmentDigit(
                    path = scratchPath,
                    mask = SEVEN_SEGMENT_DIGIT_MASKS[digit],
                    x0 = mainXs[i],
                    y0 = topY,
                    w = digitW,
                    h = digitH,
                    t = thickness,
                    gap = segGap,
                    shearDx = shearDx,
                    color = mainGlow,
                    strokeOnlyWidth = 3.6f * scale
                )
            }
        }

        // Pass 4: Crisp lit 7-segment crystal ink
        for (i in 0 until minOf(6, hmsDigits.size)) {
            val digit = hmsDigits[i] ?: continue
            drawSevenSegmentDigit(
                path = scratchPath,
                mask = SEVEN_SEGMENT_DIGIT_MASKS[digit],
                x0 = mainXs[i],
                y0 = topY,
                w = digitW,
                h = digitH,
                t = thickness,
                gap = segGap,
                shearDx = shearDx,
                color = activeColor
            )
        }
        for (cx in colonPositions) {
            drawRect(
                color = activeColor,
                topLeft = Offset(cx - colonPipSize * 0.5f + upperColonShear, colonUpperY - colonPipSize * 0.5f),
                size = Size(colonPipSize, colonPipSize)
            )
            drawRect(
                color = activeColor,
                topLeft = Offset(cx - colonPipSize * 0.5f + lowerColonShear, colonLowerY - colonPipSize * 0.5f),
                size = Size(colonPipSize, colonPipSize)
            )
        }
    }
}

private fun DrawScope.drawSevenSegmentDigit(
    path: Path,
    mask: Int,
    x0: Float,
    y0: Float,
    w: Float,
    h: Float,
    t: Float,
    gap: Float,
    shearDx: Float,
    color: Color,
    strokeOnlyWidth: Float = 0f
) {
    val ht = t * 0.5f
    val l = x0
    val r = x0 + w
    val top = y0
    val bot = y0 + h
    val mid = y0 + h * 0.5f
    val g = gap

    fun skewX(x: Float, y: Float): Float = x + (1f - (y - y0) / h) * shearDx

    fun emitPath() {
        path.close()
        if (strokeOnlyWidth > 0f) {
            drawPath(path = path, color = color, style = Stroke(width = strokeOnlyWidth))
        } else {
            drawPath(path = path, color = color)
        }
    }

    // a: top trapezoid (flush outer top edge, 45° inner bevels)
    if ((mask and (1 shl 0)) != 0) {
        path.reset()
        path.moveTo(skewX(l + g, top), top)
        path.lineTo(skewX(r - g, top), top)
        path.lineTo(skewX(r - t - g, top + t), top + t)
        path.lineTo(skewX(l + t + g, top + t), top + t)
        emitPath()
    }

    // b: top-right 5-gon
    if ((mask and (1 shl 1)) != 0) {
        path.reset()
        path.moveTo(skewX(r, top + g), top + g)
        path.lineTo(skewX(r, mid - g), mid - g)
        path.lineTo(skewX(r - ht, mid - g), mid - g)
        path.lineTo(skewX(r - t, mid - ht - g), mid - ht - g)
        path.lineTo(skewX(r - t, top + t + g), top + t + g)
        emitPath()
    }

    // c: bottom-right 5-gon
    if ((mask and (1 shl 2)) != 0) {
        path.reset()
        path.moveTo(skewX(r, mid + g), mid + g)
        path.lineTo(skewX(r, bot - g), bot - g)
        path.lineTo(skewX(r - t, bot - t - g), bot - t - g)
        path.lineTo(skewX(r - t, mid + ht + g), mid + ht + g)
        path.lineTo(skewX(r - ht, mid + g), mid + g)
        emitPath()
    }

    // d: bottom trapezoid (flush outer bottom edge)
    if ((mask and (1 shl 3)) != 0) {
        path.reset()
        path.moveTo(skewX(l + t + g, bot - t), bot - t)
        path.lineTo(skewX(r - t - g, bot - t), bot - t)
        path.lineTo(skewX(r - g, bot), bot)
        path.lineTo(skewX(l + g, bot), bot)
        emitPath()
    }

    // e: bottom-left 5-gon
    if ((mask and (1 shl 4)) != 0) {
        path.reset()
        path.moveTo(skewX(l, mid + g), mid + g)
        path.lineTo(skewX(l + ht, mid + g), mid + g)
        path.lineTo(skewX(l + t, mid + ht + g), mid + ht + g)
        path.lineTo(skewX(l + t, bot - t - g), bot - t - g)
        path.lineTo(skewX(l, bot - g), bot - g)
        emitPath()
    }

    // f: top-left 5-gon
    if ((mask and (1 shl 5)) != 0) {
        path.reset()
        path.moveTo(skewX(l, top + g), top + g)
        path.lineTo(skewX(l + t, top + t + g), top + t + g)
        path.lineTo(skewX(l + t, mid - ht - g), mid - ht - g)
        path.lineTo(skewX(l + ht, mid - g), mid - g)
        path.lineTo(skewX(l, mid - g), mid - g)
        emitPath()
    }

    // g: middle hexagon
    if ((mask and (1 shl 6)) != 0) {
        path.reset()
        path.moveTo(skewX(l + ht + g, mid), mid)
        path.lineTo(skewX(l + t + g, mid - ht), mid - ht)
        path.lineTo(skewX(r - t - g, mid - ht), mid - ht)
        path.lineTo(skewX(r - ht - g, mid), mid)
        path.lineTo(skewX(r - t - g, mid + ht), mid + ht)
        path.lineTo(skewX(l + t + g, mid + ht), mid + ht)
        emitPath()
    }
}
