package com.jeffcoonen.oscilla.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

enum class CaptureMode {
    SINGLE_SHOT_MEASURE,
    CONTINUOUS_TICK_RATE
}

enum class TickRatePhase {
    ACQUIRING_LOCK,
    TRACKING,
    PAUSED
}

enum class HistoricalComparisonVerdict {
    NO_HISTORICAL_DATA,
    CONVERGING,
    MATCHES_HISTORICAL,
    DIVERGES_FROM_HISTORICAL
}

data class TickObservation(
    val tickIndex: Int,
    val onsetMs: Double,
    val deviationFromNominalMs: Double
)

data class TickRateAnalysis(
    val tickCount: Int,
    val spanSeconds: Double,
    val periodMs: Double,
    val periodStdErrMs: Double,
    val trueSecondsPerWatchSecond: Double,
    val watchSecondsPerTrueSecond: Double,
    val tickRateHz: Double,
    val impliedDriftSecPerDay: Double,
    val driftStdErrSecPerDay: Double,
    val driftMargin95SecPerDay: Double,
    val impliedPpm: Double,
    val rmsJitterMs: Double,
    val observations: List<TickObservation>,
    val historicalDriftSecPerDay: Double?,
    val deltaFromHistoricalSecPerDay: Double?,
    val comparisonVerdict: HistoricalComparisonVerdict
)

data class TickRateSnapshot(
    val phase: TickRatePhase,
    val detectedSecondsRoi: OneHzCadenceLocker.NormalizedRoi?,
    val lockProgressTicks: Int,
    val elapsedSeconds: Double,
    val acceptedTicks: Int,
    val droppedTicks: Int,
    val measuredFps: Float,
    val analysis: TickRateAnalysis?
)

/**
 * Pure-Kotlin OLS statistical analyzer for consecutive tick onset timestamps.
 * Fits t_i = intercept + periodMs * k_i using Double precision to avoid catastrophic cancellation
 * over multi-minute runs.
 */
object TickRateAnalyzer {
    private val STUDENT_T_95 = doubleArrayOf(
        12.706, // df = 1
        4.303,  // df = 2
        3.182,  // df = 3
        2.776,  // df = 4
        2.571,  // df = 5
        2.447,  // df = 6
        2.365,  // df = 7
        2.306,  // df = 8
        2.262,  // df = 9
        2.228,  // df = 10
        2.201,  // df = 11
        2.179,  // df = 12
        2.160,  // df = 13
        2.145,  // df = 14
        2.131,  // df = 15
        2.120,  // df = 16
        2.110,  // df = 17
        2.101,  // df = 18
        2.093,  // df = 19
        2.086,  // df = 20
        2.080,  // df = 21
        2.074,  // df = 22
        2.069,  // df = 23
        2.064,  // df = 24
        2.060,  // df = 25
        2.056,  // df = 26
        2.052,  // df = 27
        2.048,  // df = 28
        2.045,  // df = 29
        2.042   // df = 30
    )

    fun studentT95(df: Int): Double {
        if (df <= 0) return STUDENT_T_95[0]
        if (df <= STUDENT_T_95.size) return STUDENT_T_95[df - 1]
        return 1.96
    }

