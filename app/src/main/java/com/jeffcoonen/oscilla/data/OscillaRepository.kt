package com.jeffcoonen.oscilla.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import java.util.UUID

private val COLOR_HEX_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

class OscillaRepository(
    private val dao: OscillaDao
) {
    fun observeWatches(): Flow<List<Watch>> = dao.observeWatches()

    fun observeMeasurements(): Flow<List<Measurement>> = dao.observeMeasurements()

    suspend fun addWatch(
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?
    ): Result<String> {
        return try {
            val cleanBrand = brand.trim().take(60)
            val cleanModel = model.trim().take(80)
            require(cleanBrand.isNotEmpty()) { "Brand is required." }
            require(cleanModel.isNotEmpty()) { "Model is required." }
            val safeColor = if (COLOR_HEX_REGEX.matches(colorHex)) colorHex else "#28516E"
            val cleanNotes = caliberNotes?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
            val safeRated = ratedSecPerMonth?.takeIf { it in 0.0..300.0 }
            val now = System.currentTimeMillis()
            val id = UUID.randomUUID().toString()
            val nextSortOrder = dao.getMaxSortOrder() + 1

            dao.insertWatch(
                Watch(
                    id = id,
                    brand = cleanBrand,
                    model = cleanModel,
                    caliberNotes = cleanNotes,
                    colorHex = safeColor,
                    ratedSecPerMonth = safeRated,
                    faceImageUpdatedAtMs = 0L,
                    sortOrder = nextSortOrder,
                    createdAtMs = now,
                    updatedAtMs = now
                )
            )
            Result.success(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateWatch(
        watchId: String,
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?
    ): Result<Unit> {
        return try {
            require(watchId.isNotBlank()) { "Watch ID must not be blank." }
            val cleanBrand = brand.trim().take(60)
            val cleanModel = model.trim().take(80)
            require(cleanBrand.isNotEmpty()) { "Brand is required." }
            require(cleanModel.isNotEmpty()) { "Model is required." }
            val safeColor = if (COLOR_HEX_REGEX.matches(colorHex)) colorHex else "#28516E"
            val cleanNotes = caliberNotes?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
            val safeRated = ratedSecPerMonth?.takeIf { it in 0.0..300.0 }

            dao.updateWatchDetails(
                watchId = watchId,
                brand = cleanBrand,
                model = cleanModel,
                caliberNotes = cleanNotes,
                colorHex = safeColor,
                ratedSecPerMonth = safeRated,
                updatedAtMs = System.currentTimeMillis()
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markWatchFaceUpdated(watchId: String): Result<Unit> {
        return try {
            require(watchId.isNotBlank()) { "Watch ID must not be blank." }
            dao.markWatchFaceUpdated(watchId, System.currentTimeMillis())
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteWatch(watchId: String): Result<Unit> {
        return try {
            require(watchId.isNotBlank()) { "Watch ID must not be blank." }
            dao.deleteWatchById(watchId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun addMeasurement(
        watchId: String,
        measuredAtEpochMs: Long,
        watchDisplayedTime: String,
        offsetMs: Long,
        detectionMethod: DetectionMethod,
        ntpSource: String,
        ntpRttMs: Long,
        notes: String?,
        isResetBaseline: Boolean = false
    ): Result<String> {
        return try {
            require(watchId.isNotBlank()) { "Watch must be selected." }
            require(measuredAtEpochMs > 0L) { "Invalid measurement timestamp." }
            val cleanDisplay = watchDisplayedTime.trim().take(32)
            require(cleanDisplay.isNotEmpty()) { "Watch displayed time is required." }
            val clampedOffset = offsetMs.coerceIn(-43_200_000L, 43_200_000L)
            val cleanSource = ntpSource.trim().ifEmpty { "NTP" }.take(80)
            val safeRtt = ntpRttMs.coerceIn(0L, 60_000L)
            val cleanNotes = notes?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()

            dao.insertMeasurement(
                Measurement(
                    id = id,
                    watchId = watchId,
                    measuredAtEpochMs = measuredAtEpochMs,
                    watchDisplayedTime = cleanDisplay,
                    offsetMs = clampedOffset,
                    detectionMethod = detectionMethod.name,
                    ntpSource = cleanSource,
                    ntpRttMs = safeRtt,
                    notes = cleanNotes,
                    isResetBaseline = isResetBaseline,
                    createdAtMs = now
                )
            )
            dao.setWatchResetPending(watchId = watchId, resetPendingAtMs = null, updatedAtMs = now)
            Result.success(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setWatchResetPending(watchId: String, resetPendingAtMs: Long?): Result<Unit> {
        return try {
            require(watchId.isNotBlank()) { "Watch ID must not be blank." }
            dao.setWatchResetPending(
                watchId = watchId,
                resetPendingAtMs = resetPendingAtMs,
                updatedAtMs = System.currentTimeMillis()
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setMeasurementResetBaseline(measurementId: String, isResetBaseline: Boolean): Result<Unit> {
        return try {
            require(measurementId.isNotBlank()) { "Measurement ID must not be blank." }
            dao.setMeasurementResetBaseline(
                measurementId = measurementId,
                isResetBaseline = isResetBaseline
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteMeasurement(measurementId: String): Result<Unit> {
        return try {
            require(measurementId.isNotBlank()) { "Measurement ID must not be blank." }
            dao.deleteMeasurementById(measurementId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importCsvRows(
        rows: List<CsvMeasurementRow>,
        invalidRowsSkipped: Int,
        colorPalette: List<String>
    ): Result<CsvImportSummary> {
        return try {
            val existingWatches = dao.getAllWatchesOnce().toMutableList()
            val existingMeasurements = dao.getAllMeasurementsOnce()

            val watchById = existingWatches.associateBy { it.id }.toMutableMap()
            val watchByNameKey = existingWatches.associateBy {
                "${it.brand.trim().lowercase()}|${it.model.trim().lowercase()}"
            }.toMutableMap()

            val existingKeys = existingMeasurements.mapTo(HashSet()) { m ->
                Triple(m.watchId, m.measuredAtEpochMs, m.offsetMs)
            }

            val palette = colorPalette.ifEmpty { listOf("#1B5599") }
            val baseNow = System.currentTimeMillis()
            var nextSortOrder = dao.getMaxSortOrder() + 1
            var watchesCreated = 0
            var measurementsImported = 0
            var duplicatesSkipped = 0

            for (row in rows) {
                val brand = row.brand.trim().take(60).ifEmpty { "Watch" }
                val model = row.model.trim().take(80).ifEmpty {
                    row.watchId.take(12).ifEmpty { "Imported" }
                }
                val nameKey = "${brand.lowercase()}|${model.lowercase()}"

                val resolvedWatch = (row.watchId.takeIf { it.isNotBlank() }?.let { watchById[it] })
                    ?: watchByNameKey[nameKey]
                    ?: run {
                        val newId = row.watchId
                            .takeIf { it.isNotBlank() && it !in watchById }
                            ?: UUID.randomUUID().toString()
                        val colorHex = palette[(existingWatches.size + watchesCreated) % palette.size]
                        val createdAt = baseNow + watchesCreated.toLong()
                        val created = Watch(
                            id = newId,
                            brand = brand,
                            model = model,
                            caliberNotes = null,
                            colorHex = if (COLOR_HEX_REGEX.matches(colorHex)) colorHex else "#1B5599",
                            ratedSecPerMonth = null,
                            faceImageUpdatedAtMs = 0L,
                            sortOrder = nextSortOrder++,
                            createdAtMs = createdAt,
                            updatedAtMs = createdAt
                        )
                        dao.insertWatch(created)
                        watchById[created.id] = created
                        watchByNameKey[nameKey] = created
                        watchesCreated++
                        created
                    }

                val dedupKey = Triple(resolvedWatch.id, row.measuredAtEpochMs, row.offsetMs)
                if (!existingKeys.add(dedupKey)) {
                    duplicatesSkipped++
                    continue
                }

                dao.insertMeasurement(
                    Measurement(
                        id = UUID.randomUUID().toString(),
                        watchId = resolvedWatch.id,
                        measuredAtEpochMs = row.measuredAtEpochMs,
                        watchDisplayedTime = row.watchDisplayedTime.trim().take(32),
                        offsetMs = row.offsetMs.coerceIn(-43_200_000L, 43_200_000L),
                        detectionMethod = row.detectionMethod.name,
                        ntpSource = row.ntpSource.trim().ifEmpty { "NTP" }.take(80),
                        ntpRttMs = row.ntpRttMs.coerceIn(0L, 60_000L),
                        notes = row.notes?.trim()?.takeIf { it.isNotEmpty() }?.take(200),
                        isResetBaseline = row.isResetBaseline,
                        createdAtMs = System.currentTimeMillis()
                    )
                )
                measurementsImported++
            }

            Result.success(
                CsvImportSummary(
                    watchesCreated = watchesCreated,
                    measurementsImported = measurementsImported,
                    duplicatesSkipped = duplicatesSkipped,
                    invalidRowsSkipped = invalidRowsSkipped
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun reorderWatches(orderedWatchIds: List<String>): Result<Unit> {
        return try {
            if (orderedWatchIds.isNotEmpty()) {
                dao.updateWatchOrder(orderedWatchIds, System.currentTimeMillis())
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
