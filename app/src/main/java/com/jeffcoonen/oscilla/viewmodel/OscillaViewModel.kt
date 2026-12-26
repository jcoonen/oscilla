package com.jeffcoonen.oscilla.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jeffcoonen.oscilla.camera.AutomaticTickCapture
import com.jeffcoonen.oscilla.data.AtomicSyncSnapshot
import com.jeffcoonen.oscilla.data.AtomicTimeProvider
import com.jeffcoonen.oscilla.data.ChartTimeRange
import com.jeffcoonen.oscilla.data.CsvExporter
import com.jeffcoonen.oscilla.data.CsvImportSummary
import com.jeffcoonen.oscilla.data.DetectionMethod
import com.jeffcoonen.oscilla.data.HorologyAnalytics
import com.jeffcoonen.oscilla.data.HorologyFormatter
import com.jeffcoonen.oscilla.data.Measurement
import com.jeffcoonen.oscilla.data.OscillaDatabase
import com.jeffcoonen.oscilla.data.OscillaRepository
import com.jeffcoonen.oscilla.data.ThemeMode
import com.jeffcoonen.oscilla.data.ThemePreferences
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.data.WatchCapturePreferences
import com.jeffcoonen.oscilla.data.WatchCaptureSettings
import com.jeffcoonen.oscilla.data.WatchDriftStats
import com.jeffcoonen.oscilla.data.WatchImageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

private const val TAG = "OscillaVM"
private const val STOP_TIMEOUT_MILLIS = 5000L

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

sealed interface FacePhotoStatus {
    data object Idle : FacePhotoStatus
    data object Fetching : FacePhotoStatus
    data class Error(val message: String) : FacePhotoStatus
}

data class PendingMeasurementDraft(
    val watchId: String,
    val atomicEpochMs: Long,
    val watchHours: Int,
    val watchMinutes: Int,
    val watchSeconds: Int,
    val hasCompleteTime: Boolean = true,
    val cadenceVerifiedMatch: Boolean = false,
    val detectionMethod: DetectionMethod,
    val ntpSource: String,
    val ntpRttMs: Long,
    val rawCropBitmap: Bitmap? = null,
    val binaryDebugBitmap: Bitmap? = null,
    val digitsAutoDetected: Boolean = false,
    val rawDigitsDetected: String = "",
    val digitConfidence: Float = 0f,
    val ocrSource: String = "OCR",
    val statusMessage: String = "",
    val notes: String = "",
    val isResetBaseline: Boolean = false
) {
    val watchDisplayedTime: String
        get() = String.format(Locale.US, "%02d:%02d:%02d", watchHours, watchMinutes, watchSeconds)

    val offsetMs: Long
        get() = computeWatchOffsetMs(atomicEpochMs, watchHours, watchMinutes, watchSeconds)
}

data class LastAutoSavedBanner(
    val watchName: String,
    val watchDisplayedTime: String,
    val offsetMs: Long,
    val ocrSource: String,
    val capturedAtMs: Long
)

/**
 * Computes exact signed offset in milliseconds (watchDisplayedTime - atomicEpochMs),
 * resolving midnight day-boundary wraparound within [-12h, +12h].
 */
fun computeWatchOffsetMs(
    atomicEpochMs: Long,
    watchHours: Int,
    watchMinutes: Int,
    watchSeconds: Int
): Long {
    val cal = Calendar.getInstance().apply {
        timeInMillis = atomicEpochMs
        set(Calendar.HOUR_OF_DAY, watchHours.coerceIn(0, 23))
        set(Calendar.MINUTE, watchMinutes.coerceIn(0, 59))
        set(Calendar.SECOND, watchSeconds.coerceIn(0, 59))
        set(Calendar.MILLISECOND, 0)
    }
    var diff = cal.timeInMillis - atomicEpochMs
    val halfDay = 12L * 3600L * 1000L
    val fullDay = 24L * 3600L * 1000L
    if (diff > halfDay) diff -= fullDay
    if (diff < -halfDay) diff += fullDay
    return diff
}

