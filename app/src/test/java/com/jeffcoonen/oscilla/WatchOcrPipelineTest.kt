package com.jeffcoonen.oscilla

import com.jeffcoonen.oscilla.camera.Camera2WatchController
import com.jeffcoonen.oscilla.camera.OneHzCadenceLocker
import com.jeffcoonen.oscilla.camera.SevenSegmentDigitReader
import com.jeffcoonen.oscilla.camera.WatchDigitOcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.util.Calendar
import javax.imageio.ImageIO

class WatchOcrPipelineTest {

    @Test
    fun parseMinuteSecondFromOcrText_parsesMmSsAndFullWatchFormats() {
        val p1 = WatchDigitOcrEngine.parseMinuteSecondFromOcrText("7:37 28")
        assertNotNull(p1)
        assertEquals(37, p1!!.minutes)
        assertEquals(28, p1.seconds)

        val p2 = WatchDigitOcrEngine.parseMinuteSecondFromOcrText("07 05")
        assertNotNull(p2)
        assertEquals(7, p2!!.minutes)
        assertEquals(5, p2.seconds)

        val p3 = WatchDigitOcrEngine.parseMinuteSecondFromOcrText("07:05")
        assertNotNull(p3)
        assertEquals(7, p3!!.minutes)
        assertEquals(5, p3.seconds)

        val p4 = WatchDigitOcrEngine.parseMinuteSecondFromOcrText("l2:05 0B")
        assertNotNull(p4)
        assertEquals(5, p4!!.minutes)
        assertEquals(8, p4.seconds)

        val p5 = WatchDigitOcrEngine.parseMinuteSecondFromOcrText("0705")
        assertNotNull(p5)
        assertEquals(7, p5!!.minutes)
        assertEquals(5, p5.seconds)
    }

    @Test
    fun resolveNearestHourForMinuteSecond_handlesHourAndMidnightBoundaries() {
        fun makeEpoch(h: Int, m: Int, s: Int, ms: Int): Long {
            return Calendar.getInstance().apply {
                set(2026, Calendar.DECEMBER, 1, h, m, s)
                set(Calendar.MILLISECOND, ms)
            }.timeInMillis
        }

        // Normal case: atomic 08:06:58.907, watch 07:05 -> hour 8 (08:07:05)
        assertEquals(
            8,
            WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(7, 5, makeEpoch(8, 6, 58, 907))
        )
        // Hour boundary (watch slow): atomic 08:00:02.100, watch 59:58 -> hour 7 (07:59:58)
        assertEquals(
            7,
            WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(59, 58, makeEpoch(8, 0, 2, 100))
        )
        // Hour boundary (watch fast): atomic 07:59:58.200, watch 00:03 -> hour 8 (08:00:03)
        assertEquals(
            8,
            WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(0, 3, makeEpoch(7, 59, 58, 200))
        )
        // Midnight boundary (watch slow): atomic 00:00:01.500, watch 59:57 -> hour 23 (23:59:57)
        assertEquals(
            23,
            WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(59, 57, makeEpoch(0, 0, 1, 500))
        )
        // Midnight boundary (watch fast): atomic 23:59:58.000, watch 00:04 -> hour 0 (00:00:04)
        assertEquals(
            0,
            WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(0, 4, makeEpoch(23, 59, 58, 0))
        )
    }

    @Test
    fun sevenSegmentDigitReader_decodesPositiveLcdCrop_7_37_28() {
        val img = loadSampleImage("lcd_positive_7_37_28.png")

        val outW = 360
        val outH = 120
        val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, outW, outH)

