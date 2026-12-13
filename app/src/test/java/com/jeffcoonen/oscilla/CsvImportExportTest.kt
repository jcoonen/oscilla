package com.jeffcoonen.oscilla

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jeffcoonen.oscilla.data.CsvExporter
import com.jeffcoonen.oscilla.data.DetectionMethod
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.OscillaDatabase
import com.jeffcoonen.oscilla.data.OscillaRepository
import com.jeffcoonen.oscilla.data.Watch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CsvImportExportTest {

    @Test
    fun buildAndParseCsv_roundTripsQuotedNotesAndTimestamps() {
        val watch1 = Watch(id = "w-chrono-1", brand = "DigitalLab", model = "Chrono-01")
        val watch2 = Watch(id = "w-chrono-2", brand = "DigitalLab", model = "Chrono-02")
        val m1 = Measurement(
            id = "m1",
            watchId = watch1.id,
            measuredAtEpochMs = 1_765_000_000_123L,
            watchDisplayedTime = "12:00:01",
            offsetMs = 450L,
            detectionMethod = DetectionMethod.CAMERA_AUTO.name,
            ntpSource = "time.google.com",
            ntpRttMs = 24L,
            notes = "Warm wrist, \"high\" stability\nline 2"
        )
        val m2 = Measurement(
            id = "m2",
            watchId = watch2.id,
            measuredAtEpochMs = 1_765_086_400_987L,
            watchDisplayedTime = "11:59:59",
            offsetMs = -1_120L,
            detectionMethod = DetectionMethod.MANUAL_TAP.name,
            ntpSource = "cloudflare.com",
            ntpRttMs = 19L,
            notes = null,
            isResetBaseline = true
        )

        val csv = "\uFEFF" + CsvExporter.buildCsv(listOf(watch1, watch2), listOf(m1, m2))
        val parsed = CsvExporter.parseCsv(csv).getOrThrow()

        assertEquals(0, parsed.skippedRows)
        assertEquals(2, parsed.rows.size)

        val r1 = parsed.rows[0]
        assertEquals("w-chrono-1", r1.watchId)
        assertEquals("DigitalLab", r1.brand)
        assertEquals("Chrono-01", r1.model)
        assertEquals(1_765_000_000_123L, r1.measuredAtEpochMs)
        assertEquals("12:00:01", r1.watchDisplayedTime)
        assertEquals(450L, r1.offsetMs)
        assertEquals(DetectionMethod.CAMERA_AUTO, r1.detectionMethod)
        assertEquals("time.google.com", r1.ntpSource)
        assertEquals(24L, r1.ntpRttMs)
        assertEquals("Warm wrist, \"high\" stability\nline 2", r1.notes)

        val r2 = parsed.rows[1]
        assertEquals("w-chrono-2", r2.watchId)
        assertEquals("DigitalLab", r2.brand)
        assertEquals("Chrono-02", r2.model)
        assertEquals(1_765_086_400_987L, r2.measuredAtEpochMs)
        assertEquals(-1_120L, r2.offsetMs)
        assertEquals(DetectionMethod.MANUAL_TAP, r2.detectionMethod)
        assertEquals(null, r2.notes)
        assertTrue(!r1.isResetBaseline)
        assertTrue(r2.isResetBaseline)
    }

    @Test
    fun parseCsv_rejectsEmptyOrInvalidHeadersAndSupportsNoMillisTimestamp() {
        assertTrue(CsvExporter.parseCsv("").isFailure)
        assertTrue(CsvExporter.parseCsv("foo,bar\n1,2\n").isFailure)

        val legacyCsv = """
            watch_id,brand,model,measured_at_iso_utc,watch_displayed_time,offset_ms,offset_seconds,detection_method,ntp_source,ntp_rtt_ms,notes
            ,DigitalLab,Chrono-03,2026-12-01T10:33:01Z,10:33:01,-250,-0.250,CAMERA_AUTO,time.google.com,40,
            bad_row,DigitalLab,Chrono-03,not-a-date,10:33:02,100,0.100,CAMERA_AUTO,NTP,10,
        """.trimIndent()

        val parsed = CsvExporter.parseCsv(legacyCsv).getOrThrow()
        assertEquals(1, parsed.rows.size)
        assertEquals(1, parsed.skippedRows)
        assertEquals(-250L, parsed.rows[0].offsetMs)
        assertEquals("Chrono-03", parsed.rows[0].model)
    }

    @Test
    fun repositoryImport_createsWatchesMatchesExistingAndDeduplicates() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OscillaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = OscillaRepository(db.OscillaDao())
            // Pre-existing watch with same brand+model as a CSV row that has a different watch_id
            val existingId = repo.addWatch(
                brand = "DigitalLab",
                model = "Chrono-04",
                caliberNotes = null,
                colorHex = "#1B5599",
                ratedSecPerMonth = 20.0
            ).getOrThrow()

            val csv = """
                watch_id,brand,model,measured_at_iso_utc,watch_displayed_time,offset_ms,offset_seconds,detection_method,ntp_source,ntp_rtt_ms,notes,is_reset_baseline
                old-uuid-c1,DigitalLab,Chrono-01,2026-12-01T10:00:00.000Z,10:00:00,200,0.200,CAMERA_AUTO,time.google.com,30,first,false
                old-uuid-c1,DigitalLab,Chrono-01,2026-12-08T10:00:00.000Z,10:00:02,2200,2.200,CAMERA_AUTO,time.google.com,25,second,true
                old-uuid-c4,DigitalLab,chrono-04,2026-12-02T09:00:00.000Z,09:00:00,-150,-0.150,MANUAL_TAP,cloudflare.com,20,matched by name,false
            """.trimIndent()

            val parsed = CsvExporter.parseCsv(csv).getOrThrow()
            val palette = listOf("#1B5599", "#C53929", "#1D7A56")

            val firstImport = repo.importCsvRows(parsed.rows, parsed.skippedRows, palette).getOrThrow()
            assertEquals(1, firstImport.watchesCreated) // Chrono-01 created, Chrono-04 matched existing
            assertEquals(3, firstImport.measurementsImported)
            assertEquals(0, firstImport.duplicatesSkipped)

            val watches = repo.observeWatches().first()
            assertEquals(2, watches.size)
            assertTrue(watches.any { it.id == "old-uuid-c1" && it.model == "Chrono-01" })
            assertTrue(watches.any { it.id == existingId && it.model == "Chrono-04" })

            val measurements = repo.observeMeasurements().first()
            assertEquals(3, measurements.size)
            assertEquals(2, measurements.count { it.watchId == "old-uuid-c1" })
            assertEquals(1, measurements.count { it.watchId == "old-uuid-c1" && it.isResetBaseline })
            assertEquals(1, measurements.count { it.watchId == existingId })

            // Re-importing exact same CSV should create 0 watches and skip all 3 duplicates
            val secondImport = repo.importCsvRows(parsed.rows, parsed.skippedRows, palette).getOrThrow()
            assertEquals(0, secondImport.watchesCreated)
            assertEquals(0, secondImport.measurementsImported)
            assertEquals(3, secondImport.duplicatesSkipped)
        } finally {
            db.close()
        }
    }
}
