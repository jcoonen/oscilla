package com.jeffcoonen.oscilla.camera

import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin 100% on-device digital watch OCR focused on MM:SS (minutes & seconds) using
 * Oscilla's deterministic 7-Segment Sequence Reader on sharpness-weighted temporally fused frames.
 * Infers the exact watch hour cleanly from atomic reference time (handling hour & midnight
 * boundaries automatically) so hour glare, 12h/24h differences, or bezel cropping never cause errors.
 */
class WatchDigitOcrEngine {

    private data class MinuteSecondCandidate(
        val minutes: Int,
        val seconds: Int,
        val baseScore: Float,
        val source: String,
        val rawText: String,
        val isVerifiedSequence: Boolean = false
    )

    fun analyzeSequenceBlocking(
        settledSeconds: List<OneHzCadenceLocker.SettledSecondFrame>,
        fusedStaticLuma: ByteArray,
        width: Int,
        height: Int,
        secondsRoi: OneHzCadenceLocker.NormalizedRoi?,
        forceInvertedLcd: Boolean? = null,
        referenceEpochMs: Long = System.currentTimeMillis()
    ): SevenSegmentResult {
        val t0 = System.currentTimeMillis()
        val seqRes = SevenSegmentDigitReader.analyzeSequence(
            settledSeconds = settledSeconds,
            fusedStaticLuma = fusedStaticLuma,
            width = width,
            height = height,
            secondsRoi = secondsRoi,
            forceInvertedLcd = forceInvertedLcd,
            buildOcrBitmaps = false
        )

        val candidates = mutableListOf<MinuteSecondCandidate>()
        if (seqRes.detected) {
            val base = if (seqRes.sequenceVerified) {
                0.94f
            } else {
                0.65f + seqRes.confidence * 0.24f
            }
            candidates.add(
                MinuteSecondCandidate(
                    minutes = seqRes.minutes,
                    seconds = seqRes.seconds,
                    baseScore = base,
                    source = if (seqRes.sequenceVerified) "7-Seg Seq" else "7-Segment",
                    rawText = seqRes.rawDigits,
                    isVerifiedSequence = seqRes.sequenceVerified
                )
            )
        }

        return resolveFinalCandidate(
            baseResult = seqRes.bestFrameResult,
            candidates = candidates,
            referenceEpochMs = referenceEpochMs,
            elapsedMs = System.currentTimeMillis() - t0,
            segRawDigits = seqRes.rawDigits
        )
    }

    fun analyzeBlocking(
        grayLuma: ByteArray,
        width: Int,
        height: Int,
        forceInvertedLcd: Boolean? = null,
        referenceEpochMs: Long = System.currentTimeMillis()
    ): SevenSegmentResult {
        val t0 = System.currentTimeMillis()
        val segResult = SevenSegmentDigitReader.analyze(
            grayLuma = grayLuma,
            width = width,
            height = height,
            forceInvertedLcd = forceInvertedLcd,
            buildOcrBitmaps = false
        )

        val candidates = mutableListOf<MinuteSecondCandidate>()
        if (segResult.detected) {
            candidates.add(
                MinuteSecondCandidate(
                    minutes = segResult.minutes,
                    seconds = segResult.seconds,
                    baseScore = 0.65f + segResult.confidence * 0.25f,
                    source = "7-Segment",
                    rawText = segResult.rawDigits
                )
            )
        }

        return resolveFinalCandidate(
            baseResult = segResult,
            candidates = candidates,
            referenceEpochMs = referenceEpochMs,
            elapsedMs = System.currentTimeMillis() - t0,
            segRawDigits = segResult.rawDigits
        )
    }

    private fun resolveFinalCandidate(
        baseResult: SevenSegmentResult,
        candidates: List<MinuteSecondCandidate>,
        referenceEpochMs: Long,
        elapsedMs: Long,
        segRawDigits: String
    ): SevenSegmentResult {
        if (candidates.isEmpty()) {
            OpticalDiagnosticsLog.record(
                "OCR",
                "NONE (${elapsedMs}ms) 7seg='$segRawDigits'"
            )
            return baseResult
        }

        val best = candidates.maxBy { cand ->
            var score = cand.baseScore
            if (!cand.isVerifiedSequence) {
                val absSecDiff = computeMinAbsOffsetSeconds(cand.minutes, cand.seconds, referenceEpochMs)
                when {
                    absSecDiff <= 120.0 -> score += 0.14f
                    absSecDiff <= 600.0 -> score += 0.07f
                    absSecDiff > 1200.0 -> score -= 0.10f
                }
            }
            score
        }

        val resolvedHour = resolveNearestHourForMinuteSecond(
            minutes = best.minutes,
            seconds = best.seconds,
            referenceEpochMs = referenceEpochMs
        )

        val finalConfidence = if (best.isVerifiedSequence) {
            0.94f
        } else {
            best.baseScore.coerceIn(0.68f, 0.92f)
        }

        OpticalDiagnosticsLog.record(
            "OCR",
            "OK (${elapsedMs}ms) -> %02d:%02d:%02d conf=%.2f src=${best.source} | 7seg='$segRawDigits'".format(
                Locale.US,
                resolvedHour,
                best.minutes,
                best.seconds,
                finalConfidence
            )
        )

        return baseResult.copy(
            detected = true,
            hours = resolvedHour,
            minutes = best.minutes,
            seconds = best.seconds,
            confidence = finalConfidence,
            rawDigits = best.rawText,
            ocrSource = best.source,
            hourInferred = true
        )
    }

