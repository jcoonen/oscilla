package com.jeffcoonen.oscilla

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.jeffcoonen.oscilla.data.HorologyAnalytics
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.OscillaDatabase
import com.jeffcoonen.oscilla.data.OscillaRepository
import com.jeffcoonen.oscilla.data.Watch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WatchResetAnalyticsTest {

    private val dayMs = 86_400_000L
    private val baseEpochMs = 1_765_000_000_000L

    private fun makeMeasurement(
        id: String,
        watchId: String,
        dayOffset: Double,
        offsetMs: Long,
        isResetBaseline: Boolean = false
    ): Measurement = Measurement(
        id = id,
        watchId = watchId,
        measuredAtEpochMs = baseEpochMs + (dayOffset * dayMs).toLong(),
        watchDisplayedTime = "12:00:00",
        offsetMs = offsetMs,
        isResetBaseline = isResetBaseline
    )

    @Test
    fun computeStats_recoversConstantDriftAcrossResetJumpViaPooledOls() {
        val watch = Watch(id = "w1", brand = "DigitalLab", model = "Chrono-01")
        // True drift rate is +0.50 s/day.
        // Run 1 (days 0..10): +10.00s -> +15.00s
        // User resets watch back near 0s (~ +0.20s due to human setting error)
        // Run 2 (days 11..21): +0.20s -> +5.20s (+0.50 s/day)
        val measurements = listOf(
            makeMeasurement("m1", "w1", 0.0, 10_000L, isResetBaseline = false),
            makeMeasurement("m2", "w1", 5.0, 12_500L, isResetBaseline = false),
            makeMeasurement("m3", "w1", 10.0, 15_000L, isResetBaseline = false),
            makeMeasurement("m4", "w1", 11.0, 200L, isResetBaseline = true),
            makeMeasurement("m5", "w1", 16.0, 2_700L, isResetBaseline = false),
            makeMeasurement("m6", "w1", 21.0, 5_200L, isResetBaseline = false)
        )

        val stats = HorologyAnalytics.computeStats(watch, measurements)
        assertEquals(2, stats.runCount)
        assertNotNull(stats.driftSecPerDay)
        assertEquals(0.50, stats.driftSecPerDay!!, 1e-4)
        assertNotNull(stats.currentRunDriftSecPerDay)
        assertEquals(0.50, stats.currentRunDriftSecPerDay!!, 1e-4)
    }

    @Test
    fun computeStats_singlePostResetReadingPreservesPriorRunRate() {
        val watch = Watch(id = "w1", brand = "DigitalLab", model = "Chrono-01")
        // Run 1 establishes +0.40 s/day; Run 2 currently has only the reset baseline point.
        val measurements = listOf(
            makeMeasurement("m1", "w1", 0.0, 4_000L),
            makeMeasurement("m2", "w1", 10.0, 8_000L),
            makeMeasurement("m3", "w1", 12.0, -100L, isResetBaseline = true)
        )

        val stats = HorologyAnalytics.computeStats(watch, measurements)
        assertEquals(2, stats.runCount)
        assertEquals(0.40, stats.driftSecPerDay!!, 1e-4)
        assertNull(stats.currentRunDriftSecPerDay)
        assertEquals("m3", stats.latestMeasurement?.id)
    }

    @Test
    fun computeStats_weightsPooledSlopeByRunTimeVariance() {
        val watch = Watch(id = "w1", brand = "DigitalLab", model = "Chrono-01")
        // Run 1: days [0, 10], offsets [0, +5.0s] -> Sxx = 50, Sxy = 25 (slope 0.50)
        // Run 2: days [11, 12], offsets [0, +1.0s] -> Sxx = 0.5, Sxy = 0.5 (slope 1.00)
        // Pooled slope = (25 + 0.5) / (50 + 0.5) = 25.5 / 50.5 = 0.504950495...
        val measurements = listOf(
            makeMeasurement("m1", "w1", 0.0, 0L),
            makeMeasurement("m2", "w1", 10.0, 5_000L),
            makeMeasurement("m3", "w1", 11.0, 0L, isResetBaseline = true),
            makeMeasurement("m4", "w1", 12.0, 1_000L)
        )

        val stats = HorologyAnalytics.computeStats(watch, measurements)
        assertEquals(25.5 / 50.5, stats.driftSecPerDay!!, 1e-4)
        assertEquals(1.00, stats.currentRunDriftSecPerDay!!, 1e-4)
    }

    @Test
    fun repositoryResetWorkflow_persistsFlagsAndClearsPendingOnNextMeasurement() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OscillaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = OscillaRepository(db.OscillaDao())
            val watchId = repo.addWatch("DigitalLab", "Chrono-01", null, "#1B5599", 20.0).getOrThrow()

            val m1Id = repo.addMeasurement(
                watchId = watchId,
                measuredAtEpochMs = baseEpochMs,
                watchDisplayedTime = "12:00:00",
                offsetMs = 5_000L,
                detectionMethod = com.jeffcoonen.oscilla.data.DetectionMethod.CAMERA_AUTO,
                ntpSource = "time.google.com",
                ntpRttMs = 20L,
                notes = null
            ).getOrThrow()

            repo.setWatchResetPending(watchId, baseEpochMs + 1000L).getOrThrow()
            val pendingWatch = repo.observeWatches().first().single { it.id == watchId }
            assertNotNull(pendingWatch.resetPendingAtMs)

            val m2Id = repo.addMeasurement(
                watchId = watchId,
                measuredAtEpochMs = baseEpochMs + dayMs,
                watchDisplayedTime = "12:00:00",
                offsetMs = 100L,
                detectionMethod = com.jeffcoonen.oscilla.data.DetectionMethod.CAMERA_AUTO,
                ntpSource = "time.google.com",
                ntpRttMs = 18L,
                notes = null,
                isResetBaseline = true
            ).getOrThrow()

            val clearedWatch = repo.observeWatches().first().single { it.id == watchId }
            assertNull(clearedWatch.resetPendingAtMs)

            val storedMeasurements = repo.observeMeasurements().first()
            assertFalse(storedMeasurements.single { it.id == m1Id }.isResetBaseline)
            assertTrue(storedMeasurements.single { it.id == m2Id }.isResetBaseline)

            repo.setMeasurementResetBaseline(m2Id, false).getOrThrow()
            assertFalse(repo.observeMeasurements().first().single { it.id == m2Id }.isResetBaseline)
        } finally {
            db.close()
        }
    }

    @Test
    fun databaseMigration2To3_preservesExistingDataWithDefaultResetFlags() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "test_migration_2_3.db")
        if (dbFile.exists()) dbFile.delete()

        try {
            val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            sqlite.execSQL(
                """
                CREATE TABLE watches (
                    id TEXT NOT NULL PRIMARY KEY,
                    brand TEXT NOT NULL,
                    model TEXT NOT NULL,
                    caliberNotes TEXT,
                    colorHex TEXT NOT NULL,
                    ratedSecPerMonth REAL,
                    faceImageUpdatedAtMs INTEGER NOT NULL,
                    sortOrder INTEGER NOT NULL,
                    createdAtMs INTEGER NOT NULL,
                    updatedAtMs INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE measurements (
                    id TEXT NOT NULL PRIMARY KEY,
                    watchId TEXT NOT NULL,
                    measuredAtEpochMs INTEGER NOT NULL,
                    watchDisplayedTime TEXT NOT NULL,
                    offsetMs INTEGER NOT NULL,
                    detectionMethod TEXT NOT NULL,
                    ntpSource TEXT NOT NULL,
                    ntpRttMs INTEGER NOT NULL,
                    notes TEXT,
                    createdAtMs INTEGER NOT NULL,
                    FOREIGN KEY(watchId) REFERENCES watches(id) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sqlite.execSQL("CREATE INDEX index_measurements_watchId ON measurements(watchId)")
            sqlite.execSQL("CREATE INDEX index_measurements_measuredAtEpochMs ON measurements(measuredAtEpochMs)")
            sqlite.execSQL("INSERT INTO watches VALUES ('w1', 'DigitalLab', 'Chrono-01', NULL, '#1B5599', 20.0, 0, 0, 1000, 1000)")
            sqlite.execSQL("INSERT INTO measurements VALUES ('m1', 'w1', 1765000000000, '12:00:00', 350, 'CAMERA_AUTO', 'time.google.com', 20, NULL, 1000)")
            sqlite.version = 2
            sqlite.close()

            val migratedDb = Room.databaseBuilder(context, OscillaDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
                .addMigrations(OscillaDatabase.MIGRATION_1_2, OscillaDatabase.MIGRATION_2_3)
                .allowMainThreadQueries()
                .build()
            try {
                val watches = migratedDb.OscillaDao().getAllWatchesOnce()
                val measurements = migratedDb.OscillaDao().getAllMeasurementsOnce()
                assertEquals(1, watches.size)
                assertNull(watches[0].resetPendingAtMs)
                assertEquals(1, measurements.size)
                assertFalse(measurements[0].isResetBaseline)
            } finally {
                migratedDb.close()
            }
        } finally {
            if (dbFile.exists()) dbFile.delete()
        }
    }
}
