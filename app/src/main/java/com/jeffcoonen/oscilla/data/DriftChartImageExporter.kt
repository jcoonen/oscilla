package com.jeffcoonen.oscilla.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders a desktop / social-ready 2400 x 1350 (16:9) PNG image of Oscilla's
 * recessed LCD drift chart paired with an embedded telemetry legend panel.
 */
object DriftChartImageExporter {
    const val WIDTH = 2400
    const val HEIGHT = 1350

    private val FILE_STAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val HEADER_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    private data class ExportPalette(
        val chassisBg: Int,
        val panelSurface: Int,
        val recessedBg: Int,
        val rule: Int,
        val ruleSubtle: Int,
        val ink: Int,
        val slate: Int,
        val muted: Int,
        val bezelBlue: Int,
        val bezelGold: Int,
        val bezelRed: Int,
        val signalGreen: Int,
        val signalAmber: Int,
        val lcdTop: Int,
        val lcdMid: Int,
        val lcdBottom: Int,
        val lcdBorder: Int,
        val lcdInk: Int,
        val lcdAxis: Int,
        val lcdGrid: Int,
        val lcdPip: Int,
        val lcdZeroLine: Int,
        val lcdDropShadow: Int,
        val lcdInnerBezel: Int,
        val isDark: Boolean
    )

    private fun paletteFor(isDark: Boolean): ExportPalette = if (isDark) {
        ExportPalette(
            chassisBg = 0xFF121417.toInt(),
            panelSurface = 0xFF1B1F24.toInt(),
            recessedBg = 0xFF232830.toInt(),
            rule = 0xFF363E4A.toInt(),
            ruleSubtle = 0xFF272D36.toInt(),
            ink = 0xFFECEFF4.toInt(),
            slate = 0xFFA2ACB8.toInt(),
            muted = 0xFF7D8896.toInt(),
            bezelBlue = 0xFF3B82F6.toInt(),
            bezelGold = 0xFFE6B84C.toInt(),
            bezelRed = 0xFFEF5350.toInt(),
            signalGreen = 0xFF3BD188.toInt(),
            signalAmber = 0xFFF0A93B.toInt(),
            lcdTop = 0xFF1A2721.toInt(),
            lcdMid = 0xFF16221C.toInt(),
            lcdBottom = 0xFF131D18.toInt(),
            lcdBorder = 0xFF3A4E43.toInt(),
            lcdInk = 0xFFE2EFE6.toInt(),
            lcdAxis = 0xB8E2EFE6.toInt(),
            lcdGrid = 0x24E2EFE6.toInt(),
            lcdPip = 0x38E2EFE6.toInt(),
            lcdZeroLine = 0x66E2EFE6.toInt(),
            lcdDropShadow = 0x45040806.toInt(),
            lcdInnerBezel = 0x40050907.toInt(),
            isDark = true
        )
    } else {
        ExportPalette(
            chassisBg = 0xFFECEFF2.toInt(),
            panelSurface = 0xFFF7F9FA.toInt(),
            recessedBg = 0xFFE1E6EB.toInt(),
            rule = 0xFFC4CCD4.toInt(),
            ruleSubtle = 0xFFDCE2E8.toInt(),
            ink = 0xFF161B20.toInt(),
            slate = 0xFF4D5864.toInt(),
            muted = 0xFF74818F.toInt(),
            bezelBlue = 0xFF1B5599.toInt(),
            bezelGold = 0xFF9E7B2F.toInt(),
            bezelRed = 0xFFC53929.toInt(),
            signalGreen = 0xFF1D7A56.toInt(),
            signalAmber = 0xFFB86B00.toInt(),
            lcdTop = 0xFFDCE5D4.toInt(),
            lcdMid = 0xFFD5DFCA.toInt(),
            lcdBottom = 0xFFCFD9C5.toInt(),
            lcdBorder = 0xFF9CA799.toInt(),
            lcdInk = 0xFF161B20.toInt(),
            lcdAxis = 0xB8161B20.toInt(),
            lcdGrid = 0x24161B20.toInt(),
            lcdPip = 0x33161B20.toInt(),
            lcdZeroLine = 0x61161B20.toInt(),
            lcdDropShadow = 0x36141D16.toInt(),
            lcdInnerBezel = 0x24101812.toInt(),
            isDark = false
        )
    }