    /**
     * Analyzes observed `(tickIndex, onsetMs)` pairs and optionally compares against
     * historical drift (sec/day).
     */
    fun analyzeObservations(
        observations: List<Pair<Int, Double>>,
        historicalDriftSecPerDay: Double? = null
    ): TickRateAnalysis? {
        val m = observations.size
        if (m < 3) return null

        val firstIdx = observations.first().first
        val firstOnset = observations.first().second

        var sumK = 0.0
        var sumT = 0.0
        for ((k, t) in observations) {
            sumK += (k - firstIdx).toDouble()
            sumT += (t - firstOnset)
        }
        val meanK = sumK / m
        val meanT = sumT / m

        var skk = 0.0
        var skt = 0.0
        for ((k, t) in observations) {
            val dk = (k - firstIdx).toDouble() - meanK
            val dt = (t - firstOnset) - meanT
            skk += dk * dk
            skt += dk * dt
        }
        if (skk <= 1e-9) return null

        val periodMs = skt / skk
        if (periodMs <= 100.0) return null
        val interceptRel = meanT - periodMs * meanK

        var rss = 0.0
        for ((k, t) in observations) {
            val pred = interceptRel + periodMs * (k - firstIdx).toDouble()
            val residual = (t - firstOnset) - pred
            rss += residual * residual
        }
        val dof = m - 2
        val rmsJitterMs = sqrt(rss / dof)
        val periodStdErrMs = rmsJitterMs / sqrt(skk)

        val trueSecondsPerWatchSecond = periodMs / 1000.0
        val watchSecondsPerTrueSecond = 1000.0 / periodMs
        val tickRateHz = 1000.0 / periodMs
        val impliedDriftSecPerDay = 86_400.0 * (watchSecondsPerTrueSecond - 1.0)

        // Propagate period SE to sec/day SE: |d(86400*(1000/P - 1))/dP| = 86400 * 1000 / P^2
        val driftStdErrSecPerDay = 86_400_000.0 * periodStdErrMs / (periodMs * periodMs)
        val driftMargin95SecPerDay = studentT95(dof) * driftStdErrSecPerDay
        val impliedPpm = (watchSecondsPerTrueSecond - 1.0) * 1_000_000.0

        val mappedObs = observations.map { (k, t) ->
            TickObservation(
                tickIndex = k,
                onsetMs = t,
                deviationFromNominalMs = (t - firstOnset) - (k - firstIdx) * 1000.0
            )
        }

        val spanSeconds = ((observations.last().second - firstOnset) / 1000.0).coerceAtLeast(0.0)
        val deltaFromHist = historicalDriftSecPerDay?.let { impliedDriftSecPerDay - it }
        val verdict = when {
            historicalDriftSecPerDay == null || deltaFromHist == null -> HistoricalComparisonVerdict.NO_HISTORICAL_DATA
            abs(deltaFromHist) > driftMargin95SecPerDay && m >= 12 -> HistoricalComparisonVerdict.DIVERGES_FROM_HISTORICAL
            m < 10 || driftMargin95SecPerDay > 2.5 -> HistoricalComparisonVerdict.CONVERGING
            abs(deltaFromHist) <= driftMargin95SecPerDay -> HistoricalComparisonVerdict.MATCHES_HISTORICAL
            else -> HistoricalComparisonVerdict.DIVERGES_FROM_HISTORICAL
        }

        return TickRateAnalysis(
            tickCount = m,
            spanSeconds = spanSeconds,
            periodMs = periodMs,
            periodStdErrMs = periodStdErrMs,
            trueSecondsPerWatchSecond = trueSecondsPerWatchSecond,
            watchSecondsPerTrueSecond = watchSecondsPerTrueSecond,
            tickRateHz = tickRateHz,
            impliedDriftSecPerDay = impliedDriftSecPerDay,
            driftStdErrSecPerDay = driftStdErrSecPerDay,
            driftMargin95SecPerDay = driftMargin95SecPerDay,
            impliedPpm = impliedPpm,
            rmsJitterMs = rmsJitterMs,
            observations = mappedObs,
            historicalDriftSecPerDay = historicalDriftSecPerDay,
            deltaFromHistoricalSecPerDay = deltaFromHist,
            comparisonVerdict = verdict
        )
    }
}

/**
 * Stateful, constant-memory continuous tick-rate tracker for experimental live rate diagnostics.
 * Acquires the watch's seconds ROI via [OneHzCadenceLocker], then stores only the small ROI patch
 * (~2.2s ring buffer) and measures sub-frame 50% crossing times across arbitrarily long runs.
 */
