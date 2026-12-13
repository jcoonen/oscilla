package com.jeffcoonen.oscilla.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DigitBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class CoreDigitDetection(
    val digit: Int,
    val confidence: Float,
    val box: DigitBox,
    val scores: FloatArray = FloatArray(10) { if (it == digit) confidence else 0f }
)

data class CoreSevenSegmentResult(
    val detected: Boolean,
    val hours: Int?,
    val minutes: Int,
    val seconds: Int,
    val confidence: Float,
    val rawDigits: String,
    val detections: List<CoreDigitDetection>,
    val focusDetections: List<CoreDigitDetection>,
    val isInverted: Boolean,
    val norm: IntArray,
    val binary: BooleanArray
) {
    val highConfidenceDigitCount: Int
        get() = detections.count { it.confidence >= 0.72f }

    val rightmostHighConfDigit: Int?
        get() = detections.lastOrNull { it.confidence >= 0.72f }?.digit
}

data class DigitDetection(
    val digit: Int,
    val confidence: Float,
    val box: Rect
)

data class SevenSegmentResult(
    val detected: Boolean,
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
    val confidence: Float,
    val rawDigits: String,
    val digitCount: Int,
    val rawCropBitmap: Bitmap,
    val binaryDebugBitmap: Bitmap,
    val ocrGrayBitmap: Bitmap? = null,
    val ocrBinaryBitmap: Bitmap? = null,
    val ocrSource: String = "7-Segment",
    val hourInferred: Boolean = false,
    val highConfidenceDigitCount: Int = 0
)

data class CoreSequenceOcrResult(
    val detected: Boolean,
    val minutes: Int,
    val seconds: Int,
    val confidence: Float,
    val sequenceVerified: Boolean,
    val rawDigits: String,
    val lastCore: CoreSevenSegmentResult
)

data class SequenceOcrResult(
    val detected: Boolean,
    val minutes: Int,
    val seconds: Int,
    val confidence: Float,
    val sequenceVerified: Boolean,
    val rawDigits: String,
    val bestFrameResult: SevenSegmentResult
)

/**
 * Pure deterministic 7-segment LCD/LED digit preprocessor, slant-deskewed classifier,
 * and multi-second sequence decoder:
 * 1. Interior percentile contrast stretch (ignores dark watch bezel around edges)
 * 2. Fast O(1) integral-image Sauvola adaptive local thresholding (glare-resistant)
 * 3. Interior-only polarity detection
 * 4. Bezel, side-text, and horizontal divider suppression (without dropping edge '1' digits)
 * 5. 3x3 morphological closing (bridges 1-2px gaps between 7-segment LCD bars)
 * 6. Gap-limited vertical segment merging + optional seconds-ROI row anchoring
 * 7. Multi-shear italic deskewing & 10-class soft template scoring
 * 8. Multi-second (+1s cadence) joint sequence decoding across fused frames
 */
object SevenSegmentDigitReader {

