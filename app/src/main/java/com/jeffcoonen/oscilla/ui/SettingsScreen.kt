package com.jeffcoonen.oscilla.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jeffcoonen.oscilla.BuildConfig
import com.jeffcoonen.oscilla.R
import com.jeffcoonen.oscilla.data.CsvExporter
import com.jeffcoonen.oscilla.data.ThemeMode
import com.jeffcoonen.oscilla.ui.theme.OscillaTheme
import com.jeffcoonen.oscilla.ui.theme.WatchSeriesPalette
import com.jeffcoonen.oscilla.viewmodel.OscillaViewModel
import com.jeffcoonen.oscilla.viewmodel.UiState

private data class ThemeOptionSpec(
    val mode: ThemeMode,
    val labelRes: Int
)

private val ThemeOptions = listOf(
    ThemeOptionSpec(
        mode = ThemeMode.SYSTEM,
        labelRes = R.string.settings_theme_system
    ),
    ThemeOptionSpec(
        mode = ThemeMode.LIGHT,
        labelRes = R.string.settings_theme_light
    ),
    ThemeOptionSpec(
        mode = ThemeMode.DARK,
        labelRes = R.string.settings_theme_dark
    )
)

@Composable
fun SettingsScreen(
    viewModel: OscillaViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = OscillaTheme.colors
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val watchesState by viewModel.watchesState.collectAsStateWithLifecycle()
    val measurementsState by viewModel.measurementsState.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSavingMutation.collectAsStateWithLifecycle()

    var showAbout by rememberSaveable { mutableStateOf(false) }

    val watches = (watchesState as? UiState.Success)?.data.orEmpty()
    val measurements = (measurementsState as? UiState.Success)?.data.orEmpty()

    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            CsvExporter.readFromUri(context, uri)
                .onSuccess { csvText ->
                    viewModel.importCsvText(csvText, WatchSeriesPalette)
                }
                .onFailure { err ->
                    viewModel.showMessage(err.localizedMessage ?: "Failed to read selected CSV file.")
                }
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            val csv = CsvExporter.buildCsv(watches, measurements)
            CsvExporter.writeToUri(context, uri, csv)
                .onSuccess {
                    viewModel.showMessage(
                        "Exported ${measurements.size} measurement${if (measurements.size == 1) "" else "s"} across ${watches.size} watch${if (watches.size == 1) "" else "es"}."
                    )
                }
                .onFailure { err ->
                    viewModel.showMessage(err.localizedMessage ?: "Failed to write CSV file.")
                }
        }
    }

    BackHandler {
        if (showAbout) {
            showAbout = false
        } else {
            onBack()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Header bar matching sub-screen digital styling
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            IconButton(
                onClick = {
                    if (showAbout) {
                        showAbout = false
                    } else {
                        onBack()
                    }
                },
                modifier = Modifier.testTag("settings_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = colors.ink
                )
            }
            Text(
                text = if (showAbout) {
                    stringResource(R.string.settings_about_title)
                } else {
                    stringResource(R.string.settings_title)
                },
                style = MaterialTheme.typography.titleLarge,
                color = colors.ink,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Dual-theme watch bezel pinstripe: blue + champagne/gold + WR crimson + hairline rule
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

        AnimatedContent(
            targetState = showAbout,
            label = "settings_sub_page",
            transitionSpec = {
                if (targetState) {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { it / 16 })
                        .togetherWith(fadeOut(tween(120)))
                } else {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { -it / 16 })
                        .togetherWith(fadeOut(tween(140)) + slideOutHorizontally(tween(140)) { it / 16 })
                }
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { showingAbout ->
            if (showingAbout) {
                AboutOscillaContent(
                    onShowMessage = { viewModel.showMessage(it) },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                // --- Appearance / Theme ---
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionEyebrow(text = stringResource(R.string.settings_appearance))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.panelSurface,
                            border = BorderStroke(1.dp, colors.rule),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.selectableGroup()) {
                                ThemeOptions.forEachIndexed { index, option ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            thickness = 1.dp,
                                            color = colors.rule
                                        )
                                    }
                                    ThemeOptionRow(
                                        option = option,
                                        selected = themeMode == option.mode,
                                        onSelect = { viewModel.setThemeMode(option.mode) }
                                    )
                                }
                            }
                        }
                    }
                }

                // --- Data & Backup ---
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionEyebrow(text = stringResource(R.string.settings_data_backup))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.panelSurface,
                            border = BorderStroke(1.dp, colors.rule),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Text(
                                    text = "${watches.size} watch${if (watches.size == 1) "" else "es"} \u00B7 ${measurements.size} measurement${if (measurements.size == 1) "" else "s"} stored locally",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.ink,
                                    fontFamily = FontFamily.Monospace
                                )

                                Text(
                                    text = "Transfer your vault via standard CSV. If device backup is enabled in Android System Settings, Android also automatically backs up your database, watch photos, and theme preference.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.slate
                                )

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            importCsvLauncher.launch(
                                                arrayOf(
                                                    "text/*",
                                                    "text/csv",
                                                    "text/comma-separated-values",
                                                    "application/csv"
                                                )
                                            )
                                        },
                                        enabled = !isSaving,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, colors.rule),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = colors.ink
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("settings_import_csv")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.UploadFile,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Import",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            exportCsvLauncher.launch(CsvExporter.defaultFileName())
                                        },
                                        enabled = !isSaving && (watches.isNotEmpty() || measurements.isNotEmpty()),
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, colors.rule),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = colors.ink
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("settings_export_csv")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Export",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            val csv = CsvExporter.buildCsv(watches, measurements)
                                            val shareIntent = CsvExporter.createShareIntent(
                                                context = context,
                                                fileName = CsvExporter.defaultFileName(),
                                                csvContent = csv
                                            )
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Share Oscilla CSV")
                                            )
                                        },
                                        enabled = !isSaving && (watches.isNotEmpty() || measurements.isNotEmpty()),
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, colors.rule),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = colors.bezelBlue
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("settings_share_csv")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Share,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Share",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // --- About ---
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionEyebrow(text = stringResource(R.string.settings_about_title))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colors.panelSurface,
                            border = BorderStroke(1.dp, colors.rule),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showAbout = true }
                                .testTag("settings_about_row")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = null,
                                    tint = colors.bezelBlue,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.settings_about_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.ink
                                    )
                                    Text(
                                        text = "Version ${BuildConfig.VERSION_NAME} \u00B7 Apache 2.0 Open Source",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.slate
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.slate
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SectionEyebrow(text: String) {
    val colors = OscillaTheme.colors
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = colors.slate,
        letterSpacing = 1.1.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun ThemeOptionRow(
    option: ThemeOptionSpec,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val colors = OscillaTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                onClick = onSelect,
                role = Role.RadioButton
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("theme_option_${option.mode.name.lowercase()}")
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = colors.bezelBlue,
                unselectedColor = colors.slate
            )
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = stringResource(option.labelRes),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AboutOscillaContent(
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = OscillaTheme.colors
    val privacyPolicyUrl = stringResource(R.string.settings_privacy_policy_url)
    val supportEmail = stringResource(R.string.settings_support_email)
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.lcdBg,
                border = BorderStroke(1.5.dp, colors.lcdBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(18.dp)
                ) {
                    Text(
                        text = "DIGITAL QUARTZ TIMING INSTRUMENT",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.lcdSubtleInk,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "OSCILLA",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.lcdInk,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.sp
                    )
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) \u00B7 ${BuildConfig.APPLICATION_ID}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.lcdSubtleInk,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        item {
            AboutInfoCard(
                title = "How It Works",
                body = "Oscilla monitors your watch's LCD seconds transition with Camera2 frame analysis at 30+ fps, locks onto the exact 1 Hz phase transition, and timestamps each tick against SNTP atomic network time (time.google.com / pool.ntp.org) to measure drift rate in s/day and true-second ratios."
            )
        }

        item {
            AboutInfoCard(
                title = "Privacy & Local Data",
                body = "All watch records, drift history, face photos, and preferences are stored locally on your device. Network access is used solely to sync atomic time via UDP SNTP (with HTTPS fallback). Oscilla contains no ads, accounts, analytics, or third-party tracking SDKs. If device backup is enabled in Android System Settings, Android automatically backs up your local app data to your Google account (System Settings \u2192 Google \u2192 Backup)."
            )
        }

        item {
            AboutInfoCard(
                title = "Open Source License",
                body = "Licensed under the Apache License, Version 2.0. Built on Android Camera2, Jetpack Compose Material 3, and Room."
            )
        }

        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.panelSurface,
                border = BorderStroke(1.dp, colors.rule),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                try {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(privacyPolicyUrl))
                                    )
                                } catch (_: Exception) {
                                    onShowMessage("No browser available to open $privacyPolicyUrl")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("about_privacy_policy_row")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Policy,
                            contentDescription = null,
                            tint = colors.bezelBlue,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_privacy_policy_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.ink,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = privacyPolicyUrl.removePrefix("https://"),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.slate
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = colors.slate,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    HorizontalDivider(thickness = 1.dp, color = colors.rule)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_SENDTO,
                                            Uri.parse("mailto:$supportEmail?subject=${Uri.encode("Oscilla Support")}")
                                        )
                                    )
                                } catch (_: Exception) {
                                    onShowMessage("Support email: $supportEmail")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("about_support_email_row")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Email,
                            contentDescription = null,
                            tint = colors.bezelBlue,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_support_email_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.ink,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = supportEmail,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.slate
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.slate
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutInfoCard(
    title: String,
    body: String
) {
    val colors = OscillaTheme.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.panelSurface,
        border = BorderStroke(1.dp, colors.rule),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.ink,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.slate
            )
        }
    }
}
