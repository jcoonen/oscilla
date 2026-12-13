package com.jeffcoonen.oscilla

import android.graphics.Bitmap
import com.jeffcoonen.oscilla.data.DriftChartImageExporter
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.Watch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DriftChartImageExporterTest {

    private val dayMs = 86_400_000L
    private val t0 = 1_760_000_000_000L

    private fun sampleWatches(): List<Watch> = listOf(
        Watch(
            id = "w1",
            brand = "Quartz",
            model = "Reference A",
            colorHex = "#1B5599"
        ),
        Watch(
            id = "w2",
            brand = "Chrono",
            model = "Reference B",
            colorHex = "#C53929"
        )
    )

    private fun sampleMeasurements(): List<Measurement> = listOf(
        Measurement("m1", "w1", t0, "12:00:00", 120L, isResetBaseline = false),
        Measurement("m2", "w1", t0 + 2 * dayMs, "12:00:01", 860L, isResetBaseline = false),
        Measurement("m3", "w1", t0 + 4 * dayMs, "12:00:02", 1_610L, isResetBaseline = false),
        Measurement("m4", "w2", t0 + dayMs, "12:00:00", -450L, isResetBaseline = false),
        Measurement("m5", "w2", t0 + 3 * dayMs, "11:59:59", -1_100L, isResetBaseline = false),
        Measurement("m6", "w2", t0 + 5 * dayMs, "12:00:00", 30L, isResetBaseline = true),
        Measurement("m7", "w2", t0 + 7 * dayMs, "12:00:00", -280L, isResetBaseline = false)
    )

    @Test
    fun renderMultiWatchLightAndDarkProduceHighResPngs() {
        val watches = sampleWatches()
        val measurements = sampleMeasurements()

        for (isDark in listOf(false, true)) {
            val bitmap = DriftChartImageExporter.renderBitmap(
                watches = watches,
                measurements = measurements,
                isDark = isDark,
                title = "Accuracy & Drift",
                timeRangeLabel = "30D",
                nowEpochMs = t0 + 7 * dayMs
            )
            try {
                assertEquals(DriftChartImageExporter.WIDTH, bitmap.width)
                assertEquals(DriftChartImageExporter.HEIGHT, bitmap.height)
                assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)

                // Plot LCD interior and background corner should differ
                val cornerPixel = bitmap.getPixel(4, 4)
                val lcdCenterPixel = bitmap.getPixel(850, 700)
                assertNotEquals(cornerPixel, lcdCenterPixel)

                val baos = ByteArrayOutputStream()
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos))
                val bytes = baos.toByteArray()
                assertTrue(bytes.size > 4_000)
                assertEquals(0x89.toByte(), bytes[0])
                assertEquals(0x50.toByte(), bytes[1])
                assertEquals(0x4E.toByte(), bytes[2])
                assertEquals(0x47.toByte(), bytes[3])
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    fun renderSingleWatchWithResetRunsProducesValidPng() {
        val singleWatch = sampleWatches().drop(1)
        val measurements = sampleMeasurements().filter { it.watchId == "w2" }

        val bitmap = DriftChartImageExporter.renderBitmap(
            watches = singleWatch,
            measurements = measurements,
            isDark = true,
            title = singleWatch.first().displayName,
            timeRangeLabel = "ALL",
            nowEpochMs = t0 + 7 * dayMs
        )
        try {
            assertEquals(2400, bitmap.width)
            assertEquals(1350, bitmap.height)
            val baos = ByteArrayOutputStream()
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos))
            assertTrue(baos.size() > 4_000)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun defaultFileNameSanitizesLabelAndUsesPngExtension() {
        val name = DriftChartImageExporter.defaultFileName("Quartz Reference A / 30D", nowMs = t0)
        assertTrue(name.startsWith("oscilla_graph_quartz_reference_a"))
        assertTrue(name.endsWith(".png"))
        assertTrue(DriftChartImageExporter.defaultFileName(nowMs = t0).endsWith(".png"))
    }
}