    fun close() = Unit

    companion object {
        private val EXPLICIT_HMS_REGEX = Regex("""(\d{1,2})\s*[:.;]\s*(\d{2})\s*[:.;\s]?\s*(\d{2})""")
        private val SPACED_HMS_REGEX = Regex("""(\d{1,2})\s+(\d{2})\s+(\d{2})""")
        private val EXPLICIT_MS_REGEX = Regex("""(\d{2})\s*[:.;\s]\s*(\d{2})""")

        fun parseMinuteSecondFromOcrText(raw: String): ParsedWatchTime? {
            if (raw.isBlank()) return null
            val normalized = raw
                .replace('O', '0').replace('o', '0').replace('D', '0')
                .replace('I', '1').replace('l', '1').replace('|', '1')
                .replace('Z', '2').replace('z', '2')
                .replace('S', '5').replace('s', '5')
                .replace('B', '8')
                .replace('g', '9').replace('q', '9')
                .trim()

            EXPLICIT_HMS_REGEX.find(normalized)?.let { m ->
                val h = m.groupValues[1].toIntOrNull()
                val min = m.groupValues[2].toIntOrNull()
                val sec = m.groupValues[3].toIntOrNull()
                if (h != null && min != null && sec != null && h in 0..23 && min in 0..59 && sec in 0..59) {
                    return ParsedWatchTime(h, min, sec, hasSeparator = true)
                }
            }

            SPACED_HMS_REGEX.find(normalized)?.let { m ->
                val h = m.groupValues[1].toIntOrNull()
                val min = m.groupValues[2].toIntOrNull()
                val sec = m.groupValues[3].toIntOrNull()
                if (h != null && min != null && sec != null && h in 0..23 && min in 0..59 && sec in 0..59) {
                    return ParsedWatchTime(h, min, sec, hasSeparator = true)
                }
            }

            EXPLICIT_MS_REGEX.find(normalized)?.let { m ->
                val min = m.groupValues[1].toIntOrNull()
                val sec = m.groupValues[2].toIntOrNull()
                if (min != null && sec != null && min in 0..59 && sec in 0..59) {
                    return ParsedWatchTime(hours = null, minutes = min, seconds = sec, hasSeparator = true)
                }
            }

            val digitsOnly = normalized.filter { it.isDigit() }
            if (digitsOnly.length in 4..6) {
                val tail4 = digitsOnly.takeLast(4)
                val min = tail4.substring(0, 2).toInt()
                val sec = tail4.substring(2, 4).toInt()
                if (min in 0..59 && sec in 0..59) {
                    val h = when (digitsOnly.length) {
                        6 -> digitsOnly.substring(0, 2).toInt().takeIf { it in 0..23 }
                        5 -> digitsOnly.substring(0, 1).toInt().takeIf { it in 0..12 }
                        else -> null
                    }
                    return ParsedWatchTime(hours = h, minutes = min, seconds = sec, hasSeparator = false)
                }
            }
            return null
        }

        fun resolveNearestHourForMinuteSecond(
            minutes: Int,
            seconds: Int,
            referenceEpochMs: Long
        ): Int {
            val baseCal = Calendar.getInstance().apply {
                timeInMillis = referenceEpochMs
                set(Calendar.MINUTE, minutes)
                set(Calendar.SECOND, seconds)
                set(Calendar.MILLISECOND, 0)
            }
            var bestHour = baseCal.get(Calendar.HOUR_OF_DAY)
            var bestAbsDiff = Long.MAX_VALUE
            for (hourDelta in -1..1) {
                val candidateCal = (baseCal.clone() as Calendar).apply {
                    add(Calendar.HOUR_OF_DAY, hourDelta)
                }
                val diff = abs(candidateCal.timeInMillis - referenceEpochMs)
                if (diff < bestAbsDiff) {
                    bestAbsDiff = diff
                    bestHour = candidateCal.get(Calendar.HOUR_OF_DAY)
                }
            }
            return bestHour
        }

        private fun computeMinAbsOffsetSeconds(
            minutes: Int,
            seconds: Int,
            referenceEpochMs: Long
        ): Double {
            val baseCal = Calendar.getInstance().apply {
                timeInMillis = referenceEpochMs
                set(Calendar.MINUTE, minutes)
                set(Calendar.SECOND, seconds)
                set(Calendar.MILLISECOND, 0)
            }
            var bestAbsMs = Long.MAX_VALUE
            for (hourDelta in -1..1) {
                val candidateCal = (baseCal.clone() as Calendar).apply {
                    add(Calendar.HOUR_OF_DAY, hourDelta)
                }
                val diff = abs(candidateCal.timeInMillis - referenceEpochMs)
                if (diff < bestAbsMs) bestAbsMs = diff
            }
            return bestAbsMs / 1000.0
        }
    }

    data class ParsedWatchTime(
        val hours: Int?,
        val minutes: Int,
        val seconds: Int,
        val hasSeparator: Boolean
    )
}
