package com.jeffcoonen.oscilla

import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.OffsetSeverity
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.data.WatchDriftStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HorologyFormatterTest {

    private val nowMs = 1_700_000_000_000L
    private val minuteMs = 60_000L
    private val hourMs = 3_600_000L
    private val dayMs = 86_400_000L

    @Test
    fun formatTimeSince_clampsNegativeSkewToJustNow() {
        assertEquals("Just now", HorologyFormatter.formatTimeSince(nowMs + 15_000L, nowMs))
        assertEquals("Just now", HorologyFormatter.formatTimeSince(nowMs, nowMs))
    }

    @Test
    fun formatTimeSince_formatsSecondsMinutesHoursDaysWeeksMonthsYears() {
        assertEquals("Just now", HorologyFormatter.formatTimeSince(nowMs - 45_000L, nowMs))
        assertEquals("Just now", HorologyFormatter.formatTimeSince(nowMs - (minuteMs - 1L), nowMs))

        assertEquals("1m ago", HorologyFormatter.formatTimeSince(nowMs - minuteMs, nowMs))
        assertEquals("59m ago", HorologyFormatter.formatTimeSince(nowMs - 59L * minuteMs, nowMs))

        assertEquals("1h ago", HorologyFormatter.formatTimeSince(nowMs - hourMs, nowMs))
        assertEquals("23h ago", HorologyFormatter.formatTimeSince(nowMs - 23L * hourMs, nowMs))

        assertEquals("1d ago", HorologyFormatter.formatTimeSince(nowMs - dayMs, nowMs))
        assertEquals("13d ago", HorologyFormatter.formatTimeSince(nowMs - 13L * dayMs, nowMs))

        assertEquals("2w ago", HorologyFormatter.formatTimeSince(nowMs - 14L * dayMs, nowMs))
        assertEquals("8w ago", HorologyFormatter.formatTimeSince(nowMs - 59L * dayMs, nowMs))

        assertEquals("2mo ago", HorologyFormatter.formatTimeSince(nowMs - 60L * dayMs, nowMs))
        assertEquals("12mo ago", HorologyFormatter.formatTimeSince(nowMs - 364L * dayMs, nowMs))

        assertEquals("1y ago", HorologyFormatter.formatTimeSince(nowMs - 365L * dayMs, nowMs))
        assertEquals("2y ago", HorologyFormatter.formatTimeSince(nowMs - 800L * dayMs, nowMs))
    }

    @Test
    fun formatLastMeasuredLabel_handlesNullAndAllTimeBuckets() {
        assertEquals("Never measured", HorologyFormatter.formatLastMeasuredLabel(null, nowMs))
        assertEquals("Measured just now", HorologyFormatter.formatLastMeasuredLabel(nowMs + 5_000L, nowMs))
        assertEquals("Measured just now", HorologyFormatter.formatLastMeasuredLabel(nowMs - 30_000L, nowMs))
        assertEquals("Measured 5m ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 5L * minuteMs, nowMs))
        assertEquals("Measured 3h ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 3L * hourMs, nowMs))
        assertEquals("Measured 4d ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 4L * dayMs, nowMs))
        assertEquals("Measured 3w ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 21L * dayMs, nowMs))
        assertEquals("Measured 3mo ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 90L * dayMs, nowMs))
        assertEquals("Measured 2y ago", HorologyFormatter.formatLastMeasuredLabel(nowMs - 730L * dayMs, nowMs))
    }

    @Test
    fun watchDriftStats_computesSecondEquivalenceRatios() {
        val watch = Watch(id = "w1", brand = "DigitalLab", model = "Chrono-01")

        // Null drift -> null ratios
        val noDrift = WatchDriftStats(
            watch = watch,
            measurementCount = 1,
            latestMeasurement = null,
            driftSecPerDay = null,
            driftSecPerMonth = null,
            minOffsetSec = null,
            maxOffsetSec = null
        )
        assertNull(noDrift.trueSecondsPerWatchSecond)
        assertNull(noDrift.watchSecondsPerTrueSecond)

        // Zero drift -> exact 1.0
        val zeroDrift = noDrift.copy(driftSecPerDay = 0.0)
        assertEquals(1.0, zeroDrift.trueSecondsPerWatchSecond!!, 1e-12)
        assertEquals(1.0, zeroDrift.watchSecondsPerTrueSecond!!, 1e-12)

        // Fast watch (+8.64 s/day = +100 ppm): 1 watch second < 1 true second, 1 true second > 1 watch second
        val fastWatch = noDrift.copy(driftSecPerDay = 8.64)
        assertEquals(86400.0 / 86408.64, fastWatch.trueSecondsPerWatchSecond!!, 1e-12)
        assertEquals(86408.64 / 86400.0, fastWatch.watchSecondsPerTrueSecond!!, 1e-12)
        assertTrue(fastWatch.trueSecondsPerWatchSecond!! < 1.0)
        assertTrue(fastWatch.watchSecondsPerTrueSecond!! > 1.0)

        // Slow watch (-8.64 s/day = -100 ppm): 1 watch second > 1 true second, 1 true second < 1 watch second
        val slowWatch = noDrift.copy(driftSecPerDay = -8.64)
        assertEquals(86400.0 / 86391.36, slowWatch.trueSecondsPerWatchSecond!!, 1e-12)
        assertEquals(86391.36 / 86400.0, slowWatch.watchSecondsPerTrueSecond!!, 1e-12)
        assertTrue(slowWatch.trueSecondsPerWatchSecond!! > 1.0)
        assertTrue(slowWatch.watchSecondsPerTrueSecond!! < 1.0)
    }

    @Test
    fun formatSecondEquivalence_formatsExpectedPhrasingAndPrecision() {
        val watchSecRatio = 86_400.0 / 86_400.50 // +0.50 s/day fast
        val trueSecRatio = 86_400.50 / 86_400.0

        val line1 = HorologyFormatter.formatWatchSecondToTrueSeconds(watchSecRatio)
        val line2 = HorologyFormatter.formatTrueSecondToWatchSeconds(trueSecRatio)

        assertNotNull(line1)
        assertEquals("1 second on this watch is equal to 0.9999942 true seconds", line1)
        assertEquals("1 true second is equal to 1.0000058 seconds on this watch", line2)
    }

    @Test
    fun formatAtomicClockParts_respects12hAnd24hModesAndPmIndicator() {
        val utc = TimeZone.getTimeZone("UTC")
        fun utcMs(hour: Int, minute: Int, second: Int): Long = Calendar.getInstance(utc).apply {
            set(2026, Calendar.DECEMBER, 13, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val midnight12 = HorologyFormatter.formatAtomicClockParts(utcMs(0, 5, 9), is24Hour = false, timeZone = utc)
        assertEquals("12:05:09", midnight12.hms)
        assertFalse(midnight12.isPm)
        assertEquals("00:05:09", HorologyFormatter.formatAtomicClockParts(utcMs(0, 5, 9), is24Hour = true, timeZone = utc).hms)

        val morning12 = HorologyFormatter.formatAtomicClockParts(utcMs(9, 15, 30), is24Hour = false, timeZone = utc)
        assertEquals(" 9:15:30", morning12.hms)
        assertFalse(morning12.isPm)
        assertEquals("09:15:30", HorologyFormatter.formatAtomicClockParts(utcMs(9, 15, 30), is24Hour = true, timeZone = utc).hms)

        val noon12 = HorologyFormatter.formatAtomicClockParts(utcMs(12, 0, 0), is24Hour = false, timeZone = utc)
        assertEquals("12:00:00", noon12.hms)
        assertTrue(noon12.isPm)
        assertEquals("12:00:00", HorologyFormatter.formatAtomicClockParts(utcMs(12, 0, 0), is24Hour = true, timeZone = utc).hms)

        val evening12 = HorologyFormatter.formatAtomicClockParts(utcMs(18, 6, 14), is24Hour = false, timeZone = utc)
        assertEquals(" 6:06:14", evening12.hms)
        assertTrue(evening12.isPm)
        assertEquals("18:06:14", HorologyFormatter.formatAtomicClockParts(utcMs(18, 6, 14), is24Hour = true, timeZone = utc).hms)
    }

    @Test
    fun classifyOffsetSeverity_isSymmetricAndUsesAbsoluteDistanceThresholds() {
        val goodValues = listOf(0L, 150L, -150L, 1_000L, -1_000L)
        val moderateValues = listOf(1_001L, -1_001L, 5_000L, -5_000L, 10_000L, -10_000L)
        val largeValues = listOf(10_001L, -10_001L, 60_000L, -60_000L, Long.MIN_VALUE, Long.MAX_VALUE)

        goodValues.forEach {
            assertEquals("Expected GOOD for $it", OffsetSeverity.GOOD, HorologyFormatter.classifyOffsetSeverity(it))
        }
        moderateValues.forEach {
            assertEquals("Expected MODERATE for $it", OffsetSeverity.MODERATE, HorologyFormatter.classifyOffsetSeverity(it))
        }
        largeValues.forEach {
            assertEquals("Expected LARGE for $it", OffsetSeverity.LARGE, HorologyFormatter.classifyOffsetSeverity(it))
        }

        val symmetricPairs = listOf(150L, 500L, 1_000L, 1_001L, 5_000L, 10_000L, 10_001L, 60_000L)
        symmetricPairs.forEach { magnitude ->
            assertEquals(
                "Severity should match for +$magnitude and -$magnitude",
                HorologyFormatter.classifyOffsetSeverity(magnitude),
                HorologyFormatter.classifyOffsetSeverity(-magnitude)
            )
        }
    }
}