class TickRateTracker(
    val frameW: Int = 320,
    val frameH: Int = 128
) {
    companion object {
        private const val PATCH_CAPACITY = 160 // ~2.6s at 60fps
        private const val MIN_FPS_ALPHA = 0.12f
        private const val MAX_PRED_WAIT_AFTER_MS = 450.0
        private const val MIN_PATCH_FRAMES_PRE = 2
        private const val MIN_PATCH_FRAMES_POST = 2
    }

    private val cadenceLocker = OneHzCadenceLocker(frameW, frameH)
    private var phase: TickRatePhase = TickRatePhase.ACQUIRING_LOCK
    private var detectedSecondsRoi: OneHzCadenceLocker.NormalizedRoi? = null
    private var lockProgressTicks: Int = 0

    // ROI pixel bounds inside aligned 320x128 frame
    private var rx0 = 0
    private var ry0 = 0
    private var rw = 1
    private var rh = 1
    private var patchN = 1

    // Constant-memory circular buffer storing ONLY the seconds ROI patch
    private var patchPool = emptyArray<ByteArray>()
    private var patchTimestampsMs = DoubleArray(PATCH_CAPACITY)
    private var patchHead = 0
    private var patchCount = 0

    // Continuous tracking state
    private var sessionStartMs: Double? = null
    private var anchorTimeMs: Double = 0.0
    private var regressionInterceptMs: Double = 0.0
    private var estimatedPeriodMs: Double = 1000.0
    private var useFittedPredictor = false
    private var nextExpectedTickIndex = 1

    private val observations = mutableListOf<Pair<Int, Double>>()
    private var droppedTicks = 0
    private var latestAnalysis: TickRateAnalysis? = null
    private var latestHistoricalDrift: Double? = null

    private var lastFrameTsMs: Double? = null
    private var measuredFps = 0f

    // Reusable scratch arrays for patch evaluation
    private var prePatch = FloatArray(0)
    private var postPatch = FloatArray(0)
    private var diffBuf = FloatArray(0)
    private var maskIndices = IntArray(0)
    private val evalTimes = DoubleArray(PATCH_CAPACITY)
    private val evalS = FloatArray(PATCH_CAPACITY)

    fun reset() {
        cadenceLocker.reset()
        phase = TickRatePhase.ACQUIRING_LOCK
        detectedSecondsRoi = null
        lockProgressTicks = 0
        patchHead = 0
        patchCount = 0
        patchPool = emptyArray()
        sessionStartMs = null
        anchorTimeMs = 0.0
        regressionInterceptMs = 0.0
        estimatedPeriodMs = 1000.0
        useFittedPredictor = false
        nextExpectedTickIndex = 1
        observations.clear()
        droppedTicks = 0
        latestAnalysis = null
        lastFrameTsMs = null
        measuredFps = 0f
    }

    fun onAlignmentLost(historicalDriftSecPerDay: Double? = latestHistoricalDrift): TickRateSnapshot {
        latestHistoricalDrift = historicalDriftSecPerDay
        return buildSnapshot(currentTsMs = lastFrameTsMs)
    }

    fun pushAlignedFrame(
        timestampMs: Double,
        alignedLuma: ByteArray,
        alignmentMad: Float,
        sharpnessScore: Float,
        sensitivity: Float = 0.65f,
        lowContrastMode: Boolean = false,
        historicalDriftSecPerDay: Double? = null
    ): TickRateSnapshot {
        latestHistoricalDrift = historicalDriftSecPerDay
        if (alignedLuma.size < frameW * frameH) {
            return buildSnapshot(currentTsMs = timestampMs)
        }

        val prevTs = lastFrameTsMs
        if (prevTs != null) {
            val dt = timestampMs - prevTs
            if (dt <= 0.0) {
                return buildSnapshot(currentTsMs = prevTs)
            }
            if (dt in 4.0..150.0) {
                val instFps = (1000.0 / dt).toFloat()
                measuredFps = if (measuredFps <= 0f) {
                    instFps
                } else {
                    measuredFps * (1f - MIN_FPS_ALPHA) + instFps * MIN_FPS_ALPHA
                }
            }
        }
        lastFrameTsMs = timestampMs

        if (phase == TickRatePhase.ACQUIRING_LOCK) {
            val status = cadenceLocker.pushAlignedFrame(
                timestampMs = timestampMs.roundToLong(),
                alignedLuma = alignedLuma,
                alignmentMad = alignmentMad,
                sharpnessScore = sharpnessScore,
                sensitivity = sensitivity,
                lowContrastMode = lowContrastMode
            )
            lockProgressTicks = status.candidateTicks
            if (status.detectedSecondsRoi != null) {
                detectedSecondsRoi = status.detectedSecondsRoi
            }
            val lockResult = status.lockResult
            if (lockResult != null) {
                enterTrackingMode(
                    roi = lockResult.secondsRoi,
                    anchorTickMs = lockResult.latestTickOnsetMs.toDouble(),
                    currentTimestampMs = timestampMs
                )
            }
            return buildSnapshot(currentTsMs = timestampMs)
        }

        // Phase: TRACKING — append cropped ROI patch into constant-memory circular buffer
        appendPatchFrame(timestampMs, alignedLuma)

        // Evaluate expected tick once buffer covers [pred - 260, pred + 450]
        var safetyIterations = 0
        while (safetyIterations < 4) {
            safetyIterations++
            val predictedMs = predictTickMs(nextExpectedTickIndex)
            if (timestampMs < predictedMs + MAX_PRED_WAIT_AFTER_MS) {
                break
            }
            val measuredOnsetMs = measureTickMidpointMs(predictedMs, lowContrastMode)
            if (measuredOnsetMs != null) {
                observations.add(nextExpectedTickIndex to measuredOnsetMs)
                if (sessionStartMs == null) {
                    sessionStartMs = measuredOnsetMs
                }
                if (observations.size >= 6) {
                    updatePredictorFromObservations()
                }
                latestAnalysis = TickRateAnalyzer.analyzeObservations(
                    observations = observations,
                    historicalDriftSecPerDay = latestHistoricalDrift
                )
            } else {
                droppedTicks++
            }
            nextExpectedTickIndex++

            // If we somehow fell way behind (e.g. phone paused or occluded >3s), re-align tick index cleanly
            val nextPred = predictTickMs(nextExpectedTickIndex)
            if (timestampMs - nextPred > 1800.0) {
                val period = estimatedPeriodMs.coerceIn(950.0, 1050.0)
                val jump = ((timestampMs - nextPred) / period).toInt().coerceAtLeast(1)
                nextExpectedTickIndex += jump
            }
        }

        if (observations.size >= 3 && latestAnalysis?.historicalDriftSecPerDay != latestHistoricalDrift) {
            latestAnalysis = TickRateAnalyzer.analyzeObservations(
                observations = observations,
                historicalDriftSecPerDay = latestHistoricalDrift
            )
        }

        return buildSnapshot(currentTsMs = timestampMs)
    }

    private fun enterTrackingMode(
        roi: OneHzCadenceLocker.NormalizedRoi,
        anchorTickMs: Double,
        currentTimestampMs: Double
    ) {
        phase = TickRatePhase.TRACKING
        detectedSecondsRoi = roi
        lockProgressTicks = 3

        val x0 = (roi.left * frameW).roundToInt().coerceIn(4, frameW - 8)
        val y0 = (roi.top * frameH).roundToInt().coerceIn(4, frameH - 8)
        val x1 = (roi.right * frameW).roundToInt().coerceIn(x0 + 4, frameW - 4)
        val y1 = (roi.bottom * frameH).roundToInt().coerceIn(y0 + 4, frameH - 4)
        rx0 = x0
        ry0 = y0
        rw = x1 - x0
        rh = y1 - y0
        patchN = rw * rh

        patchPool = Array(PATCH_CAPACITY) { ByteArray(patchN) }
        patchHead = 0
        patchCount = 0
        prePatch = FloatArray(patchN)
        postPatch = FloatArray(patchN)
        diffBuf = FloatArray(patchN)
        maskIndices = IntArray(patchN)

        anchorTimeMs = anchorTickMs
        estimatedPeriodMs = 1000.0
        useFittedPredictor = false
        observations.clear()
        droppedTicks = 0
        latestAnalysis = null
        sessionStartMs = null

        // Choose first tick index whose full pre-window [pred - 260, ...] starts cleanly from currentTimestampMs
        var k = 1
        while (anchorTimeMs + k * 1000.0 - 260.0 < currentTimestampMs && k < 10) {
            k++
        }
        nextExpectedTickIndex = k
    }

    private fun appendPatchFrame(timestampMs: Double, alignedLuma: ByteArray) {
        if (patchCount > 0) {
            val newest = patchSlot(patchCount - 1)
            if (timestampMs <= patchTimestampsMs[newest]) return
        }
        val cutoffMs = timestampMs - 2400.0
        while (patchCount > 0 && (patchTimestampsMs[patchHead] < cutoffMs || patchCount >= PATCH_CAPACITY)) {
            patchHead = (patchHead + 1) % PATCH_CAPACITY
            patchCount--
        }

        val writeSlot = patchSlot(patchCount)
        val dst = patchPool[writeSlot]
        for (dy in 0 until rh) {
            val srcOff = (ry0 + dy) * frameW + rx0
            val dstOff = dy * rw
            System.arraycopy(alignedLuma, srcOff, dst, dstOff, rw)
        }
        patchTimestampsMs[writeSlot] = timestampMs
        patchCount++
    }

    private fun patchSlot(chronologicalIdx: Int): Int = (patchHead + chronologicalIdx) % PATCH_CAPACITY

    private fun predictTickMs(tickIndex: Int): Double {
        return if (useFittedPredictor) {
            regressionInterceptMs + estimatedPeriodMs * tickIndex.toDouble()
        } else {
            anchorTimeMs + estimatedPeriodMs * tickIndex.toDouble()
        }
    }

    private fun updatePredictorFromObservations() {
        val m = observations.size
        if (m < 6) return
        var sumK = 0.0
        var sumT = 0.0
        for ((k, t) in observations) {
            sumK += k.toDouble()
            sumT += t
        }
        val meanK = sumK / m
        val meanT = sumT / m
        var skk = 0.0
        var skt = 0.0
        for ((k, t) in observations) {
            val dk = k.toDouble() - meanK
            skk += dk * dk
            skt += dk * (t - meanT)
        }
        if (skk > 1e-6) {
            val rawPeriod = skt / skk
            if (rawPeriod in 950.0..1050.0) {
                estimatedPeriodMs = rawPeriod
                regressionInterceptMs = meanT - rawPeriod * meanK
                useFittedPredictor = true
            }
        }
    }

    private fun measureTickMidpointMs(predMs: Double, lowContrastMode: Boolean): Double? {
        if (!averagePatchWindow(predMs - 260.0, predMs - 50.0, prePatch, MIN_PATCH_FRAMES_PRE)) {
            return null
        }
        if (!averagePatchWindow(predMs + 210.0, predMs + 430.0, postPatch, MIN_PATCH_FRAMES_POST)) {
            return null
        }

        var maxAbsD = 0f
        for (i in 0 until patchN) {
            val d = postPatch[i] - prePatch[i]
            diffBuf[i] = d
            val ad = abs(d)
            if (ad > maxAbsD) maxAbsD = ad
        }
        val minMaxAbsD = if (lowContrastMode) 6f else 11f
        val minEnergySum = if (lowContrastMode) 35.0 else 90.0
        if (maxAbsD < minMaxAbsD) return null

        val maskThresh = maxAbsD * 0.45f
        var maskCount = 0
        var energySum = 0.0
        for (i in 0 until patchN) {
            if (abs(diffBuf[i]) >= maskThresh) {
                maskIndices[maskCount++] = i
                energySum += (diffBuf[i] * diffBuf[i]).toDouble()
            }
        }
        if (maskCount < 6 || energySum < minEnergySum) return null

        val winStart = predMs - 140.0
        val winEnd = predMs + 260.0
        var nPts = 0
        for (ci in 0 until patchCount) {
            val slot = patchSlot(ci)
            val ts = patchTimestampsMs[slot]
            if (ts in winStart..winEnd) {
                val patch = patchPool[slot]
                var dot = 0.0
                for (m in 0 until maskCount) {
                    val pIdx = maskIndices[m]
                    val px = (patch[pIdx].toInt() and 0xFF).toFloat()
                    dot += (px - prePatch[pIdx]) * diffBuf[pIdx]
                }
                evalTimes[nPts] = ts
                evalS[nPts] = (dot / energySum).toFloat().coerceIn(-0.25f, 1.25f)
                nPts++
            }
        }
        if (nPts < 4) return null

        var peakIdx = -1
        for (i in 0 until nPts) {
            if (evalS[i] >= 0.78f) {
                peakIdx = i
                break
            }
        }
        if (peakIdx <= 0) return null

        var startIdx = 0
        for (i in peakIdx - 1 downTo 0) {
            if (evalS[i] <= 0.18f) {
                startIdx = i
                break
            }
        }

        // Locate sub-frame 50% crossing (minimum variance; fixed LCD latency cancels out across ticks)
        var t50: Double? = null
        for (i in startIdx until peakIdx) {
            val v0 = evalS[i]
            val v1 = evalS[i + 1]
            if (v0 <= 0.50f && v1 >= 0.50f && v1 > v0 + 1e-4f) {
                val frac = (0.50f - v0).toDouble() / (v1 - v0).toDouble()
                t50 = evalTimes[i] + frac * (evalTimes[i + 1] - evalTimes[i])
            }
        }
        if (t50 == null) return null
        if (abs(t50 - predMs) > 115.0) return null
        return t50
    }

    private fun averagePatchWindow(
        startMs: Double,
        endMs: Double,
        out: FloatArray,
        minFrames: Int
    ): Boolean {
        out.fill(0f)
        var n = 0
        for (ci in 0 until patchCount) {
            val slot = patchSlot(ci)
            val ts = patchTimestampsMs[slot]
            if (ts in startMs..endMs) {
                val patch = patchPool[slot]
                for (i in 0 until patchN) {
                    out[i] += (patch[i].toInt() and 0xFF).toFloat()
                }
                n++
            }
        }
        if (n < minFrames) return false
        val inv = 1f / n
        for (i in 0 until patchN) {
            out[i] *= inv
        }
        return true
    }

    private fun buildSnapshot(currentTsMs: Double?): TickRateSnapshot {
        val elapsedSec = if (sessionStartMs != null && currentTsMs != null) {
            ((currentTsMs - sessionStartMs!!) / 1000.0).coerceAtLeast(0.0)
        } else {
            0.0
        }
        return TickRateSnapshot(
            phase = phase,
            detectedSecondsRoi = detectedSecondsRoi,
            lockProgressTicks = lockProgressTicks,
            elapsedSeconds = elapsedSec,
            acceptedTicks = observations.size,
            droppedTicks = droppedTicks,
            measuredFps = measuredFps,
            analysis = latestAnalysis
        )
    }
}