    // Canonical 7-segment vectors: [a(top), b(tr), c(br), d(bot), e(bl), f(tl), g(mid)]
    private val templates: List<Pair<Int, FloatArray>> = listOf(
        0 to floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 0f),
        1 to floatArrayOf(0f, 1f, 1f, 0f, 0f, 0f, 0f),
        2 to floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 1f),
        3 to floatArrayOf(1f, 1f, 1f, 1f, 0f, 0f, 1f),
        4 to floatArrayOf(0f, 1f, 1f, 0f, 0f, 1f, 1f),
        5 to floatArrayOf(1f, 0f, 1f, 1f, 0f, 1f, 1f),
        6 to floatArrayOf(1f, 0f, 1f, 1f, 1f, 1f, 1f),
        6 to floatArrayOf(0f, 0f, 1f, 1f, 1f, 1f, 1f), // Unhooked top 6
        7 to floatArrayOf(1f, 1f, 1f, 0f, 0f, 0f, 0f),
        7 to floatArrayOf(1f, 1f, 1f, 0f, 0f, 1f, 0f), // 7 with upper-left hook
        8 to floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 1f),
        9 to floatArrayOf(1f, 1f, 1f, 1f, 0f, 1f, 1f),
        9 to floatArrayOf(1f, 1f, 1f, 0f, 0f, 1f, 1f)  // Unhooked bottom 9
    )

    private val candidateShears = floatArrayOf(-0.04f, 0.02f, 0.10f, 0.18f)

    fun analyzeLumaCore(
        grayLuma: ByteArray,
        width: Int,
        height: Int,
        forceInvertedLcd: Boolean? = null,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): CoreSevenSegmentResult {
        val total = width * height
        if (width < 24 || height < 16 || grayLuma.size < total) {
            return CoreSevenSegmentResult(
                false, null, 0, 0, 0f, "", emptyList(), emptyList(), false, IntArray(0), BooleanArray(0)
            )
        }

        return when (forceInvertedLcd) {
            false -> analyzeLumaCoreWithPolarity(grayLuma, width, height, isInverted = false, secondsRoiHint = secondsRoiHint)
            true -> analyzeLumaCoreWithPolarity(grayLuma, width, height, isInverted = true, secondsRoiHint = secondsRoiHint)
            null -> {
                val pos = analyzeLumaCoreWithPolarity(
                    grayLuma = grayLuma,
                    width = width,
                    height = height,
                    isInverted = false,
                    secondsRoiHint = secondsRoiHint
                )
                if (pos.detected && pos.confidence >= 0.78f && pos.highConfidenceDigitCount >= 3) {
                    return pos
                }

                val sig = hasInvertedHistogramSignature(
                    grayLuma = grayLuma,
                    width = width,
                    height = height
                )
                if (!sig) return pos

                val inv = analyzeLumaCoreWithPolarity(
                    grayLuma = grayLuma,
                    width = width,
                    height = height,
                    isInverted = true,
                    secondsRoiHint = secondsRoiHint
                )
                val pickInverted = (inv.detected && !pos.detected && inv.confidence >= 0.68f && inv.highConfidenceDigitCount >= 3) ||
                    (inv.detected && pos.detected && inv.confidence >= pos.confidence + 0.10f && inv.highConfidenceDigitCount >= pos.highConfidenceDigitCount) ||
                    (!pos.detected && !inv.detected && inv.highConfidenceDigitCount >= max(pos.highConfidenceDigitCount + 2, 3) && inv.confidence >= 0.72f)
                if (pickInverted) inv else pos
            }
        }
    }

    private fun analyzeLumaCoreWithPolarity(
        grayLuma: ByteArray,
        width: Int,
        height: Int,
        isInverted: Boolean,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): CoreSevenSegmentResult {
        val total = width * height

        // 1. Interior percentile contrast stretch (tighter interior window on inverted displays to avoid outer bezel/rim compression)
        val hist = IntArray(256)
        val mx = max(2, (width * if (isInverted) 0.14f else 0.08f).toInt())
        val my = max(2, (height * if (isInverted) 0.18f else 0.14f).toInt())
        var interiorCount = 0
        for (y in my until (height - my)) {
            val rowOff = y * width
            for (x in mx until (width - mx)) {
                hist[grayLuma[rowOff + x].toInt() and 0xFF]++
                interiorCount++
            }
        }
        val safeCount = max(1, interiorCount)
        val lowTarget = (safeCount * if (isInverted) 0.08f else 0.04f).toInt()
        val highTarget = (safeCount * 0.96f).toInt()
        var acc = 0
        var pLow = 0
        var pHigh = 255
        var foundLow = false
        for (v in 0..255) {
            acc += hist[v]
            if (!foundLow && acc >= lowTarget) {
                pLow = v
                foundLow = true
            }
            if (acc >= highTarget) {
                pHigh = v
                break
            }
        }
        val span = max(20, pHigh - pLow)
        val norm = IntArray(total)
        for (i in 0 until total) {
            val raw = grayLuma[i].toInt() and 0xFF
            norm[i] = (((raw - pLow) * 255) / span).coerceIn(0, 255)
        }

        // 2. Integral images (sum & squared sum) for fast O(1) adaptive thresholding
        val stride = width + 1
        val integral = LongArray((width + 1) * (height + 1))
        val integralSq = LongArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var rowSum = 0L
            var rowSqSum = 0L
            val rowOff = y * width
            val intRow = (y + 1) * stride
            val prevIntRow = y * stride
            for (x in 0 until width) {
                val px = norm[rowOff + x].toLong()
                rowSum += px
                rowSqSum += px * px
                integral[intRow + x + 1] = integral[prevIntRow + x + 1] + rowSum
                integralSq[intRow + x + 1] = integralSq[prevIntRow + x + 1] + rowSqSum
            }
        }

        val winRadius = if (isInverted) {
            max(8, min(width, height) / 8)
        } else {
            max(10, min(width, height) / 4)
        }
        val sauvolaK = 0.22
        val minLocalContrast = 18.0
        val rawBinary = BooleanArray(total)
        for (y in 0 until height) {
            val y0 = max(0, y - winRadius)
            val y1 = min(height - 1, y + winRadius)
            for (x in 0 until width) {
                val x0 = max(0, x - winRadius)
                val x1 = min(width - 1, x + winRadius)
                val area = ((x1 - x0 + 1) * (y1 - y0 + 1)).toDouble()
                val sum = (integral[(y1 + 1) * stride + (x1 + 1)] -
                    integral[y0 * stride + (x1 + 1)] -
                    integral[(y1 + 1) * stride + x0] +
                    integral[y0 * stride + x0]).toDouble()
                val sqSum = (integralSq[(y1 + 1) * stride + (x1 + 1)] -
                    integralSq[y0 * stride + (x1 + 1)] -
                    integralSq[(y1 + 1) * stride + x0] +
                    integralSq[y0 * stride + x0]).toDouble()

                val mean = sum / area
                val variance = max(0.0, (sqSum / area) - mean * mean)
                val std = sqrt(variance)
                val px = norm[y * width + x].toDouble()

                rawBinary[y * width + x] = if (isInverted) {
                    val diff = px - mean
                    val invThresh = (0.45 * std).coerceIn(12.0, 22.0)
                    diff >= invThresh
                } else {
                    val thresh = mean * (1.0 - sauvolaK * (1.0 - std / 128.0))
                    px < thresh && (mean - px) >= minLocalContrast
                }
            }
        }

        // Clear outer 2px frame border to disconnect bezel artifacts from interior digits
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (x < 2 || x >= width - 2 || y < 2 || y >= height - 2) {
                    rawBinary[y * width + x] = false
                }
            }
        }

        val binary = morphClose3x3(rawBinary, width, height)
        val rawBoxes = extractConnectedBoxes(binary, width, height, isInverted = isInverted)
        val digitBoxes = mergeVerticalSegmentsAndFilter(binary, rawBoxes, width, height, secondsRoiHint)
        val bestShear = selectBestRowShear(binary, width, digitBoxes)
        val detections = digitBoxes.map { box -> classifyDigit(binary, width, box, bestShear) }
        val parsed = parseMinuteSecondFromDetections(detections)
        val focusDetections = if (detections.size >= 4) detections.takeLast(4) else detections
        val focusConfidence = if (focusDetections.isEmpty()) {
            0f
        } else {
            focusDetections.map { it.confidence }.average().toFloat()
        }

        return CoreSevenSegmentResult(
            detected = parsed != null,
            hours = parsed?.hours,
            minutes = parsed?.minutes ?: 0,
            seconds = parsed?.seconds ?: 0,
            confidence = focusConfidence,
            rawDigits = detections.joinToString("") { it.digit.toString() },
            detections = detections,
            focusDetections = focusDetections,
            isInverted = isInverted,
            norm = norm,
            binary = binary
        )
    }

    fun analyze(
        grayLuma: ByteArray,
        width: Int,
        height: Int,
        forceInvertedLcd: Boolean? = null,
        buildOcrBitmaps: Boolean = false,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): SevenSegmentResult {
        val total = width * height
        if (width < 24 || height < 16 || grayLuma.size < total) {
            val empty = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            return SevenSegmentResult(false, 0, 0, 0, 0f, "", 0, empty, empty)
        }

        val core = analyzeLumaCore(grayLuma, width, height, forceInvertedLcd, secondsRoiHint)
        return buildSevenSegmentResult(core, width, height, buildOcrBitmaps)
    }

    /**
     * Pure-Kotlin multi-second sequence decoder (zero Android Bitmap dependency, fast JVM testing).
     */
    fun analyzeSequenceCore(
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        fusedStaticLuma: ByteArray,
        width: Int,
        height: Int,
        secondsRoi: OneHzCadenceLocker.NormalizedRoi? = null,
        forceInvertedLcd: Boolean? = null
    ): CoreSequenceOcrResult {
        require(settledSeconds.isNotEmpty()) { "settledSeconds must not be empty" }
        if (forceInvertedLcd == null) {
            val primary = analyzeSequenceCoreInternal(
                settledSeconds = settledSeconds,
                fusedStaticLuma = fusedStaticLuma,
                width = width,
                height = height,
                secondsRoi = secondsRoi,
                forceInvertedLcd = false
            )
            if (primary.sequenceVerified && primary.confidence >= 0.78f) {
                return primary
            }
            val refLuma = if (fusedStaticLuma.size >= width * height) fusedStaticLuma else settledSeconds.last().fusedLuma
            if (hasInvertedHistogramSignature(
                    grayLuma = refLuma,
                    width = width,
                    height = height
                )
            ) {
                val invSeq = analyzeSequenceCoreInternal(
                    settledSeconds = settledSeconds,
                    fusedStaticLuma = fusedStaticLuma,
                    width = width,
                    height = height,
                    secondsRoi = secondsRoi,
                    forceInvertedLcd = true
                )
                if (invSeq.sequenceVerified || (invSeq.detected && !primary.detected && invSeq.confidence >= 0.70f)) {
                    return invSeq
                }
            }
            return primary
        }
        return analyzeSequenceCoreInternal(
            settledSeconds = settledSeconds,
            fusedStaticLuma = fusedStaticLuma,
            width = width,
            height = height,
            secondsRoi = secondsRoi,
            forceInvertedLcd = forceInvertedLcd
        )
    }

    private fun analyzeSequenceCoreInternal(
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        fusedStaticLuma: ByteArray,
        width: Int,
        height: Int,
        secondsRoi: OneHzCadenceLocker.NormalizedRoi? = null,
        forceInvertedLcd: Boolean
    ): CoreSequenceOcrResult {

        val frameCores = settledSeconds.map { frame ->
            analyzeLumaCore(frame.fusedLuma, width, height, forceInvertedLcd, secondsRoi)
        }
        val staticCore = if (fusedStaticLuma.size >= width * height) {
            analyzeLumaCore(fusedStaticLuma, width, height, forceInvertedLcd, secondsRoi)
        } else {
            null
        }

        val lastCore = frameCores.last()
        val mFrames = frameCores.size

        // Identify (M1, M2, S1, S2) slot detections per frame anchored on the actively ticking S2 digit
        data class FrameSlots(
            val m1: CoreDigitDetection?,
            val m2: CoreDigitDetection?,
            val s1: CoreDigitDetection?,
            val s2: CoreDigitDetection?
        )

        val roiLeftPx = secondsRoi?.let { (it.left * width).toInt() }
        val roiRightPx = secondsRoi?.let { (it.right * width).toInt() }

        val frameTail4s = frameCores.map { core ->
            findActiveTail4(core.detections, settledSeconds, width, height, roiLeftPx, roiRightPx)
        }
        val staticTail4 = staticCore?.let {
            findActiveTail4(it.detections, settledSeconds, width, height, roiLeftPx, roiRightPx)
        }.orEmpty()

        // Compute median reference X positions for (M1, M2, S1, S2) from all full 4-digit anchored tails
        val fullTail4List = buildList {
            frameTail4s.forEach { if (it.size >= 4) add(it) }
            if (staticTail4.size >= 4) add(staticTail4)
        }
        val refCenters: IntArray? = if (fullTail4List.isNotEmpty()) {
            IntArray(4) { slotIdx ->
                val xs = fullTail4List.map { it[slotIdx].box.centerX }.sorted()
                xs[xs.size / 2]
            }
        } else {
            null
        }
        val refPitch: Float = if (refCenters != null) {
            val gaps = listOf(
                (refCenters[1] - refCenters[0]).toFloat(),
                (refCenters[3] - refCenters[2]).toFloat()
            ).filter { it > 4f }
            if (gaps.isNotEmpty()) gaps.average().toFloat() else (width / 7f)
        } else {
            width / 7f
        }

        val frameSlots = frameCores.mapIndexed { idx, core ->
            val tail = frameTail4s[idx]
            val dets = core.detections
            if (tail.size >= 4) {
                FrameSlots(tail[0], tail[1], tail[2], tail[3])
            } else if (refCenters != null && dets.isNotEmpty()) {
                val maxDist = max(10f, refPitch * 0.60f)
                val matched = arrayOfNulls<CoreDigitDetection>(4)
                val bestDist = FloatArray(4) { Float.MAX_VALUE }
                for (d in dets) {
                    var bestSlot = -1
                    var minDist = Float.MAX_VALUE
                    for (sIdx in 0..3) {
                        val dist = abs(d.box.centerX - refCenters[sIdx]).toFloat()
                        if (dist < minDist) {
                            minDist = dist
                            bestSlot = sIdx
                        }
                    }
                    if (bestSlot in 0..3 && minDist <= maxDist && minDist < bestDist[bestSlot]) {
                        bestDist[bestSlot] = minDist
                        matched[bestSlot] = d
                    }
                }
                FrameSlots(matched[0], matched[1], matched[2], matched[3])
            } else if (roiLeftPx != null && roiRightPx != null && dets.isNotEmpty()) {
                val pad = max(8, width / 32)
                val secDets = dets.filter { it.box.centerX in (roiLeftPx - pad)..(roiRightPx + pad) }
                val minDets = dets.filter { it.box.centerX < roiLeftPx - pad }
                val s1 = if (secDets.size >= 2) secDets[secDets.size - 2] else null
                val s2 = secDets.lastOrNull()
                val m1 = if (minDets.size >= 2) minDets[minDets.size - 2] else null
                val m2 = minDets.lastOrNull()
                FrameSlots(m1, m2, s1, s2)
            } else {
                val s1 = if (dets.size >= 2) dets[dets.size - 2] else null
                val s2 = dets.lastOrNull()
                FrameSlots(null, null, s1, s2)
            }
        }

        // Compute S1 vs S2 transition energy ratio using actual resolved S1 & S2 digit boxes
        val s1Boxes = frameSlots.mapNotNull { it.s1?.box }
        val s2Boxes = frameSlots.mapNotNull { it.s2?.box }
        val refS1Box = medianDigitBox(s1Boxes)
        val refS2Box = medianDigitBox(s2Boxes)
        val leftFlipRatio = if (mFrames >= 2 && refS1Box != null && refS2Box != null && refS1Box.right <= refS2Box.left + 4) {
            FloatArray(mFrames - 1) { k ->
                val a = settledSeconds[k].fusedLuma
                val b = settledSeconds[k + 1].fusedLuma
                val s1Energy = boxDiffEnergy(a, b, width, height, refS1Box)
                val s2Energy = boxDiffEnergy(a, b, width, height, refS2Box)
                val tot = s1Energy + s2Energy
                if (tot > 100L) s1Energy.toFloat() / tot else 0f
            }
        } else {
            FloatArray(0)
        }

        // Jointly score all 60 starting seconds s0 in 0..59 under +1s cadence
        var bestS0 = 0
        var bestSecScore = Float.NEGATIVE_INFINITY
        var secondBestSecScore = Float.NEGATIVE_INFINITY

        for (s0 in 0..59) {
            var totalScore = 0f
            var weightSum = 0f
            for (k in 0 until mFrames) {
                val sk = (s0 + k) % 60
                val d1 = sk / 10
                val d2 = sk % 10
                val slots = frameSlots[k]
                slots.s1?.let {
                    totalScore += it.scores[d1]
                    weightSum += 1f
                }
                slots.s2?.let {
                    totalScore += it.scores[d2]
                    weightSum += 1f
                }
                if (k < leftFlipRatio.size) {
                    val expectTensFlip = (sk % 10 == 9)
                    val lr = leftFlipRatio[k]
                    if (lr > 0f) {
                        val bonus = if (expectTensFlip) {
                            if (lr >= 0.22f) 0.18f else -0.18f
                        } else {
                            if (lr <= 0.30f) 0.08f else -0.15f
                        }
                        totalScore += bonus
                    }
                }
            }
            val normScore = if (weightSum > 0f) totalScore / weightSum else -1f
            if (normScore > bestSecScore) {
                secondBestSecScore = bestSecScore
                bestSecScore = normScore
                bestS0 = s0
            } else if (normScore > secondBestSecScore) {
                secondBestSecScore = normScore
            }
        }

        val targetSeconds = (bestS0 + mFrames - 1) % 60
        val secMargin = (bestSecScore - secondBestSecScore).coerceAtLeast(0f)

        // Determine if minute rollover (:59 -> :00) happened at some step k in 1 until mFrames
        var rolloverIdx = -1
        for (k in 1 until mFrames) {
            if ((bestS0 + k) % 60 == 0) {
                rolloverIdx = k
                break
            }
        }

        // Jointly score target minutes mTarget in 0..59 across all frames + static fused luma
        var bestMin = lastCore.minutes
        var bestMinScore = Float.NEGATIVE_INFINITY
        var secondBestMinScore = Float.NEGATIVE_INFINITY
        var hasMinObservations = false

        val staticDets = staticTail4.ifEmpty { staticCore?.detections.orEmpty() }
        val staticM1: CoreDigitDetection?
        val staticM2: CoreDigitDetection?
        if (rolloverIdx < 0 && staticDets.size >= 4) {
            val tail4 = staticDets.takeLast(4)
            staticM1 = tail4[0]
            staticM2 = tail4[1]
        } else {
            staticM1 = null
            staticM2 = null
        }

        for (mTarget in 0..59) {
            var score = 0f
            var weight = 0f
            for (k in 0 until mFrames) {
                val mk = if (rolloverIdx in 1 until mFrames && k < rolloverIdx) {
                    (mTarget + 59) % 60
                } else {
                    mTarget
                }
                val slots = frameSlots[k]
                slots.m1?.let {
                    score += it.scores[mk / 10]
                    weight += 1f
                }
                slots.m2?.let {
                    score += it.scores[mk % 10]
                    weight += 1f
                }
            }
            if (staticM1 != null) {
                score += staticM1.scores[mTarget / 10] * 1.5f
                weight += 1.5f
            }
            if (staticM2 != null) {
                score += staticM2.scores[mTarget % 10] * 1.5f
                weight += 1.5f
            }
            if (weight > 0f) {
                hasMinObservations = true
                val normScore = score / weight
                if (normScore > bestMinScore) {
                    secondBestMinScore = bestMinScore
                    bestMinScore = normScore
                    bestMin = mTarget
                } else if (normScore > secondBestMinScore) {
                    secondBestMinScore = normScore
                }
            }
        }

        val minMargin = if (hasMinObservations) (bestMinScore - secondBestMinScore).coerceAtLeast(0f) else 0f
        val seqVerified = mFrames >= 3 &&
            hasMinObservations &&
            bestSecScore >= 0.72f &&
            bestMinScore >= 0.70f &&
            secMargin >= 0.04f

        val combinedConf = if (seqVerified) {
            ((bestSecScore * 0.55f + bestMinScore * 0.45f) + min(0.12f, secMargin * 0.8f)).coerceIn(0f, 0.99f)
        } else if (lastCore.detected) {
            lastCore.confidence
        } else {
            0f
        }

        val finalMin = if (seqVerified) bestMin else lastCore.minutes
        val finalSec = if (seqVerified) targetSeconds else lastCore.seconds
        val finalDetected = seqVerified || lastCore.detected
        val rawStr = if (seqVerified) {
            String.format("%02d%02d", finalMin, finalSec)
        } else {
            lastCore.rawDigits
        }

        val anchoredLastTail4 = frameTail4s.last()
        val anchoredLastCore = if (anchoredLastTail4.size >= 4) {
            lastCore.copy(focusDetections = anchoredLastTail4)
        } else {
            lastCore
        }

        return CoreSequenceOcrResult(
            detected = finalDetected,
            minutes = finalMin,
            seconds = finalSec,
            confidence = combinedConf,
            sequenceVerified = seqVerified,
            rawDigits = rawStr,
            lastCore = anchoredLastCore
        )
    }

    /**
     * Decodes a multi-second sequence of temporally fused frames jointly using the 1.000 Hz
     * cadence constraint (`S_{k+1} = (S_k + 1) mod 60`) and renders debug/OCR bitmaps.
     */
    fun analyzeSequence(
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        fusedStaticLuma: ByteArray,
        width: Int,
        height: Int,
        secondsRoi: OneHzCadenceLocker.NormalizedRoi? = null,
        forceInvertedLcd: Boolean? = null,
        buildOcrBitmaps: Boolean = true
    ): SequenceOcrResult {
        val coreSeq = analyzeSequenceCore(
            settledSeconds = settledSeconds,
            fusedStaticLuma = fusedStaticLuma,
            width = width,
            height = height,
            secondsRoi = secondsRoi,
            forceInvertedLcd = forceInvertedLcd
        )
        val lastResult = buildSevenSegmentResult(
            core = coreSeq.lastCore,
            width = width,
            height = height,
            buildOcrBitmaps = buildOcrBitmaps,
            secondsRoiHint = secondsRoi
        )
        val updatedBestResult = if (coreSeq.sequenceVerified) {
            lastResult.copy(
                detected = true,
                minutes = coreSeq.minutes,
                seconds = coreSeq.seconds,
                confidence = coreSeq.confidence,
                rawDigits = coreSeq.rawDigits,
                ocrSource = "7-Seg Sequence (${settledSeconds.size}s)"
            )
        } else {
            lastResult
        }

        return SequenceOcrResult(
            detected = coreSeq.detected,
            minutes = coreSeq.minutes,
            seconds = coreSeq.seconds,
            confidence = coreSeq.confidence,
            sequenceVerified = coreSeq.sequenceVerified,
            rawDigits = coreSeq.rawDigits,
            bestFrameResult = updatedBestResult
        )
    }

    private fun buildSevenSegmentResult(
        core: CoreSevenSegmentResult,
        width: Int,
        height: Int,
        buildOcrBitmaps: Boolean,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): SevenSegmentResult {
        val total = width * height
        val rawPixels = IntArray(total)
        for (i in 0 until total) {
            val v = core.norm[i]
            rawPixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val rawCropBitmap = Bitmap.createBitmap(rawPixels, width, height, Bitmap.Config.ARGB_8888)

        val androidDetections = core.detections.map {
            DigitDetection(
                digit = it.digit,
                confidence = it.confidence,
                box = Rect(it.box.left, it.box.top, it.box.right, it.box.bottom)
            )
        }
        val focusBoxes = core.focusDetections.map {
            Rect(it.box.left, it.box.top, it.box.right, it.box.bottom)
        }
        val debugBitmap = renderDebugBitmap(core.binary, width, height, androidDetections)
        val ocrGray = if (buildOcrBitmaps) {
            buildPaddedGrayOcrBitmap(core.norm, width, height, core.isInverted, focusBoxes, secondsRoiHint)
        } else {
            null
        }
        val ocrBin = if (buildOcrBitmaps) {
            buildPaddedBinaryOcrBitmap(core.binary, width, height, focusBoxes)
        } else {
            null
        }

        return SevenSegmentResult(
            detected = core.detected,
            hours = core.hours ?: 0,
            minutes = core.minutes,
            seconds = core.seconds,
            confidence = core.confidence,
            rawDigits = core.rawDigits,
            digitCount = core.detections.size,
            rawCropBitmap = rawCropBitmap,
            binaryDebugBitmap = debugBitmap,
            ocrGrayBitmap = ocrGray,
            ocrBinaryBitmap = ocrBin,
            ocrSource = "7-Segment",
            hourInferred = core.hours == null,
            highConfidenceDigitCount = core.highConfidenceDigitCount
        )
    }

    /**
     * Checks raw luma right-tail skewness in the central 60% of the reticle:
     * inverted LCDs (bright digits on a darker gray background) exhibit a longer upper tail
     * `(p95 - p50)` relative to the lower tail `(p50 - p10)`, whereas standard positive LCDs
     * are bright background with a long dark tail.
     */
    private fun hasInvertedHistogramSignature(
        grayLuma: ByteArray,
        width: Int,
        height: Int
    ): Boolean {
        if (width < 24 || height < 16 || grayLuma.size < width * height) return false
        val x0 = (width * 0.20f).toInt()
        val x1 = (width * 0.80f).toInt()
        val y0 = (height * 0.22f).toInt()
        val y1 = (height * 0.78f).toInt()
        val hist = IntArray(256)
        var total = 0
        for (y in y0 until y1) {
            val rowOff = y * width
            for (x in x0 until x1) {
                hist[grayLuma[rowOff + x].toInt() and 0xFF]++
                total++
            }
        }
        if (total == 0) return false
        val t10 = (total * 0.10f).toInt()
        val t50 = total / 2
        val t95 = (total * 0.95f).toInt()
        var acc = 0
        var p10 = 0
        var p50 = 128
        var p95 = 255
        var got10 = false
        var got50 = false
        for (v in 0..255) {
            acc += hist[v]
            if (!got10 && acc >= t10) {
                p10 = v
                got10 = true
            }
            if (!got50 && acc >= t50) {
                p50 = v
                got50 = true
            }
            if (acc >= t95) {
                p95 = v
                break
            }
        }
        val lowTail = p50 - p10
        val hiTail = p95 - p50
        return hiTail >= 16 && hiTail >= lowTail * 1.15f && p50 <= 165
    }

    private fun morphClose3x3(src: BooleanArray, width: Int, height: Int): BooleanArray {
        val dilated = BooleanArray(width * height)
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                var any = false
                loop@ for (dy in -1..1) {
                    val r = (y + dy) * width
                    for (dx in -1..1) {
                        if (src[r + x + dx]) {
                            any = true
                            break@loop
                        }
                    }
                }
                dilated[row + x] = any
            }
        }
        val eroded = BooleanArray(width * height)
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                var all = true
                loop@ for (dy in -1..1) {
                    val r = (y + dy) * width
                    for (dx in -1..1) {
                        if (!dilated[r + x + dx]) {
                            all = false
                            break@loop
                        }
                    }
                }
                eroded[row + x] = all
            }
        }
        return eroded
    }

    private fun extractConnectedBoxes(
        binary: BooleanArray,
        width: Int,
        height: Int,
        isInverted: Boolean = false
    ): List<DigitBox> {
        val visited = BooleanArray(width * height)
        val queue = IntArray(width * height)
        val boxes = mutableListOf<DigitBox>()
        val minArea = max(10, (width * height) / 1500)

        for (y in 2 until height - 2) {
            for (x in 2 until width - 2) {
                val start = y * width + x
                if (!binary[start] || visited[start]) continue

                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true

                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var area = 0

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % width
                    val cy = cur / width
                    area++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    if (cx > 0) {
                        val n = cur - 1
                        if (binary[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx + 1 < width) {
                        val n = cur + 1
                        if (binary[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = cur - width
                        if (binary[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy + 1 < height) {
                        val n = cur + width
                        if (binary[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                val touchesOuterX = minX <= 2 || maxX >= width - 3
                val touchesTopOrBottom = minY <= 3 || maxY >= height - 4
                val isWideDivider = bw > width * 0.28f && bh < height * 0.24f
                val isHugeBezel = (touchesOuterX || touchesTopOrBottom) &&
                    (bw > width * 0.24f || bh > height * 0.78f)
                val isThinEdgeBar = (minX <= 2 || maxX >= width - 3) &&
                    (bh > height * 0.56f || bw < width * 0.025f)
                // Suppress clipped date-row fragments touching top edge or bezel stamps touching bottom edge
                val isEdgeDateFragment = (minY <= 3 && maxY < height * 0.36f) ||
                    (maxY >= height - 4 && minY > height * 0.68f)

                val isThinMetallicFrameBar = isInverted &&
                    bw <= max(7, width / 38) &&
                    bh >= height * 0.46f &&
                    (bw.toFloat() / max(1, bh)) < 0.16f
                val isWideInnerFrameBar = isInverted &&
                    bw > width * 0.22f &&
                    bh < height * 0.24f

                if (area >= minArea &&
                    !isWideDivider &&
                    !isHugeBezel &&
                    !isThinEdgeBar &&
                    !isEdgeDateFragment &&
                    !isThinMetallicFrameBar &&
                    !isWideInnerFrameBar &&
                    bw < width * 0.30f &&
                    bh < height * 0.88f
                ) {
                    boxes.add(DigitBox(minX, minY, maxX + 1, maxY + 1))
                }
            }
        }
        return boxes
    }

    private fun mergeVerticalSegmentsAndFilter(
        binary: BooleanArray,
        rawBoxes: List<DigitBox>,
        imgW: Int,
        imgH: Int,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): List<DigitBox> {
        if (rawBoxes.isEmpty()) return emptyList()
        val sorted = rawBoxes.sortedWith(compareBy<DigitBox> { it.left }.thenBy { it.top })
        val merged = mutableListOf<DigitBox>()
        val maxAllowedVGap = max(4, (imgH * 0.08f).toInt())

        for (box in sorted) {
            val matchIdx = merged.indexOfFirst { existing ->
                val overlap = min(existing.right, box.right) - max(existing.left, box.left)
                val minWidth = max(1, min(existing.width, box.width))
                val horizClose = overlap >= -max(2, imgW / 120) &&
                    (overlap.toFloat() / minWidth >= 0.30f ||
                        abs(existing.centerX - box.centerX) <= max(4, imgW / 32))
                val vGap = max(0, max(existing.top, box.top) - min(existing.bottom, box.bottom))
                val mergedW = max(existing.right, box.right) - min(existing.left, box.left)
                val mergedH = max(existing.bottom, box.bottom) - min(existing.top, box.top)
                horizClose &&
                    vGap <= maxAllowedVGap &&
                    mergedW <= imgW * 0.26f &&
                    mergedH <= imgH * 0.80f
            }
            if (matchIdx >= 0) {
                val e = merged[matchIdx]
                merged[matchIdx] = DigitBox(
                    min(e.left, box.left),
                    min(e.top, box.top),
                    max(e.right, box.right),
                    max(e.bottom, box.bottom)
                )
            } else {
                merged.add(box)
            }
        }

        // Identify the dominant watch time row (tallest valid digit-proportioned boxes)
        val allTallCandidates = merged.filter { b ->
            val aspect = b.width.toFloat() / max(1, b.height)
            b.height >= imgH * 0.24f &&
                aspect in 0.12f..0.95f &&
                b.top > 3
        }
        val tallCandidates = if (secondsRoiHint != null && allTallCandidates.isNotEmpty()) {
            val hintTop = (secondsRoiHint.top * imgH).toInt()
            val hintBot = (secondsRoiHint.bottom * imgH).toInt()
            val hintMidY = (hintTop + hintBot) / 2
            val padY = max(8, (hintBot - hintTop) / 2)
            val anchored = allTallCandidates.filter { b ->
                val overlapsY = b.bottom >= hintTop && b.top <= hintBot
                overlapsY || abs(b.centerY - hintMidY) <= padY
            }
            anchored.ifEmpty { allTallCandidates }
        } else {
            allTallCandidates
        }

        val maxH = tallCandidates.maxOfOrNull { it.height } ?: return emptyList()

        val mainDigits = tallCandidates.filter { it.height >= maxH * 0.70f }
        val sortedTops = mainDigits.map { it.top }.sorted()
        val sortedBottoms = mainDigits.map { it.bottom }.sorted()
        val sortedWidths = mainDigits.map { it.width }.sorted()
        val rowMedianTop = if (sortedTops.isNotEmpty()) sortedTops[sortedTops.size / 2] else (imgH * 0.25f).toInt()
        val rowMedianBottom = if (sortedBottoms.isNotEmpty()) sortedBottoms[sortedBottoms.size / 2] else (imgH * 0.85f).toInt()
        val medianW = if (sortedWidths.isNotEmpty()) sortedWidths[sortedWidths.size / 2].toFloat() else (maxH * 0.50f)

        val rowTopBound = (rowMedianTop - maxH * 0.24f).toInt()
        val rowBottomBound = (rowMedianBottom + maxH * 0.24f).toInt()
        val refDigitW = max(medianW, maxH * 0.44f)

        val secRightLimit: Int? = if (secondsRoiHint != null && secondsRoiHint.left >= 0.35f) {
            val hintTop = (secondsRoiHint.top * imgH).toInt()
            val hintBot = (secondsRoiHint.bottom * imgH).toInt()
            val isInlineWithRow = hintBot >= rowMedianTop && hintTop <= rowMedianBottom
            if (isInlineWithRow) {
                (secondsRoiHint.right * imgW + max(10f, imgW * 0.045f)).toInt()
            } else {
                null
            }
        } else {
            null
        }

        val candidates = merged.filter { box ->
            val h = box.height
            val w = box.width
            val aspect = w.toFloat() / max(1, h)
            val bottomAligned = abs(box.bottom - rowMedianBottom) <= (maxH * 0.28f).toInt() ||
                box.centerY in rowMedianTop..rowMedianBottom
            val inRowVertically = box.top >= rowTopBound && box.bottom <= rowBottomBound && bottomAligned
            val tallEnough = h >= maxH * 0.42f
            val reasonableAspect = w >= 3 && aspect in 0.045f..0.92f
            val reasonableWidth = w <= max(refDigitW * 1.50f, maxH * 0.88f)
            val withinInlineRightLimit = secRightLimit == null || box.left < secRightLimit
            val shortEdgeBezel = (box.left <= 3 || box.right >= imgW - 3) && h < maxH * 0.62f
            val colon = isColonBox(binary, imgW, box, maxH, refDigitW, rowMedianBottom)
            val stackedBezel = isStackedVerticalText(binary, imgW, box)
            inRowVertically && tallEnough && withinInlineRightLimit && !shortEdgeBezel &&
                !colon && !stackedBezel && reasonableAspect && reasonableWidth
        }.sortedBy { it.left }

        return if (candidates.size > 6) {
            candidates.sortedByDescending { it.height * it.width }
                .take(6)
                .sortedBy { it.left }
        } else {
            candidates
        }
    }

    /**
     * Rejects vertically stacked bezel lettering (e.g. SEARCH, ADJUST, MODE) merged into a
     * single tall box: genuine 7-segment digits have vertical connecting stems (at most 1-2
     * full-width gaps even if broken), whereas stacked bezel words have >= 4 distinct bands
     * separated by full-width empty horizontal gaps across the entire box width.
     */
    private fun isStackedVerticalText(
        binary: BooleanArray,
        imgW: Int,
        box: DigitBox
    ): Boolean {
        val bw = box.width
        val bh = box.height
        if (bw < 5 || bh < 12) return false
        val imgH = binary.size / max(1, imgW)
        val x0 = box.left.coerceIn(0, imgW - 1)
        val x1 = box.right.coerceIn(x0 + 1, imgW)
        val y0 = box.top.coerceIn(0, imgH - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, imgH)
        val spanW = (x1 - x0).toFloat()

        var bandCount = 0
        var runLen = 0
        for (y in y0 until y1) {
            val rowOff = y * imgW
            var onCnt = 0
            for (x in x0 until x1) {
                if (binary[rowOff + x]) onCnt++
            }
            if (onCnt / spanW > 0.05f) {
                runLen++
            } else {
                if (runLen >= 2) bandCount++
                runLen = 0
            }
        }
        if (runLen >= 2) bandCount++
        return bandCount >= 4
    }

    private fun findActiveTail4(
        detections: List<CoreDigitDetection>,
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        width: Int,
        height: Int,
        roiLeftPx: Int?,
        roiRightPx: Int?
    ): List<CoreDigitDetection> {
        if (detections.isEmpty()) return emptyList()
        if (settledSeconds.size < 2) {
            return if (detections.size >= 4) detections.takeLast(4) else detections
        }
        val diffs = FloatArray(detections.size) { i ->
            computeBoxTemporalDiff(detections[i].box, settledSeconds, width, height)
        }
        val maxDiff = diffs.maxOrNull() ?: 0f

        var s2Idx = -1
        if (roiLeftPx != null && roiRightPx != null) {
            val pad = max(10, width / 24)
            val inRoiIndices = detections.indices.filter {
                detections[it].box.centerX in (roiLeftPx - pad)..(roiRightPx + pad)
            }
            if (inRoiIndices.isNotEmpty()) {
                val activeInRoi = if (maxDiff >= 6f) {
                    inRoiIndices.filter { diffs[it] >= maxDiff * 0.18f }
                } else {
                    emptyList()
                }
                s2Idx = (activeInRoi.ifEmpty { inRoiIndices }).last()
            }
        }
        if (s2Idx < 0) {
            s2Idx = if (maxDiff >= 8f) {
                detections.indices.lastOrNull { diffs[it] >= maxDiff * 0.22f } ?: detections.lastIndex
            } else {
                detections.lastIndex
            }
        }
        val startIdx = max(0, s2Idx - 3)
        return detections.subList(startIdx, s2Idx + 1)
    }

    private fun computeBoxTemporalDiff(
        box: DigitBox,
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        width: Int,
        height: Int
    ): Float {
        if (settledSeconds.size < 2) return 0f
        val x0 = box.left.coerceIn(0, width - 1)
        val x1 = box.right.coerceIn(x0 + 1, width)
        val y0 = box.top.coerceIn(0, height - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, height)
        val area = (x1 - x0) * (y1 - y0)
        var sum = 0L
        for (k in 0 until settledSeconds.size - 1) {
            val a = settledSeconds[k].fusedLuma
            val b = settledSeconds[k + 1].fusedLuma
            for (y in y0 until y1) {
                val row = y * width
                for (x in x0 until x1) {
                    sum += abs((a[row + x].toInt() and 0xFF) - (b[row + x].toInt() and 0xFF))
                }
            }
        }
        return sum.toFloat() / max(1, area * (settledSeconds.size - 1))
    }

    private fun medianDigitBox(boxes: List<DigitBox>): DigitBox? {
        if (boxes.isEmpty()) return null
        val ls = boxes.map { it.left }.sorted()
        val ts = boxes.map { it.top }.sorted()
        val rs = boxes.map { it.right }.sorted()
        val bs = boxes.map { it.bottom }.sorted()
        val mid = boxes.size / 2
        return DigitBox(ls[mid], ts[mid], rs[mid], bs[mid])
    }

    private fun boxDiffEnergy(
        a: ByteArray,
        b: ByteArray,
        width: Int,
        height: Int,
        box: DigitBox
    ): Long {
        val x0 = box.left.coerceIn(0, width - 1)
        val x1 = box.right.coerceIn(x0 + 1, width)
        val y0 = box.top.coerceIn(0, height - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, height)
        var energy = 0L
        for (y in y0 until y1) {
            val row = y * width
            for (x in x0 until x1) {
                val d = abs((a[row + x].toInt() and 0xFF) - (b[row + x].toInt() and 0xFF))
                if (d > 14) energy += d
            }
        }
        return energy
    }

    /**
     * Rejects two-dot watch colons (:) merged vertically while preserving narrow seconds digit '1'.
     */
    private fun isColonBox(
        binary: BooleanArray,
        imgW: Int,
        box: DigitBox,
        maxH: Int,
        refDigitW: Float,
        rowMedianBottom: Int
    ): Boolean {
        val h = box.height
        val w = box.width
        val midFill = zoneDensity(binary, imgW, box, 0.0f, 0.38f, 1.0f, 0.62f, 0f)
        val topFill = zoneDensity(binary, imgW, box, 0.0f, 0.0f, 1.0f, 0.34f, 0f)
        val botFill = zoneDensity(binary, imgW, box, 0.0f, 0.66f, 1.0f, 1.0f, 0f)

        val hasColonMiddleGap = midFill < 0.12f && topFill > 0.14f && botFill > 0.14f
        val floatsAboveBaseline = box.bottom < rowMedianBottom - (maxH * 0.10f).toInt()
        if (hasColonMiddleGap && h < maxH * 0.82f && w < refDigitW * 0.72f) {
            return true
        }
        if (floatsAboveBaseline && midFill < 0.18f && h < maxH * 0.68f && w < refDigitW * 0.55f) {
            return true
        }
        return false
    }

    private fun selectBestRowShear(
        binary: BooleanArray,
        imgW: Int,
        boxes: List<DigitBox>
    ): Float {
        if (boxes.isEmpty()) return 0.08f
        var bestShear = 0.08f
        var bestScore = Float.NEGATIVE_INFINITY
        for (shear in candidateShears) {
            var sumConf = 0f
            for (box in boxes) {
                sumConf += classifyDigit(binary, imgW, box, shear).confidence
            }
            val avg = sumConf / boxes.size
            if (avg > bestScore) {
                bestScore = avg
                bestShear = shear
            }
        }
        return bestShear
    }

    private fun classifyDigit(
        binary: BooleanArray,
        imgW: Int,
        box: DigitBox,
        shear: Float = 0.08f
    ): CoreDigitDetection {
        val bw = box.width
        val bh = box.height
        val aspect = bw.toFloat() / max(1, bh)

        if (aspect < 0.36f) {
            val looksLikeNarrowThree = if (aspect >= 0.28f) {
                val aLeft = zoneDensity(binary, imgW, box, 0.05f, 0.00f, 0.55f, 0.22f, shear)
                val gLeft = zoneDensity(binary, imgW, box, 0.05f, 0.40f, 0.55f, 0.60f, shear)
                val dLeft = zoneDensity(binary, imgW, box, 0.05f, 0.78f, 0.55f, 1.00f, shear)
                val fVoid = zoneDensity(binary, imgW, box, 0.00f, 0.18f, 0.42f, 0.40f, shear)
                val eVoid = zoneDensity(binary, imgW, box, 0.00f, 0.60f, 0.42f, 0.82f, shear)
                aLeft >= 0.25f && gLeft >= 0.25f && dLeft >= 0.25f &&
                    fVoid <= 0.18f && eVoid <= 0.18f
            } else {
                false
            }
            if (!looksLikeNarrowThree) {
                val fill = zoneDensity(binary, imgW, box, 0f, 0f, 1f, 1f, 0f)
                val midFill = zoneDensity(binary, imgW, box, 0f, 0.38f, 1f, 0.62f, 0f)
                val (rowCov, midRowCov) = verticalStemCoverage(binary, imgW, box)
                if ((fill > 0.28f && midFill > 0.20f) || (rowCov >= 0.72f && midRowCov >= 0.65f)) {
                    val scores = FloatArray(10) { d -> if (d == 1) 0.94f else 0.22f }
                    return CoreDigitDetection(digit = 1, confidence = 0.94f, box = box, scores = scores)
                }
            }
        }

        // Deskewed 7-segment zone sampling (handles upright LEDs and 6-14 deg italic digital LCDs)
        val rawDensity = floatArrayOf(
            zoneDensity(binary, imgW, box, 0.22f, 0.00f, 0.78f, 0.20f, shear), // a: top
            zoneDensity(binary, imgW, box, 0.66f, 0.12f, 1.00f, 0.48f, shear), // b: top-right
            zoneDensity(binary, imgW, box, 0.64f, 0.52f, 1.00f, 0.88f, shear), // c: bottom-right
            zoneDensity(binary, imgW, box, 0.22f, 0.80f, 0.78f, 1.00f, shear), // d: bottom
            zoneDensity(binary, imgW, box, 0.00f, 0.52f, 0.36f, 0.88f, shear), // e: bottom-left
            zoneDensity(binary, imgW, box, 0.00f, 0.12f, 0.36f, 0.48f, shear), // f: top-left
            zoneDensity(binary, imgW, box, 0.24f, 0.41f, 0.74f, 0.59f, shear)  // g: middle
        )

        val peak = rawDensity.maxOrNull()?.coerceAtLeast(0.25f) ?: 0.5f
        val active = FloatArray(7) { i ->
            val rel = (rawDensity[i] / peak).coerceIn(0f, 1f)
            if (rel >= 0.44f) 1f else if (rel <= 0.22f) 0f else rel
        }

        val minDistPerDigit = FloatArray(10) { Float.MAX_VALUE }
        for ((digit, tmpl) in templates) {
            var dist = 0f
            for (i in 0 until 7) {
                val diff = active[i] - tmpl[i]
                // Slightly higher penalty when a clearly ON segment appears where template expects OFF
                val weight = if (tmpl[i] == 0f && active[i] > 0.5f) 1.15f else 1.0f
                dist += abs(diff) * weight
            }
            if (dist < minDistPerDigit[digit]) {
                minDistPerDigit[digit] = dist
            }
        }

        val scores = FloatArray(10) { d ->
            (1f - (minDistPerDigit[d] / 7f)).coerceIn(0f, 1f)
        }
        var bestDigit = 0
        var bestScore = -1f
        for (d in 0..9) {
            if (scores[d] > bestScore) {
                bestScore = scores[d]
                bestDigit = d
            }
        }
        return CoreDigitDetection(
            digit = bestDigit,
            confidence = bestScore.coerceIn(0f, 1f),
            box = box,
            scores = scores
        )
    }

    private fun verticalStemCoverage(
        binary: BooleanArray,
        imgW: Int,
        box: DigitBox
    ): Pair<Float, Float> {
        val imgH = binary.size / max(1, imgW)
        val y0 = box.top.coerceIn(0, imgH - 1)
        val y1 = box.bottom.coerceIn(y0 + 1, imgH)
        val x0 = box.left.coerceIn(0, imgW - 1)
        val x1 = box.right.coerceIn(x0 + 1, imgW)
        val midY0 = y0 + ((y1 - y0) * 0.38f).toInt()
        val midY1 = max(midY0 + 1, y0 + ((y1 - y0) * 0.62f).toInt())
        var allOn = 0
        var midOn = 0
        for (y in y0 until y1) {
            val row = y * imgW
            var hasPx = false
            for (x in x0 until x1) {
                if (binary[row + x]) {
                    hasPx = true
                    break
                }
            }
            if (hasPx) {
                allOn++
                if (y in midY0 until midY1) midOn++
            }
        }
        val cov = allOn.toFloat() / max(1, y1 - y0)
        val midCov = midOn.toFloat() / max(1, midY1 - midY0)
        return cov to midCov
    }

    private fun zoneDensity(
        binary: BooleanArray,
        imgW: Int,
        box: DigitBox,
        fx0: Float,
        fy0: Float,
        fx1: Float,
        fy1: Float,
        shear: Float
    ): Float {
        val x0 = box.left + (box.width * fx0).toInt()
        val x1 = max(x0 + 1, box.left + (box.width * fx1).toInt())
        val y0 = box.top + (box.height * fy0).toInt()
        val y1 = max(y0 + 1, box.top + (box.height * fy1).toInt())
        val cy = box.centerY
        val imgH = binary.size / max(1, imgW)
        var on = 0
        var total = 0
        for (y in y0 until y1) {
            val cyClamped = y.coerceIn(0, imgH - 1)
            val rowOff = cyClamped * imgW
            val shift = (shear * (y - cy)).toInt()
            for (x in x0 until x1) {
                val sx = (x - shift).coerceIn(box.left, box.right - 1).coerceIn(0, imgW - 1)
                if (binary[rowOff + sx]) on++
                total++
            }
        }
        return if (total > 0) on.toFloat() / total else 0f
    }

    private data class ParsedRowTime(
        val hours: Int?,
        val minutes: Int,
        val seconds: Int
    )

    private fun parseMinuteSecondFromDetections(detections: List<CoreDigitDetection>): ParsedRowTime? {
        val digits = detections.map { it.digit }
        if (digits.size !in 4..6) return null
        val ms = digits.takeLast(4)
        val m = ms[0] * 10 + ms[1]
        val s = ms[2] * 10 + ms[3]
        if (m !in 0..59 || s !in 0..59) return null

        val h: Int? = when (digits.size) {
            6 -> (digits[0] * 10 + digits[1]).takeIf { it in 0..23 }
            5 -> digits[0].takeIf { it in 0..12 }
            else -> null
        }
        return ParsedRowTime(hours = h, minutes = m, seconds = s)
    }

    /**
     * Produces a clean, tightly-cropped padded grayscale bitmap around the detected MM:SS digits
     * when available, or the clean full normalized crop otherwise.
     */
    private fun buildPaddedGrayOcrBitmap(
        norm: IntArray,
        width: Int,
        height: Int,
        isInverted: Boolean,
        focusBoxes: List<Rect>,
        secondsRoiHint: OneHzCadenceLocker.NormalizedRoi? = null
    ): Bitmap {
        val pad = 32
        val fallbackRight = if (secondsRoiHint != null && secondsRoiHint.left >= 0.35f) {
            (secondsRoiHint.right * width + max(10f, width * 0.045f)).toInt().coerceIn(16, width)
        } else {
            width
        }
        val cropLeft = if (focusBoxes.size >= 4) (focusBoxes.minOf { it.left } - 8).coerceAtLeast(0) else 0
        val cropRight = if (focusBoxes.size >= 4) (focusBoxes.maxOf { it.right } + 8).coerceAtMost(width) else fallbackRight
        val cropTop = if (focusBoxes.size >= 4) (focusBoxes.minOf { it.top } - 8).coerceAtLeast(0) else 0
        val cropBottom = if (focusBoxes.size >= 4) (focusBoxes.maxOf { it.bottom } + 8).coerceAtMost(height) else height

        val cropW = max(1, cropRight - cropLeft)
        val cropH = max(1, cropBottom - cropTop)
        val outW = cropW + pad * 2
        val outH = cropH + pad * 2
        val pixels = IntArray(outW * outH) { Color.WHITE }

        for (y in 0 until cropH) {
            val srcRow = (cropTop + y) * width + cropLeft
            val dstRow = (y + pad) * outW + pad
            for (x in 0 until cropW) {
                val v = if (isInverted) 255 - norm[srcRow + x] else norm[srcRow + x]
                pixels[dstRow + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun buildPaddedBinaryOcrBitmap(
        binary: BooleanArray,
        width: Int,
        height: Int,
        focusBoxes: List<Rect>
    ): Bitmap {
        val pad = 32
        if (focusBoxes.size < 4) {
            val outW = width + pad * 2
            val outH = height + pad * 2
            val pixels = IntArray(outW * outH) { Color.WHITE }
            for (y in 0 until height) {
                val srcRow = y * width
                val dstRow = (y + pad) * outW + pad
                for (x in 0 until width) {
                    if (binary[srcRow + x]) pixels[dstRow + x] = Color.BLACK
                }
            }
            return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
        }

        val maxDigitH = focusBoxes.maxOf { it.height() }.coerceAtLeast(16)
        val intraGap = max(8, maxDigitH / 6)
        val pairGap = max(24, maxDigitH / 2)
        val contentW = focusBoxes.sumOf { it.width() } + intraGap * 2 + pairGap
        val outW = contentW + pad * 2
        val outH = maxDigitH + pad * 2
        val pixels = IntArray(outW * outH) { Color.WHITE }

        var cursorX = pad
        focusBoxes.forEachIndexed { idx, box ->
            val bh = box.height()
            val bw = box.width()
            val dstTop = pad + (maxDigitH - bh)
            for (dy in 0 until bh) {
                val sy = (box.top + dy).coerceIn(0, height - 1)
                val dstRow = (dstTop + dy) * outW + cursorX
                val srcRow = sy * width
                for (dx in 0 until bw) {
                    val sx = (box.left + dx).coerceIn(0, width - 1)
                    if (binary[srcRow + sx]) {
                        pixels[dstRow + dx] = Color.BLACK
                    }
                }
            }
            cursorX += bw + when (idx) {
                1 -> pairGap
                3 -> 0
                else -> intraGap
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun renderDebugBitmap(
        binary: BooleanArray,
        width: Int,
        height: Int,
        detections: List<DigitDetection>
    ): Bitmap {
        val pixels = IntArray(width * height)
        val bg = Color.rgb(216, 224, 209)
        val fg = Color.rgb(22, 27, 32)
        for (i in pixels.indices) {
            pixels[i] = if (binary[i]) fg else bg
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)

        val canvas = Canvas(bmp)
        val boxPaint = Paint().apply {
            color = Color.rgb(197, 57, 41)
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, height / 60f)
        }
        val textPaint = Paint().apply {
            color = Color.rgb(27, 85, 153)
            textSize = max(12f, height / 6.5f)
            isFakeBoldText = true
            isAntiAlias = true
        }
        detections.forEach { d ->
            canvas.drawRect(d.box, boxPaint)
            canvas.drawText(
                d.digit.toString(),
                d.box.left.toFloat(),
                max(textPaint.textSize, d.box.top - 3f),
                textPaint
            )
        }
        return bmp
    }
}
