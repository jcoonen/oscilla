package com.jeffcoonen.oscilla.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface OscillaDao {

    @Query("SELECT * FROM watches ORDER BY sortOrder ASC, createdAtMs ASC")
    fun observeWatches(): Flow<List<Watch>>

    @Query("SELECT * FROM watches ORDER BY sortOrder ASC, createdAtMs ASC")
    suspend fun getAllWatchesOnce(): List<Watch>

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM watches")
    suspend fun getMaxSortOrder(): Int

    @Query("SELECT * FROM measurements ORDER BY measuredAtEpochMs ASC")
    fun observeMeasurements(): Flow<List<Measurement>>

    @Query("SELECT * FROM measurements ORDER BY measuredAtEpochMs ASC")
    suspend fun getAllMeasurementsOnce(): List<Measurement>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWatch(watch: Watch)

    @Query(
        """
        UPDATE watches
        SET brand = :brand,
            model = :model,
            caliberNotes = :caliberNotes,
            colorHex = :colorHex,
            ratedSecPerMonth = :ratedSecPerMonth,
            updatedAtMs = :updatedAtMs
        WHERE id = :watchId
        """
    )
    suspend fun updateWatchDetails(
        watchId: String,
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?,
        updatedAtMs: Long
    )

    @Query(
        """
        UPDATE watches
        SET faceImageUpdatedAtMs = :updatedAtMs,
            updatedAtMs = :updatedAtMs
        WHERE id = :watchId
        """
    )
    suspend fun markWatchFaceUpdated(watchId: String, updatedAtMs: Long)

    @Query(
        """
        UPDATE watches
        SET sortOrder = :sortOrder,
            updatedAtMs = :updatedAtMs
        WHERE id = :watchId
        """
    )
    suspend fun updateWatchSortOrder(watchId: String, sortOrder: Int, updatedAtMs: Long)

    @Transaction
    suspend fun updateWatchOrder(orderedWatchIds: List<String>, updatedAtMs: Long) {
        orderedWatchIds.forEachIndexed { index, id ->
            updateWatchSortOrder(watchId = id, sortOrder = index, updatedAtMs = updatedAtMs)
        }
    }

    @Query("DELETE FROM watches WHERE id = :watchId")
    suspend fun deleteWatchById(watchId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMeasurement(measurement: Measurement)

    @Query(
        """
        UPDATE watches
        SET resetPendingAtMs = :resetPendingAtMs,
            updatedAtMs = :updatedAtMs
        WHERE id = :watchId
        """
    )
    suspend fun setWatchResetPending(watchId: String, resetPendingAtMs: Long?, updatedAtMs: Long)

    @Query(
        """
        UPDATE measurements
        SET isResetBaseline = :isResetBaseline
        WHERE id = :measurementId
        """
    )
    suspend fun setMeasurementResetBaseline(measurementId: String, isResetBaseline: Boolean)

    @Query("DELETE FROM measurements WHERE id = :measurementId")
    suspend fun deleteMeasurementById(measurementId: String)
}

@Database(
    entities = [Watch::class, Measurement::class],
    version = 3,
    exportSchema = false
)
abstract class OscillaDatabase : RoomDatabase() {
    abstract fun OscillaDao(): OscillaDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE watches ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE watches
                    SET sortOrder = (
                        SELECT COUNT(*) FROM watches AS w2
                        WHERE w2.createdAtMs < watches.createdAtMs
                           OR (w2.createdAtMs = watches.createdAtMs AND w2.id < watches.id)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE measurements ADD COLUMN isResetBaseline INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE watches ADD COLUMN resetPendingAtMs INTEGER")
            }
        }

        @Volatile
        private var INSTANCE: OscillaDatabase? = null

        fun getInstance(context: Context): OscillaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OscillaDatabase::class.java,
                    "oscilla_local.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                    .build().also { INSTANCE = it }
            }
        }
    }
}