        val res = SevenSegmentDigitReader.analyzeLumaCore(luma, outW, outH)
        println(
            "Positive LCD #1 (7:37 28) -> detected=${res.detected} raw=${res.rawDigits} " +
                "mm:ss=${res.minutes}:${res.seconds} conf=${res.confidence} " +
                "boxes=${res.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected detected=true, got raw=${res.rawDigits}", res.detected)
        assertEquals(37, res.minutes)
        assertEquals(28, res.seconds)
        assertTrue("Expected high confidence >= 0.90, got ${res.confidence}", res.confidence >= 0.90f)
    }

    @Test
    fun sevenSegmentDigitReader_decodesPositiveLcdDateRowCrop_8_07_05() {
        val img = loadSampleImage("lcd_positive_date_row_8_07_05.png")

        // Watch LCD crop (includes 12-1 date row above & side bezel markings on right)
        val outW = 420
        val outH = 148
        val fullCropLuma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, outW, outH)

        val resFull = SevenSegmentDigitReader.analyzeLumaCore(fullCropLuma, outW, outH)
        println(
            "Positive LCD #2 FULL (8:07 05 + 12-1 date row) -> detected=${resFull.detected} raw=${resFull.rawDigits} " +
                "mm:ss=${resFull.minutes}:${resFull.seconds} conf=${resFull.confidence} " +
                "boxes=${resFull.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected detected=true on 8:07 05 crop, got raw=${resFull.rawDigits}", resFull.detected)
        assertEquals(7, resFull.minutes)
        assertEquals(5, resFull.seconds)
        assertTrue("Expected confidence >= 0.88, got ${resFull.confidence}", resFull.confidence >= 0.88f)

        // Also verify MM:SS-only zoomed framing (hour '8' completely excluded, proportional zoom aspect ratio)
        val mmssOnlyLuma = cropBoxLuma(
            img = img,
            fx0 = (0.275 - 0.198) / (0.486 - 0.198),
            fx1 = (0.455 - 0.198) / (0.486 - 0.198),
            fy0 = (0.340 - 0.323) / (0.379 - 0.323),
            fy1 = (0.376 - 0.323) / (0.379 - 0.323),
            outW = 360,
            outH = 148
        )
        val resMmSs = SevenSegmentDigitReader.analyzeLumaCore(mmssOnlyLuma, 360, 148)
        println(
            "Positive LCD #2 MM:SS-ONLY (07 05) -> detected=${resMmSs.detected} raw=${resMmSs.rawDigits} " +
                "mm:ss=${resMmSs.minutes}:${resMmSs.seconds} conf=${resMmSs.confidence} " +
                "boxes=${resMmSs.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected detected=true on MM:SS-only crop, got raw=${resMmSs.rawDigits}", resMmSs.detected)
        assertEquals(7, resMmSs.minutes)
        assertEquals(5, resMmSs.seconds)
    }

    @Test
    fun sevenSegmentDigitReader_decodesPositiveLcdSecondsDigitOne_51_01_and_50_12() {
        // Watch crop #3 showing "1:51 01" (small seconds '1' on the right)
        run {
            val img = loadSampleImage("lcd_positive_thin_one_1_51_01.png")
            val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 420, 148)
            val res = SevenSegmentDigitReader.analyzeLumaCore(luma, 420, 148)
            println(
                "Positive LCD #3 (1:51 01) -> detected=${res.detected} raw=${res.rawDigits} " +
                    "mm:ss=${res.minutes}:${res.seconds} conf=${res.confidence} " +
                    "boxes=${res.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
            )
            assertTrue("Expected detected=true on 1:51 01, got raw=${res.rawDigits}", res.detected)
            assertEquals(51, res.minutes)
            assertEquals(1, res.seconds)
        }

        // Watch crop #4 showing "4:50 12" (small seconds '1' in tens place + side bezel lettering)
        run {
            val img = loadSampleImage("lcd_positive_thin_one_4_50_12.png")
            val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 420, 148)
            val res = SevenSegmentDigitReader.analyzeLumaCore(luma, 420, 148)
            println(
                "Positive LCD #4 (4:50 12) -> detected=${res.detected} raw=${res.rawDigits} " +
                    "mm:ss=${res.minutes}:${res.seconds} conf=${res.confidence} " +
                    "boxes=${res.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
            )
            assertTrue("Expected detected=true on 4:50 12, got raw=${res.rawDigits}", res.detected)
            assertEquals(50, res.minutes)
            assertEquals(12, res.seconds)
        }
    }

    @Test
    fun sevenSegmentDigitReader_decodesPositiveSideBezelCrop_7_32_15_andRejectsSideText() {
        val img = loadSampleImage("lcd_positive_side_bezel_7_32_15.png")

        val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 320, 128)
        val res = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128)
        println(
            "Positive LCD + side bezel (7:32 15) -> detected=${res.detected} raw=${res.rawDigits} " +
                "mm:ss=${res.minutes}:${res.seconds} conf=${res.confidence} " +
                "boxes=${res.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected detected=true on 7:32 15 side-bezel crop, got raw=${res.rawDigits}", res.detected)
        assertEquals(32, res.minutes)
        assertEquals(15, res.seconds)

        // With single-digit S2 ROI hint (as produced by non-rollover 11..15 cadence lock)
        val roiHint = OneHzCadenceLocker.NormalizedRoi(0.62f, 0.28f, 0.76f, 0.85f)
        val resRoi = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128, secondsRoiHint = roiHint)
        assertTrue("Expected detected=true with ROI hint, got raw=${resRoi.rawDigits}", resRoi.detected)
        assertEquals(32, resRoi.minutes)
        assertEquals(15, resRoi.seconds)
    }

    @Test
    fun sevenSegmentDigitReader_decodesInvertedLcd_10_33_01_inDarkAndAutoMode() {
        val img = loadSampleImage("lcd_inverted_10_33_01.png")
        val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 320, 128)

        val darkRes = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128, forceInvertedLcd = true)
        println(
            "Inverted LCD 10:33 01 (DARK) -> detected=${darkRes.detected} inv=${darkRes.isInverted} " +
                "raw=${darkRes.rawDigits} mm:ss=${darkRes.minutes}:${darkRes.seconds} conf=${darkRes.confidence} " +
                "boxes=${darkRes.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected Dark mode detected=true on 10:33 01, got raw=${darkRes.rawDigits}", darkRes.detected)
        assertTrue(darkRes.isInverted)
        assertEquals(33, darkRes.minutes)
        assertEquals(1, darkRes.seconds)

        val autoRes = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128, forceInvertedLcd = null)
        println(
            "Inverted LCD 10:33 01 (AUTO) -> detected=${autoRes.detected} inv=${autoRes.isInverted} " +
                "raw=${autoRes.rawDigits} mm:ss=${autoRes.minutes}:${autoRes.seconds} conf=${autoRes.confidence}"
        )
        assertTrue("Expected Auto mode detected=true on 10:33 01, got raw=${autoRes.rawDigits}", autoRes.detected)
        assertTrue(autoRes.isInverted)
        assertEquals(33, autoRes.minutes)
        assertEquals(1, autoRes.seconds)
    }

    @Test
    fun sevenSegmentDigitReader_decodesInvertedLcd_10_32_12_inDarkAndAutoMode() {
        val img = loadSampleImage("lcd_inverted_10_32_12.png")
        val luma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 320, 128)

        val darkRes = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128, forceInvertedLcd = true)
        println(
            "Inverted LCD 10:32 12 (DARK) -> detected=${darkRes.detected} inv=${darkRes.isInverted} " +
                "raw=${darkRes.rawDigits} mm:ss=${darkRes.minutes}:${darkRes.seconds} conf=${darkRes.confidence} " +
                "boxes=${darkRes.detections.map { "${it.digit}@(${it.box.left}..${it.box.right},${it.box.top}..${it.box.bottom})" }}"
        )
        assertTrue("Expected Dark mode detected=true on 10:32 12, got raw=${darkRes.rawDigits}", darkRes.detected)
        assertTrue(darkRes.isInverted)
        assertEquals(32, darkRes.minutes)
        assertEquals(12, darkRes.seconds)

        val autoRes = SevenSegmentDigitReader.analyzeLumaCore(luma, 320, 128, forceInvertedLcd = null)
        println(
            "Inverted LCD 10:32 12 (AUTO) -> detected=${autoRes.detected} inv=${autoRes.isInverted} " +
                "raw=${autoRes.rawDigits} mm:ss=${autoRes.minutes}:${autoRes.seconds} conf=${autoRes.confidence}"
        )
        assertTrue("Expected Auto mode detected=true on 10:32 12, got raw=${autoRes.rawDigits}", autoRes.detected)
        assertTrue(autoRes.isInverted)
        assertEquals(32, autoRes.minutes)
        assertEquals(12, autoRes.seconds)

        // Diagnostic check on heavily glared 10:31 47 frame
        val glareImg = loadSampleImage("lcd_inverted_glare_10_31_47.png")
        val glareLuma = cropBoxLuma(glareImg, 0.0, 1.0, 0.0, 1.0, 320, 128)
        val glareDark = SevenSegmentDigitReader.analyzeLumaCore(glareLuma, 320, 128, forceInvertedLcd = true)
        println(
            "Inverted LCD 10:31 47 (GLARE DARK diag) -> detected=${glareDark.detected} " +
                "raw=${glareDark.rawDigits} mm:ss=${glareDark.minutes}:${glareDark.seconds} conf=${glareDark.confidence}"
        )
    }

    @Test
    fun sevenSegmentDigitReader_rejectsNonWatchFloorScene_soCadenceNeverLocks() {
        val img = loadSampleImage("wood_floor_negative.png")

        // Wood/tile floor background sample (must never produce false watch detections)
        val floorLiveLuma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 320, 112)
        val liveRes = SevenSegmentDigitReader.analyzeLumaCore(floorLiveLuma, 320, 112)
        println(
            "Floor scene (320x112 live) -> detected=${liveRes.detected} hiConf=${liveRes.highConfidenceDigitCount} " +
                "raw=${liveRes.rawDigits} conf=${liveRes.confidence}"
        )
        assertFalse(
            "Floor scene must NOT lock live watch digits",
            liveRes.detected && liveRes.confidence >= Camera2WatchController.LIVE_OCR_MIN_CONF
        )
        assertTrue(
            "Floor scene must NOT meet partial high-conf digit lock threshold (<3), got ${liveRes.highConfidenceDigitCount}",
            liveRes.highConfidenceDigitCount < Camera2WatchController.LIVE_PARTIAL_MIN_HIGH_CONF_DIGITS
        )

        val floorSharpLuma = cropBoxLuma(img, 0.0, 1.0, 0.0, 1.0, 420, 148)
        val sharpRes = SevenSegmentDigitReader.analyzeLumaCore(floorSharpLuma, 420, 148)
        println(
            "Floor scene (420x148 sharp) -> detected=${sharpRes.detected} hiConf=${sharpRes.highConfidenceDigitCount} " +
                "raw=${sharpRes.rawDigits} conf=${sharpRes.confidence}"
        )
        assertFalse(
            "Floor scene must NOT pass final OCR verification",
            sharpRes.detected && sharpRes.confidence >= Camera2WatchController.FINAL_OCR_MIN_CONF
        )
        assertTrue(
            "Floor scene must NOT pass partial Tick-2 digit threshold (<2), got ${sharpRes.highConfidenceDigitCount}",
            sharpRes.highConfidenceDigitCount < Camera2WatchController.FINAL_PARTIAL_MIN_HIGH_CONF_DIGITS
        )
    }

    @Test
    fun cadenceVerifier_validatesExactSecondIncrementsAndRollovers() {
        // Normal +1s tick (50:11 -> 50:12)
        assertTrue(Camera2WatchController.isExpectedSecondIncrement(50 * 60 + 11, 50 * 60 + 12, 1))
        // Minute rollover (07:59 -> 08:00)
        assertTrue(Camera2WatchController.isExpectedSecondIncrement(7 * 60 + 59, 8 * 60 + 0, 1))
        // Hour rollover (59:59 -> 00:00)
        assertTrue(Camera2WatchController.isExpectedSecondIncrement(59 * 60 + 59, 0, 1))
        // Missed 1 frame / 2-second cadence (59:59 -> 00:01)
        assertTrue(Camera2WatchController.isExpectedSecondIncrement(59 * 60 + 59, 1, 2))

        // Reject unchanged digits (false spike without actual second flip!)
        assertFalse(Camera2WatchController.isExpectedSecondIncrement(50 * 60 + 12, 50 * 60 + 12, 1))
        // Reject backwards or mismatched jumps
        assertFalse(Camera2WatchController.isExpectedSecondIncrement(50 * 60 + 12, 50 * 60 + 11, 1))
        assertFalse(Camera2WatchController.isExpectedSecondIncrement(50 * 60 + 12, 50 * 60 + 15, 1))
        assertFalse(Camera2WatchController.isExpectedSecondIncrement(50 * 60 + 12, 50 * 60 + 13, 2))

        // Partial-digit rightmost seconds-ones verification (including 9 -> 0 wrap)
        assertTrue(Camera2WatchController.isExpectedOnesIncrement(7, 8, 1))
        assertTrue(Camera2WatchController.isExpectedOnesIncrement(9, 0, 1))
        assertTrue(Camera2WatchController.isExpectedOnesIncrement(9, 1, 2))
        assertFalse(Camera2WatchController.isExpectedOnesIncrement(7, 7, 1))
        assertFalse(Camera2WatchController.isExpectedOnesIncrement(7, 9, 1))
    }

    @Test
    fun sensorMeteringBox_mapsTapIntoZoomedCropCorrectly() {
        // 4000x3000 active array zoomed 2x -> crop [1000..3000, 750..2250] (2000x1500), portrait rot=90
        val centerBox = Camera2WatchController.computeSensorMeteringBox(
            nx = 0.50f,
            ny = 0.50f,
            vpLeft = 0f,
            vpTop = 0.10f,
            vpWidth = 1f,
            vpHeight = 0.80f,
            sensorOrientation = 90,
            cropLeft = 1000,
            cropTop = 750,
            cropWidth = 2000,
            cropHeight = 1500,
            regionFraction = 0.24f
        )
        assertEquals(2000, (centerBox.left + centerBox.right) / 2)
        assertEquals(1500, (centerBox.top + centerBox.bottom) / 2)
        assertTrue(centerBox.left >= 1000 && centerBox.right <= 3000)
        assertTrue(centerBox.top >= 750 && centerBox.bottom <= 2250)

        // Edge tap clamps strictly inside zoomed crop region
        val edgeBox = Camera2WatchController.computeSensorMeteringBox(
            nx = 0.02f,
            ny = 0.98f,
            vpLeft = 0f,
            vpTop = 0f,
            vpWidth = 1f,
            vpHeight = 1f,
            sensorOrientation = 90,
            cropLeft = 1000,
            cropTop = 750,
            cropWidth = 2000,
            cropHeight = 1500,
            regionFraction = 0.22f
        )
        assertTrue(edgeBox.left >= 1000 && edgeBox.right <= 3000)
        assertTrue(edgeBox.top >= 750 && edgeBox.bottom <= 2250)
        assertTrue(edgeBox.right > edgeBox.left && edgeBox.bottom > edgeBox.top)
    }

    private fun loadSampleImage(name: String): BufferedImage {
        val stream = javaClass.classLoader?.getResourceAsStream("watch_samples/$name")
        assertNotNull("Missing test sample resource watch_samples/$name", stream)
        val img = stream!!.use { ImageIO.read(it) }
        assertNotNull("Unable to decode test sample image watch_samples/$name", img)
        return img!!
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

    private fun shiftAndBrighten(
        src: ByteArray,
        w: Int,
        h: Int,
        dx: Int,
        dy: Int,
        lumaShift: Int
    ): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val sy = (y - dy).coerceIn(0, h - 1)
            for (x in 0 until w) {
                val sx = (x - dx).coerceIn(0, w - 1)
                val v = ((src[sy * w + sx].toInt() and 0xFF) + lumaShift).coerceIn(0, 255)
                out[y * w + x] = v.toByte()
            }
        }
        return out
    }
}