    fun defaultFileName(label: String? = null, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = Instant.ofEpochMilli(nowMs)
            .atZone(ZoneId.systemDefault())
            .format(FILE_STAMP_FORMATTER)
        val slug = label
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9]+"), "_")
            ?.trim('_')
            ?.take(28)
            ?.takeIf { it.isNotEmpty() }
        return if (slug != null) {
            "oscilla_graph_${slug}_$stamp.png"
        } else {
            "oscilla_graph_$stamp.png"
        }
    }

    fun renderBitmap(
        watches: List<Watch>,
        measurements: List<Measurement>,
        isDark: Boolean,
        title: String = "Accuracy & Drift",
        timeRangeLabel: String = "ALL",
        nowEpochMs: Long = System.currentTimeMillis()
    ): Bitmap {
        val palette = paletteFor(isDark)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val visibleIds = watches.map { it.id }.toSet()
        val groupedByWatch = measurements
            .filter { it.watchId in visibleIds }
            .sortedBy { it.measuredAtEpochMs }
            .groupBy { it.watchId }
        val activeWatches = watches.filter { groupedByWatch[it.id]?.isNotEmpty() == true }
        val allPoints = activeWatches
            .flatMap { groupedByWatch[it.id].orEmpty() }
            .sortedBy { it.measuredAtEpochMs }

        drawBackgroundAndHeader(
            canvas = canvas,
            palette = palette,
            title = title,
            timeRangeLabel = timeRangeLabel,
            watches = activeWatches,
            allPoints = allPoints,
            nowEpochMs = nowEpochMs
        )

        val chartCardRect = RectF(64f, 152f, 1684f, 1300f)
        drawPlotPanel(
            canvas = canvas,
            palette = palette,
            cardRect = chartCardRect,
            watches = activeWatches,
            groupedByWatch = groupedByWatch,
            allPoints = allPoints
        )

        val legendCardRect = RectF(1714f, 152f, 2336f, 1300f)
        drawTelemetryLegendPanel(
            canvas = canvas,
            palette = palette,
            cardRect = legendCardRect,
            watches = activeWatches,
            groupedByWatch = groupedByWatch,
            allPoints = allPoints
        )

        return bitmap
    }

    fun writePngToUri(context: Context, uri: Uri, bitmap: Bitmap): Result<Unit> {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    "Failed to encode graph PNG."
                }
                out.flush()
            } ?: error("Unable to open output stream for destination image.")
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun createSharePngIntent(context: Context, fileName: String, bitmap: Bitmap): Intent {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val pngFile = File(exportDir, fileName)
        FileOutputStream(pngFile).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                "Failed to encode graph PNG."
            }
            out.flush()
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            pngFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Oscilla Drift Graph")
            clipData = ClipData.newRawUri("Oscilla Drift Graph", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun drawBackgroundAndHeader(
        canvas: Canvas,
        palette: ExportPalette,
        title: String,
        timeRangeLabel: String,
        watches: List<Watch>,
        allPoints: List<Measurement>,
        nowEpochMs: Long
    ) {
        canvas.drawColor(palette.chassisBg)

        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.panelSurface
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), 124f, headerBgPaint)

        // Three-stripe horological bezel pinstripe at bottom of header
        val stripeY = 122f
        val stripePaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        stripePaint.color = palette.bezelBlue
        canvas.drawLine(0f, stripeY, 220f, stripeY, stripePaint)
        stripePaint.color = palette.bezelGold
        canvas.drawLine(220f, stripeY, 300f, stripeY, stripePaint)
        stripePaint.color = palette.bezelRed
        canvas.drawLine(300f, stripeY, 360f, stripeY, stripePaint)
        val rulePaint = Paint().apply {
            color = palette.rule
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawLine(360f, stripeY + 1f, WIDTH.toFloat(), stripeY + 1f, rulePaint)

        // Main export title
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 46f
        }
        val clippedTitle = TextUtils.ellipsize(title, titlePaint, 1650f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(clippedTitle, 64f, 64f, titlePaint)

        // Date span + reading summary subtitle
        val dateRangeText = if (allPoints.isNotEmpty()) {
            val zone = ZoneId.systemDefault()
            val startStr = Instant.ofEpochMilli(allPoints.first().measuredAtEpochMs)
                .atZone(zone).format(HEADER_DATE_FORMATTER)
            val endStr = Instant.ofEpochMilli(allPoints.last().measuredAtEpochMs)
                .atZone(zone).format(HEADER_DATE_FORMATTER)
            val span = if (startStr == endStr) startStr else "$startStr – $endStr"
            "$span  ·  ${allPoints.size} reading${if (allPoints.size == 1) "" else "s"} across ${watches.size} watch${if (watches.size == 1) "" else "es"}"
        } else {
            val today = Instant.ofEpochMilli(nowEpochMs).atZone(ZoneId.systemDefault()).format(HEADER_DATE_FORMATTER)
            "$today  ·  No readings in range"
        }
        val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.slate
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 21f
        }
        canvas.drawText(dateRangeText, 64f, 100f, subtitlePaint)

        // Top-right range pill
        val badgeText = "RANGE: $timeRangeLabel"
        val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 22f
        }
        val badgeTextW = badgePaint.measureText(badgeText)
        val pillW = badgeTextW + 44f
        val pillRect = RectF(WIDTH - 64f - pillW, 38f, WIDTH - 64f, 86f)
        val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.recessedBg
            style = Paint.Style.FILL
        }
        val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.rule
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(pillRect, 12f, 12f, pillBgPaint)
        canvas.drawRoundRect(pillRect, 12f, 12f, pillStrokePaint)
        val fm = badgePaint.fontMetrics
        val baseline = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(badgeText, pillRect.left + 22f, baseline, badgePaint)
    }

    private fun drawPlotPanel(
        canvas: Canvas,
        palette: ExportPalette,
        cardRect: RectF,
        watches: List<Watch>,
        groupedByWatch: Map<String, List<Measurement>>,
        allPoints: List<Measurement>
    ) {
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.panelSurface
            style = Paint.Style.FILL
        }
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.rule
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(cardRect, 16f, 16f, cardFill)
        canvas.drawRoundRect(cardRect, 16f, 16f, cardBorder)

        // Card header strip
        val cardHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.slate
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 20f
            letterSpacing = 0.1f
        }
        canvas.drawText("OFFSET (+/- SEC) VS DATE", cardRect.left + 30f, cardRect.top + 42f, cardHeaderPaint)

        val refLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.bezelBlue
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 20f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("0.000s dashed = atomic reference", cardRect.right - 30f, cardRect.top + 42f, refLabelPaint)

        // Recessed LCD well
        val lcdRect = RectF(
            cardRect.left + 26f,
            cardRect.top + 62f,
            cardRect.right - 26f,
            cardRect.bottom - 26f
        )
        val lcdGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                lcdRect.left,
                lcdRect.top,
                lcdRect.left,
                lcdRect.bottom,
                palette.lcdTop,
                palette.lcdBottom,
                Shader.TileMode.CLAMP
            )
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(lcdRect, 10f, 10f, lcdGradientPaint)

        // Top & left recessed bezel shadow
        val topShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                lcdRect.left, lcdRect.top, lcdRect.left, lcdRect.top + 8f,
                palette.lcdInnerBezel, 0x00000000, Shader.TileMode.CLAMP
            )
        }
        val leftShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                lcdRect.left, lcdRect.top, lcdRect.left + 8f, lcdRect.top,
                palette.lcdInnerBezel, 0x00000000, Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        val lcdClipPath = Path().apply { addRoundRect(lcdRect, 10f, 10f, Path.Direction.CW) }
        canvas.clipPath(lcdClipPath)
        canvas.drawRect(lcdRect.left, lcdRect.top, lcdRect.right, lcdRect.top + 8f, topShadow)
        canvas.drawRect(lcdRect.left, lcdRect.top, lcdRect.left + 8f, lcdRect.bottom, leftShadow)

        if (allPoints.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdAxis
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                textSize = 28f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("No measurements available for this filter.", lcdRect.centerX(), lcdRect.centerY(), emptyPaint)
            canvas.restore()
            val lcdBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdBorder
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawRoundRect(lcdRect, 10f, 10f, lcdBorderPaint)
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

        val plotLeft = lcdRect.left + 132f
        val plotTop = lcdRect.top + 38f
        val plotRight = lcdRect.right - 36f
        val plotBottom = lcdRect.bottom - 68f
        val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
        val plotH = (plotBottom - plotTop).coerceAtLeast(1f)

        fun toX(epochMs: Long): Float {
            val frac = (epochMs - xMin).toDouble() / xSpan.toDouble()
            return (plotLeft + frac * plotW).toFloat()
        }

        fun toY(offsetSec: Double): Float {
            val frac = (yMax - offsetSec) / ySpan
            return (plotTop + frac * plotH).toFloat()
        }

        // Gridlines & Y labels
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdGrid
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            pathEffect = DashPathEffect(floatArrayOf(8f, 10f), 0f)
        }
        val pipPaint = Paint().apply {
            color = palette.lcdPip
            style = Paint.Style.FILL
        }
        val axisTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdAxis
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 21f
            textAlign = Paint.Align.RIGHT
        }
        val axisFm = axisTextPaint.fontMetrics

        for (i in 0..4) {
            val frac = i / 4f
            val y = plotTop + plotH * frac
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            val valAtY = yMax - ySpan * frac
            val label = String.format(Locale.US, "%+.1fs", valAtY)
            val labelBaseline = y - (axisFm.ascent + axisFm.descent) * 0.5f
            canvas.drawText(label, plotLeft - 14f, labelBaseline, axisTextPaint)

            for (j in 0..4) {
                val x = plotLeft + plotW * (j / 4f)
                canvas.drawRect(x - 2.2f, y - 2.2f, x + 2.2f, y + 2.2f, pipPaint)
            }
        }

        // Vertical time guides & X labels
        val xAxisPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdAxis
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = 21f
        }
        for (i in 0..4) {
            val frac = i / 4.0
            val x = (plotLeft + plotW * frac).toFloat()
            if (i in 1..3) {
                canvas.drawLine(x, plotTop, x, plotBottom, gridPaint)
            }
            val t = xMin + (xSpan * frac).toLong()
            val text = HorologyFormatter.formatDateAxis(t, xSpan)
            xAxisPaint.textAlign = when (i) {
                0 -> Paint.Align.LEFT
                4 -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            canvas.drawText(text, x, plotBottom + 36f, xAxisPaint)
        }

        // Atomic 0.000s reference line
        val zeroY = toY(0.0).coerceIn(plotTop, plotBottom)
        val zeroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdZeroLine
            style = Paint.Style.STROKE
            strokeWidth = 3f
            pathEffect = DashPathEffect(floatArrayOf(18f, 10f), 0f)
        }
        canvas.drawLine(plotLeft, zeroY, plotRight, zeroY, zeroPaint)

        // Plot watch runs & points
        val shadowShiftX = 4.5f
        val shadowShiftY = 6f
        val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdDropShadow
            style = Paint.Style.STROKE
            strokeWidth = 6.5f
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 13f
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
        val resetGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(palette.signalAmber, 165)
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            pathEffect = DashPathEffect(floatArrayOf(9f, 9f), 0f)
        }
        val wellMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdMid
            style = Paint.Style.FILL
        }
        val dotShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdDropShadow
            style = Paint.Style.FILL
        }
        val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        for (watch in watches) {
            val series = groupedByWatch[watch.id].orEmpty()
            val colorArgb = parseSeriesArgb(watch.colorHex, palette.isDark)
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
                            shadowPath.moveTo(px + shadowShiftX, py + shadowShiftY)
                        } else {
                            path.lineTo(px, py)
                            shadowPath.lineTo(px + shadowShiftX, py + shadowShiftY)
                        }
                    }
                    canvas.drawPath(shadowPath, shadowLinePaint)
                    if (palette.isDark) {
                        glowPaint.color = ColorUtils.setAlphaComponent(colorArgb, 58)
                        canvas.drawPath(path, glowPaint)
                    }
                    linePaint.color = colorArgb
                    canvas.drawPath(path, linePaint)
                }

                run.forEachIndexed { ptIndex, m ->
                    val px = toX(m.measuredAtEpochMs)
                    val py = toY(m.offsetSeconds)
                    val isResetMarker = runIndex > 0 && ptIndex == 0 && m.isResetBaseline

                    if (isResetMarker) {
                        canvas.drawLine(px, plotTop, px, plotBottom, resetGuidePaint)
                        val r = 10f
                        val shadowDiamond = diamondPath(px + shadowShiftX, py + shadowShiftY, r)
                        val maskDiamond = diamondPath(px, py, r + 3f)
                        val amberDiamond = diamondPath(px, py, r)
                        canvas.drawPath(shadowDiamond, dotShadowPaint)
                        canvas.drawPath(maskDiamond, wellMaskPaint)
                        markerFillPaint.color = palette.signalAmber
                        canvas.drawPath(amberDiamond, markerFillPaint)
                    } else {
                        val half = 7.5f
                        canvas.drawRect(
                            px - half + shadowShiftX,
                            py - half + shadowShiftY,
                            px + half + shadowShiftX,
                            py + half + shadowShiftY,
                            dotShadowPaint
                        )
                        val margin = half + 2.5f
                        canvas.drawRect(px - margin, py - margin, px + margin, py + margin, wellMaskPaint)
                        markerFillPaint.color = colorArgb
                        canvas.drawRect(px - half, py - half, px + half, py + half, markerFillPaint)
                    }
                }
            }
        }

        canvas.restore()

        val lcdBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.lcdBorder
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(lcdRect, 10f, 10f, lcdBorderPaint)
    }

    private fun drawTelemetryLegendPanel(
        canvas: Canvas,
        palette: ExportPalette,
        cardRect: RectF,
        watches: List<Watch>,
        groupedByWatch: Map<String, List<Measurement>>,
        allPoints: List<Measurement>
    ) {
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.panelSurface
            style = Paint.Style.FILL
        }
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.rule
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(cardRect, 16f, 16f, cardFill)
        canvas.drawRoundRect(cardRect, 16f, 16f, cardBorder)

        val headerText = if (watches.size == 1) "WATCH SUMMARY" else "WATCH KEY & DRIFT"
        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.slate
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 20f
            letterSpacing = 0.1f
        }
        canvas.drawText(headerText, cardRect.left + 28f, cardRect.top + 42f, headerPaint)

        val dividerPaint = Paint().apply {
            color = palette.ruleSubtle
            strokeWidth = 2f
        }
        var curY = cardRect.top + 60f
        canvas.drawLine(cardRect.left + 24f, curY, cardRect.right - 24f, curY, dividerPaint)
        curY += 20f

        val hasAnyResets = allPoints.any { it.isResetBaseline }
        val bottomReserve = if (hasAnyResets) 52f else 22f
        val availableH = cardRect.bottom - bottomReserve - curY

        val maxRows = 10
        val shownWatches = watches.take(maxRows)
        val hiddenCount = (watches.size - shownWatches.size).coerceAtLeast(0)

        if (shownWatches.isEmpty()) {
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.muted
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                textSize = 22f
            }
            canvas.drawText("No active watches.", cardRect.left + 28f, curY + 34f, emptyPaint)
        } else if (shownWatches.size == 1) {
            val watch = shownWatches.first()
            val series = groupedByWatch[watch.id].orEmpty()
            val stats = HorologyAnalytics.computeStats(watch, series)
            drawSingleWatchLegendBlock(
                canvas = canvas,
                palette = palette,
                cardRect = cardRect,
                startY = curY,
                stats = stats
            )
        } else {
            val reservedOverflow = if (hiddenCount > 0) 36f else 0f
            val rowSpacing = 12f
            val rowH = ((availableH - reservedOverflow - rowSpacing * (shownWatches.size - 1)) / shownWatches.size)
                .coerceIn(76f, 134f)
            val compact = rowH < 96f

            shownWatches.forEachIndexed { idx, watch ->
                val series = groupedByWatch[watch.id].orEmpty()
                val stats = HorologyAnalytics.computeStats(watch, series)
                val rowRect = RectF(cardRect.left + 24f, curY, cardRect.right - 24f, curY + rowH)
                drawMultiWatchLegendRow(canvas, palette, rowRect, stats, compact)
                curY += rowH + rowSpacing
            }

            if (hiddenCount > 0) {
                val morePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette.muted
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                    textSize = 20f
                }
                canvas.drawText(
                    "+$hiddenCount more watch${if (hiddenCount == 1) "" else "es"}",
                    cardRect.left + 28f,
                    curY + 18f,
                    morePaint
                )
            }
        }

        if (hasAnyResets) {
            val legendY = cardRect.bottom - 26f
            val diamondCx = cardRect.left + 36f
            val diamondCy = legendY - 7f
            val diamondFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.signalAmber
                style = Paint.Style.FILL
            }
            canvas.drawPath(diamondPath(diamondCx, diamondCy, 8f), diamondFill)
            val resetTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.slate
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                textSize = 18f
            }
            canvas.drawText("Reset baseline marks start of new drift run", diamondCx + 18f, legendY, resetTextPaint)
        }
    }

    private fun drawSingleWatchLegendBlock(
        canvas: Canvas,
        palette: ExportPalette,
        cardRect: RectF,
        startY: Float,
        stats: WatchDriftStats
    ) {
        val colorArgb = parseSeriesArgb(stats.watch.colorHex, palette.isDark)
        var y = startY + 6f
        val left = cardRect.left + 28f
        val right = cardRect.right - 28f

        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(left, y, left + 22f, y + 22f, 5f, 5f, swatchPaint)

        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 30f
        }
        val watchName = TextUtils.ellipsize(
            stats.watch.displayName,
            namePaint,
            (right - left - 36f),
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(watchName, left + 36f, y + 21f, namePaint)
        y += 50f

        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.muted
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 17f
            letterSpacing = 0.08f
        }
        val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 28f
        }
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.recessedBg
            style = Paint.Style.FILL
        }
        val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ruleSubtle
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        val metrics = listOf(
            "DAILY DRIFT RATE" to (stats.driftSecPerDay?.let { HorologyFormatter.formatDriftRate(it) } ?: "Need 2+ readings"),
            "MONTHLY ESTIMATE" to (stats.driftSecPerMonth?.let { HorologyFormatter.formatMonthlyDrift(it) } ?: "—"),
            "LATEST OFFSET" to (stats.latestMeasurement?.let { HorologyFormatter.formatOffsetSeconds(it.offsetMs) } ?: "—"),
            "READINGS LOGGED" to buildString {
                append("${stats.measurementCount} reading${if (stats.measurementCount == 1) "" else "s"}")
                if (stats.runCount > 1) append(" · ${stats.runCount} runs pooled")
            }
        )

        for ((label, value) in metrics) {
            val box = RectF(left, y, right, y + 84f)
            canvas.drawRoundRect(box, 10f, 10f, cardFill)
            canvas.drawRoundRect(box, 10f, 10f, cardStroke)
            canvas.drawText(label, left + 18f, y + 28f, labelPaint)
            val clippedVal = TextUtils.ellipsize(value, valuePaint, (right - left - 36f), TextUtils.TruncateAt.END).toString()
            canvas.drawText(clippedVal, left + 18f, y + 66f, valuePaint)
            y += 98f
        }

        val truePerWatch = stats.trueSecondsPerWatchSecond
        val watchPerTrue = stats.watchSecondsPerTrueSecond
        if (truePerWatch != null && watchPerTrue != null) {
            y += 6f
            val lcdBox = RectF(left, y, right, y + 128f)
            val lcdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdMid
                style = Paint.Style.FILL
            }
            val lcdBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdBorder
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            canvas.drawRoundRect(lcdBox, 10f, 10f, lcdPaint)
            canvas.drawRoundRect(lcdBox, 10f, 10f, lcdBorderPaint)

            val eqHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdAxis
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 17f
                letterSpacing = 0.08f
            }
            val eqBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.lcdInk
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                textSize = 20f
            }
            canvas.drawText("SECOND EQUIVALENCE", left + 18f, y + 30f, eqHeaderPaint)
            canvas.drawText(
                "1s watch = ${HorologyFormatter.formatSecondEquivalence(truePerWatch)} true s",
                left + 18f,
                y + 68f,
                eqBodyPaint
            )
            canvas.drawText(
                "1s true  = ${HorologyFormatter.formatSecondEquivalence(watchPerTrue)} watch s",
                left + 18f,
                y + 102f,
                eqBodyPaint
            )
        }
    }

    private fun drawMultiWatchLegendRow(
        canvas: Canvas,
        palette: ExportPalette,
        rowRect: RectF,
        stats: WatchDriftStats,
        compact: Boolean
    ) {
        val colorArgb = parseSeriesArgb(stats.watch.colorHex, palette.isDark)

        val rowBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.recessedBg
            style = Paint.Style.FILL
        }
        val rowBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ruleSubtle
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }
        canvas.drawRoundRect(rowRect, 10f, 10f, rowBgPaint)
        canvas.drawRoundRect(rowRect, 10f, 10f, rowBorderPaint)

        // Swatch
        val swatchSize = if (compact) 16f else 18f
        val swatchLeft = rowRect.left + 18f
        val swatchTop = rowRect.top + (if (compact) 16f else 22f)
        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(swatchLeft, swatchTop, swatchLeft + swatchSize, swatchTop + swatchSize, 4f, 4f, swatchPaint)

        // Drift rate right-aligned
        val rateText = stats.driftSecPerDay?.let { HorologyFormatter.formatDriftRate(it) } ?: "—"
        val ratePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (stats.driftSecPerDay != null) palette.bezelBlue else palette.muted
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = if (compact) 21f else 24f
            textAlign = Paint.Align.RIGHT
        }
        val rateRight = rowRect.right - 18f
        val rateW = ratePaint.measureText(rateText)
        val topBaseline = rowRect.top + (if (compact) 31f else 39f)
        canvas.drawText(rateText, rateRight, topBaseline, ratePaint)

        // Watch displayName
        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.ink
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = if (compact) 21f else 24f
        }
        val nameLeft = swatchLeft + swatchSize + 14f
        val maxNameW = (rateRight - rateW - 14f - nameLeft).coerceAtLeast(60f)
        val clippedName = TextUtils.ellipsize(
            stats.watch.displayName,
            namePaint,
            maxNameW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(clippedName, nameLeft, topBaseline, namePaint)

        // Secondary telemetry line: latest offset, monthly est, reading count (+ runs if pooled)
        val metaParts = buildList {
            stats.latestMeasurement?.let { add("Last ${HorologyFormatter.formatOffsetSeconds(it.offsetMs)}") }
            stats.driftSecPerMonth?.let { add(HorologyFormatter.formatMonthlyDrift(it)) }
            add("${stats.measurementCount} pt${if (stats.measurementCount == 1) "" else "s"}")
            if (stats.runCount > 1) add("${stats.runCount} runs")
        }.joinToString(" · ")

        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.slate
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = if (compact) 17f else 19f
        }
        val clippedMeta = TextUtils.ellipsize(
            metaParts,
            metaPaint,
            (rowRect.right - 18f - nameLeft).coerceAtLeast(80f),
            TextUtils.TruncateAt.END
        ).toString()
        val secondBaseline = rowRect.top + (if (compact) 61f else 74f)
        canvas.drawText(clippedMeta, nameLeft, secondBaseline, metaPaint)
    }

    private fun diamondPath(cx: Float, cy: Float, radius: Float): Path = Path().apply {
        moveTo(cx, cy - radius)
        lineTo(cx + radius, cy)
        lineTo(cx, cy + radius)
        lineTo(cx - radius, cy)
        close()
    }

    private fun parseSeriesArgb(hex: String, isDark: Boolean): Int {
        val parsed = try {
            val cleaned = hex.removePrefix("#")
            if (cleaned.length == 6) {
                (0xFF000000L or cleaned.toLong(16)).toInt()
            } else {
                0xFF1B5599.toInt()
            }
        } catch (_: Exception) {
            0xFF1B5599.toInt()
        }
        if (!isDark) return parsed
        return if (ColorUtils.calculateLuminance(parsed) < 0.25) {
            ColorUtils.blendARGB(parsed, 0xFFFFFFFF.toInt(), 0.38f)
        } else {
            parsed
        }
    }
}