class OscillaViewModel(
    private val repository: OscillaRepository,
    private val atomicTimeProvider: AtomicTimeProvider,
    val watchImageStore: WatchImageStore,
    private val themePreferences: ThemePreferences? = null,
    private val capturePreferences: WatchCapturePreferences? = null
) : ViewModel() {

    val watchesState: StateFlow<UiState<List<Watch>>> = repository.observeWatches()
        .map<List<Watch>, UiState<List<Watch>>> { UiState.Success(it) }
        .catch { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "Error observing local watches", error)
            emit(UiState.Error(error.message ?: "Failed to load watches."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    val measurementsState: StateFlow<UiState<List<Measurement>>> = repository.observeMeasurements()
        .map<List<Measurement>, UiState<List<Measurement>>> { UiState.Success(it) }
        .catch { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "Error observing local measurements", error)
            emit(UiState.Error(error.message ?: "Failed to load measurements."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading
        )

    private val _atomicSync = MutableStateFlow(AtomicSyncSnapshot.unsyncedDeviceFallback())
    val atomicSync: StateFlow<AtomicSyncSnapshot> = _atomicSync.asStateFlow()

    private val _isSyncingTime = MutableStateFlow(false)
    val isSyncingTime: StateFlow<Boolean> = _isSyncingTime.asStateFlow()

    val liveAtomicEpochMs: StateFlow<Long> = combine(
        _atomicSync,
        flow {
            while (true) {
                emit(Unit)
                delay(33L)
            }
        }
    ) { sync, _ ->
        sync.toAtomicEpochMs(SystemClock.elapsedRealtime())
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = System.currentTimeMillis()
    )

    /** Coarse 15-second-bucketed timestamp so relative "Measured Xm ago" labels do not wake the 30 Hz clock ticker. */
    val relativeNowEpochMs: StateFlow<Long> = combine(
        _atomicSync,
        flow {
            while (true) {
                emit(Unit)
                delay(15_000L)
            }
        }
    ) { sync, _ ->
        (sync.toAtomicEpochMs(SystemClock.elapsedRealtime()) / 15_000L) * 15_000L
    }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = (System.currentTimeMillis() / 15_000L) * 15_000L
        )

    private val _selectedMeasureWatchId = MutableStateFlow<String?>(null)
    val selectedMeasureWatchId: StateFlow<String?> = _selectedMeasureWatchId.asStateFlow()

    private val _lastAutoSaved = MutableStateFlow<LastAutoSavedBanner?>(null)
    val lastAutoSaved: StateFlow<LastAutoSavedBanner?> = _lastAutoSaved.asStateFlow()

    private val _hiddenChartWatchIds = MutableStateFlow<Set<String>>(emptySet())
    val hiddenChartWatchIds: StateFlow<Set<String>> = _hiddenChartWatchIds.asStateFlow()

    private val _chartTimeRange = MutableStateFlow(ChartTimeRange.DAYS_30)
    val chartTimeRange: StateFlow<ChartTimeRange> = _chartTimeRange.asStateFlow()

    private val _pendingDraft = MutableStateFlow<PendingMeasurementDraft?>(null)
    val pendingDraft: StateFlow<PendingMeasurementDraft?> = _pendingDraft.asStateFlow()

    private val _facePhotoStatuses = MutableStateFlow<Map<String, FacePhotoStatus>>(emptyMap())
    val facePhotoStatuses: StateFlow<Map<String, FacePhotoStatus>> = _facePhotoStatuses.asStateFlow()

    private val _faceImageCacheVersion = MutableStateFlow(0)
    val faceImageCacheVersion: StateFlow<Int> = _faceImageCacheVersion.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _isSavingMutation = MutableStateFlow(false)
    val isSavingMutation: StateFlow<Boolean> = _isSavingMutation.asStateFlow()

    private val _themeMode = MutableStateFlow(themePreferences?.getThemeMode() ?: ThemeMode.SYSTEM)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private var lastAtomicSyncElapsedMs: Long = 0L

    val watchDriftStats: StateFlow<List<WatchDriftStats>> = combine(
        watchesState,
        measurementsState
    ) { wState, mState ->
        val watches = (wState as? UiState.Success)?.data.orEmpty()
        val measurements = (mState as? UiState.Success)?.data.orEmpty()
        val byWatch = measurements.groupBy { it.watchId }
        watches.map { watch ->
            HorologyAnalytics.computeStats(watch, byWatch[watch.id].orEmpty())
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList()
    )

    init {
        syncAtomicTime()
        observeDefaultWatchSelection()
    }

    private fun observeDefaultWatchSelection() {
        viewModelScope.launch {
            watchesState.collect { state ->
                if (state is UiState.Success) {
                    val watches = state.data
                    val current = _selectedMeasureWatchId.value
                    if (watches.isEmpty()) {
                        _selectedMeasureWatchId.value = null
                    } else if (current == null || watches.none { it.id == current }) {
                        _selectedMeasureWatchId.value = watches.first().id
                    }
                }
            }
        }
    }

    fun syncAtomicTime() {
        if (_isSyncingTime.value) return
        viewModelScope.launch {
            _isSyncingTime.value = true
            try {
                val snapshot = atomicTimeProvider.syncAtomicTime()
                _atomicSync.value = snapshot
                if (snapshot.synced) {
                    lastAtomicSyncElapsedMs = SystemClock.elapsedRealtime()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Atomic sync error", e)
            } finally {
                _isSyncingTime.value = false
            }
        }
    }

    fun syncAtomicTimeIfStale(maxAgeMs: Long = 15L * 60L * 1000L) {
        val sync = _atomicSync.value
        val ageMs = SystemClock.elapsedRealtime() - lastAtomicSyncElapsedMs
        if (!sync.synced || ageMs > maxAgeMs) {
            syncAtomicTime()
        }
    }

    fun selectMeasureWatch(watchId: String) {
        _selectedMeasureWatchId.value = watchId
    }

    fun toggleWatchOnChart(watchId: String) {
        _hiddenChartWatchIds.update { current ->
            if (watchId in current) current - watchId else current + watchId
        }
    }

    fun setChartTimeRange(range: ChartTimeRange) {
        _chartTimeRange.value = range
    }

    fun setThemeMode(mode: ThemeMode) {
        themePreferences?.setThemeMode(mode)
        _themeMode.value = mode
    }

    fun getWatchCaptureSettings(watchId: String?): WatchCaptureSettings {
        if (watchId.isNullOrBlank()) return WatchCaptureSettings.DEFAULT
        return capturePreferences?.getSettings(watchId) ?: WatchCaptureSettings.DEFAULT
    }

    fun saveWatchCaptureSettings(watchId: String?, settings: WatchCaptureSettings) {
        if (watchId.isNullOrBlank()) return
        capturePreferences?.setSettings(watchId, settings)
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    /**
     * Called automatically by Camera2WatchController the exact millisecond a second transition
     * is detected and analyzed on-device. Always opens the confirmation dialog so the user can
     * visually verify the watch crop before saving.
     */
    fun onAutomaticCamera2Capture(
        capture: AutomaticTickCapture,
        onResumeCamera: () -> Unit
    ) {
        val watchId = _selectedMeasureWatchId.value ?: run {
            _snackbarMessage.value = "Add and select a watch before measuring."
            onResumeCamera()
            return
        }
        val cv = capture.readerResult
        val hasTimingLock = capture.ticksLocked >= 3
        val hasFullOcr = cv.detected && cv.confidence >= com.jeffcoonen.oscilla.camera.Camera2WatchController.FINAL_OCR_MIN_CONF
        val hasPartialDigits = cv.highConfidenceDigitCount >= com.jeffcoonen.oscilla.camera.Camera2WatchController.FINAL_PARTIAL_MIN_HIGH_CONF_DIGITS
        if (!hasTimingLock && !hasFullOcr && !hasPartialDigits) {
            com.jeffcoonen.oscilla.camera.OpticalDiagnosticsLog.record(
                "VM",
                "Rejected capture with no timing lock or watch digits (ticks=${capture.ticksLocked}, detected=${cv.detected}, hiConf=${cv.highConfidenceDigitCount})"
            )
            onResumeCamera()
            return
        }

        val sync = _atomicSync.value
        val atomicEpochMs = sync.toAtomicEpochMs(capture.elapsedRealtimeMs)
        val projectedSec = capture.projectedTick2Sec

        val resolvedMmSs: Pair<Int, Int>?
        val statusMsg: String
        when {
            hasFullOcr && (capture.sequenceVerified || capture.cadenceVerifiedMatch) -> {
                resolvedMmSs = cv.minutes to cv.seconds
                statusMsg = "Time read automatically — check it matches the photo"
            }
            hasFullOcr -> {
                resolvedMmSs = cv.minutes to cv.seconds
                statusMsg = "Check the digits below against the photo"
            }
            projectedSec != null -> {
                val pMin = projectedSec / 60
                val pSec = projectedSec % 60
                resolvedMmSs = pMin to pSec
                statusMsg = "Check the digits below against the photo"
            }
            else -> {
                resolvedMmSs = null
                statusMsg = "Enter the minutes and seconds shown in the photo"
            }
        }

        val atomicCal = Calendar.getInstance().apply { timeInMillis = atomicEpochMs }
        val watchH = if (resolvedMmSs != null) {
            com.jeffcoonen.oscilla.camera.WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(
                minutes = resolvedMmSs.first,
                seconds = resolvedMmSs.second,
                referenceEpochMs = atomicEpochMs
            )
        } else {
            atomicCal.get(Calendar.HOUR_OF_DAY)
        }
        val watchM = resolvedMmSs?.first ?: 0
        val watchS = resolvedMmSs?.second ?: 0

        val activeWatch = (watchesState.value as? UiState.Success)
            ?.data?.firstOrNull { it.id == watchId }

        _pendingDraft.value = PendingMeasurementDraft(
            watchId = watchId,
            atomicEpochMs = atomicEpochMs,
            watchHours = watchH,
            watchMinutes = watchM,
            watchSeconds = watchS,
            hasCompleteTime = resolvedMmSs != null,
            cadenceVerifiedMatch = capture.cadenceVerifiedMatch,
            detectionMethod = DetectionMethod.CAMERA_AUTO,
            ntpSource = sync.source,
            ntpRttMs = sync.rttMs,
            rawCropBitmap = cv.rawCropBitmap,
            binaryDebugBitmap = cv.binaryDebugBitmap,
            digitsAutoDetected = resolvedMmSs != null,
            rawDigitsDetected = cv.rawDigits,
            digitConfidence = cv.confidence,
            ocrSource = cv.ocrSource,
            statusMessage = statusMsg,
            isResetBaseline = activeWatch?.resetPendingAtMs != null
        )
    }

    fun setDraftMinuteSecond(minutes: Int, seconds: Int) {
        val m = minutes.coerceIn(0, 59)
        val s = seconds.coerceIn(0, 59)
        _pendingDraft.update { draft ->
            if (draft == null) return@update null
            val resolvedHour = com.jeffcoonen.oscilla.camera.WatchDigitOcrEngine.resolveNearestHourForMinuteSecond(
                minutes = m,
                seconds = s,
                referenceEpochMs = draft.atomicEpochMs
            )
            draft.copy(
                watchHours = resolvedHour,
                watchMinutes = m,
                watchSeconds = s,
                hasCompleteTime = true
            )
        }
    }

    fun clearDraftTime() {
        _pendingDraft.update { draft ->
            draft?.copy(hasCompleteTime = false)
        }
    }

    fun adjustDraftHours(deltaHours: Int) {
        _pendingDraft.update { draft ->
            if (draft == null) return@update null
            val nextH = ((draft.watchHours + deltaHours) % 24 + 24) % 24
            draft.copy(watchHours = nextH)
        }
    }

    fun adjustDraftSeconds(deltaSec: Int) {
        _pendingDraft.update { draft ->
            if (draft == null || !draft.hasCompleteTime) return@update draft
            val totalSec = ((draft.watchHours * 3600 + draft.watchMinutes * 60 + draft.watchSeconds + deltaSec) % 86400 + 86400) % 86400
            draft.copy(
                watchHours = totalSec / 3600,
                watchMinutes = (totalSec % 3600) / 60,
                watchSeconds = totalSec % 60
            )
        }
    }

    fun updateDraftNotes(notes: String) {
        _pendingDraft.update { it?.copy(notes = notes.take(200)) }
    }

    fun setDraftResetBaseline(isReset: Boolean) {
        _pendingDraft.update { it?.copy(isResetBaseline = isReset) }
    }

    fun dismissDraft() {
        _pendingDraft.value = null
    }

    fun savePendingMeasurement(onSaved: () -> Unit = {}) {
        val draft = _pendingDraft.value ?: return
        if (!draft.hasCompleteTime || _isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.addMeasurement(
                    watchId = draft.watchId,
                    measuredAtEpochMs = draft.atomicEpochMs,
                    watchDisplayedTime = draft.watchDisplayedTime,
                    offsetMs = draft.offsetMs,
                    detectionMethod = draft.detectionMethod,
                    ntpSource = draft.ntpSource,
                    ntpRttMs = draft.ntpRttMs,
                    notes = draft.notes,
                    isResetBaseline = draft.isResetBaseline
                )
                res.onSuccess {
                    val watchName = (watchesState.value as? UiState.Success)
                        ?.data?.firstOrNull { it.id == draft.watchId }?.displayName ?: "Watch"
                    _lastAutoSaved.value = LastAutoSavedBanner(
                        watchName = watchName,
                        watchDisplayedTime = draft.watchDisplayedTime,
                        offsetMs = draft.offsetMs,
                        ocrSource = draft.ocrSource,
                        capturedAtMs = System.currentTimeMillis()
                    )
                    val formattedOffset = HorologyFormatter.formatOffsetSeconds(draft.offsetMs)
                    _snackbarMessage.value = if (draft.isResetBaseline) {
                        "Saved post-reset baseline ($formattedOffset)"
                    } else {
                        "Saved $formattedOffset measurement"
                    }
                    onSaved()
                    _pendingDraft.value = null
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to save measurement."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun markWatchReset(watchId: String) {
        if (_isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.setWatchResetPending(watchId, System.currentTimeMillis())
                res.onSuccess {
                    _snackbarMessage.value = "Watch marked as reset — next measurement starts a new run"
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to mark watch reset."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun clearWatchResetPending(watchId: String) {
        if (_isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.setWatchResetPending(watchId, null)
                res.onSuccess {
                    _snackbarMessage.value = "Pending watch reset cleared"
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to clear pending reset."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun toggleMeasurementResetBaseline(measurement: Measurement) {
        if (_isSavingMutation.value) return
        val next = !measurement.isResetBaseline
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.setMeasurementResetBaseline(measurement.id, next)
                res.onSuccess {
                    _snackbarMessage.value = if (next) {
                        "Marked reading as post-reset baseline"
                    } else {
                        "Removed post-reset baseline marker"
                    }
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to update reading."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun deleteMeasurement(measurementId: String) {
        viewModelScope.launch {
            val res = repository.deleteMeasurement(measurementId)
            res.onSuccess {
                _snackbarMessage.value = "Measurement deleted"
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Failed to delete measurement."
            }
        }
    }

    fun importCsvText(
        csvContent: String,
        colorPalette: List<String>,
        onFinished: (CsvImportSummary) -> Unit = {}
    ) {
        if (_isSavingMutation.value) return
        val parsed = CsvExporter.parseCsv(csvContent).getOrElse { err ->
            _snackbarMessage.value = err.localizedMessage ?: "Failed to parse CSV file."
            return
        }
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.importCsvRows(
                    rows = parsed.rows,
                    invalidRowsSkipped = parsed.skippedRows,
                    colorPalette = colorPalette
                )
                res.onSuccess { summary ->
                    val watchPart = if (summary.watchesCreated > 0) {
                        "${summary.watchesCreated} watch${if (summary.watchesCreated == 1) "" else "es"}, "
                    } else {
                        ""
                    }
                    val dupPart = if (summary.duplicatesSkipped > 0) {
                        " (${summary.duplicatesSkipped} duplicate${if (summary.duplicatesSkipped == 1) "" else "s"} skipped)"
                    } else {
                        ""
                    }
                    _snackbarMessage.value =
                        "Imported $watchPart${summary.measurementsImported} reading${if (summary.measurementsImported == 1) "" else "s"}$dupPart"
                    onFinished(summary)
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to import CSV."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    // --- Watch CRUD & Local Photo Storage ---

    fun addWatch(
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?,
        onCreated: (String) -> Unit = {}
    ) {
        if (_isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.addWatch(
                    brand = brand,
                    model = model,
                    caliberNotes = caliberNotes,
                    colorHex = colorHex,
                    ratedSecPerMonth = ratedSecPerMonth
                )
                res.onSuccess { newWatchId ->
                    _selectedMeasureWatchId.value = newWatchId
                    onCreated(newWatchId)
                    _snackbarMessage.value = "Added $brand $model"
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to add watch."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun updateWatch(
        watchId: String,
        brand: String,
        model: String,
        caliberNotes: String?,
        colorHex: String,
        ratedSecPerMonth: Double?,
        onUpdated: () -> Unit = {}
    ) {
        if (_isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.updateWatch(
                    watchId = watchId,
                    brand = brand,
                    model = model,
                    caliberNotes = caliberNotes,
                    colorHex = colorHex,
                    ratedSecPerMonth = ratedSecPerMonth
                )
                res.onSuccess {
                    _snackbarMessage.value = "Watch updated"
                    onUpdated()
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to update watch."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun deleteWatch(watchId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            val res = repository.deleteWatch(watchId)
            res.onSuccess {
                watchImageStore.deleteLocal(watchId)
                capturePreferences?.clearSettings(watchId)
                _snackbarMessage.value = "Watch and its measurements removed"
                onDeleted()
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Failed to delete watch."
            }
        }
    }

    fun reorderWatches(orderedWatchIds: List<String>, onSaved: () -> Unit = {}) {
        if (_isSavingMutation.value) return
        viewModelScope.launch {
            _isSavingMutation.value = true
            try {
                val res = repository.reorderWatches(orderedWatchIds)
                res.onSuccess {
                    _snackbarMessage.value = "Watch order saved"
                    onSaved()
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to save watch order."
                }
            } finally {
                _isSavingMutation.value = false
            }
        }
    }

    fun setWatchFaceFromPhotoUri(watchId: String, uri: Uri) {
        viewModelScope.launch {
            _facePhotoStatuses.update { it + (watchId to FacePhotoStatus.Fetching) }
            try {
                val bitmap = watchImageStore.decodeFromUri(uri)
                    ?: throw IllegalStateException("Unable to load selected photo.")
                watchImageStore.saveHighResLocal(watchId, bitmap)
                repository.markWatchFaceUpdated(watchId)
                _faceImageCacheVersion.update { it + 1 }
                _facePhotoStatuses.update { it + (watchId to FacePhotoStatus.Idle) }
                _snackbarMessage.value = "Watch photo updated"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _facePhotoStatuses.update {
                    it + (watchId to FacePhotoStatus.Error(e.localizedMessage ?: "Could not process photo."))
                }
            }
        }
    }

    companion object {
        fun provideFactory(): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app: Application = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val dao = OscillaDatabase.getInstance(app).OscillaDao()
                OscillaViewModel(
                    repository = OscillaRepository(dao),
                    atomicTimeProvider = AtomicTimeProvider(),
                    watchImageStore = WatchImageStore(app),
                    themePreferences = ThemePreferences(app),
                    capturePreferences = WatchCapturePreferences(app)
                )
            }
        }
    }
}
