package com.jeffcoonen.oscilla.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

data class CsvMeasurementRow(
    val watchId: String,
    val brand: String,
    val model: String,
    val measuredAtEpochMs: Long,
    val watchDisplayedTime: String,
    val offsetMs: Long,
    val detectionMethod: DetectionMethod,
    val ntpSource: String,
    val ntpRttMs: Long,
    val notes: String?,
    val isResetBaseline: Boolean = false
)

data class CsvParseResult(
    val rows: List<CsvMeasurementRow>,
    val skippedRows: Int
)

data class CsvImportSummary(
    val watchesCreated: Int,
    val measurementsImported: Int,
    val duplicatesSkipped: Int,
    val invalidRowsSkipped: Int
)

object CsvExporter {
    private val isoUtcFormat: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    private val isoUtcNoMillisFormat: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    fun buildCsv(watches: List<Watch>, measurements: List<Measurement>): String {
        val watchMap = watches.associateBy { it.id }
        val sb = StringBuilder()
        sb.appendLine(
            "watch_id,brand,model,measured_at_iso_utc,watch_displayed_time,offset_ms,offset_seconds,detection_method,ntp_source,ntp_rtt_ms,notes,is_reset_baseline"
        )
        val sorted = measurements.sortedBy { it.measuredAtEpochMs }
        for (m in sorted) {
            val w = watchMap[m.watchId]
            val iso = isoUtcFormat.format(Date(m.measuredAtEpochMs))
            val offsetSec = String.format(Locale.US, "%.3f", m.offsetMs / 1000.0)
            sb.append(escape(m.watchId)).append(',')
            sb.append(escape(w?.brand.orEmpty())).append(',')
            sb.append(escape(w?.model.orEmpty())).append(',')
            sb.append(escape(iso)).append(',')
            sb.append(escape(m.watchDisplayedTime)).append(',')
            sb.append(m.offsetMs).append(',')
            sb.append(offsetSec).append(',')
            sb.append(escape(m.detectionMethod)).append(',')
            sb.append(escape(m.ntpSource)).append(',')
            sb.append(m.ntpRttMs).append(',')
            sb.append(escape(m.notes.orEmpty())).append(',')
            sb.appendLine(m.isResetBaseline)
        }
        return sb.toString()
    }

    fun parseCsv(csvContent: String): Result<CsvParseResult> {
        return try {
            val cleaned = csvContent.removePrefix("\uFEFF")
            val records = parseRfc4180Records(cleaned)
            if (records.isEmpty()) {
                return Result.failure(IllegalArgumentException("CSV file is empty."))
            }

            val header = records.first().map { it.trim().lowercase(Locale.US) }
            val idxWatchId = header.indexOf("watch_id")
            val idxBrand = header.indexOf("brand")
            val idxModel = header.indexOf("model")
            val idxMeasuredAt = header.indexOf("measured_at_iso_utc")
            val idxDisplayed = header.indexOf("watch_displayed_time")
            val idxOffsetMs = header.indexOf("offset_ms")
            val idxOffsetSec = header.indexOf("offset_seconds")
            val idxMethod = header.indexOf("detection_method")
            val idxNtpSource = header.indexOf("ntp_source")
            val idxNtpRtt = header.indexOf("ntp_rtt_ms")
            val idxNotes = header.indexOf("notes")
            val idxIsResetBaseline = header.indexOf("is_reset_baseline")

            if (idxMeasuredAt < 0 || idxDisplayed < 0 || (idxOffsetMs < 0 && idxOffsetSec < 0)) {
                return Result.failure(
                    IllegalArgumentException("Unrecognized CSV format. Expected Oscilla export columns.")
                )
            }

            fun field(rec: List<String>, idx: Int): String =
                if (idx in rec.indices) rec[idx].trim() else ""

            val rows = mutableListOf<CsvMeasurementRow>()
            var skipped = 0

            for (i in 1 until records.size) {
                val rec = records[i]
                if (rec.all { it.isBlank() }) continue

                val epochMs = parseIsoUtcEpochMs(field(rec, idxMeasuredAt))
                val displayed = field(rec, idxDisplayed)
                val offsetMs = field(rec, idxOffsetMs).toLongOrNull()
                    ?: field(rec, idxOffsetSec).toDoubleOrNull()?.times(1000.0)?.roundToLong()

                if (epochMs == null || epochMs <= 0L || displayed.isEmpty() || offsetMs == null) {
                    skipped++
                    continue
                }

                val watchId = field(rec, idxWatchId)
                val brand = field(rec, idxBrand)
                val model = field(rec, idxModel)
                if (watchId.isEmpty() && brand.isEmpty() && model.isEmpty()) {
                    skipped++
                    continue
                }

                val method = DetectionMethod.fromRaw(field(rec, idxMethod))
                val ntpSource = field(rec, idxNtpSource).ifEmpty { "NTP" }
                val ntpRtt = field(rec, idxNtpRtt).toLongOrNull()?.coerceIn(0L, 60_000L) ?: 0L
                val notes = if (idxNotes in rec.indices) rec[idxNotes].trim().takeIf { it.isNotEmpty() } else null
                val resetRaw = field(rec, idxIsResetBaseline).lowercase(Locale.US)
                val isResetBaseline = resetRaw == "true" || resetRaw == "1"

                rows.add(
                    CsvMeasurementRow(
                        watchId = watchId,
                        brand = brand,
                        model = model,
                        measuredAtEpochMs = epochMs,
                        watchDisplayedTime = displayed,
                        offsetMs = offsetMs.coerceIn(-43_200_000L, 43_200_000L),
                        detectionMethod = method,
                        ntpSource = ntpSource,
                        ntpRttMs = ntpRtt,
                        notes = notes,
                        isResetBaseline = isResetBaseline
                    )
                )
            }

            if (rows.isEmpty()) {
                return Result.failure(IllegalArgumentException("No valid measurements found in CSV."))
            }

            Result.success(CsvParseResult(rows = rows, skippedRows = skipped))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun readFromUri(context: Context, uri: Uri): Result<String> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                Result.success(input.bufferedReader(Charsets.UTF_8).readText())
            } ?: Result.failure(IllegalStateException("Unable to open selected CSV file."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun writeToUri(context: Context, uri: Uri, csvContent: String): Result<Unit> {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(csvContent.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: error("Unable to open output stream for destination file.")
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun createShareIntent(context: Context, fileName: String, csvContent: String): Intent {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val csvFile = File(exportDir, fileName)
        csvFile.writeText(csvContent, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            csvFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Oscilla Watch Accuracy Export")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun defaultFileName(watchName: String? = null): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val slug = watchName
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9]+"), "_")
            ?.trim('_')
            ?.take(28)
            ?.takeIf { it.isNotEmpty() }
        return if (slug != null) "oscilla_${slug}_$stamp.csv" else "oscilla_all_watches_$stamp.csv"
    }

    private fun parseIsoUtcEpochMs(raw: String): Long? {
        if (raw.isEmpty()) return null
        val millis = try {
            isoUtcFormat.parse(raw)?.time
        } catch (_: ParseException) {
            null
        }
        if (millis != null) return millis
        return try {
            isoUtcNoMillisFormat.parse(raw)?.time
        } catch (_: ParseException) {
            null
        }
    }

    private fun parseRfc4180Records(input: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = input.length

        while (i < len) {
            val c = input[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && input[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        if (i + 1 < len && input[i + 1] == '\n') i++
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }

        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            records.add(currentRow)
        }
        return records
    }

    private fun escape(value: String): String {
        return if (value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }
}
