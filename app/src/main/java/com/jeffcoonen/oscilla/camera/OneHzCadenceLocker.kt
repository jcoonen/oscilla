package com.jeffcoonen.oscilla.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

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
        val lockResult: PhaseLockResult?
    )

    companion object {
        const val BLOCK_W = 40 // 320 / 8
        const val BLOCK_H = 16 // 128 / 8
        private const val BLOCK_N = BLOCK_W * BLOCK_H
        private const val WINDOW_SPAN_MS = 4800L
        private const val MIN_SPAN_FOR_EVAL_MS = 3300L
        private const val MIN_FRAMES_FOR_EVAL = 60
        private const val EVAL_INTERVAL_MS = 120L

        private const val SEARCH_WIN_BW = 12
        private const val SEARCH_WIN_BH = 10
        private const val MAX_TICKS = 6
    }

    private val frameSize = frameW * frameH
    private val framePool = Array(maxFrames) { ByteArray(frameSize) }
    private val blockGrids = Array(maxFrames) { FloatArray(BLOCK_N) }
    private val timestampsMs = LongArray(maxFrames)
    private val sharpnessScores = FloatArray(maxFrames)
    private val alignMads = FloatArray(maxFrames)

    private var head = 0
    private var count = 0
    private var lastEvalElapsedMs = Long.MIN_VALUE
    private var lastCandidateTicks = 0
    private var lastDetectedRoi: NormalizedRoi? = null

    // Reusable scratch buffers for comb-filter evaluation (zero allocation during live tracking)
    private val coarseScores = FloatArray(50) // phi in 0, 20, ..., 980
    private val preGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val postGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val midGrid = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val stepDelta = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val netDelta = Array(MAX_TICKS) { FloatArray(BLOCK_N) }
    private val meanNet = FloatArray(BLOCK_N)
    private val colonSuppressed = BooleanArray(BLOCK_N)
    private val activeBlockMask = BooleanArray(BLOCK_N)
    private val scratchBlockDiffs = FloatArray(BLOCK_N)
    private val tickCentersMs = LongArray(MAX_TICKS)
    private val inTickScores = FloatArray(MAX_TICKS)
    private val bgTickScores = FloatArray(MAX_TICKS)
    private val liveDiffScratch = FloatArray(BLOCK_N)

    fun reset() {
        head = 0
        count = 0
        lastEvalElapsedMs = Long.MIN_VALUE
        lastCandidateTicks = 0
        lastDetectedRoi = null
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
        lowContrastMode: Boolean = false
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
        computeBlockGrid(alignedLuma, blockGrids[writeSlot])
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
            lockResult = lockResult
        )
    }

    private fun computeBlockGrid(luma: ByteArray, outBlocks: FloatArray) {
        for (by in 0 until BLOCK_H) {
            val y0 = (by * frameH) / BLOCK_H
            val y1 = max(y0 + 1, ((by + 1) * frameH) / BLOCK_H)
            val bRow = by * BLOCK_W
            for (bx in 0 until BLOCK_W) {
                val x0 = (bx * frameW) / BLOCK_W
                val x1 = max(x0 + 1, ((bx + 1) * frameW) / BLOCK_W)
                var sum = 0
                var cnt = 0
                for (y in y0 until y1) {
                    val rowOff = y * frameW
                    for (x in x0 until x1) {
                        sum += luma[rowOff + x].toInt() and 0xFF
                        cnt++
                    }
                }
                outBlocks[bRow + bx] = if (cnt > 0) sum.toFloat() / cnt else 0f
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

    private fun evaluatePhaseLock(
        sensitivity: Float,
        lowContrastMode: Boolean = false
    ): PhaseLockResult? {
        val tStart = timestampsMs[head]
        val tEnd = timestampsMs[slotAt(count - 1)]
        if (tEnd - tStart < MIN_SPAN_FOR_EVAL_MS) return null

        // Coarse sweep across 0..980 ms in 20 ms steps
        var bestCoarseIdx = 0
        var bestCoarseEval: CombEval? = null
        for (step in 0 until 50) {
            val phi = step * 20L
            val ev = scoreCandidatePhase(tStart, tEnd, phi)
            coarseScores[step] = ev.score
            if (bestCoarseEval == null || ev.score > bestCoarseEval.score) {
                bestCoarseEval = ev
                bestCoarseIdx = step
            }
        }

        val coarseBest = bestCoarseEval ?: return null
        val bestCoarsePhi = bestCoarseIdx * 20L
        lastCandidateTicks = if (coarseBest.score > 0.0005f) coarseBest.ticks else 0

        // Compute off-phase median (phases >= 160 ms away from bestCoarsePhi modulo 1000 ms)
        val offPhaseValues = FloatArray(50)
        var offCount = 0
        for (step in 0 until 50) {
            val phi = step * 20L
            val dist = circularDistMs(phi, bestCoarsePhi)
            if (dist >= 160L) {
                offPhaseValues[offCount++] = coarseScores[step]
            }
        }
        val offMedian = if (offCount > 0) {
            offPhaseValues.sort(0, offCount)
            offPhaseValues[offCount / 2]
        } else {
            0f
        }

        // Fine sweep around bestCoarsePhi +/- 30 ms in 5 ms steps
        var bestFinePhi = bestCoarsePhi
        var bestFineEval = coarseBest
        for (delta in -30L..30L step 5L) {
            val phi = ((bestCoarsePhi + delta) % 1000L + 1000L) % 1000L
            val ev = scoreCandidatePhase(tStart, tEnd, phi)
            if (ev.score > bestFineEval.score) {
                bestFineEval = ev
                bestFinePhi = phi
            }
        }

        val baseMinContrast = 0.028f + (1f - sensitivity) * 0.050f
        val minContrast = if (lowContrastMode) baseMinContrast * 0.65f else baseMinContrast
        val basePeakRatio = 2.6f + (1f - sensitivity) * 1.4f
        val minPeakRatio = if (lowContrastMode) basePeakRatio * 0.85f else basePeakRatio
        val peakToOffRatio = bestFineEval.score / (offMedian + 1e-6f)

        val roi = NormalizedRoi(
            left = bestFineEval.roiLeftB.toFloat() / BLOCK_W,
            top = bestFineEval.roiTopB.toFloat() / BLOCK_H,
            right = bestFineEval.roiRightB.toFloat() / BLOCK_W,
            bottom = bestFineEval.roiBottomB.toFloat() / BLOCK_H
        )

        if (bestFineEval.ticks >= 3 &&
            !bestFineEval.isAlternatingColonOnly &&
            bestFineEval.minInScore >= minContrast &&
            bestFineEval.meanSnr >= 2.1f &&
            peakToOffRatio >= minPeakRatio
        ) {
            lastDetectedRoi = roi
        } else {
            if (bestFineEval.minInScore < minContrast * 0.6f) {
                lastDetectedRoi = null
            }
            return null
        }

        // Sub-frame LCD ramp onset refinement on full-resolution aligned luma inside ROI
        val roiPxLeft = (bestFineEval.roiLeftB * frameW) / BLOCK_W
        val roiPxRight = (bestFineEval.roiRightB * frameW) / BLOCK_W
        val roiPxTop = (bestFineEval.roiTopB * frameH) / BLOCK_H
        val roiPxBottom = (bestFineEval.roiBottomB * frameH) / BLOCK_H

        val numTicks = collectTickCenters(tStart, tEnd, bestFinePhi)
        if (numTicks < 3) return null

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

        if (validOnsetCount < 3) return null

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

        if (robustSpread > 30f) return null

        var inlierSum = 0.0
        var inlierCount = 0
        for (i in 0 until validOnsetCount) {
            if (abs(onsetResiduals[i] - rMed) <= 32f) {
                inlierSum += onsetResiduals[i]
                inlierCount++
            }
        }
        val refinedBaseMs = if (inlierCount > 0) (inlierSum / inlierCount).roundToLong() else rMed.roundToLong()

        // Ensure monotonic exact tick timestamps matching t0Base-relative phase
        val exactTicks = LongArray(numTicks) { k -> refinedBaseMs + k * 1000L }
        // Sanity check vs coarse center (must stay within 160ms of coarse center)
        if (abs(exactTicks[0] - t0Base) > 160L) return null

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

        if (settledSeconds.size < 3) return null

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
        val kCount = collectTickCenters(tStart, tEnd, phiModMs)
        if (kCount < 3) {
            return CombEval(0f, kCount, 0, 0, 1, 1, 0f, 0f, isAlternatingColonOnly = false)
        }

        meanNet.fill(0f)
        colonSuppressed.fill(false)

        for (k in 0 until kCount) {
            val tk = tickCentersMs[k]
            averageBlocksInWindow(tk - 280L, tk - 40L, preGrid[k])
            averageBlocksInWindow(tk + 200L, tk + 440L, postGrid[k])
            val hasMid = countFramesInWindow(tk + 500L, tk + 740L) >= 2
            if (hasMid) {
                averageBlocksInWindow(tk + 500L, tk + 740L, midGrid[k])
            }

            val pre = preGrid[k]
            val post = postGrid[k]
            val mid = midGrid[k]
            val sDelta = stepDelta[k]
            val nDelta = netDelta[k]

            for (by in 1 until BLOCK_H - 1) {
                val row = by * BLOCK_W
                for (bx in 1 until BLOCK_W - 1) {
                    val idx = row + bx
                    val sd = abs(post[idx] - pre[idx])
                    sDelta[idx] = sd
                    val ad = if (hasMid) abs(mid[idx] - post[idx]) else 0f
                    val net = max(0f, sd - 1.15f * ad)
                    nDelta[idx] = net
                    meanNet[idx] += net
                }
            }
        }

        for (i in 0 until BLOCK_N) {
            meanNet[i] /= kCount
        }

        // Suppress isolated narrow 1 Hz alternating period-2 colon blocks (S0 == S2 and S1 == S3 on every pair)
        if (kCount >= 3) {
            for (by in 1 until BLOCK_H - 1) {
                val row = by * BLOCK_W
                for (bx in 1 until BLOCK_W - 1) {
                    val idx = row + bx
                    if (meanNet[idx] < 6f) continue
                    var sumStep = 0f
                    var maxAltDiff = 0f
                    for (k in 0 until kCount - 1) {
                        sumStep += stepDelta[k][idx]
                        val altDiff = abs(postGrid[k + 1][idx] - preGrid[k][idx])
                        if (altDiff > maxAltDiff) maxAltDiff = altDiff
                    }
                    val meanS = sumStep / (kCount - 1)
                    if (meanS > 5f && maxAltDiff < meanS * 0.22f) {
                        // Only suppress if horizontally narrow (not part of a wider digit block)
                        val leftActive = bx > 1 && meanNet[idx - 1] >= 6f
                        val rightActive = bx < BLOCK_W - 2 && meanNet[idx + 1] >= 6f
                        val twoLeft = bx > 2 && meanNet[idx - 2] >= 6f
                        val twoRight = bx < BLOCK_W - 3 && meanNet[idx + 2] >= 6f
                        val hasWideNeighbors = (leftActive && rightActive) || (leftActive && twoLeft) || (rightActive && twoRight)
                        if (!hasWideNeighbors) {
                            colonSuppressed[idx] = true
                        }
                    }
                }
            }
        }

        // Sliding window search for spatial seconds cluster (layout-agnostic)
        var bestWinX = 1
        var bestWinY = 1
        var bestWinEnergy = -1f
        val maxWx = (BLOCK_W - 1) - SEARCH_WIN_BW
        val maxWy = (BLOCK_H - 1) - SEARCH_WIN_BH
        for (wy in 1..maxWy) {
            for (wx in 1..maxWx) {
                var energy = 0f
                for (by in wy until wy + SEARCH_WIN_BH) {
                    val row = by * BLOCK_W
                    for (bx in wx until wx + SEARCH_WIN_BW) {
                        val idx = row + bx
                        if (!colonSuppressed[idx]) {
                            val v = meanNet[idx]
                            if (v > 3f) energy += v
                        }
                    }
                }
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
                if (!colonSuppressed[idx] && meanNet[idx] > maxActInWin) {
                    maxActInWin = meanNet[idx]
                }
            }
        }
        val actThresh = max(4f, maxActInWin * 0.30f)
        var rMinX = BLOCK_W
        var rMaxX = 0
        var rMinY = BLOCK_H
        var rMaxY = 0
        var activeClusterCount = 0
        for (by in bestWinY until bestWinY + SEARCH_WIN_BH) {
            val row = by * BLOCK_W
            for (bx in bestWinX until bestWinX + SEARCH_WIN_BW) {
                val idx = row + bx
                if (!colonSuppressed[idx] && meanNet[idx] >= actThresh) {
                    if (bx < rMinX) rMinX = bx
                    if (bx > rMaxX) rMaxX = bx
                    if (by < rMinY) rMinY = by
                    if (by > rMaxY) rMaxY = by
                    activeClusterCount++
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
        val roiArea = max(1, (roiR - roiL) * (roiB - roiT))

        // Check if the discovered ROI itself is just a tiny period-2 blinking colon (no real seconds digits)
        var isColonOnly = false
        if ((rMaxX - rMinX + 1) <= 2 && activeClusterCount <= 5 && kCount >= 3) {
            var sumS = 0f
            var maxAlt = 0f
            for (by in rMinY..rMaxY) {
                val row = by * BLOCK_W
                for (bx in rMinX..rMaxX) {
                    val idx = row + bx
                    if (meanNet[idx] >= actThresh) {
                        for (k in 0 until kCount - 1) {
                            sumS += stepDelta[k][idx]
                            val alt = abs(postGrid[k + 1][idx] - preGrid[k][idx])
                            if (alt > maxAlt) maxAlt = alt
                        }
                    }
                }
            }
            val avgS = sumS / max(1, activeClusterCount * (kCount - 1))
            if (avgS > 4f && maxAlt < avgS * 0.25f) {
                isColonOnly = true
            }
        }

        // Compute per-tick foreground inside ROI vs background outside ROI
        val margL = max(1, roiL - 1)
        val margT = max(1, roiT - 1)
        val margR = min(BLOCK_W - 1, roiR + 1)
        val margB = min(BLOCK_H - 1, roiB + 1)

        var minIn = Float.MAX_VALUE
        var snrSum = 0f
        var netContrastSum = 0f

        for (k in 0 until kCount) {
            val nDelta = netDelta[k]
            val sDelta = stepDelta[k]

            var inCnt = 0
            for (by in roiT until roiB) {
                val row = by * BLOCK_W
                for (bx in roiL until roiR) {
                    val idx = row + bx
                    if (!colonSuppressed[idx]) {
                        scratchBlockDiffs[inCnt++] = nDelta[idx] / 255f
                    }
                }
            }
            val inTopK = min(inCnt, 4)
            val inScore = topKMean(scratchBlockDiffs, inCnt, inTopK)
            inTickScores[k] = inScore
            if (inScore < minIn) minIn = inScore

            var bgCnt = 0
            for (by in 1 until BLOCK_H - 1) {
                val row = by * BLOCK_W
                for (bx in 1 until BLOCK_W - 1) {
                    val inExpandedRoi = bx in margL until margR && by in margT until margB
                    val idx = row + bx
                    if (!inExpandedRoi && !colonSuppressed[idx]) {
                        scratchBlockDiffs[bgCnt++] = sDelta[idx] / 255f
                    }
                }
            }
            val bgScore = topKMean(scratchBlockDiffs, bgCnt, min(10, bgCnt))
            bgTickScores[k] = bgScore

            snrSum += inScore / (bgScore + 0.004f)
            netContrastSum += max(0f, inScore - 1.2f * bgScore)
        }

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

        val diff = FloatArray(patchN)
        var maxAbsD = 0f
        for (i in 0 until patchN) {
            val d = postPatch[i] - prePatch[i]
            diff[i] = d
            val ad = abs(d)
            if (ad > maxAbsD) maxAbsD = ad
        }
        val minMaxAbsD = if (lowContrastMode) 7f else 12f
        val minEnergySum = if (lowContrastMode) 40.0 else 100.0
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
        val times = LongArray(count)
        val sVals = FloatArray(count)
        var nPts = 0
        for (ci in 0 until count) {
            val slot = slotAt(ci)
            val ts = timestampsMs[slot]
            if (ts in winStart..winEnd) {
                val luma = framePool[slot]
                var dot = 0.0
                for (m in 0 until maskCount) {
                    val pIdx = maskIndices[m]
                    val py = ry0 + (pIdx / rw)
                    val px = rx0 + (pIdx % rw)
                    val valPx = (luma[py * frameW + px].toInt() and 0xFF).toFloat()
                    dot += (valPx - prePatch[pIdx]) * diff[pIdx]
                }
                times[nPts] = ts
                sVals[nPts] = (dot / energySum).toFloat().coerceIn(-0.25f, 1.25f)
                nPts++
            }
        }
        if (nPts < 4) return null

        // Find last baseline index where s <= 0.12 before rising toward >= 0.78
        var peakIdx = -1
        for (i in 0 until nPts) {
            if (sVals[i] >= 0.78f) {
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
        val t70 = findCrossingTime(times, sVals, startIdx, peakIdx, 0.70f)
        val avgDt = ((times[nPts - 1] - times[0]).toFloat() / max(1, nPts - 1)).coerceIn(8f, 45f)

        return if (t70 != null && (t70 - t20) >= 12f) {
            // Project linear ramp through (t20, 0.20) and (t70, 0.70) back to s = 0.0
            val projected = t20 - 0.20f * ((t70 - t20) / 0.50f)
            projected.coerceIn(t20 - 80f, t20)
        } else {
            // Fast 1-frame snap (OLED or high-speed display)
            (t20 - 0.25f * avgDt)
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
        val candidateSlots = IntArray(count)
        val candidateScores = FloatArray(count)
        var nCand = 0
        for (ci in 0 until count) {
            val slot = slotAt(ci)
            val ts = timestampsMs[slot]
            if (ts in startMs..endMs) {
                candidateSlots[nCand] = slot
                candidateScores[nCand] = sharpnessScores[slot] / (alignMads[slot] + 0.01f)
                nCand++
            }
        }
        if (nCand < 3) return null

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
        var c = 0
        for (ci in 0 until count) {
            val ts = timestampsMs[slotAt(ci)]
            if (ts in startMs..endMs) c++
        }
        return c
    }

    private fun averageBlocksInWindow(startMs: Long, endMs: Long, out: FloatArray) {
        out.fill(0f)
        var n = 0
        for (ci in 0 until count) {
            val slot = slotAt(ci)
            val ts = timestampsMs[slot]
            if (ts in startMs..endMs) {
                val b = blockGrids[slot]
                for (i in 0 until BLOCK_N) {
                    out[i] += b[i]
                }
                n++
            }
        }
        if (n > 0) {
            val inv = 1f / n
            for (i in 0 until BLOCK_N) {
                out[i] *= inv
            }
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
        out.fill(0f)
        var n = 0
        for (ci in 0 until count) {
            val slot = slotAt(ci)
            val ts = timestampsMs[slot]
            if (ts in startMs..endMs) {
                val luma = framePool[slot]
                for (dy in 0 until rh) {
                    val srcRow = (y0 + dy) * frameW + x0
                    val dstRow = dy * rw
                    for (dx in 0 until rw) {
                        out[dstRow + dx] += (luma[srcRow + dx].toInt() and 0xFF).toFloat()
                    }
                }
                n++
            }
        }
        if (n < 2) return false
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
