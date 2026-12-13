package com.jeffcoonen.oscilla.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.ui.components.OffsetBadge
import com.jeffcoonen.oscilla.ui.theme.MonoFontFamily
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.viewmodel.PendingMeasurementDraft
import java.util.Locale

private enum class CropPreviewMode {
    PHOTO,
    MASK,
    BOTH
}

@Composable
fun MeasurementReviewDialog(
    draft: PendingMeasurementDraft,
    watch: Watch?,
    isSaving: Boolean,
    onSetMinuteSecond: (minutes: Int, seconds: Int) -> Unit,
    onClearTime: () -> Unit,
    onAdjustHours: (Int) -> Unit,
    onAdjustSeconds: (Int) -> Unit,
    onNotesChange: (String) -> Unit,
    onResetBaselineChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit
) {
    var previewMode by remember(draft.atomicEpochMs) { mutableStateOf(CropPreviewMode.PHOTO) }
    // Open the built-in numeric keypad automatically whenever OCR is partial or unconfirmed
    var showKeypad by remember(draft.atomicEpochMs) {
        mutableStateOf(!draft.hasCompleteTime || !draft.cadenceVerifiedMatch)
    }
    var showHourAdjust by remember(draft.atomicEpochMs) { mutableStateOf(false) }
    val rawImageBitmap = remember(draft.rawCropBitmap) { draft.rawCropBitmap?.asImageBitmap() }
    val maskImageBitmap = remember(draft.binaryDebugBitmap) { draft.binaryDebugBitmap?.asImageBitmap() }
    val colors = OscillaTheme.colors

    // 4 interactive digit slots: [M1, M2, S1, S2]
    var slotDigits by remember(draft.atomicEpochMs) {
        mutableStateOf(
            if (draft.hasCompleteTime) {
                listOf<Int?>(
                    draft.watchMinutes / 10,
                    draft.watchMinutes % 10,
                    draft.watchSeconds / 10,
                    draft.watchSeconds % 10
                )
            } else {
                listOf<Int?>(null, null, null, null)
            }
        )
    }
    var activeSlot by remember(draft.atomicEpochMs) { mutableIntStateOf(0) }

    // Keep digit slots in sync when quick nudge buttons (-1m/-1s/+1s/+1m) update draft
    LaunchedEffect(draft.hasCompleteTime, draft.watchMinutes, draft.watchSeconds) {
        if (draft.hasCompleteTime) {
            val expected = listOf<Int?>(
                draft.watchMinutes / 10,
                draft.watchMinutes % 10,
                draft.watchSeconds / 10,
                draft.watchSeconds % 10
            )
            if (slotDigits != expected) {
                slotDigits = expected
            }
        }
    }

    fun applyDigitInput(digit: Int) {
        val isTensSlot = activeSlot == 0 || activeSlot == 2
        if (isTensSlot && digit > 5) return
        val updated = slotDigits.toMutableList()
        updated[activeSlot] = digit
        slotDigits = updated
        activeSlot = if (activeSlot < 3) activeSlot + 1 else 0

        val m1 = updated[0]
        val m2 = updated[1]
        val s1 = updated[2]
        val s2 = updated[3]
        if (m1 != null && m2 != null && s1 != null && s2 != null) {
            onSetMinuteSecond(m1 * 10 + m2, s1 * 10 + s2)
        } else {
            onClearTime()
        }
    }

    fun applyBackspace() {
        val updated = slotDigits.toMutableList()
        if (updated[activeSlot] != null) {
            updated[activeSlot] = null
        } else {
            val prev = if (activeSlot > 0) activeSlot - 1 else 3
            activeSlot = prev
            updated[prev] = null
        }
        slotDigits = updated
        onClearTime()
    }

    fun applyClearAll() {
        slotDigits = listOf(null, null, null, null)
        activeSlot = 0
        showKeypad = true
        onClearTime()
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDiscard() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 440.dp)
                .testTag("measurement_review_dialog")
        ) {
            val dialogScrollState = rememberScrollState()
            LaunchedEffect(draft.atomicEpochMs) {
                dialogScrollState.scrollTo(0)
            }
            Column(
                modifier = Modifier
                    .padding(horizontal = 18.dp, vertical = 16.dp)
                    .verticalScroll(dialogScrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header: Watch name + Timing Locked stamp
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Confirm Captured Reading",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = watch?.displayName ?: "Selected Watch",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.signalGreen.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.signalGreen.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "CAPTURED",
                            fontFamily = MonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.6.sp,
                            color = colors.signalGreen,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                        )
                    }
                }

                // Large, High-Clarity Watch Capture Inspection Viewer (Photo | Mask | Both)
                if (rawImageBitmap != null && maskImageBitmap != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (previewMode) {
                                    CropPreviewMode.PHOTO -> "CAPTURED WATCH"
                                    CropPreviewMode.MASK -> "DIGIT MASK"
                                    CropPreviewMode.BOTH -> "PHOTO & MASK"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(
                                    CropPreviewMode.PHOTO to "Photo",
                                    CropPreviewMode.MASK to "Mask",
                                    CropPreviewMode.BOTH to "Both"
                                ).forEach { (mode, label) ->
                                    val selected = previewMode == mode
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primary else colors.recessedBg,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) MaterialTheme.colorScheme.primary else colors.rule
                                        ),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable { previewMode = mode }
                                            .testTag("crop_mode_${label.lowercase(Locale.US)}")
                                    ) {
                                        Text(
                                            text = label,
                                            fontFamily = MonoFontFamily,
                                            fontSize = 10.sp,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary else colors.ink,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        when (previewMode) {
                            CropPreviewMode.PHOTO -> {
                                Image(
                                    bitmap = rawImageBitmap,
                                    contentDescription = "Captured watch LCD crop",
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(2.50f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                                )
                            }

                            CropPreviewMode.MASK -> {
                                Image(
                                    bitmap = maskImageBitmap,
                                    contentDescription = "7-segment digit analysis mask",
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(2.50f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                                )
                            }

                            CropPreviewMode.BOTH -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(
                                        bitmap = rawImageBitmap,
                                        contentDescription = "Captured watch LCD crop",
                                        contentScale = ContentScale.FillBounds,
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(2.50f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                                    )
                                    Image(
                                        bitmap = maskImageBitmap,
                                        contentDescription = "7-segment digit analysis mask",
                                        contentScale = ContentScale.FillBounds,
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(2.50f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                                    )
                                }
                            }
                        }
                    }
                }

                // Status hint line
                if (draft.statusMessage.isNotBlank()) {
                    Text(
                        text = draft.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (draft.cadenceVerifiedMatch) colors.signalGreen else colors.bezelBlue
                    )
                }

                // Interactive HH : [M][M] : [S][S] Time Entry LCD Well + Live Atomic Offset
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.lcdBg,
                    border = BorderStroke(1.dp, colors.lcdBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "WATCH TIME (TAP DIGITS TO EDIT)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.lcdInk.copy(alpha = 0.72f)
                        )

                        // Inferred HH pill + 4 interactive MM:SS digit slots
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // Auto-inferred hour pill (tappable if user ever needs ±1h override)
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = colors.lcdBg.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, colors.lcdBorder),
                                modifier = Modifier
                                    .height(52.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { showHourAdjust = !showHourAdjust }
                                    .testTag("draft_hour_pill")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%02d", draft.watchHours),
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 22.sp,
                                        color = colors.lcdInk.copy(alpha = 0.78f)
                                    )
                                }
                            }

                            Text(
                                text = ":",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 24.sp,
                                color = colors.lcdInk.copy(alpha = 0.78f),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )

                            // Minute slots: M1, M2
                            DigitSlotBox(
                                digit = slotDigits[0],
                                isActive = showKeypad && activeSlot == 0,
                                testTag = "digit_slot_m1",
                                onClick = {
                                    activeSlot = 0
                                    showKeypad = true
                                }
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            DigitSlotBox(
                                digit = slotDigits[1],
                                isActive = showKeypad && activeSlot == 1,
                                testTag = "digit_slot_m2",
                                onClick = {
                                    activeSlot = 1
                                    showKeypad = true
                                }
                            )

                            Text(
                                text = ":",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 26.sp,
                                color = colors.lcdInk,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )

                            // Second slots: S1, S2
                            DigitSlotBox(
                                digit = slotDigits[2],
                                isActive = showKeypad && activeSlot == 2,
                                testTag = "digit_slot_s1",
                                onClick = {
                                    activeSlot = 2
                                    showKeypad = true
                                }
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            DigitSlotBox(
                                digit = slotDigits[3],
                                isActive = showKeypad && activeSlot == 3,
                                testTag = "digit_slot_s2",
                                onClick = {
                                    activeSlot = 3
                                    showKeypad = true
                                }
                            )
                        }

                        // Optional hour override stepper (only revealed if user taps the auto-inferred HH pill)
                        AnimatedVisibility(visible = showHourAdjust) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { onAdjustHours(-1) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier.height(36.dp)
                                ) {
                                    Text("-1h", fontFamily = MonoFontFamily, fontSize = 12.sp)
                                }
                                Text(
                                    text = "Hour matched to atomic time",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.lcdInk.copy(alpha = 0.72f)
                                )
                                OutlinedButton(
                                    onClick = { onAdjustHours(1) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier.height(36.dp)
                                ) {
                                    Text("+1h", fontFamily = MonoFontFamily, fontSize = 12.sp)
                                }
                            }
                        }

                        Text(
                            text = "Atomic: ${HorologyFormatter.formatAtomicClockHms(draft.atomicEpochMs)}${HorologyFormatter.formatAtomicClockMillis(draft.atomicEpochMs)}",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.bezelBlue
                        )

                        if (draft.hasCompleteTime) {
                            OffsetBadge(offsetMs = draft.offsetMs, showVerdict = true)
                        } else {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = colors.signalAmber.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.signalAmber.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = "Enter MM:SS from watch photo to calculate offset",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 11.sp,
                                    color = colors.lcdInk,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }

                // Quick Fine-Tune Strip (-1m, -1s, +1s, +1m) + Keypad toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(-60 to "-1m", -1 to "-1s", 1 to "+1s", 60 to "+1m").forEach { (delta, label) ->
                        OutlinedButton(
                            onClick = { onAdjustSeconds(delta) },
                            enabled = draft.hasCompleteTime,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                        ) {
                            Text(
                                text = label,
                                fontFamily = MonoFontFamily,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (showKeypad) colors.bezelBlue else colors.recessedBg,
                        border = BorderStroke(1.dp, if (showKeypad) colors.bezelBlue else MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { showKeypad = !showKeypad }
                            .testTag("toggle_time_keypad_button")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 11.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Dialpad,
                                contentDescription = if (showKeypad) "Hide numeric keypad" else "Show numeric keypad",
                                tint = if (showKeypad) MaterialTheme.colorScheme.onPrimary else colors.ink,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Built-In Tactile Digital Calculator-Style Numeric Keypad
                AnimatedVisibility(
                    visible = showKeypad,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    val isTensSlot = activeSlot == 0 || activeSlot == 2
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inline_time_keypad")
                    ) {
                        val rows = listOf(
                            listOf(1, 2, 3),
                            listOf(4, 5, 6),
                            listOf(7, 8, 9)
                        )
                        rows.forEach { rowDigits ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowDigits.forEach { d ->
                                    val enabled = !isTensSlot || d <= 5
                                    KeypadDigitButton(
                                        label = d.toString(),
                                        enabled = enabled,
                                        testTag = "keypad_digit_$d",
                                        onClick = { applyDigitInput(d) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        // Bottom keypad row: CLR | 0 | Backspace
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = colors.recessedBg,
                                border = BorderStroke(1.dp, colors.rule),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { applyClearAll() }
                                    .testTag("keypad_clear")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "CLR",
                                        fontFamily = MonoFontFamily,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.bezelBlue
                                    )
                                }
                            }

                            KeypadDigitButton(
                                label = "0",
                                enabled = true,
                                testTag = "keypad_digit_0",
                                onClick = { applyDigitInput(0) },
                                modifier = Modifier.weight(1f)
                            )

                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = colors.recessedBg,
                                border = BorderStroke(1.dp, colors.rule),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { applyBackspace() }
                                    .testTag("keypad_backspace")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                                        contentDescription = "Delete digit",
                                        tint = colors.ink,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Reset Epoch Baseline Toggle
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (draft.isResetBaseline) {
                        colors.signalAmber.copy(alpha = if (colors.isDark) 0.16f else 0.10f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        1.dp,
                        if (draft.isResetBaseline) colors.signalAmber.copy(alpha = 0.55f) else colors.rule
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onResetBaselineChange(!draft.isResetBaseline) }
                        .testTag("measurement_reset_baseline_toggle")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Checkbox(
                            checked = draft.isResetBaseline,
                            onCheckedChange = null
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.measure_reset_toggle_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.ink
                            )
                            Text(
                                text = stringResource(R.string.measure_reset_toggle_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.slate
                            )
                        }
                    }
                }

                // Optional Notes
                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = onNotesChange,
                    label = { Text("Notes (optional)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("measurement_notes_input")
                )

                // Bottom Action Row: Discard | Save Measurement
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDiscard,
                        enabled = !isSaving,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("discard_measurement_button")
                    ) {
                        Text(stringResource(R.string.measure_discard))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onSave,
                        enabled = draft.hasCompleteTime && !isSaving,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("save_measurement_button")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(stringResource(R.string.measure_save_measurement))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DigitSlotBox(
    digit: Int?,
    isActive: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = OscillaTheme.colors
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (isActive) colors.bezelBlue.copy(alpha = 0.16f) else colors.panelSurface.copy(alpha = 0.85f),
        border = BorderStroke(
            width = if (isActive) 2.dp else 1.dp,
            color = if (isActive) colors.bezelBlue else colors.lcdBorder
        ),
        modifier = Modifier
            .width(44.dp)
            .height(52.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = digit?.toString() ?: "–",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 26.sp,
                textAlign = TextAlign.Center,
                color = if (digit != null) colors.lcdInk else colors.lcdInk.copy(alpha = 0.35f)
            )
            if (isActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp)
                        .width(20.dp)
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.bezelBlue)
                )
            }
        }
    }
}

@Composable
private fun KeypadDigitButton(
    label: String,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OscillaTheme.colors
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (enabled) colors.panelSurface else colors.recessedBg.copy(alpha = 0.55f),
        border = BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else colors.rule.copy(alpha = 0.5f)
        ),
        modifier = modifier
            .height(46.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colors.ink else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
            )
        }
    }
}
