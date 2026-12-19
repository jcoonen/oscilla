package com.jeffcoonen.oscilla

import com.jeffcoonen.oscilla.camera.OneHzCadenceLocker
import com.jeffcoonen.oscilla.camera.SevenSegmentDigitReader
import com.jeffcoonen.oscilla.camera.SubPixelFrameAligner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class DeterministicWatchPipelineTest {

    private val width = 320
    private val height = 128

    private data class FontStyle(
        val shear: Float,
        val strokeThickness: Int,
        val inverted: Boolean,
        val smallSeconds: Boolean,
        val secondsTopLeft: Boolean = false
    )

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
    fun subPixelAligner_recoversFractionalShiftLargeShiftRotationAndBrightness() {
        val ref = renderWatchScene(
            minutes = 37,
            seconds = 28,
            style = FontStyle(shear = 0.12f, strokeThickness = 5, inverted = false, smallSeconds = true)
        )
        val aligner = SubPixelFrameAligner(width, height)
        aligner.setReference(ref)

        // 1. Fractional shift (+7.3, -4.6) + brightness +18
        val fracMoved = transformScene(ref, dx = 7.3f, dy = -4.6f, thetaRad = 0f, lumaOffset = 18f)
        val resFrac = aligner.align(fracMoved)
        assertTrue("Fractional alignment must be valid", resFrac.valid)
        assertTrue("dx expected ~7.3, got ${resFrac.dx}", abs(resFrac.dx - 7.3f) < 0.7f)
        assertTrue("dy expected ~-4.6, got ${resFrac.dy}", abs(resFrac.dy - (-4.6f)) < 0.7f)
        assertTrue("Low residual MAD expected, got ${resFrac.residualMad}", resFrac.residualMad < 0.035f)

        // 2. Large shift (+20.0, -11.5)
        val largeMoved = transformScene(ref, dx = 20.0f, dy = -11.5f, thetaRad = 0f, lumaOffset = -12f)
        val resLarge = aligner.align(largeMoved)
        assertTrue("Large shift alignment must be valid", resLarge.valid)
        assertTrue("dx expected ~20.0, got ${resLarge.dx}", abs(resLarge.dx - 20.0f) < 1.0f)
        assertTrue("dy expected ~-11.5, got ${resLarge.dy}", abs(resLarge.dy - (-11.5f)) < 1.0f)

        // 3. Rotation +2.8 deg + shift (-5.5, +4.2)
        val theta = Math.toRadians(2.8).toFloat()
        val rotMoved = transformScene(ref, dx = -5.5f, dy = 4.2f, thetaRad = theta, lumaOffset = 8f)
        val resRot = aligner.align(rotMoved)
        assertTrue("Rotated alignment must be valid", resRot.valid)
        assertTrue("dx expected ~-5.5, got ${resRot.dx}", abs(resRot.dx - (-5.5f)) < 1.1f)
        assertTrue("dy expected ~4.2, got ${resRot.dy}", abs(resRot.dy - 4.2f) < 1.1f)
        assertTrue(
            "dtheta expected ~${theta} rad, got ${resRot.dthetaRad}",
            abs(resRot.dthetaRad - theta) < 0.015f
        )

        val warped = ByteArray(width * height)
        aligner.warpToReference(rotMoved, resRot, warped)
        val postWarpMad = interiorMad(ref, warped)
        assertTrue("Warped frame MAD must be low (<0.05), got $postWarpMad", postWarpMad < 0.05f)
    }

    @Test
    fun oneHzCadenceLocker_locksPhaseUnderHeavyHandshakeAndSlowLcdRamp_60fpsAnd30fps() {
        val style = FontStyle(shear = 0.12f, strokeThickness = 5, inverted = false, smallSeconds = true)
        val truePhaseMs = 430L

        for (frameStepMs in listOf(16L, 33L)) {
            val aligner = SubPixelFrameAligner(width, height)
            val locker = OneHzCadenceLocker(width, height)
            val alignedBuf = ByteArray(width * height)
            val rng = Random(42 + frameStepMs)

            var lockResult: OneHzCadenceLocker.PhaseLockResult? = null
            var t = 1000L
            while (t <= 5600L) {
                val frame = renderWatchAtTime(
                    tMs = t,
                    truePhaseMs = truePhaseMs,
                    baseMinutes = 50,
                    baseSeconds = 5,
                    style = style,
                    lcdRampMs = 95f,
                    colonMode = ColonMode.BLINK_2HZ
                )
                // Inject realistic handheld tremor every frame (+/- 14px, +/- 2 deg, +/- 10 luma)
                val dx = (rng.nextFloat() * 2f - 1f) * 14f
                val dy = (rng.nextFloat() * 2f - 1f) * 8f
                val theta = Math.toRadians((rng.nextFloat() * 2f - 1f) * 2.0).toFloat()
                val lumaOff = (rng.nextFloat() * 2f - 1f) * 10f
                val shaken = transformScene(frame, dx, dy, theta, lumaOff)

                if (!aligner.isReady()) {
                    aligner.setReference(shaken)
                    System.arraycopy(shaken, 0, alignedBuf, 0, alignedBuf.size)
                } else {
                    val res = aligner.align(shaken)
                    assertTrue("Frame at t=$t must align cleanly (mad=${res.residualMad})", res.valid)
                    aligner.warpToReference(shaken, res, alignedBuf)
                }

                val sharp = aligner.computeSharpness(alignedBuf)
                val status = locker.pushAlignedFrame(t, alignedBuf, 0.015f, sharp, sensitivity = 0.65f)
                if (status.lockResult != null) {
                    lockResult = status.lockResult
                    break
                }
                t += frameStepMs
            }

            assertNotNull("Expected 1.000 Hz lock at step=${frameStepMs}ms", lockResult)
            val locked = lockResult!!
            assertTrue("Expected >= 3 ticks, got ${locked.ticksFound}", locked.ticksFound >= 3)
            val phaseErrMs = circularDistMs(locked.latestTickOnsetMs % 1000L, truePhaseMs)
            assertTrue(
                "Expected phase error < 25ms at step=${frameStepMs}ms, got ${phaseErrMs}ms (onset=${locked.latestTickOnsetMs})",
                phaseErrMs < 25L
            )
            assertTrue(
                "Expected seconds ROI on right half (left=${locked.secondsRoi.left}), got ${locked.secondsRoi}",
                locked.secondsRoi.left >= 0.45f
            )
            assertTrue("Expected >= 3 fused seconds, got ${locked.settledSeconds.size}", locked.settledSeconds.size >= 3)
        }
    }

    @Test
    fun oneHzCadenceLocker_discoversTopLeftSecondsLayout_andIgnoresAlternatingColon() {
        val style = FontStyle(
            shear = 0.0f,
            strokeThickness = 5,
            inverted = false,
            smallSeconds = false,
            secondsTopLeft = true
        )
        val truePhaseMs = 670L
        val aligner = SubPixelFrameAligner(width, height)
        val locker = OneHzCadenceLocker(width, height)
        val alignedBuf = ByteArray(width * height)
        val rng = Random(99)

        var lockResult: OneHzCadenceLocker.PhaseLockResult? = null
        var t = 1000L
        while (t <= 5600L) {
            val frame = renderWatchAtTime(
                tMs = t,
                truePhaseMs = truePhaseMs,
                baseMinutes = 12,
                baseSeconds = 7,
                style = style,
                lcdRampMs = 70f,
                colonMode = ColonMode.ALTERNATING_1HZ
            )
            val shaken = transformScene(
                frame,
                dx = (rng.nextFloat() * 2f - 1f) * 8f,
                dy = (rng.nextFloat() * 2f - 1f) * 5f,
                thetaRad = 0f,
                lumaOffset = 0f
            )
            if (!aligner.isReady()) {
                aligner.setReference(shaken)
                System.arraycopy(shaken, 0, alignedBuf, 0, alignedBuf.size)
            } else {
                val res = aligner.align(shaken)
                aligner.warpToReference(shaken, res, alignedBuf)
            }
            val status = locker.pushAlignedFrame(t, alignedBuf, 0.01f, aligner.computeSharpness(alignedBuf), 0.65f)
            if (status.lockResult != null) {
                lockResult = status.lockResult
                break
            }
            t += 20L
        }

        assertNotNull("Expected lock on top-left seconds layout", lockResult)
        val locked = lockResult!!
        val phaseErrMs = circularDistMs(locked.latestTickOnsetMs % 1000L, truePhaseMs)
        assertTrue("Expected phase error < 25ms, got ${phaseErrMs}ms", phaseErrMs < 25L)
        assertTrue(
            "Expected seconds ROI discovered on LEFT half (right=${locked.secondsRoi.right}), got ${locked.secondsRoi}",
            locked.secondsRoi.right <= 0.62f
        )
    }

    @Test
    fun oneHzCadenceLocker_rejectsWoodFloorWithFlicker_andColonOnlyWatch() {
        // 1. Wood floor crop with random jitter + 60Hz lighting flicker must NEVER lock
        val floorStream = javaClass.classLoader?.getResourceAsStream("watch_samples/wood_floor_negative.png")
        assertNotNull("Missing test resource watch_samples/wood_floor_negative.png", floorStream)
        val img = ImageIO.read(floorStream!!)
        assertNotNull(img)
        val floorBase = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, width, height)
        val locker = OneHzCadenceLocker(width, height)
        val rng = Random(7)
        var lockedFloor: OneHzCadenceLocker.PhaseLockResult? = null
        var tFloor = 1000L
        while (tFloor <= 5500L) {
            val flicker = (8f * sin(2.0 * PI * 60.0 * (tFloor / 1000.0))).toFloat()
            val jittered = transformScene(
                floorBase,
                dx = (rng.nextFloat() * 2f - 1f) * 3f,
                dy = (rng.nextFloat() * 2f - 1f) * 2f,
                thetaRad = 0f,
                lumaOffset = flicker
            )
            val status = locker.pushAlignedFrame(tFloor, jittered, 0.02f, 100f, sensitivity = 0.85f)
            if (status.lockResult != null) lockedFloor = status.lockResult
            tFloor += 20L
        }
        assertNull("Wood floor with 60Hz flicker must NEVER lock", lockedFloor)

        // 2. Static watch with ONLY a blinking colon (no changing seconds) must NEVER lock
        val style = FontStyle(shear = 0.10f, strokeThickness = 5, inverted = false, smallSeconds = true)
        val colonLocker = OneHzCadenceLocker(width, height)
        var lockedColonOnly: OneHzCadenceLocker.PhaseLockResult? = null
        var t = 1000L
        while (t <= 5500L) {
            val colonOn = ((t % 1000L) < 500L)
            val frame = renderWatchScene(minutes = 12, seconds = 34, style = style, colonOn = colonOn)
            val status = colonLocker.pushAlignedFrame(t, frame, 0.01f, 100f, sensitivity = 0.85f)
            if (status.lockResult != null) lockedColonOnly = status.lockResult
            t += 20L
        }
        assertNull("Blinking-colon-only scene must NEVER lock", lockedColonOnly)
    }

    @Test
    fun sevenSegmentSequenceReader_decodesMultipleFontsAndRolloversUnderGlare() {
        val styles = listOf(
            FontStyle(shear = 0.0f, strokeThickness = 5, inverted = false, smallSeconds = false),  // Upright boxy
            FontStyle(shear = 0.14f, strokeThickness = 5, inverted = false, smallSeconds = true),  // Italic digital LCD
            FontStyle(shear = 0.06f, strokeThickness = 3, inverted = false, smallSeconds = true),  // Thin-stroke LCD
            FontStyle(shear = 0.08f, strokeThickness = 5, inverted = true, smallSeconds = false)   // Dark inverted LCD
        )

        val cases = listOf(
            50 to 8,  // 50:08 -> 50:09 -> 50:10 -> 50:11 (tens rollover!)
            7 to 58   // 07:58 -> 07:59 -> 08:00 -> 08:01 (minute rollover!)
        )

        for ((startMin, startSec) in cases) {
            for ((idx, style) in styles.withIndex()) {
                val frames = (0 until 4).map { k ->
                    val tot = startMin * 60 + startSec + k
                    val m = (tot / 60) % 60
                    val s = tot % 60
                    val img = renderWatchScene(m, s, style, colonOn = (k % 2 == 0))
                    // Inject localized bright glare patch on frame k=1 to test multi-frame robustness
                    if (k == 1) {
                        for (y in 20..85) {
                            for (x in 195..235) {
                                img[y * width + x] = (if (style.inverted) 25 else 245).toByte()
                            }
                        }
                    }
                    OneHzCadenceLocker.SettledSecondFrame(
                        tickOnsetMs = 1000L + k * 1000L,
                        fusedLuma = img,
                        frameCount = 8
                    )
                }
                val fusedStatic = ByteArray(width * height) { p ->
                    var sum = 0
                    frames.forEach { sum += it.fusedLuma[p].toInt() and 0xFF }
                    (sum / frames.size).toByte()
                }

                val res = SevenSegmentDigitReader.analyzeSequenceCore(
                    settledSeconds = frames,
                    fusedStaticLuma = fusedStatic,
                    width = width,
                    height = height,
                    forceInvertedLcd = style.inverted
                )

                val expectedEndTot = startMin * 60 + startSec + 3
                val expectedM = (expectedEndTot / 60) % 60
                val expectedS = expectedEndTot % 60

                assertTrue(
                    "Style #$idx (${startMin}:${startSec}) expected sequenceVerified=true, got ${res.rawDigits} (detected=${res.detected})",
                    res.sequenceVerified
                )
                assertEquals("Style #$idx minutes mismatch", expectedM, res.minutes)
                assertEquals("Style #$idx seconds mismatch", expectedS, res.seconds)
            }
        }
    }

    @Test
    fun sevenSegmentSequenceReader_ignoresStaticRightBezelText_duringNonRolloverSequence() {
        val style = FontStyle(shear = 0.12f, strokeThickness = 5, inverted = false, smallSeconds = true)
        val frames = (0 until 5).map { k ->
            val img = renderWatchScene(minutes = 32, seconds = 11 + k, style = style, colonOn = (k % 2 == 0))
            // Draw tall vertical stacked bezel lettering ("SEARCH"-like bars) at far right x=286..304
            for (band in 0 until 5) {
                val y0 = 24 + band * 17
                drawRect(img, 286, y0, 304, y0 + 10, 28)
            }
            OneHzCadenceLocker.SettledSecondFrame(
                tickOnsetMs = 1000L + k * 1000L,
                fusedLuma = img,
                frameCount = 8
            )
        }
        val fusedStatic = ByteArray(width * height) { p ->
            var sum = 0
            frames.forEach { sum += it.fusedLuma[p].toInt() and 0xFF }
            (sum / frames.size).toByte()
        }

        // Single-digit S2 ROI (since only '1..5' ones digit changed during 11..15!)
        val singleDigitS2Roi = OneHzCadenceLocker.NormalizedRoi(0.70f, 0.30f, 0.88f, 0.85f)
        val res = SevenSegmentDigitReader.analyzeSequenceCore(
            settledSeconds = frames,
            fusedStaticLuma = fusedStatic,
            width = width,
            height = height,
            secondsRoi = singleDigitS2Roi,
            forceInvertedLcd = false
        )

        assertTrue("Expected sequenceVerified=true with right bezel clutter, got raw=${res.rawDigits}", res.sequenceVerified)
        assertEquals(32, res.minutes)
        assertEquals(15, res.seconds)
    }

    @Test
    fun oneHzCadenceLocker_locksLowContrastInvertedLcdUnderSweepingGlareAndScaleBreathing() {
        val style = FontStyle(shear = 0.08f, strokeThickness = 5, inverted = true, smallSeconds = true)
        val truePhaseMs = 370L

        for ((lowContrast, contrastSpan) in listOf(false to 56f, true to 34f)) {
            val aligner = SubPixelFrameAligner(width, height)
            val locker = OneHzCadenceLocker(width, height)
            val alignedBuf = ByteArray(width * height)
            var lockResult: OneHzCadenceLocker.PhaseLockResult? = null
            val rawSpanScale = contrastSpan / (228f - 24f)

            var t = 1000L
            var step = 0
            while (t <= 5600L) {
                val baseFrame = renderWatchAtTime(
                    tMs = t,
                    truePhaseMs = truePhaseMs,
                    baseMinutes = 20,
                    baseSeconds = 11,
                    style = style,
                    lcdRampMs = 95f,
                    colonMode = ColonMode.BLINK_2HZ
                )
                // Remap pixel contrast down to a faint inverted LCD while preserving black/white polarity
                for (i in baseFrame.indices) {
                    val px = baseFrame[i].toInt() and 0xFF
                    baseFrame[i] = (46f + (px - 24) * rawSpanScale).roundToInt().coerceIn(0, 255).toByte()
                }
                // High-contrast outer bezel marks for optical tracking + sweeping clipped left-bezel glare
                for (x in 6 until width - 6) {
                    baseFrame[6 * width + x] = 225.toByte()
                    baseFrame[7 * width + x] = 225.toByte()
                    baseFrame[(height - 7) * width + x] = 225.toByte()
                    baseFrame[(height - 8) * width + x] = 225.toByte()
                }
                val glareSweep = 0.5f + 0.5f * sin(2.0 * PI * (step / 23.0)).toFloat()
                val glareLuma = (228 + (glareSweep * 27f).roundToInt()).coerceIn(0, 255)
                val gx0 = 10 + (glareSweep * 12f).roundToInt()
                drawRect(baseFrame, gx0, 14, gx0 + 26, 112, glareLuma)

                // Inject sweeping illumination gradient across LCD + ±2.5% Z-scale breathing + ±6 px tremor
                val sec = t / 1000.0
                for (y in 10 until height - 10) {
                    val row = y * width
                    for (x in 0 until width) {
                        val grad = (26.0 * sin(2.0 * PI * (x.toDouble() / width + sec * 0.45))).toInt()
                        val cur = baseFrame[row + x].toInt() and 0xFF
                        baseFrame[row + x] = (cur + grad).coerceIn(0, 255).toByte()
                    }
                }

                val dx = (5.5 * sin(sec * 2.1)).toFloat()
                val dy = (3.5 * cos(sec * 1.7)).toFloat()
                val theta = Math.toRadians(1.2 * sin(sec * 1.3)).toFloat()
                val scale = 1f + (0.025 * sin(sec * 1.9)).toFloat()
                val warpedInput = transformScene(baseFrame, dx, dy, theta, lumaOffset = 0f, scale = scale)

                var lastAlign: SubPixelFrameAligner.AlignmentResult? = null
                if (!aligner.isReady()) {
                    aligner.setReference(warpedInput)
                    System.arraycopy(warpedInput, 0, alignedBuf, 0, alignedBuf.size)
                } else {
                    val res = aligner.align(warpedInput)
                    assertTrue(
                        "Expected zero alignment wipes under glare+scale (lowContrast=$lowContrast t=$t mad=${res.residualMad} conf=${res.peakConfidence})",
                        res.valid
                    )
                    lastAlign = res
                    aligner.warpToReference(warpedInput, res, alignedBuf)
                }

                val sharp = aligner.computeSharpness(alignedBuf)
                val status = locker.pushAlignedFrame(
                    timestampMs = t,
                    alignedLuma = alignedBuf,
                    alignmentMad = 0.015f,
                    sharpnessScore = sharp,
                    sensitivity = 0.65f,
                    lowContrastMode = lowContrast,
                    alignment = lastAlign
                )
                if (status.lockResult != null) {
                    lockResult = status.lockResult
                    break
                }
                t += 33L
                step++
            }

            assertNotNull("Expected 1.000 Hz lock on faint inverted LCD with glare+scale (lowContrast=$lowContrast)", lockResult)
            val locked = lockResult!!
            val phaseErrMs = circularDistMs(locked.latestTickOnsetMs % 1000L, truePhaseMs)
            assertTrue(
                "Expected phase error < 30ms (lowContrast=$lowContrast), got ${phaseErrMs}ms",
                phaseErrMs < 30L
            )
            assertTrue(
                "Expected seconds ROI on right half, not hijacked by left bezel glare (left=${locked.secondsRoi.left})",
                locked.secondsRoi.left >= 0.45f
            )
            assertTrue("Expected >= 3 settled seconds, got ${locked.settledSeconds.size}", locked.settledSeconds.size >= 3)
        }
    }

    private enum class ColonMode { BLINK_2HZ, ALTERNATING_1HZ }

    private fun renderWatchAtTime(
        tMs: Long,
        truePhaseMs: Long,
        baseMinutes: Int,
        baseSeconds: Int,
        style: FontStyle,
        lcdRampMs: Float,
        colonMode: ColonMode
    ): ByteArray {
        val elapsedTicks = ((tMs - truePhaseMs).toDouble() / 1000.0)
        val prevIdx = kotlin.math.floor(elapsedTicks).toInt()
        val intoTickMs = (tMs - (truePhaseMs + prevIdx * 1000L)).toFloat()

        val prevTot = baseMinutes * 60 + baseSeconds + prevIdx
        val nextTot = prevTot + 1
        val prevFrame = renderWatchScene(
            minutes = (prevTot / 60) % 60,
            seconds = ((prevTot % 60) + 60) % 60,
            style = style,
            colonOn = when (colonMode) {
                ColonMode.BLINK_2HZ -> true
                ColonMode.ALTERNATING_1HZ -> (prevIdx % 2 == 0)
            }
        )
        val nextFrame = renderWatchScene(
            minutes = (nextTot / 60) % 60,
            seconds = ((nextTot % 60) + 60) % 60,
            style = style,
            colonOn = when (colonMode) {
                ColonMode.BLINK_2HZ -> (intoTickMs < 500f)
                ColonMode.ALTERNATING_1HZ -> ((prevIdx + 1) % 2 == 0)
            }
        )

        val alpha = (intoTickMs / lcdRampMs).coerceIn(0f, 1f)
        val out = ByteArray(width * height)
        for (i in out.indices) {
            val a = prevFrame[i].toInt() and 0xFF
            val b = nextFrame[i].toInt() and 0xFF
            out[i] = (a + alpha * (b - a)).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun renderWatchScene(
        minutes: Int,
        seconds: Int,
        style: FontStyle,
        colonOn: Boolean = true
    ): ByteArray {
        val bg = if (style.inverted) 24 else 212
        val fg = if (style.inverted) 228 else 28
        val buf = ByteArray(width * height) { bg.toByte() }

        // Subtle texture/bezel borders so Phase Correlation locks firmly even when digits change
        for (x in 6 until width - 6) {
            buf[6 * width + x] = fg.toByte()
            buf[7 * width + x] = fg.toByte()
            buf[(height - 7) * width + x] = fg.toByte()
            buf[(height - 8) * width + x] = fg.toByte()
        }
        // Small upper date stamp ("12-1") on classic right-seconds layout to test clutter rejection
        if (!style.secondsTopLeft) {
            drawRect(buf, 118, 12, 126, 22, fg)
            drawRect(buf, 134, 12, 146, 22, fg)
            drawRect(buf, 152, 16, 160, 18, fg)
            drawRect(buf, 166, 12, 174, 22, fg)
        }

        val m1 = minutes / 10
        val m2 = minutes % 10
        val s1 = seconds / 10
        val s2 = seconds % 10

        if (style.secondsTopLeft) {
            // Stacked layout: seconds at top-left, minutes at bottom-right
            drawSevenSegDigit(buf, s1, x0 = 26, y0 = 16, w = 34, h = 50, style = style, fg = fg)
            drawSevenSegDigit(buf, s2, x0 = 68, y0 = 16, w = 34, h = 50, style = style, fg = fg)
            drawSevenSegDigit(buf, m1, x0 = 178, y0 = 42, w = 44, h = 72, style = style, fg = fg)
            drawSevenSegDigit(buf, m2, x0 = 236, y0 = 42, w = 44, h = 72, style = style, fg = fg)
            if (colonOn) {
                drawRect(buf, 156, 58, 162, 66, fg)
                drawRect(buf, 156, 86, 162, 94, fg)
            }
        } else {
            val secW = if (style.smallSeconds) 34 else 44
            val secH = if (style.smallSeconds) 58 else 78
            val secY = 28 + (78 - secH)
            drawSevenSegDigit(buf, m1, x0 = 66, y0 = 28, w = 44, h = 78, style = style, fg = fg)
            drawSevenSegDigit(buf, m2, x0 = 124, y0 = 28, w = 44, h = 78, style = style, fg = fg)
            if (colonOn) {
                drawRect(buf, 178, 48, 184, 56, fg)
                drawRect(buf, 178, 76, 184, 84, fg)
            }
            drawSevenSegDigit(buf, s1, x0 = 198, y0 = secY, w = secW, h = secH, style = style, fg = fg)
            drawSevenSegDigit(buf, s2, x0 = 198 + secW + 12, y0 = secY, w = secW, h = secH, style = style, fg = fg)
        }
        return buf
    }

    private fun drawSevenSegDigit(
        buf: ByteArray,
        digit: Int,
        x0: Int,
        y0: Int,
        w: Int,
        h: Int,
        style: FontStyle,
        fg: Int
    ) {
        val segs = segTable[digit]
        val t = style.strokeThickness
        val cy = y0 + h / 2
        val halfH = h / 2

        fun putSkewed(x: Int, y: Int) {
            val sx = (x - style.shear * (y - cy)).roundToInt()
            if (sx in 0 until width && y in 0 until height) {
                buf[y * width + sx] = fg.toByte()
            }
        }

        fun fillSeg(rx0: Int, ry0: Int, rx1: Int, ry1: Int) {
            for (y in ry0 until ry1) {
                for (x in rx0 until rx1) {
                    putSkewed(x, y)
                }
            }
        }

        if (segs[0]) fillSeg(x0 + t, y0, x0 + w - t, y0 + t)                   // a
        if (segs[1]) fillSeg(x0 + w - t, y0 + 2, x0 + w, cy - 1)                // b
        if (segs[2]) fillSeg(x0 + w - t, cy + 1, x0 + w, y0 + h - 2)            // c
        if (segs[3]) fillSeg(x0 + t, y0 + h - t, x0 + w - t, y0 + h)            // d
        if (segs[4]) fillSeg(x0, cy + 1, x0 + t, y0 + h - 2)                    // e
        if (segs[5]) fillSeg(x0, y0 + 2, x0 + t, cy - 1)                        // f
        if (segs[6]) fillSeg(x0 + t, y0 + halfH - t / 2, x0 + w - t, y0 + halfH + (t + 1) / 2) // g
    }

    private fun drawRect(buf: ByteArray, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in max(0, y0) until min(height, y1)) {
            for (x in max(0, x0) until min(width, x1)) {
                buf[y * width + x] = color.toByte()
            }
        }
    }

    private fun transformScene(
        ref: ByteArray,
        dx: Float,
        dy: Float,
        thetaRad: Float,
        lumaOffset: Float,
        scale: Float = 1f
    ): ByteArray {
        val out = ByteArray(width * height)
        val halfW = (width - 1) * 0.5f
        val halfH = (height - 1) * 0.5f
        val invScale = 1f / scale
        val cosT = cos(thetaRad)
        val sinT = sin(thetaRad)
        // Forward mapping inverse lookup: for output pixel (cx, cy) in curr, find (rx, ry) in ref
        for (cy in 0 until height) {
            val uy = (cy - halfH - dy) * invScale
            for (cx in 0 until width) {
                val ux = (cx - halfW - dx) * invScale
                val sx = (ux * cosT + uy * sinT + halfW).coerceIn(0f, width - 1.001f)
                val sy = (-ux * sinT + uy * cosT + halfH).coerceIn(0f, height - 1.001f)
                val ix = sx.toInt()
                val iy = sy.toInt()
                val fx = sx - ix
                val fy = sy - iy
                val idx = iy * width + ix
                val p00 = ref[idx].toInt() and 0xFF
                val p10 = ref[idx + 1].toInt() and 0xFF
                val p01 = ref[idx + width].toInt() and 0xFF
                val p11 = ref[idx + width + 1].toInt() and 0xFF
                val v = p00 + fx * (p10 - p00) + fy * ((p01 + fx * (p11 - p01)) - (p00 + fx * (p10 - p00))) + lumaOffset
                out[cy * width + cx] = v.roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    private fun interiorMad(a: ByteArray, b: ByteArray): Float {
        var sum = 0.0
        var cnt = 0
        for (y in 12 until height - 12) {
            val row = y * width
            for (x in 24 until width - 24) {
                sum += abs((a[row + x].toInt() and 0xFF) - (b[row + x].toInt() and 0xFF)) / 255.0
                cnt++
            }
        }
        return (sum / max(1, cnt)).toFloat()
    }

    private fun circularDistMs(a: Long, b: Long): Long {
        val d = abs(a - b) % 1000L
        return min(d, 1000L - d)
    }

    private fun cropBoxLuma(
        img: java.awt.image.BufferedImage,
        fx0: Double,
        fx1: Double,
        fy0: Double,
        fy1: Double,
        outW: Int,
        outH: Int
    ): ByteArray {
        val x0 = (img.width * fx0).toInt()
        val x1 = (img.width * fx1).toInt()
        val y0 = (img.height * fy0).toInt()
        val y1 = (img.height * fy1).toInt()
        val luma = ByteArray(outW * outH)
        for (oy in 0 until outH) {
            val sy = y0 + (oy * (y1 - y0)) / outH
            for (ox in 0 until outW) {
                val sx = x0 + (ox * (x1 - x0)) / outW
                val rgb = img.getRGB(sx, sy)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                val yVal = (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255)
                luma[oy * outW + ox] = yVal.toByte()
            }
        }
        return luma
    }
}
