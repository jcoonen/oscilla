package com.jeffcoonen.oscilla

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.jeffcoonen.oscilla.data.OscillaDatabase
import com.jeffcoonen.oscilla.data.OscillaRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WatchReorderTest {

    @Test
    fun repositoryReorder_persistsCustomOrderAndAppendsNewWatches() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OscillaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = OscillaRepository(db.OscillaDao())
            val id1 = repo.addWatch("DigitalLab", "Chrono-01", null, "#1B5599", 30.0).getOrThrow()
            val id2 = repo.addWatch("DigitalLab", "Chrono-02", null, "#C53929", 30.0).getOrThrow()
            val id3 = repo.addWatch("DigitalLab", "Chrono-03", null, "#1D7A56", 25.0).getOrThrow()

            assertEquals(listOf(id1, id2, id3), repo.observeWatches().first().map { it.id })

            // Reorder to [id3, id1, id2]
            repo.reorderWatches(listOf(id3, id1, id2)).getOrThrow()
            assertEquals(listOf(id3, id1, id2), repo.observeWatches().first().map { it.id })
            assertEquals(listOf(0, 1, 2), db.OscillaDao().getAllWatchesOnce().map { it.sortOrder })

            // Adding a new watch appends to bottom (sortOrder = 3)
            val id4 = repo.addWatch("DigitalLab", "Chrono-04", null, "#9A5F16", 20.0).getOrThrow()
            assertEquals(listOf(id3, id1, id2, id4), repo.observeWatches().first().map { it.id })
        } finally {
            db.close()
        }
    }

    @Test
    fun databaseMigration1To2_preservesExistingWatchesAndInitializesSortOrder() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "test_migration_1_2.db")
        if (dbFile.exists()) dbFile.delete()

        try {
            // Create genuine Room v1 schema without sortOrder column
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
            sqlite.execSQL("INSERT INTO watches VALUES ('w-old', 'DigitalLab', 'Steel-01', NULL, '#1B5599', 30.0, 0, 1000, 1000)")
            sqlite.execSQL("INSERT INTO watches VALUES ('w-new', 'DigitalLab', 'Chrono-01', NULL, '#C53929', 30.0, 0, 2000, 2000)")
            sqlite.execSQL("INSERT INTO watches VALUES ('w-mid', 'DigitalLab', 'Chrono-02', NULL, '#1D7A56', 30.0, 0, 1500, 1500)")
            sqlite.version = 1
            sqlite.close()

            val migratedDb = Room.databaseBuilder(context, OscillaDatabase::class.java, dbFile.absolutePath)
                .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
                .addMigrations(OscillaDatabase.MIGRATION_1_2, OscillaDatabase.MIGRATION_2_3)
                .allowMainThreadQueries()
                .build()
            try {
                val loaded = migratedDb.OscillaDao().getAllWatchesOnce()
                assertEquals(listOf("w-old", "w-mid", "w-new"), loaded.map { it.id })
                assertEquals(listOf(0, 1, 2), loaded.map { it.sortOrder })
            } finally {
                migratedDb.close()
            }
        } finally {
            if (dbFile.exists()) dbFile.delete()
        }
    }
}
