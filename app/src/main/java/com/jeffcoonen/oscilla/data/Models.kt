package com.jeffcoonen.oscilla.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

enum class DetectionMethod {
    CAMERA_AUTO,
    MANUAL_TAP;

    companion object {
        fun fromRaw(raw: String?): DetectionMethod {
            return entries.firstOrNull { it.name == raw } ?: CAMERA_AUTO
        }
    }
}

@Entity(tableName = "watches")
data class Watch(
    @PrimaryKey val id: String,
    val brand: String,
    val model: String,
    val caliberNotes: String? = null,
    val colorHex: String = "#28516E",
    val ratedSecPerMonth: Double? = null,
    val faceImageUpdatedAtMs: Long = 0L,
    val sortOrder: Int = 0,
    val resetPendingAtMs: Long? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val displayName: String
        get() = listOf(brand.trim(), model.trim()).filter { it.isNotEmpty() }.joinToString(" ")
}

@Entity(
    tableName = "measurements",
    foreignKeys = [
        ForeignKey(
            entity = Watch::class,
            parentColumns = ["id"],
            childColumns = ["watchId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["watchId"]),
        Index(value = ["measuredAtEpochMs"])
    ]
)
data class Measurement(
    @PrimaryKey val id: String,
    val watchId: String,
    val measuredAtEpochMs: Long,
    val watchDisplayedTime: String,
    val offsetMs: Long,
    val detectionMethod: String = DetectionMethod.CAMERA_AUTO.name,
    val ntpSource: String = "",
    val ntpRttMs: Long = 0L,
    val notes: String? = null,
    val isResetBaseline: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val offsetSeconds: Double
        get() = offsetMs / 1000.0

    val method: DetectionMethod
        get() = DetectionMethod.fromRaw(detectionMethod)
}

data class WatchDriftStats(
    val watch: Watch,
    val measurementCount: Int,
    val latestMeasurement: Measurement?,
    val driftSecPerDay: Double?,
    val driftSecPerMonth: Double?,
    val minOffsetSec: Double?,
    val maxOffsetSec: Double?,
    val runCount: Int = 1,
    val currentRunDriftSecPerDay: Double? = null
) {
    /** How many true seconds elapse during 1 second on this watch (< 1 if fast, > 1 if slow). */
    val trueSecondsPerWatchSecond: Double?
        get() = driftSecPerDay?.let { d ->
            val denom = 86_400.0 + d
            if (denom > 1.0) 86_400.0 / denom else null
        }

    /** How many seconds elapse on this watch during 1 true second (> 1 if fast, < 1 if slow). */
    val watchSecondsPerTrueSecond: Double?
        get() = driftSecPerDay?.let { d ->
            val num = 86_400.0 + d
            if (num > 1.0) num / 86_400.0 else null
        }
}

enum class ChartTimeRange(val label: String, val durationMs: Long?) {
    DAYS_7("7D", 7L * 24L * 3600L * 1000L),
    DAYS_30("30D", 30L * 24L * 3600L * 1000L),
    DAYS_90("90D", 90L * 24L * 3600L * 1000L),
    ALL("ALL", null)
}

object HorologyAnalytics {
    private const val MS_PER_DAY = 86_400_000.0

    /**
     * Splits chronologically sorted measurements into contiguous runs whenever a subsequent
     * measurement starts a post-reset baseline (`isResetBaseline == true`).
     */
    fun splitIntoRuns(sorted: List<Measurement>): List<List<Measurement>> {
        if (sorted.isEmpty()) return emptyList()
        val runs = mutableListOf<MutableList<Measurement>>()
        var currentRun = mutableListOf<Measurement>()
        for ((index, measurement) in sorted.withIndex()) {
            if (index > 0 && measurement.isResetBaseline && currentRun.isNotEmpty()) {
                runs.add(currentRun)
                currentRun = mutableListOf()
            }
            currentRun.add(measurement)
        }
        if (currentRun.isNotEmpty()) {
            runs.add(currentRun)
        }
        return runs
    }

    /**
     * Computes pooled within-segment ordinary least-squares drift rate (seconds/day) across all
     * continuous runs between resets, giving each run its own free intercept while sharing the
     * crystal's slope weighted by each run's time variance.
     */
    fun computeStats(watch: Watch, measurements: List<Measurement>): WatchDriftStats {
        val sorted = measurements.sortedBy { it.measuredAtEpochMs }
        if (sorted.isEmpty()) {
            return WatchDriftStats(
                watch = watch,
                measurementCount = 0,
                latestMeasurement = null,
                driftSecPerDay = null,
                driftSecPerMonth = null,
                minOffsetSec = null,
                maxOffsetSec = null,
                runCount = 0,
                currentRunDriftSecPerDay = null
            )
        }

        val runs = splitIntoRuns(sorted)
        val offsets = sorted.map { it.offsetSeconds }
        val driftPerDay = computePooledRegressionSecPerDay(runs)
        val currentRunDriftPerDay = if (runs.size > 1) {
            computePooledRegressionSecPerDay(listOf(runs.last()))
        } else {
            null
        }
        return WatchDriftStats(
            watch = watch,
            measurementCount = sorted.size,
            latestMeasurement = sorted.last(),
            driftSecPerDay = driftPerDay,
            driftSecPerMonth = driftPerDay?.times(30.4375),
            minOffsetSec = offsets.minOrNull(),
            maxOffsetSec = offsets.maxOrNull(),
            runCount = runs.size,
            currentRunDriftSecPerDay = currentRunDriftPerDay
        )
    }

    private fun computePooledRegressionSecPerDay(runs: List<List<Measurement>>): Double? {
        var totalNum = 0.0
        var totalDen = 0.0
        for (run in runs) {
            if (run.size < 2) continue
            val t0 = run.first().measuredAtEpochMs
            val spanMs = run.last().measuredAtEpochMs - t0
            if (spanMs < 60_000L) continue

            val xs = run.map { (it.measuredAtEpochMs - t0) / MS_PER_DAY }
            val ys = run.map { it.offsetSeconds }
            val meanX = xs.average()
            val meanY = ys.average()

            for (i in xs.indices) {
                val dx = xs[i] - meanX
                totalNum += dx * (ys[i] - meanY)
                totalDen += dx * dx
            }
        }
        if (totalDen <= 1e-12) return null
        return totalNum / totalDen
    }
}

data class AtomicClockDisplayParts(
    val hms: String,
    val is24Hour: Boolean,
    val isPm: Boolean
)

enum class OffsetSeverity {
    GOOD,
    MODERATE,
    LARGE
}

object HorologyFormatter {
    const val OFFSET_GOOD_THRESHOLD_MS: Long = 1_000L
    const val OFFSET_MODERATE_THRESHOLD_MS: Long = 10_000L

    private val HMS_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    private val SHORT_DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)
    private val AXIS_HOUR_MIN_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val AXIS_MONTH_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val AXIS_MONTH_YEAR_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yy", Locale.US)

    fun classifyOffsetSeverity(offsetMs: Long): OffsetSeverity {
        val magnitude = if (offsetMs == Long.MIN_VALUE) Long.MAX_VALUE else abs(offsetMs)
        return when {
            magnitude <= OFFSET_GOOD_THRESHOLD_MS -> OffsetSeverity.GOOD
            magnitude <= OFFSET_MODERATE_THRESHOLD_MS -> OffsetSeverity.MODERATE
            else -> OffsetSeverity.LARGE
        }
    }

    fun formatOffsetSeconds(offsetMs: Long, decimals: Int = 3): String {
        val sec = offsetMs / 1000.0
        val sign = if (sec >= 0.0) "+" else "-"
        return String.format(Locale.US, "%s%.${decimals}f s", sign, abs(sec))
    }

    fun formatDriftRate(secPerDay: Double): String {
        val sign = if (secPerDay >= 0.0) "+" else "-"
        return String.format(Locale.US, "%s%.2f s/d", sign, abs(secPerDay))
    }

    fun formatMonthlyDrift(secPerMonth: Double): String {
        val sign = if (secPerMonth >= 0.0) "+" else "-"
        return String.format(Locale.US, "%s%.1f s/mo", sign, abs(secPerMonth))
    }

    fun formatOffsetVerdict(offsetMs: Long): String {
        return when {
            abs(offsetMs) <= 150L -> "ON TIME"
            offsetMs > 0L -> "FAST"
            else -> "SLOW"
        }
    }

    fun formatAtomicClockHms(epochMs: Long): String {
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(HMS_FORMATTER)
    }

    fun formatAtomicClockParts(
        epochMs: Long,
        is24Hour: Boolean,
        timeZone: TimeZone = TimeZone.getDefault()
    ): AtomicClockDisplayParts {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = epochMs
        }
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)
        val isPm = hour24 >= 12
        val hms = if (is24Hour) {
            String.format(Locale.US, "%02d:%02d:%02d", hour24, minute, second)
        } else {
            val hour12 = when (val h = hour24 % 12) {
                0 -> 12
                else -> h
            }
            val hourText = if (hour12 < 10) " $hour12" else "$hour12"
            String.format(Locale.US, "%s:%02d:%02d", hourText, minute, second)
        }
        return AtomicClockDisplayParts(
            hms = hms,
            is24Hour = is24Hour,
            isPm = isPm
        )
    }

    fun formatAtomicClockMillis(epochMs: Long): String {
        val ms = ((epochMs % 1000L) + 1000L) % 1000L
        return String.format(Locale.US, ".%03d", ms)
    }

    fun formatShortDateTime(epochMs: Long): String {
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(SHORT_DATE_TIME_FORMATTER)
    }

    fun formatDateAxis(epochMs: Long, spanMs: Long): String {
        val formatter = when {
            spanMs < 24L * 3600L * 1000L -> AXIS_HOUR_MIN_FORMATTER
            spanMs < 180L * 24L * 3600L * 1000L -> AXIS_MONTH_DAY_FORMATTER
            else -> AXIS_MONTH_YEAR_FORMATTER
        }
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(formatter)
    }

    fun formatTimeSince(epochMs: Long, nowEpochMs: Long = System.currentTimeMillis()): String {
        val elapsedMs = (nowEpochMs - epochMs).coerceAtLeast(0L)
        return when {
            elapsedMs < 60_000L -> "Just now"
            elapsedMs < 3_600_000L -> "${elapsedMs / 60_000L}m ago"
            elapsedMs < 86_400_000L -> "${elapsedMs / 3_600_000L}h ago"
            elapsedMs < 14L * 86_400_000L -> "${elapsedMs / 86_400_000L}d ago"
            elapsedMs < 60L * 86_400_000L -> "${elapsedMs / (7L * 86_400_000L)}w ago"
            elapsedMs < 365L * 86_400_000L -> "${elapsedMs / (30L * 86_400_000L)}mo ago"
            else -> "${elapsedMs / (365L * 86_400_000L)}y ago"
        }
    }

    fun formatLastMeasuredLabel(
        latestMeasurementEpochMs: Long?,
        nowEpochMs: Long = System.currentTimeMillis()
    ): String {
        if (latestMeasurementEpochMs == null) return "Never measured"
        val timeSince = formatTimeSince(latestMeasurementEpochMs, nowEpochMs)
        return if (timeSince == "Just now") "Measured just now" else "Measured $timeSince"
    }

    fun formatSecondEquivalence(value: Double, decimals: Int = 7): String {
        return String.format(Locale.US, "%.${decimals}f", value)
    }

    fun formatWatchSecondToTrueSeconds(trueSecondsPerWatchSecond: Double): String {
        return "1 second on this watch is equal to ${formatSecondEquivalence(trueSecondsPerWatchSecond)} true seconds"
    }

    fun formatTrueSecondToWatchSeconds(watchSecondsPerTrueSecond: Double): String {
        return "1 true second is equal to ${formatSecondEquivalence(watchSecondsPerTrueSecond)} seconds on this watch"
    }
}
