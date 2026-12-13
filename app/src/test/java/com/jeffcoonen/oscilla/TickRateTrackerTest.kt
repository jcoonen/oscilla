package com.jeffcoonen.oscilla

import com.jeffcoonen.oscilla.camera.HistoricalComparisonVerdict
import com.jeffcoonen.oscilla.camera.TickRateAnalyzer
import com.jeffcoonen.oscilla.camera.TickRatePhase
import com.jeffcoonen.oscilla.camera.TickRateTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TickRateTrackerTest {

    private val width = 320
    private val height = 128

    // 7-segment masks: [a, b, c, d, e, f, g]
    private val segTable = arrayOf(
        booleanArrayOf(true, true, true, true, true, true, false),   // 0
        booleanArrayOf(false, true, true, false, false, false, false), // 1
        booleanArrayOf(true, true, false, true, true, false, true),  // 2
        booleanArrayOf(true, true, true, true, false, false, true),  // 3
        booleanArrayOf(false, true, true, false, false, true, true), // 4
        booleanArrayOf(true, false, true, true, false, true, true),  // 5
        booleanArrayOf(true, false, true, true, true, true, true),   // 6
        booleanArrayOf(true, true, true, false, false, false, false), // 7
        booleanArrayOf(true, true, true, true, true, true, true),    // 8
        booleanArrayOf(true, true, true, true, false, true, true)    // 9
    )

    @Test
    fun analyzeObservations_computesExactPeriodDriftAndEquivalenceRatios() {
        assertNull(TickRateAnalyzer.analyzeObservations(emptyList()))
        assertNull(TickRateAnalyzer.analyzeObservations(listOf(0 to 1000.0, 1 to 2000.0)))

        // Fast watch: period = 999.0 ms -> +86.486486 s/day (+1001 ppm)
        val fastObs = (0..9).map { k -> k to (10_000.0 + k * 999.0) }
        val fast = TickRateAnalyzer.analyzeObservations(fastObs)
        assertNotNull(fast)
        fast!!
        assertEquals(999.0, fast.periodMs, 1e-6)
        assertEquals(0.999, fast.trueSecondsPerWatchSecond, 1e-7)
        assertEquals(1000.0 / 999.0, fast.watchSecondsPerTrueSecond, 1e-7)
        assertEquals(86_400.0 * (1000.0 / 999.0 - 1.0), fast.impliedDriftSecPerDay, 1e-3)
        assertEquals(HistoricalComparisonVerdict.NO_HISTORICAL_DATA, fast.comparisonVerdict)

        // Dropped tick index resilience: skip tick 3 and 7, keep exact slope
        val gappedObs = listOf(0, 1, 2, 4, 5, 6, 8, 9).map { k -> k to (5000.0 + k * 1000.5) }
        val gapped = TickRateAnalyzer.analyzeObservations(gappedObs)!!
        assertEquals(1000.5, gapped.periodMs, 1e-6)
        assertEquals(86_400.0 * (1000.0 / 1000.5 - 1.0), gapped.impliedDriftSecPerDay, 1e-3)
    }

    @Test
    fun analyzeObservations_verdictsMatchConvergingAndDivergingStates() {
        // Few noisy ticks -> wide margin -> CONVERGING when history is close
        val noisyShort = (0..5).map { k ->
            val noise = if (k % 2 == 0) 2.5 else -2.5
            k to (1000.0 + k * 1000.0 + noise)
        }
        val conv = TickRateAnalyzer.analyzeObservations(noisyShort, historicalDriftSecPerDay = 0.5)!!
        assertEquals(HistoricalComparisonVerdict.CONVERGING, conv.comparisonVerdict)
        assertTrue(conv.driftMargin95SecPerDay > 2.5)

        // Long steady run matching +8.64 s/day (period = 1000 / (1 + 0.0001) ≈ 999.90001 ms)
        val targetPeriod = 86_400_000.0 / 86_408.64
        val longMatch = (0..180).map { k ->
            val smallNoise = ((k % 3) - 1) * 0.15
            k to (1000.0 + k * targetPeriod + smallNoise)
        }
        val matched = TickRateAnalyzer.analyzeObservations(longMatch, historicalDriftSecPerDay = 8.64)!!
        assertEquals(HistoricalComparisonVerdict.MATCHES_HISTORICAL, matched.comparisonVerdict)
        assertTrue(matched.driftMargin95SecPerDay < 2.5)

        // Same run compared against -15.0 s/day history -> DIVERGES
        val diverged = TickRateAnalyzer.analyzeObservations(longMatch, historicalDriftSecPerDay = -15.0)!!
        assertEquals(HistoricalComparisonVerdict.DIVERGES_FROM_HISTORICAL, diverged.comparisonVerdict)
        assertTrue(abs(diverged.deltaFromHistoricalSecPerDay!! - 23.64) < 0.5)
    }

    @Test
    fun tickRateTracker_locksAndMeasuresFastWatchContinuouslyAt60Fps() {
        // Simulate a fast clock (+150.0 s/day => period = 998.2669 ms) at 60 fps (16.6667 ms)
        val truePeriodMs = 86_400_000.0 / (86_400.0 + 150.0)
        val snap = simulate60FpsWatchRun(
            truePeriodMs = truePeriodMs,
            durationSec = 16.0,
            historicalDriftSecPerDay = 150.0
        )

        assertEquals(TickRatePhase.TRACKING, snap.phase)
        assertNotNull(snap.detectedSecondsRoi)
        val analysis = snap.analysis
        assertNotNull("Expected analysis after 16s of 60fps frames", analysis)
        analysis!!
        assertTrue("Expected >= 8 tracked ticks, got ${analysis.tickCount}", analysis.tickCount >= 8)
        assertEquals(0, snap.droppedTicks)
        assertTrue(
            "Expected implied drift near +150 s/d, got ${analysis.impliedDriftSecPerDay} ± ${analysis.driftMargin95SecPerDay}",
            abs(analysis.impliedDriftSecPerDay - 150.0) < 35.0
        )
        assertTrue(analysis.trueSecondsPerWatchSecond < 1.0)
        assertTrue(analysis.watchSecondsPerTrueSecond > 1.0)
    }

    @Test
    fun tickRateTracker_locksAndMeasuresSlowWatchContinuouslyAt60Fps() {
        // Simulate a slow clock (-120.0 s/day => period = 1001.3908 ms) at 60 fps
        val truePeriodMs = 86_400_000.0 / (86_400.0 - 120.0)
        val snap = simulate60FpsWatchRun(
            truePeriodMs = truePeriodMs,
            durationSec = 16.0,
            historicalDriftSecPerDay = -120.0
        )

        assertEquals(TickRatePhase.TRACKING, snap.phase)
        val analysis = snap.analysis
        assertNotNull(analysis)
        analysis!!
        assertTrue("Expected >= 8 tracked ticks, got ${analysis.tickCount}", analysis.tickCount >= 8)
        assertTrue(
            "Expected implied drift near -120 s/d, got ${analysis.impliedDriftSecPerDay}",
            abs(analysis.impliedDriftSecPerDay - (-120.0)) < 35.0
        )
        assertTrue(analysis.trueSecondsPerWatchSecond > 1.0)
        assertTrue(analysis.watchSecondsPerTrueSecond < 1.0)
    }

    private fun simulate60FpsWatchRun(
        truePeriodMs: Double,
        durationSec: Double,
        historicalDriftSecPerDay: Double
    ): com.jeffcoonen.oscilla.camera.TickRateSnapshot {
        val tracker = TickRateTracker(width, height)
        val dtMs = 1000.0 / 60.0
        val rampMs = 20.0
        val totalFrames = (durationSec * 60.0).toInt()
        val cache = HashMap<Int, ByteArray>()

        fun frameForSec(secMod: Int): ByteArray {
            return cache.getOrPut(secMod) { renderWatchScene(minutes = 12, seconds = secMod) }
        }

        var latest = tracker.onAlignmentLost(historicalDriftSecPerDay)
        val blended = ByteArray(width * height)
        val tStart = 10_000.0

        for (f in 0 until totalFrames) {
            val t = tStart + f * dtMs
            val rel = t - 10_420.0 // arbitrary phase offset inside first second
            val rawTick = kotlin.math.floor(rel / truePeriodMs).toInt()
            val tickOnset = 10_420.0 + rawTick * truePeriodMs
            val intoTick = t - tickOnset

            val prevSec = ((rawTick % 60) + 60) % 60
            val currSec = (((rawTick + 1) % 60) + 60) % 60
            val buf = if (intoTick in 0.0..rampMs) {
                val alpha = (intoTick / rampMs).toFloat().coerceIn(0f, 1f)
                val f0 = frameForSec(prevSec)
                val f1 = frameForSec(currSec)
                for (i in blended.indices) {
                    val v0 = f0[i].toInt() and 0xFF
                    val v1 = f1[i].toInt() and 0xFF
                    blended[i] = (v0 + (v1 - v0) * alpha).roundToInt().coerceIn(0, 255).toByte()
                }
                blended
            } else if (intoTick < 0.0) {
                frameForSec(prevSec)
            } else {
                frameForSec(currSec)
            }

            latest = tracker.pushAlignedFrame(
                timestampMs = t,
                alignedLuma = buf,
                alignmentMad = 0.004f,
                sharpnessScore = 80f,
                sensitivity = 0.65f,
                lowContrastMode = false,
                historicalDriftSecPerDay = historicalDriftSecPerDay
            )
        }
        return latest
    }

    private fun renderWatchScene(minutes: Int, seconds: Int): ByteArray {
        val img = ByteArray(width * height) { 210.toByte() }
        // Dark metallic bezel around watch LCD
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (x < 18 || x >= width - 18 || y < 8 || y >= height - 8) {
                    img[y * width + x] = 65.toByte()
                }
            }
        }

        val digitH = 66
        val digitW = 34
        val topY = 34
        val fg = 28

        drawDigit(img, (minutes / 10) % 10, 28, topY, digitW, digitH, fg)
        drawDigit(img, minutes % 10, 74, topY, digitW, digitH, fg)

        // Colon
        drawBlock(img, 120, topY + 18, 6, 7, fg)
        drawBlock(img, 120, topY + 42, 6, 7, fg)

        // Seconds (slightly right)
        val secW = 28
        val secH = 54
        drawDigit(img, (seconds / 10) % 10, 198, topY + 8, secW, secH, fg)
        drawDigit(img, seconds % 10, 238, topY + 8, secW, secH, fg)
        return img
    }

    private fun drawDigit(
        img: ByteArray,
        digit: Int,
        x0: Int,
        y0: Int,
        w: Int,
        h: Int,
        fg: Int
    ) {
        val t = 5
        val segs = segTable[digit.coerceIn(0, 9)]
        val midY = y0 + h / 2 - t / 2
        if (segs[0]) drawBlock(img, x0 + t, y0, w - 2 * t, t, fg)
        if (segs[1]) drawBlock(img, x0 + w - t, y0 + t, t, h / 2 - t, fg)
        if (segs[2]) drawBlock(img, x0 + w - t, y0 + h / 2, t, h / 2 - t, fg)
        if (segs[3]) drawBlock(img, x0 + t, y0 + h - t, w - 2 * t, t, fg)
        if (segs[4]) drawBlock(img, x0, y0 + h / 2, t, h / 2 - t, fg)
        if (segs[5]) drawBlock(img, x0, y0 + t, t, h / 2 - t, fg)
        if (segs[6]) drawBlock(img, x0 + t, midY, w - 2 * t, t, fg)
    }

    private fun drawBlock(img: ByteArray, x0: Int, y0: Int, w: Int, h: Int, value: Int) {
        val xEnd = min(width, x0 + w)
        val yEnd = min(height, y0 + h)
        for (y in max(0, y0) until yEnd) {
            val row = y * width
            for (x in max(0, x0) until xEnd) {
                img[row + x] = value.toByte()
            }
        }
    }
}
