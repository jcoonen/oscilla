package com.jeffcoonen.oscilla.camera

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Pure-Kotlin 1.000 Hz comb-filter phase locker, layout-agnostic seconds-ROI discoverer,
 * sub-frame LCD ramp onset fitter, and sharpness-weighted multi-frame temporal fuser.
 *
 * Operates on aligned 320x128 grayscale frames inside a pre-allocated ring buffer (zero GC churn).
 */
class OneHzCadenceLocker(
    val frameW: Int = 320,
    val frameH: Int = 128,
    val maxFrames: Int = 300
) {
    data class NormalizedRoi(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    data class SettledSecondFrame(
        val tickOnsetMs: Long,
        val fusedLuma: ByteArray,
        val frameCount: Int
    )

    data class PhaseLockResult(
        val locked: Boolean,
        val ticksFound: Int,
        val phaseJitterMs: Float,
        val peakToOffPhaseRatio: Float,
        val latestTickOnsetMs: Long,
        val secondsRoi: NormalizedRoi,
        val settledSeconds: List<SettledSecondFrame>,
        val fusedStaticLuma: ByteArray
    )

    data class LiveCadenceStatus(
        val bufferSpanMs: Long,
        val liveSecondsDelta: Float,
        val candidateTicks: Int,
        val detectedSecondsRoi: NormalizedRoi?,
        val lockResult: PhaseLockResult?,
        val diagnosticSummary: String? = null
    )

    companion object {
        const val BLOCK_W = 40 // 320 / 8
        const val BLOCK_H = 16 // 128 / 8
        private const val BLOCK_N = BLOCK_W * BLOCK_H
        private const val WINDOW_SPAN_MS = 4800L
        private const val MIN_SPAN_FOR_EVAL_MS = 3300L
        private const val MIN_FRAMES_FOR_EVAL = 60
        private const val EVAL_INTERVAL_MS = 200L

        private const val SEARCH_WIN_BW = 10
        private const val SEARCH_WIN_BH = 8
        private const val MAX_TICKS = 6
        private const val HP_SURROUND_PX = 10
        private const val GLARE_CLIP_LUMA = 242
        private const val GLARE_CLIP_MIN_PX = 16
        private const val GLARE_DARK_MEAN = 140f
        private const val MAX_PHASE_CANDIDATES = 3
        private const val MAX_SPATIAL_PASSES = 3
    }

    private val frameSize = frameW * frameH
    private val framePool = Array(maxFrames) { ByteArray(frameSize) }
    private val blockGrids = Array(maxFrames) { FloatArray(BLOCK_N) }
    private val blockClipped = Array(maxFrames) { BooleanArray(BLOCK_N) }
    private val blockDark = Array(maxFrames) { BooleanArray(BLOCK_N) }
    private val blockOob = Array(maxFrames) { BooleanArray(BLOCK_N) }
    private val timestampsMs = LongArray(maxFrames)
    private val sharpnessScores = FloatArray(maxFrames)
    private val alignMads = FloatArray(maxFrames)

    private var head = 0
    private var count = 0
    private var lastEvalElapsedMs = Long.MIN_VALUE
    private var lastCandidateTicks = 0
    private var lastDetectedRoi: NormalizedRoi? = null
    private var lastDiagnosticSummary: String? = null

    // Reusable scratch buffers for comb-filter evaluation (zero allocation during live tracking)
    private val integralFull = IntArray((frameW + 1) * (frameH + 1))
    private val winEnergySat = FloatArray((BLOCK_W + 1) * (BLOCK_H + 1))
    private val chronoTs = LongArray(maxFrames)
    private var chronoCount = 0
    private val prefixBlockSums = FloatArray((maxFrames + 1) * BLOCK_N)

    private val coarseScores = FloatArray(50) // phi in 0, 20, ..., 980
    private val coarseTicks = IntArray(50)
    private val coarseNetDelta = Array(50) { FloatArray(MAX_TICKS * BLOCK_N) }
    private val coarseMeanNet = Array(50) { FloatArray(BLOCK_N) }
    private val coarseColonSup = Array(50) { BooleanArray(BLOCK_N) }
    private val coarseRepBlock = Array(50) { BooleanArray(BLOCK_N) }

    private val candPhis = LongArray(MAX_PHASE_CANDIDATES)
    private val preGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val preGrid1 = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val preGrid2 = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val postGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val midGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val midGrid2 = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val stepDelta = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val fineNetDeltaFlat = FloatArray(MAX_TICKS * BLOCK_N)
    private val meanNet = FloatArray(BLOCK_N)
    private val colonSuppressed = BooleanArray(BLOCK_N)
    private val fineRepBlock = BooleanArray(BLOCK_N)
    private val glareCoreScratch = BooleanArray(BLOCK_N)
    private val glareSuppressed = BooleanArray(BLOCK_N)
    private val oobSuppressed = BooleanArray(BLOCK_N)
    private val spatialExcluded = BooleanArray(BLOCK_N)
    private val clippedCountScratch = IntArray(BLOCK_N)
    private val darkCountScratch = IntArray(BLOCK_N)
    private val oobCountScratch = IntArray(BLOCK_N)
    private val scratchBlockDiffs = FloatArray(BLOCK_N)
    private val tickCentersMs = LongArray(MAX_TICKS)
    private val inTickScores = FloatArray(MAX_TICKS)
    private val sortedInScratch = FloatArray(MAX_TICKS)
    private val bgTickScores = FloatArray(MAX_TICKS)
    private val liveDiffScratch = FloatArray(BLOCK_N)

    fun reset() {
        head = 0
        count = 0
        lastEvalElapsedMs = Long.MIN_VALUE
        lastCandidateTicks = 0
        lastDetectedRoi = null
        lastDiagnosticSummary = null
    }

    fun frameCount(): Int = count

    private fun slotAt(chronologicalIdx: Int): Int {
        return (head + chronologicalIdx) % maxFrames
    }

    fun pushAlignedFrame(
        timestampMs: Long,
        alignedLuma: ByteArray,
        alignmentMad: Float,
        sharpnessScore: Float,
        sensitivity: Float = 0.65f,
        lowContrastMode: Boolean = false,
        alignment: SubPixelFrameAligner.AlignmentResult? = null
    ): LiveCadenceStatus {
        if (alignedLuma.size < frameSize) {
            return LiveCadenceStatus(0L, 0f, 0, null, null)
        }

        // Enforce strictly monotonic timestamps
        if (count > 0) {
            val newestSlot = slotAt(count - 1)
            if (timestampMs <= timestampsMs[newestSlot]) {
                return LiveCadenceStatus(
                    bufferSpanMs = timestampsMs[newestSlot] - timestampsMs[head],
                    liveSecondsDelta = 0f,
                    candidateTicks = lastCandidateTicks,
                    detectedSecondsRoi = lastDetectedRoi,
                    lockResult = null
                )
            }
        }

        // Evict frames older than rolling window or make room if buffer is full
        val cutoffMs = timestampMs - WINDOW_SPAN_MS
        while (count > 0 && (timestampsMs[head] < cutoffMs || count >= maxFrames)) {
            head = (head + 1) % maxFrames
            count--
        }

        val writeSlot = slotAt(count)
        System.arraycopy(alignedLuma, 0, framePool[writeSlot], 0, frameSize)
        computeBlockGrid(alignedLuma, blockGrids[writeSlot], blockClipped[writeSlot], blockDark[writeSlot])
        computeOobBlockMask(alignment, blockOob[writeSlot])
        timestampsMs[writeSlot] = timestampMs
        sharpnessScores[writeSlot] = sharpnessScore
        alignMads[writeSlot] = alignmentMad
        count++

        val spanMs = timestampsMs[writeSlot] - timestampsMs[head]
        val liveDelta = computeLiveActivityDelta(writeSlot, timestampMs)

        var lockResult: PhaseLockResult? = null
        if (spanMs >= MIN_SPAN_FOR_EVAL_MS &&
            count >= MIN_FRAMES_FOR_EVAL &&
            (lastEvalElapsedMs == Long.MIN_VALUE || timestampMs - lastEvalElapsedMs >= EVAL_INTERVAL_MS)
        ) {
            lastEvalElapsedMs = timestampMs
            lastDiagnosticSummary = null
            lockResult = evaluatePhaseLock(
                sensitivity = sensitivity.coerceIn(0.15f, 0.95f),
                lowContrastMode = lowContrastMode
            )
        }

        return LiveCadenceStatus(
            bufferSpanMs = spanMs,
            liveSecondsDelta = liveDelta,
            candidateTicks = lastCandidateTicks,
            detectedSecondsRoi = lockResult?.secondsRoi ?: lastDetectedRoi,
            lockResult = lockResult,
            diagnosticSummary = lastDiagnosticSummary
        )
    }

    private fun computeBlockGrid(
        luma: ByteArray,
        outBlocks: FloatArray,
        outClipped: BooleanArray,
        outDark: BooleanArray
    ) {
        val stride = frameW + 1
        for (x in 0..frameW) {
            integralFull[x] = 0
        }
        for (y in 1..frameH) {
            val intRow = y * stride
            val prevIntRow = (y - 1) * stride
            val srcRow = (y - 1) * frameW
            integralFull[intRow] = 0
            var rowSum = 0
            for (x in 1..frameW) {
                rowSum += luma[srcRow + x - 1].toInt() and 0xFF
                integralFull[intRow + x] = integralFull[prevIntRow + x] + rowSum
            }
        }

        for (by in 0 until BLOCK_H) {
            val y0 = (by * frameH) / BLOCK_H
            val y1 = max(y0 + 1, ((by + 1) * frameH) / BLOCK_H)
            val sy0 = max(0, y0 - HP_SURROUND_PX)
            val sy1 = min(frameH, y1 + HP_SURROUND_PX)
            val sRow0 = sy0 * stride
            val sRow1 = sy1 * stride
            val bRow = by * BLOCK_W
            for (bx in 0 until BLOCK_W) {
                val x0 = (bx * frameW) / BLOCK_W
                val x1 = max(x0 + 1, ((bx + 1) * frameW) / BLOCK_W)
                var sum = 0
                var cnt = 0
                var satCount = 0
                for (y in y0 until y1) {
                    val rowOff = y * frameW
                    for (x in x0 until x1) {
                        val px = luma[rowOff + x].toInt() and 0xFF
                        sum += px
                        cnt++
                        if (px >= GLARE_CLIP_LUMA) satCount++
                    }
                }
                val rawMean = if (cnt > 0) sum.toFloat() / cnt else 0f

                val sx0 = max(0, x0 - HP_SURROUND_PX)
                val sx1 = min(frameW, x1 + HP_SURROUND_PX)
                val surArea = max(1, (sx1 - sx0) * (sy1 - sy0))
                val surSum = integralFull[sRow1 + sx1] -
                    integralFull[sRow0 + sx1] -
                    integralFull[sRow1 + sx0] +
                    integralFull[sRow0 + sx0]
                val surroundMean = surSum.toFloat() / surArea

                outBlocks[bRow + bx] = rawMean - surroundMean
                outClipped[bRow + bx] = (satCount >= GLARE_CLIP_MIN_PX)
                outDark[bRow + bx] = (rawMean < GLARE_DARK_MEAN)
            }
        }
    }

    private fun computeLiveActivityDelta(currSlot: Int, nowMs: Long): Float {
        if (count < 4) return 0f
        var refSlot = -1
        for (i in count - 2 downTo 0) {
            val s = slotAt(i)
            val age = nowMs - timestampsMs[s]
            if (age >= 120L) {
                refSlot = s
                break
            }
            refSlot = s
        }
        if (refSlot < 0) return 0f

        val currB = blockGrids[currSlot]
        val prevB = blockGrids[refSlot]
        var n = 0
        for (by in 2 until BLOCK_H - 2) {
            val row = by * BLOCK_W
            for (bx in 2 until BLOCK_W - 2) {
                liveDiffScratch[n++] = abs(currB[row + bx] - prevB[row + bx]) / 255f
            }
        }
        if (n < 12) return 0f
        liveDiffScratch.sort(0, n)
        val medianBg = liveDiffScratch[n / 2]
        var topSum = 0f
        val topK = 10
        for (i in (n - topK) until n) {
            topSum += liveDiffScratch[i]
        }
        return ((topSum / topK) - medianBg * 1.1f).coerceAtLeast(0f)
    }

    private data class CombEval(
        val score: Float,
        val ticks: Int,
        val roiLeftB: Int,
        val roiTopB: Int,
        val roiRightB: Int,
        val roiBottomB: Int,
        val minInScore: Float,
        val meanSnr: Float,
        val isAlternatingColonOnly: Boolean
    )

    private fun isPointOob(
        x: Int,
        y: Int,
        halfW: Float,
        halfH: Float,
        sCos: Float,
        sSin: Float,
        dx: Float,
        dy: Float,
        maxX: Float,
        maxY: Float
    ): Boolean {
        val rx = x - halfW
        val ry = y - halfH
        val sx = rx * sCos - ry * sSin + halfW + dx
        val sy = rx * sSin + ry * sCos + halfH + dy
        return sx < 2f || sx > maxX || sy < 2f || sy > maxY
    }

    private fun computeOobBlockMask(
        alignment: SubPixelFrameAligner.AlignmentResult?,
        outOob: BooleanArray
    ) {
        if (alignment == null || !alignment.valid) {
            outOob.fill(false)
            return
        }
        val s = 1f + alignment.dscale
        val sCos = s * cos(alignment.dthetaRad)
        val sSin = s * sin(alignment.dthetaRad)
        val dx = alignment.dx
        val dy = alignment.dy
        val halfW = (frameW - 1) * 0.5f
        val halfH = (frameH - 1) * 0.5f
        val maxX = frameW - 3f
        val maxY = frameH - 3f

        for (by in 0 until BLOCK_H) {
            val y0 = (by * frameH) / BLOCK_H
            val y1 = max(y0, ((by + 1) * frameH) / BLOCK_H - 1)
            val bRow = by * BLOCK_W
            for (bx in 0 until BLOCK_W) {
                val x0 = (bx * frameW) / BLOCK_W
                val x1 = max(x0, ((bx + 1) * frameW) / BLOCK_W - 1)
                outOob[bRow + bx] =
                    isPointOob(x0, y0, halfW, halfH, sCos, sSin, dx, dy, maxX, maxY) ||
                    isPointOob(x1, y0, halfW, halfH, sCos, sSin, dx, dy, maxX, maxY) ||
                    isPointOob(x0, y1, halfW, halfH, sCos, sSin, dx, dy, maxX, maxY) ||
                    isPointOob(x1, y1, halfW, halfH, sCos, sSin, dx, dy, maxX, maxY)
            }
        }
    }

    private fun isSuppressed(idx: Int, colonBuf: BooleanArray): Boolean {
        return colonBuf[idx] || glareSuppressed[idx] || oobSuppressed[idx] || spatialExcluded[idx]
    }

    private fun buildTemporalPrefixSums() {
        chronoCount = count
        prefixBlockSums.fill(0f, 0, BLOCK_N)
        for (ci in 0 until chronoCount) {
            val slot = slotAt(ci)
            chronoTs[ci] = timestampsMs[slot]
            val prevOff = ci * BLOCK_N
            val curOff = (ci + 1) * BLOCK_N
            val b = blockGrids[slot]
            for (i in 0 until BLOCK_N) {
                prefixBlockSums[curOff + i] = prefixBlockSums[prevOff + i] + b[i]
            }
        }
    }

    private fun lowerBoundTs(targetMs: Long): Int {
        var lo = 0
        var hi = chronoCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (chronoTs[mid] < targetMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun upperBoundTs(targetMs: Long): Int {
        var lo = 0
        var hi = chronoCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (chronoTs[mid] <= targetMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun computeFrameExclusionMasks(tStart: Long, tEnd: Long) {
        clippedCountScratch.fill(0)
        darkCountScratch.fill(0)
        oobCountScratch.fill(0)
        var totalFrames = 0
        for (ci in 0 until count) {
            val slot = slotAt(ci)
            val ts = timestampsMs[slot]
            if (ts in tStart..tEnd) {
                val clipped = blockClipped[slot]
                val dark = blockDark[slot]
                val oob = blockOob[slot]
                for (i in 0 until BLOCK_N) {
                    if (clipped[i]) clippedCountScratch[i]++
                    if (dark[i]) darkCountScratch[i]++
                    if (oob[i]) oobCountScratch[i]++
                }
                totalFrames++
            }
        }
        for (i in 0 until BLOCK_N) {
            val persistentGlare = totalFrames > 0 && clippedCountScratch[i] * 5 >= totalFrames * 2
            val flashingGlare = totalFrames > 0 &&
                clippedCountScratch[i] * 25 >= totalFrames &&
                darkCountScratch[i] * 5 >= totalFrames
            glareCoreScratch[i] = persistentGlare || flashingGlare
            oobSuppressed[i] = totalFrames > 0 && oobCountScratch[i] * 20 >= totalFrames
        }
        glareSuppressed.fill(false)
        for (by in 0 until BLOCK_H) {
            val y0 = max(0, by - 1)
            val y1 = min(BLOCK_H - 1, by + 1)
            val bRow = by * BLOCK_W
            for (bx in 0 until BLOCK_W) {
                if (!glareCoreScratch[bRow + bx]) continue
                val x0 = max(0, bx - 1)
                val x1 = min(BLOCK_W - 1, bx + 1)
                for (ny in y0..y1) {
                    val nRow = ny * BLOCK_W
                    for (nx in x0..x1) {
                        glareSuppressed[nRow + nx] = true
                    }
                }
            }
        }
    }

    private fun evaluatePhaseLock(
        sensitivity: Float,
        lowContrastMode: Boolean = false
    ): PhaseLockResult? {
        val tStart = timestampsMs[head]
        val tEnd = timestampsMs[slotAt(count - 1)]
        if (tEnd - tStart < MIN_SPAN_FOR_EVAL_MS) return null

        buildTemporalPrefixSums()
        computeFrameExclusionMasks(tStart, tEnd)
        spatialExcluded.fill(false)

        val baseMinContrast = 0.026f + (1f - sensitivity) * 0.048f
        val minContrast = if (lowContrastMode) baseMinContrast * 0.62f else baseMinContrast
        val minSnr = if (lowContrastMode) 1.75f else (1.90f + (1f - sensitivity) * 0.55f).coerceIn(1.85f, 2.35f)
        val basePeakRatio = 2.4f + (1f - sensitivity) * 1.4f
        val minPeakRatio = if (lowContrastMode) basePeakRatio * 0.80f else basePeakRatio
        val inlierTolMs = if (lowContrastMode) 40f else 32f

        var anyPassedComb = false
        var bestPrimaryMinIn = 0f

        for (spatialPass in 0 until MAX_SPATIAL_PASSES) {
            // Coarse sweep across 0..980 ms in 20 ms steps (temporal math computed once on pass 0)
            var maxCoarseScore = 0f
            for (step in 0 until 50) {
                val phi = step * 20L
                if (spatialPass == 0) {
                    coarseTicks[step] = computeTemporalPhaseData(
                        tStart = tStart,
                        tEnd = tEnd,
                        phiModMs = phi,
                        outNetDeltaFlat = coarseNetDelta[step],
                        outMeanNet = coarseMeanNet[step],
                        outColonSup = coarseColonSup[step],
                        outRepBlock = coarseRepBlock[step]
                    )
                }
                val ev = scoreFromTemporalData(
                    kCount = coarseTicks[step],
                    netDeltaFlat = coarseNetDelta[step],
                    meanNetBuf = coarseMeanNet[step],
                    colonSupBuf = coarseColonSup[step],
                    repBlockBuf = coarseRepBlock[step]
                )
                coarseScores[step] = ev.score
                if (ev.score > maxCoarseScore) {
                    maxCoarseScore = ev.score
                }
            }

            if (maxCoarseScore <= 0.0005f) {
                if (spatialPass == 0) {
                    lastCandidateTicks = 0
                    lastDetectedRoi = null
                    lastDiagnosticSummary = "gate=NONE score=${String.format(Locale.US, "%.4f", maxCoarseScore)}"
                }
                break
            }

            // Select distinct phase peaks separated by >= 80 ms
            val maxCands = if (spatialPass == 0) MAX_PHASE_CANDIDATES else 2
            var numCandidates = 0
            val usedSteps = BooleanArray(50)
            while (numCandidates < maxCands) {
                var bestStep = -1
                var bestVal = 0.0005f
                for (step in 0 until 50) {
                    if (usedSteps[step] || coarseScores[step] <= bestVal) continue
                    val phi = step * 20L
                    var tooClose = false
                    for (c in 0 until numCandidates) {
                        if (circularDistMs(phi, candPhis[c]) < 80L) {
                            tooClose = true
                            break
                        }
                    }
                    if (!tooClose) {
                        bestVal = coarseScores[step]
                        bestStep = step
                    }
                }
                if (bestStep < 0) break
                usedSteps[bestStep] = true
                candPhis[numCandidates++] = bestStep * 20L
            }

            if (numCandidates == 0) {
                if (spatialPass == 0) {
                    lastCandidateTicks = 0
                    lastDiagnosticSummary = "gate=NONE"
                }
                break
            }

            var failedRoiL = -1
            var failedRoiT = 0
            var failedRoiR = 0
            var failedRoiB = 0

            for (candIdx in 0 until numCandidates) {
                val coarsePhi = candPhis[candIdx]

                // Off-phase median (>= 160 ms away from coarsePhi mod 1000 ms)
                val offPhaseValues = FloatArray(50)
                var offCount = 0
                for (step in 0 until 50) {
                    val phi = step * 20L
                    if (circularDistMs(phi, coarsePhi) >= 160L) {
                        offPhaseValues[offCount++] = coarseScores[step]
                    }
                }
                val offMedian = if (offCount > 0) {
                    offPhaseValues.sort(0, offCount)
                    offPhaseValues[offCount / 2]
                } else {
                    0f
                }

                // Fine sweep around coarsePhi +/- 30 ms in 5 ms steps
                var bestFinePhi = coarsePhi
                var bestFineEval = scoreCandidatePhase(tStart, tEnd, coarsePhi)
                for (delta in -30L..30L step 5L) {
                    if (delta == 0L) continue
                    val phi = ((coarsePhi + delta) % 1000L + 1000L) % 1000L
                    val ev = scoreCandidatePhase(tStart, tEnd, phi)
                    if (ev.score > bestFineEval.score) {
                        bestFineEval = ev
                        bestFinePhi = phi
                    }
                }

                val peakToOffRatio = bestFineEval.score / (offMedian + 1e-6f)
                val roi = NormalizedRoi(
                    left = bestFineEval.roiLeftB.toFloat() / BLOCK_W,
                    top = bestFineEval.roiTopB.toFloat() / BLOCK_H,
                    right = bestFineEval.roiRightB.toFloat() / BLOCK_W,
                    bottom = bestFineEval.roiBottomB.toFloat() / BLOCK_H
                )

                if (spatialPass == 0 && candIdx == 0) {
                    lastCandidateTicks = if (bestFineEval.score > 0.0005f) bestFineEval.ticks else 0
                    bestPrimaryMinIn = bestFineEval.minInScore
                    lastDiagnosticSummary = String.format(
                        Locale.US,
                        "pass=%d gate=COMB ticks=%d in=%.3f/%.3f snr=%.2f/%.2f rat=%.2f/%.2f colon=%s roi=(%d..%d,%d..%d)",
                        spatialPass,
                        bestFineEval.ticks,
                        bestFineEval.minInScore,
                        minContrast,
                        bestFineEval.meanSnr,
                        minSnr,
                        peakToOffRatio,
                        minPeakRatio,
                        bestFineEval.isAlternatingColonOnly,
                        bestFineEval.roiLeftB,
                        bestFineEval.roiRightB,
                        bestFineEval.roiTopB,
                        bestFineEval.roiBottomB
                    )
                }

                val passedComb = bestFineEval.ticks >= 3 &&
                    !bestFineEval.isAlternatingColonOnly &&
                    bestFineEval.minInScore >= minContrast &&
                    bestFineEval.meanSnr >= minSnr &&
                    peakToOffRatio >= minPeakRatio

                if (!passedComb) {
                    if (bestFineEval.isAlternatingColonOnly &&
                        failedRoiL < 0 &&
                        bestFineEval.roiRightB > bestFineEval.roiLeftB
                    ) {
                        failedRoiL = bestFineEval.roiLeftB
                        failedRoiT = bestFineEval.roiTopB
                        failedRoiR = bestFineEval.roiRightB
                        failedRoiB = bestFineEval.roiBottomB
                    }
                    continue
                }

                anyPassedComb = true
                lastDetectedRoi = roi

                if (failedRoiL < 0) {
                    failedRoiL = bestFineEval.roiLeftB
                    failedRoiT = bestFineEval.roiTopB
                    failedRoiR = bestFineEval.roiRightB
                    failedRoiB = bestFineEval.roiBottomB
                }

                // Sub-frame LCD ramp onset refinement on full-resolution aligned luma inside ROI
                val roiPxLeft = (bestFineEval.roiLeftB * frameW) / BLOCK_W
                val roiPxRight = (bestFineEval.roiRightB * frameW) / BLOCK_W
                val roiPxTop = (bestFineEval.roiTopB * frameH) / BLOCK_H
                val roiPxBottom = (bestFineEval.roiBottomB * frameH) / BLOCK_H

                val numTicks = collectTickCenters(tStart, tEnd, bestFinePhi)
                if (numTicks < 3) continue

                val onsetResiduals = FloatArray(numTicks)
                var validOnsetCount = 0
                val t0Base = tickCentersMs[0]

                for (k in 0 until numTicks) {
                    val onsetMs = estimateTickRampOnsetMs(
                        centerMs = tickCentersMs[k],
                        x0 = roiPxLeft,
                        y0 = roiPxTop,
                        x1 = roiPxRight,
                        y1 = roiPxBottom,
                        lowContrastMode = lowContrastMode
                    )
                    if (onsetMs != null) {
                        onsetResiduals[validOnsetCount++] = onsetMs - (k * 1000f)
                    }
                }

                if (validOnsetCount < 3) {
                    lastDiagnosticSummary = String.format(
                        Locale.US,
                        "pass=%d gate=ONSETS cand=%d onsets=%d/%d snr=%.2f in=%.3f roi=(%d..%d,%d..%d)",
                        spatialPass,
                        candIdx,
                        validOnsetCount,
                        numTicks,
                        bestFineEval.meanSnr,
                        bestFineEval.minInScore,
                        bestFineEval.roiLeftB,
                        bestFineEval.roiRightB,
                        bestFineEval.roiTopB,
                        bestFineEval.roiBottomB
                    )
                    continue
                }

                val sortedRes = onsetResiduals.copyOf(validOnsetCount).apply { sort() }
                val rMed = sortedRes[validOnsetCount / 2]

                // Compute robust spread (MAD * 1.4826, or max abs deviation when 3 ticks)
                val absDevs = FloatArray(validOnsetCount) { i -> abs(onsetResiduals[i] - rMed) }
                val maxDev = absDevs.maxOrNull() ?: 999f
                absDevs.sort()
                val robustSpread = if (validOnsetCount <= 3) {
                    maxDev
                } else {
                    absDevs[validOnsetCount / 2] * 1.4826f
                }

                val maxSpreadMs = if (validOnsetCount <= 3) 26f else if (lowContrastMode) 38f else 30f
                if (robustSpread > maxSpreadMs) {
                    lastDiagnosticSummary = String.format(
                        Locale.US,
                        "pass=%d gate=SPREAD cand=%d onsets=%d/%d spread=%.1fms/%.0fms roi=(%d..%d,%d..%d)",
                        spatialPass,
                        candIdx,
                        validOnsetCount,
                        numTicks,
                        robustSpread,
                        maxSpreadMs,
                        bestFineEval.roiLeftB,
                        bestFineEval.roiRightB,
                        bestFineEval.roiTopB,
                        bestFineEval.roiBottomB
                    )
                    continue
                }

                var inlierSum = 0.0
                var inlierCount = 0
                for (i in 0 until validOnsetCount) {
                    if (abs(onsetResiduals[i] - rMed) <= inlierTolMs) {
                        inlierSum += onsetResiduals[i]
                        inlierCount++
                    }
                }
                val refinedBaseMs = if (inlierCount > 0) (inlierSum / inlierCount).roundToLong() else rMed.roundToLong()

                // Ensure monotonic exact tick timestamps matching t0Base-relative phase
                val exactTicks = LongArray(numTicks) { k -> refinedBaseMs + k * 1000L }
                // Sanity check vs coarse center (must stay within 160ms of coarse center)
                if (abs(exactTicks[0] - t0Base) > 160L) {
                    lastDiagnosticSummary = "pass=$spatialPass gate=SANITY cand=$candIdx drift=${abs(exactTicks[0] - t0Base)}ms"
                    continue
                }

                // Build sharpness-weighted fused frames for each settled plateau
                val settledSeconds = mutableListOf<SettledSecondFrame>()

                // Optional pre-tick-0 plateau if well covered in buffer
                val pre0Start = exactTicks[0] - 760L
                val pre0End = exactTicks[0] - 55L
                if (pre0Start >= tStart - 120L) {
                    val pre0Fused = fuseQuietPlateau(max(tStart, pre0Start), pre0End)
                    if (pre0Fused != null) {
                        settledSeconds.add(
                            SettledSecondFrame(
                                tickOnsetMs = exactTicks[0] - 1000L,
                                fusedLuma = pre0Fused.first,
                                frameCount = pre0Fused.second
                            )
                        )
                    }
                }

                for (k in 0 until numTicks) {
                    val pStart = exactTicks[k] + 220L
                    val pEnd = min(tEnd, exactTicks[k] + 880L)
                    if (pEnd - pStart < 180L) continue
                    val fused = fuseQuietPlateau(pStart, pEnd) ?: continue
                    settledSeconds.add(
                        SettledSecondFrame(
                            tickOnsetMs = exactTicks[k],
                            fusedLuma = fused.first,
                            frameCount = fused.second
                        )
                    )
                }

                if (settledSeconds.size < 3) {
                    lastDiagnosticSummary = "pass=$spatialPass gate=SETTLED cand=$candIdx fused=${settledSeconds.size}"
                    continue
                }

                // Build ultra-clean static luma by averaging all settled plateau fused frames
                val fusedStatic = ByteArray(frameSize)
                val nSet = settledSeconds.size
                for (i in 0 until frameSize) {
                    var sum = 0
                    for (s in 0 until nSet) {
                        sum += settledSeconds[s].fusedLuma[i].toInt() and 0xFF
                    }
                    fusedStatic[i] = (sum / nSet).coerceIn(0, 255).toByte()
                }

                return PhaseLockResult(
                    locked = true,
                    ticksFound = numTicks,
                    phaseJitterMs = robustSpread,
                    peakToOffPhaseRatio = peakToOffRatio,
                    latestTickOnsetMs = settledSeconds.last().tickOnsetMs,
                    secondsRoi = roi,
                    settledSeconds = settledSeconds,
                    fusedStaticLuma = fusedStatic
                )
            }

            if (failedRoiL >= 0) {
                for (by in failedRoiT until failedRoiB) {
                    val row = by * BLOCK_W
                    for (bx in failedRoiL until failedRoiR) {
                        spatialExcluded[row + bx] = true
                    }
                }
            } else {
                break
            }
        }

        if (!anyPassedComb && bestPrimaryMinIn < minContrast * 0.6f) {
            lastDetectedRoi = null
        }
        return null
    }

    private fun collectTickCenters(tStart: Long, tEnd: Long, phiModMs: Long): Int {
        val base = (tStart / 1000L) * 1000L + phiModMs
        var t = base - 1000L
        var num = 0
        while (t <= tEnd && num < MAX_TICKS) {
            val preCnt = countFramesInWindow(t - 280L, t - 40L)
            val postCnt = countFramesInWindow(t + 200L, t + 440L)
            if (preCnt >= 2 && postCnt >= 2) {
                tickCentersMs[num++] = t
            }
            t += 1000L
        }
        return num
    }

    private fun scoreCandidatePhase(tStart: Long, tEnd: Long, phiModMs: Long): CombEval {
        val kCount = computeTemporalPhaseData(
            tStart = tStart,
            tEnd = tEnd,
            phiModMs = phiModMs,
            outNetDeltaFlat = fineNetDeltaFlat,
            outMeanNet = meanNet,
            outColonSup = colonSuppressed,
            outRepBlock = fineRepBlock
        )
        return scoreFromTemporalData(
            kCount = kCount,
            netDeltaFlat = fineNetDeltaFlat,
            meanNetBuf = meanNet,
            colonSupBuf = colonSuppressed,
            repBlockBuf = fineRepBlock
        )
    }

    private fun computeTemporalPhaseData(
        tStart: Long,
        tEnd: Long,
        phiModMs: Long,
        outNetDeltaFlat: FloatArray,
        outMeanNet: FloatArray,
        outColonSup: BooleanArray,
        outRepBlock: BooleanArray
    ): Int {
        val kCount = collectTickCenters(tStart, tEnd, phiModMs)
        if (kCount < 3) return kCount

        outMeanNet.fill(0f)
        outColonSup.fill(false)
        outRepBlock.fill(false)

        for (k in 0 until kCount) {
            val tk = tickCentersMs[k]
            averageBlocksInWindow(tk - 280L, tk - 40L, preGrid[k])
            averageBlocksInWindow(tk + 200L, tk + 440L, postGrid[k])
            val hasPreSplit =
                countFramesInWindow(tk - 280L, tk - 160L) >= 2 &&
                    countFramesInWindow(tk - 160L, tk - 40L) >= 2
            if (hasPreSplit) {
                averageBlocksInWindow(tk - 280L, tk - 160L, preGrid1[k])
                averageBlocksInWindow(tk - 160L, tk - 40L, preGrid2[k])
            }
            val hasMid1 = countFramesInWindow(tk + 500L, tk + 660L) >= 2
            if (hasMid1) {
                averageBlocksInWindow(tk + 500L, tk + 660L, midGrid[k])
            }
            val hasMid2 = countFramesInWindow(tk + 660L, tk + 840L) >= 2
            if (hasMid2) {
                averageBlocksInWindow(tk + 660L, tk + 840L, midGrid2[k])
            }

            val pre = preGrid[k]
            val pre1 = preGrid1[k]
            val pre2 = preGrid2[k]
            val post = postGrid[k]
            val mid1 = midGrid[k]
            val mid2 = midGrid2[k]
            val sDelta = stepDelta[k]
            val flatOff = k * BLOCK_N

            for (by in 1 until BLOCK_H - 1) {
                val row = by * BLOCK_W
                for (bx in 1 until BLOCK_W - 1) {
                    val idx = row + bx
                    val sd = abs(post[idx] - pre[idx])
                    sDelta[idx] = sd
                    var ad = 0f
                    if (hasMid1) ad = max(ad, abs(mid1[idx] - post[idx]))
                    if (hasMid2) ad = max(ad, abs(mid2[idx] - post[idx]))
                    if (hasPreSplit) ad = max(ad, abs(pre2[idx] - pre1[idx]))
                    val net = max(0f, sd - 1.15f * ad)
                    outNetDeltaFlat[flatOff + idx] = net
                    outMeanNet[idx] += net
                }
            }
        }

        val invK = 1f / kCount
        for (i in 0 until BLOCK_N) {
            outMeanNet[i] *= invK
        }

        // Flag & suppress isolated narrow period-1 (1 Hz blinking) or period-2 (0.5 Hz alternating) colon blocks
        for (by in 1 until BLOCK_H - 1) {
            val row = by * BLOCK_W
            for (bx in 1 until BLOCK_W - 1) {
                val idx = row + bx
                if (outMeanNet[idx] < 4f) continue
                var sumStep = 0f
                var maxAltDiff = 0f
                var maxPreDiff = 0f
                var maxPostDiff = 0f
                for (k in 0 until kCount - 1) {
                    sumStep += stepDelta[k][idx]
                    val altDiff = abs(postGrid[k + 1][idx] - preGrid[k][idx])
                    if (altDiff > maxAltDiff) maxAltDiff = altDiff
                    val preDiff = abs(preGrid[k + 1][idx] - preGrid[k][idx])
                    if (preDiff > maxPreDiff) maxPreDiff = preDiff
                    val postDiff = abs(postGrid[k + 1][idx] - postGrid[k][idx])
                    if (postDiff > maxPostDiff) maxPostDiff = postDiff
                }
                val meanS = sumStep / (kCount - 1)
                val isPeriod2 = maxAltDiff < meanS * 0.25f
                val isPeriod1 = maxPreDiff < meanS * 0.28f && maxPostDiff < meanS * 0.28f
                if (meanS > 4f && (isPeriod2 || isPeriod1)) {
                    outRepBlock[idx] = true
                    val leftActive = bx > 1 && outMeanNet[idx - 1] >= 4f
                    val rightActive = bx < BLOCK_W - 2 && outMeanNet[idx + 1] >= 4f
                    val twoLeft = bx > 2 && outMeanNet[idx - 2] >= 4f
                    val twoRight = bx < BLOCK_W - 3 && outMeanNet[idx + 2] >= 4f
                    val hasWideNeighbors = (leftActive && rightActive) || (leftActive && twoLeft) || (rightActive && twoRight)
                    if (!hasWideNeighbors) {
                        outColonSup[idx] = true
                    }
                }
            }
        }
        return kCount
    }

    private fun scoreFromTemporalData(
        kCount: Int,
        netDeltaFlat: FloatArray,
        meanNetBuf: FloatArray,
        colonSupBuf: BooleanArray,
        repBlockBuf: BooleanArray
    ): CombEval {
        if (kCount < 3) {
            return CombEval(0f, kCount, 0, 0, 1, 1, 0f, 0f, isAlternatingColonOnly = false)
        }

        // Build 2D summed-area table for O(1) squared-energy 10x8 sliding window evaluation
        val satStride = BLOCK_W + 1
        winEnergySat.fill(0f, 0, satStride)
        for (by in 0 until BLOCK_H) {
            val satRow = (by + 1) * satStride
            val prevSatRow = by * satStride
            val bRow = by * BLOCK_W
            winEnergySat[satRow] = 0f
            var rowSum = 0f
            val interiorY = by in 1 until (BLOCK_H - 1)
            for (bx in 0 until BLOCK_W) {
                var e = 0f
                if (interiorY && bx in 1 until (BLOCK_W - 1)) {
                    val idx = bRow + bx
                    if (!isSuppressed(idx, colonSupBuf)) {
                        val v = meanNetBuf[idx]
                        if (v > 2.5f) e = v * v
                    }
                }
                rowSum += e
                winEnergySat[satRow + bx + 1] = winEnergySat[prevSatRow + bx + 1] + rowSum
            }
        }

        var bestWinX = 1
        var bestWinY = 1
        var bestWinEnergy = -1f
        val maxWx = (BLOCK_W - 1) - SEARCH_WIN_BW
        val maxWy = (BLOCK_H - 1) - SEARCH_WIN_BH
        for (wy in 1..maxWy) {
            val r0 = wy * satStride
            val r1 = (wy + SEARCH_WIN_BH) * satStride
            for (wx in 1..maxWx) {
                val c0 = wx
                val c1 = wx + SEARCH_WIN_BW
                val energy = winEnergySat[r1 + c1] - winEnergySat[r0 + c1] - winEnergySat[r1 + c0] + winEnergySat[r0 + c0]
                if (energy > bestWinEnergy) {
                    bestWinEnergy = energy
                    bestWinX = wx
                    bestWinY = wy
                }
            }
        }

        if (bestWinEnergy <= 0f) {
            return CombEval(0f, kCount, 0, 0, 1, 1, 0f, 0f, isAlternatingColonOnly = false)
        }

        // Find tight bounding box inside best window
        var maxActInWin = 0f
        for (by in bestWinY until bestWinY + SEARCH_WIN_BH) {
            val row = by * BLOCK_W
            for (bx in bestWinX until bestWinX + SEARCH_WIN_BW) {
                val idx = row + bx
                if (!isSuppressed(idx, colonSupBuf) && meanNetBuf[idx] > maxActInWin) {
                    maxActInWin = meanNetBuf[idx]
                }
            }
        }
        val actThresh = max(3f, maxActInWin * 0.30f)
        var rMinX = BLOCK_W
        var rMaxX = 0
        var rMinY = BLOCK_H
        var rMaxY = 0
        var activeClusterCount = 0
        var allRep = true
        for (by in bestWinY until bestWinY + SEARCH_WIN_BH) {
            val row = by * BLOCK_W
            for (bx in bestWinX until bestWinX + SEARCH_WIN_BW) {
                val idx = row + bx
                if (!isSuppressed(idx, colonSupBuf) && meanNetBuf[idx] >= actThresh) {
                    if (bx < rMinX) rMinX = bx
                    if (bx > rMaxX) rMaxX = bx
                    if (by < rMinY) rMinY = by
                    if (by > rMaxY) rMaxY = by
                    activeClusterCount++
                    if (!repBlockBuf[idx]) allRep = false
                }
            }
        }
        if (activeClusterCount == 0) {
            return CombEval(0f, kCount, 0, 0, 1, 1, 0f, 0f, isAlternatingColonOnly = false)
        }

        val roiL = max(1, rMinX - 1)
        val roiT = max(1, rMinY - 1)
        val roiR = min(BLOCK_W - 1, rMaxX + 2)
        val roiB = min(BLOCK_H - 1, rMaxY + 2)

        // Check if the discovered ROI itself is just a tiny period-1 or period-2 blinking colon
        val isColonOnly = (rMaxX - rMinX + 1) <= 3 && activeClusterCount <= 8 && allRep

        // Compute per-tick foreground inside ROI vs robust 92nd-percentile net background outside ROI
        val margL = max(1, roiL - 1)
        val margT = max(1, roiT - 1)
        val margR = min(BLOCK_W - 1, roiR + 1)
        val margB = min(BLOCK_H - 1, roiB + 1)

        var snrSum = 0f
        var netContrastSum = 0f

        for (k in 0 until kCount) {
            val flatOff = k * BLOCK_N

            var inCnt = 0
            for (by in roiT until roiB) {
                val row = flatOff + by * BLOCK_W
                val maskRow = by * BLOCK_W
                for (bx in roiL until roiR) {
                    if (!isSuppressed(maskRow + bx, colonSupBuf)) {
                        scratchBlockDiffs[inCnt++] = netDeltaFlat[row + bx] / 255f
                    }
                }
            }
            val inTopK = min(inCnt, 4)
            val inScore = topKMean(scratchBlockDiffs, inCnt, inTopK)
            inTickScores[k] = inScore

            var bgCnt = 0
            for (by in 1 until BLOCK_H - 1) {
                val row = flatOff + by * BLOCK_W
                val maskRow = by * BLOCK_W
                val inY = by in margT until margB
                for (bx in 1 until BLOCK_W - 1) {
                    if (!(inY && bx in margL until margR) && !isSuppressed(maskRow + bx, colonSupBuf)) {
                        scratchBlockDiffs[bgCnt++] = netDeltaFlat[row + bx] / 255f
                    }
                }
            }
            val bgScore = if (bgCnt > 0) {
                scratchBlockDiffs.sort(0, bgCnt)
                val pStart = (bgCnt * 0.90f).toInt().coerceIn(0, bgCnt - 1)
                val pEnd = max(pStart + 1, (bgCnt * 0.94f).toInt().coerceAtMost(bgCnt))
                var bgSum = 0f
                for (i in pStart until pEnd) {
                    bgSum += scratchBlockDiffs[i]
                }
                bgSum / (pEnd - pStart)
            } else {
                0f
            }
            bgTickScores[k] = bgScore

            snrSum += inScore / (bgScore + 0.004f)
            netContrastSum += max(0f, inScore - 1.2f * bgScore)
        }

        for (k in 0 until kCount) {
            sortedInScratch[k] = inTickScores[k]
        }
        sortedInScratch.sort(0, kCount)
        val strictMinIn = sortedInScratch[0]
        val quorumMinIn = if (kCount >= 4) sortedInScratch[1] else strictMinIn
        // Allow one faint single-segment digit flip (e.g. 6->8) when 4+ ticks are present
        val minIn = if (kCount >= 4 && strictMinIn >= 0.008f) quorumMinIn else strictMinIn

        val meanSnr = snrSum / kCount
        val meanNetContrast = netContrastSum / kCount
        val score = minIn * meanNetContrast

        return CombEval(
            score = score,
            ticks = kCount,
            roiLeftB = roiL,
            roiTopB = roiT,
            roiRightB = roiR,
            roiBottomB = roiB,
            minInScore = minIn,
            meanSnr = meanSnr,
            isAlternatingColonOnly = isColonOnly
        )
    }

    private fun estimateTickRampOnsetMs(
        centerMs: Long,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        lowContrastMode: Boolean = false
    ): Float? {
        val rx0 = x0.coerceIn(4, frameW - 6)
        val ry0 = y0.coerceIn(4, frameH - 6)
        val rx1 = x1.coerceIn(rx0 + 4, frameW - 4)
        val ry1 = y1.coerceIn(ry0 + 4, frameH - 4)
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        val patchN = rw * rh

        val prePatch = FloatArray(patchN)
        val postPatch = FloatArray(patchN)
        if (!averagePatchInWindow(centerMs - 260L, centerMs - 50L, rx0, ry0, rw, rh, prePatch)) return null
        if (!averagePatchInWindow(centerMs + 220L, centerMs + 460L, rx0, ry0, rw, rh, postPatch)) return null

        // Subtract per-patch mean so uniform exposure/glare drift across the 420 ms ramp window cancels cleanly
        var preMeanSum = 0.0
        var postMeanSum = 0.0
        for (i in 0 until patchN) {
            preMeanSum += prePatch[i]
            postMeanSum += postPatch[i]
        }
        val preMean = (preMeanSum / patchN).toFloat()
        val postMean = (postMeanSum / patchN).toFloat()
        for (i in 0 until patchN) {
            prePatch[i] -= preMean
            postPatch[i] -= postMean
        }

        val diff = FloatArray(patchN)
        var maxAbsD = 0f
        for (i in 0 until patchN) {
            val d = postPatch[i] - prePatch[i]
            diff[i] = d
            val ad = abs(d)
            if (ad > maxAbsD) maxAbsD = ad
        }
        val minMaxAbsD = if (lowContrastMode) 6f else 11f
        val minEnergySum = if (lowContrastMode) 30.0 else 90.0
        if (maxAbsD < minMaxAbsD) return null

        val maskThresh = maxAbsD * 0.45f
        val maskIndices = IntArray(patchN)
        var maskCount = 0
        var energySum = 0.0
        for (i in 0 until patchN) {
            if (abs(diff[i]) >= maskThresh) {
                maskIndices[maskCount++] = i
                energySum += (diff[i] * diff[i]).toDouble()
            }
        }
        if (maskCount < 8 || energySum < minEnergySum) return null

        // Evaluate matched-filter projection s(t) across [centerMs - 140, centerMs + 280]
        val winStart = centerMs - 140L
        val winEnd = centerMs + 280L
        val ciLo = lowerBoundTs(winStart)
        val ciHi = upperBoundTs(winEnd)
        val nWin = ciHi - ciLo
        if (nWin < 4) return null
        val times = LongArray(nWin)
        val sVals = FloatArray(nWin)
        var nPts = 0
        for (ci in ciLo until ciHi) {
            val slot = slotAt(ci)
            val ts = chronoTs[ci]
            val luma = framePool[slot]
            var frameSum = 0L
            for (dy in 0 until rh) {
                val srcRow = (ry0 + dy) * frameW + rx0
                for (dx in 0 until rw) {
                    frameSum += (luma[srcRow + dx].toInt() and 0xFF).toLong()
                }
            }
            val frameMean = (frameSum.toDouble() / patchN).toFloat()

            var dot = 0.0
            for (m in 0 until maskCount) {
                val pIdx = maskIndices[m]
                val py = ry0 + (pIdx / rw)
                val px = rx0 + (pIdx % rw)
                val valPx = (luma[py * frameW + px].toInt() and 0xFF).toFloat() - frameMean
                dot += (valPx - prePatch[pIdx]) * diff[pIdx]
            }
            times[nPts] = ts
            sVals[nPts] = (dot / energySum).toFloat().coerceIn(-0.25f, 1.25f)
            nPts++
        }
        if (nPts < 4) return null

        // Find last baseline index where s <= 0.12 before rising toward peakThresh
        val peakThresh = if (lowContrastMode) 0.72f else 0.78f
        var peakIdx = -1
        for (i in 0 until nPts) {
            if (sVals[i] >= peakThresh) {
                peakIdx = i
                break
            }
        }
        if (peakIdx <= 0) return null

        var startIdx = 0
        for (i in peakIdx - 1 downTo 0) {
            if (sVals[i] <= 0.12f) {
                startIdx = i
                break
            }
        }

        val t20 = findCrossingTime(times, sVals, startIdx, peakIdx, 0.20f) ?: return null
        val t50 = findCrossingTime(times, sVals, startIdx, peakIdx, 0.50f)
        val avgDt = ((times[nPts - 1] - times[0]).toFloat() / max(1, nPts - 1)).coerceIn(8f, 45f)
        val baselineFloor = times[startIdx].toFloat()

        return if (t50 != null && (t50 - t20) >= 10f) {
            // Project through (t20, 0.20) and (t50, 0.50) back to s = 0.0, clamped to baseline onset
            val projected = t20 - (0.20f / 0.30f) * (t50 - t20)
            projected.coerceIn(max(baselineFloor, t20 - 65f), t20)
        } else {
            // Fast snap (OLED or rapid transition)
            max(baselineFloor, t20 - 0.25f * avgDt)
        }
    }

    private fun findCrossingTime(
        times: LongArray,
        vals: FloatArray,
        startIdx: Int,
        endIdx: Int,
        level: Float
    ): Float? {
        for (i in startIdx until endIdx) {
            val v0 = vals[i]
            val v1 = vals[i + 1]
            if (v0 <= level && v1 >= level && v1 > v0 + 1e-4f) {
                val frac = (level - v0) / (v1 - v0)
                return times[i] + frac * (times[i + 1] - times[i])
            }
        }
        return null
    }

    private fun fuseQuietPlateau(startMs: Long, endMs: Long): Pair<ByteArray, Int>? {
        val ciLo = lowerBoundTs(startMs)
        val ciHi = upperBoundTs(endMs)
        val nCand = ciHi - ciLo
        if (nCand < 3) return null
        val candidateSlots = IntArray(nCand)
        val candidateScores = FloatArray(nCand)
        for (i in 0 until nCand) {
            val slot = slotAt(ciLo + i)
            candidateSlots[i] = slot
            candidateScores[i] = sharpnessScores[slot] / (alignMads[slot] + 0.01f)
        }

        // Select top min(8, nCand) frames by sharpness / alignment residual
        val keep = min(8, nCand)
        val selected = IntArray(keep)
        val used = BooleanArray(nCand)
        for (k in 0 until keep) {
            var bestI = -1
            var bestScore = Float.NEGATIVE_INFINITY
            for (i in 0 until nCand) {
                if (!used[i] && candidateScores[i] > bestScore) {
                    bestScore = candidateScores[i]
                    bestI = i
                }
            }
            if (bestI >= 0) {
                used[bestI] = true
                selected[k] = candidateSlots[bestI]
            }
        }

        val fused = ByteArray(frameSize)
        val accum = IntArray(frameSize)
        for (k in 0 until keep) {
            val luma = framePool[selected[k]]
            for (i in 0 until frameSize) {
                accum[i] += luma[i].toInt() and 0xFF
            }
        }
        for (i in 0 until frameSize) {
            fused[i] = (accum[i] / keep).coerceIn(0, 255).toByte()
        }
        return fused to keep
    }

    private fun countFramesInWindow(startMs: Long, endMs: Long): Int {
        return (upperBoundTs(endMs) - lowerBoundTs(startMs)).coerceAtLeast(0)
    }

    private fun averageBlocksInWindow(startMs: Long, endMs: Long, out: FloatArray) {
        val lo = lowerBoundTs(startMs)
        val hi = upperBoundTs(endMs)
        val n = hi - lo
        if (n <= 0) {
            out.fill(0f)
            return
        }
        val loOff = lo * BLOCK_N
        val hiOff = hi * BLOCK_N
        val inv = 1f / n
        for (i in 0 until BLOCK_N) {
            out[i] = (prefixBlockSums[hiOff + i] - prefixBlockSums[loOff + i]) * inv
        }
    }

    private fun averagePatchInWindow(
        startMs: Long,
        endMs: Long,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        out: FloatArray
    ): Boolean {
        val ciLo = lowerBoundTs(startMs)
        val ciHi = upperBoundTs(endMs)
        val n = ciHi - ciLo
        if (n < 2) {
            out.fill(0f)
            return false
        }
        out.fill(0f)
        for (ci in ciLo until ciHi) {
            val luma = framePool[slotAt(ci)]
            for (dy in 0 until rh) {
                val srcRow = (y0 + dy) * frameW + x0
                val dstRow = dy * rw
                for (dx in 0 until rw) {
                    out[dstRow + dx] += (luma[srcRow + dx].toInt() and 0xFF).toFloat()
                }
            }
        }
        val inv = 1f / n
        for (i in out.indices) {
            out[i] *= inv
        }
        return true
    }

    private fun topKMean(values: FloatArray, len: Int, k: Int): Float {
        if (len <= 0 || k <= 0) return 0f
        values.sort(0, len)
        val actualK = min(k, len)
        var sum = 0f
        for (i in (len - actualK) until len) {
            sum += values[i]
        }
        return sum / actualK
    }

    private fun circularDistMs(a: Long, b: Long): Long {
        val d = abs(a - b) % 1000L
        return min(d, 1000L - d)
    }
}
