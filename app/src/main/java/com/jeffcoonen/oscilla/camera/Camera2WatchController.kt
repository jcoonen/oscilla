package com.jeffcoonen.oscilla.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "Camera2WatchCtrl"

enum class DetectorPhase {
    SCANNING,        // Anchoring sub-pixel watch keyframe
    WATCHING,        // Sub-pixel aligned — collecting 1.000 Hz comb buffer
    CADENCE_LOCKING, // 1.000 Hz candidate phase & seconds ROI discovered — locking sub-frame ramp
    CAPTURING,       // Phase locked — fusing quiet plateaus & decoding multi-second sequence
    COOLDOWN,
    PAUSED
}

enum class FocusStatus {
    CONTINUOUS,
    FOCUSING,
    LOCKED,
    TOO_CLOSE
}

data class OpticalLiveTelemetry(
    val phase: DetectorPhase,
    val secondsDelta: Float,
    val anchorMotion: Float,
    val threshold: Float,
    val isSteady: Boolean,
    val livePreviewDigits: String,
    val ticksLocked: Int = 0,
    val stabilizationLabel: String = "",
    val focusStatus: FocusStatus = FocusStatus.CONTINUOUS,
    val detectedSecondsRoi: OneHzCadenceLocker.NormalizedRoi? = null,
    val phaseJitterMs: Float? = null,
    val hasMacroLens: Boolean = false,
    val isMacroActive: Boolean = false,
    val supportsTorchStrength: Boolean = false
)

data class AutomaticTickCapture(
    val elapsedRealtimeMs: Long,
    val readerResult: SevenSegmentResult,
    val spikeRatio: Float,
    val projectedTick2Sec: Int? = null,
    val cadenceVerifiedMatch: Boolean = false,
    val ticksLocked: Int = 0,
    val phaseJitterMs: Float? = null,
    val sequenceVerified: Boolean = false
)

/**
 * Native Android Camera2 API pipeline with:
 * 1. Clean 60 fps (or best fixed fps) Camera2 capture with hardware mid-exposure timestamps
 *    (zero gyro SCALER_CROP_REGION churn).
 * 2. Pure-Kotlin 2D sub-pixel registration (Phase Correlation + Huber-weighted Gauss-Newton)
 *    canceling handheld shake to ~0.1-0.2 px before change detection.
 * 3. Rolling 4.8-second ring buffer + 1.000 Hz comb-filter seconds discovery + sub-frame LCD
 *    ramp onset fitting across 3+ consecutive ticks (no OCR required to lock).
 * 4. Sharpness-weighted multi-frame temporal fusion + multi-second sequence OCR on a dedicated
 *    worker executor.
 */
class Camera2WatchController(
    private val context: Context,
    private val onTelemetry: (OpticalLiveTelemetry) -> Unit,
    private val onAutomaticCapture: (AutomaticTickCapture) -> Unit,
    private val onError: (String) -> Unit,
    private val onTickRateUpdate: ((TickRateSnapshot) -> Unit)? = null
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val ocrEngine = WatchDigitOcrEngine()
    private val ocrExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WatchOcrWorker").apply { isDaemon = true }
    }

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewBuilder: CaptureRequest.Builder? = null

    private var activeArraySize: Rect? = null
    private var effectiveMinZoom = 1f
    private var effectiveMaxZoom = 1f
    private var zoomRatioRange: Range<Float> = Range(1f, 1f)
    private var sensorOrientation = 90
    private var previewSize = Size(1280, 960)
    private var analysisSize = Size(960, 720)
    private var hasFlash = false
    private var torchStrengthMaxLevel = 1
    private var supportsPreviewStreamUseCase = false
    private var supportsZoomSettingsOverride = false
    private var supportsOis = false
    private var supportsPreviewStabilization = false
    private var previewStabFailedForLens = false
    private var supportsAutoAntibanding = false
    private var supportsFastNoiseReduction = false
    private var supportsFastEdge = false
    private var supportsAeLock = false
    private var usesRealtimeSensorClock = false
    private var maxAfRegions = 0
    private var maxAeRegions = 0
    private var supportsAutoAf = false
    private var supportsMacroAf = false
    private var supportsContinuousAf = true
    private var minFocusDistanceDiopters = 0f
    private var mainMinFocusDiopters = 0f
    private var targetFpsRange: Range<Int>? = null

    private var logicalCameraId: String? = null
    private var macroPhysicalCameraIds: List<String> = emptyList()
    private var activePhysicalCameraId: String? = null
    private var macroCandidateIdx: Int = 0
    private val macroRequestedRef = AtomicBoolean(true)
    private var userDisabledMacroManually = false
    private var closeFocusStruggleSinceMs = 0L
    private var activeTextureView: TextureView? = null

    // Exact visible portion of the upright camera buffer rendered inside TextureView (after center-crop)
    private val visibleViewportRef = AtomicReference(RectF(0f, 0f, 1f, 1f))

    // Runtime controls (thread-safe)
    private val paused = AtomicBoolean(false)
    private val sensitivityRef = AtomicReference(0.65f)
    private val zoomLinearRef = AtomicReference(0.30f)
    private val torchRef = AtomicBoolean(false)
    private val torchStrengthRef = AtomicReference(0.25f)
    private val forceInvertLcdRef = AtomicReference<Boolean?>(null)
    private val stabilizationEnabledRef = AtomicBoolean(true)

    // Real-time autofocus, exposure & metering state
    private val focusStatusRef = AtomicReference(FocusStatus.CONTINUOUS)
    private val lastExposureTimeNs = AtomicLong(0L)
    private val lastAeConvergedRef = AtomicBoolean(false)
    private var aeLocked = false
    private var manualFocusLocked = false
    private var manualFocusLockedAtMs = 0L
    private var focusTargetNormX = 0.50f
    private var focusTargetNormY = 0.50f
    private var lastAppliedCropRect: Rect? = null

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { expNs ->
                lastExposureTimeNs.set(expNs.coerceIn(0L, 50_000_000L))
            }
            result.get(CaptureResult.CONTROL_AE_STATE)?.let { aeState ->
                lastAeConvergedRef.set(
                    aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                        aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                )
            }

            val afState = result.get(CaptureResult.CONTROL_AF_STATE) ?: return
            if (manualFocusLocked) {
                when (afState) {
                    CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> {
                        focusStatusRef.set(FocusStatus.FOCUSING)
                    }

                    CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> {
                        if (focusStatusRef.get() != FocusStatus.LOCKED) {
                            focusStatusRef.set(FocusStatus.LOCKED)
                            val diopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
                            val cmStr = if (diopters != null && diopters > 0.05f) {
                                "${(100f / diopters).toInt()}cm"
                            } else {
                                "inf"
                            }
                            OpticalDiagnosticsLog.record("AF", "Tap focus LOCKED (dist=$cmStr)")
                        }
                    }

                    CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> {
                        if (activePhysicalCameraId == null &&
                            macroPhysicalCameraIds.isNotEmpty() &&
                            !userDisabledMacroManually
                        ) {
                            manualFocusLocked = false
                            focusTargetNormX = 0.50f
                            focusTargetNormY = 0.50f
                            macroRequestedRef.set(true)
                            macroCandidateIdx = 0
                            OpticalDiagnosticsLog.record("AF", "Close-focus failed on main lens — switching to macro lens")
                            reconfigureSessionForLens()
                        } else if (focusStatusRef.get() != FocusStatus.TOO_CLOSE) {
                            focusStatusRef.set(FocusStatus.TOO_CLOSE)
                            OpticalDiagnosticsLog.record("AF", "Tap focus NOT_FOCUSED_LOCKED (likely too close to lens)")
                        }
                    }
                }
            } else {
                val nextStatus = when (afState) {
                    CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> FocusStatus.FOCUSING
                    else -> FocusStatus.CONTINUOUS
                }
                focusStatusRef.set(nextStatus)

                // Auto-switch to macro physical lens when main wide lens is pegged near its closest stop
                if (activePhysicalCameraId == null &&
                    macroPhysicalCameraIds.isNotEmpty() &&
                    !userDisabledMacroManually &&
                    !paused.get() &&
                    mainMinFocusDiopters > 2f
                ) {
                    val dist = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
                    val nearLimit = dist >= mainMinFocusDiopters * 0.90f &&
                        (afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN)
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nearLimit) {
                        if (closeFocusStruggleSinceMs == 0L) {
                            closeFocusStruggleSinceMs = nowMs
                        } else if (nowMs - closeFocusStruggleSinceMs >= 1200L) {
                            closeFocusStruggleSinceMs = 0L
                            macroRequestedRef.set(true)
                            macroCandidateIdx = 0
                            OpticalDiagnosticsLog.record(
                                "AF",
                                "Lens pegged near min focus (${String.format(Locale.US, "%.1f", dist)}D) — auto-enabling macro lens"
                            )
                            reconfigureSessionForLens()
                        }
                    } else {
                        closeFocusStruggleSinceMs = 0L
                    }
                } else {
                    closeFocusStruggleSinceMs = 0L
                }
            }
        }
    }

    // Sub-pixel aligner + 1.000 Hz comb-filter locker + continuous tick-rate tracker (analyzer thread only)
    private val aligner = SubPixelFrameAligner(TRACK_W, TRACK_H)
    private val cadenceLocker = OneHzCadenceLocker(TRACK_W, TRACK_H)
    private val tickRateTracker = TickRateTracker(TRACK_W, TRACK_H)
    private val captureModeRef = AtomicReference(CaptureMode.SINGLE_SHOT_MEASURE)
    private val historicalDriftRef = AtomicReference<Double?>(null)
    private val pendingTickReset = AtomicBoolean(false)
    private val rawFrameBuf = ByteArray(TRACK_W * TRACK_H)
    private val alignedFrameBuf = ByteArray(TRACK_W * TRACK_H)
    private var consecutiveAlignLost = 0
    private var alignLostSinceMs = 0L
    private var cooldownUntilElapsedMs = 0L
    private var liveOcrFrameCounter = 0
    private var lastLiveDigits = ""
    private var lastLoggedPhase: DetectorPhase? = null

    companion object {
        // Screen-space reticle coordinates shared identically with MeasureScreen's OpticalReticleOverlay
        const val RETICLE_LEFT = 0.10f
        const val RETICLE_RIGHT = 0.90f
        const val RETICLE_TOP = 0.31f
        const val RETICLE_BOTTOM = 0.69f
        const val SECONDS_SPLIT_FRAC = 0.56f

        private const val TRACK_W = 320
        private const val TRACK_H = 128

        internal const val LIVE_OCR_MIN_CONF = 0.78f
        internal const val FINAL_OCR_MIN_CONF = 0.68f
        internal const val LIVE_PARTIAL_MIN_HIGH_CONF_DIGITS = 3
        internal const val FINAL_PARTIAL_MIN_HIGH_CONF_DIGITS = 2

        internal fun isExpectedSecondIncrement(
            prevTotalSec: Int,
            nextTotalSec: Int,
            intervals: Int
        ): Boolean {
            if (prevTotalSec !in 0..3599 || nextTotalSec !in 0..3599 || intervals !in 1..2) {
                return false
            }
            return (prevTotalSec + intervals) % 3600 == nextTotalSec
        }

        internal fun isExpectedOnesIncrement(
            prevOnes: Int,
            nextOnes: Int,
            intervals: Int
        ): Boolean {
            if (prevOnes !in 0..9 || nextOnes !in 0..9 || intervals !in 1..2) return false
            return (prevOnes + intervals) % 10 == nextOnes
        }

        internal fun formatMmSs(totalSec: Int?): String {
            if (totalSec == null || totalSec !in 0..3599) return "--:--"
            return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
        }

        internal data class SensorBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

        internal fun computeSensorMeteringBox(
            nx: Float,
            ny: Float,
            vpLeft: Float,
            vpTop: Float,
            vpWidth: Float,
            vpHeight: Float,
            sensorOrientation: Int,
            cropLeft: Int,
            cropTop: Int,
            cropWidth: Int,
            cropHeight: Int,
            regionFraction: Float = 0.24f
        ): SensorBox {
            val u = (vpLeft + nx.coerceIn(0f, 1f) * vpWidth).coerceIn(0f, 1f)
            val v = (vpTop + ny.coerceIn(0f, 1f) * vpHeight).coerceIn(0f, 1f)
            val rot = ((sensorOrientation % 360) + 360) % 360
            val su: Float
            val sv: Float
            when (rot) {
                90 -> {
                    su = v
                    sv = 1f - u
                }
                180 -> {
                    su = 1f - u
                    sv = 1f - v
                }
                270 -> {
                    su = 1f - v
                    sv = u
                }
                else -> {
                    su = u
                    sv = v
                }
            }
            val cx = cropLeft + (su * cropWidth).toInt()
            val cy = cropTop + (sv * cropHeight).toInt()
            val halfW = max(32, (cropWidth * regionFraction * 0.5f).toInt())
            val halfH = max(32, (cropHeight * regionFraction * 0.5f).toInt())
            val cropRight = cropLeft + cropWidth
            val cropBottom = cropTop + cropHeight
            val left = (cx - halfW).coerceIn(cropLeft, max(cropLeft, cropRight - 2))
            val top = (cy - halfH).coerceIn(cropTop, max(cropTop, cropBottom - 2))
            val right = (cx + halfW).coerceIn(left + 1, cropRight)
            val bottom = (cy + halfH).coerceIn(top + 1, cropBottom)
            return SensorBox(left, top, right, bottom)
        }
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
        if (!isPaused) {
            backgroundHandler?.post { resetTrackingState() } ?: resetTrackingState()
        }
    }

    fun setCaptureMode(mode: CaptureMode) {
        captureModeRef.set(mode)
    }

    fun setHistoricalDriftSecPerDay(driftSecPerDay: Double?) {
        historicalDriftRef.set(driftSecPerDay)
    }

    fun resetTickRateExperiment() {
        pendingTickReset.set(true)
        backgroundHandler?.post {
            pendingTickReset.set(false)
            aligner.clearReference()
            cadenceLocker.reset()
            tickRateTracker.reset()
        } ?: run {
            pendingTickReset.set(false)
            aligner.clearReference()
            cadenceLocker.reset()
            tickRateTracker.reset()
        }
    }

    fun setSensitivity(value: Float) {
        sensitivityRef.set(value.coerceIn(0.15f, 0.95f))
    }

    fun setInvertLcd(forceInvert: Boolean?) {
        forceInvertLcdRef.set(forceInvert)
    }

    fun setStabilizationEnabled(enabled: Boolean) {
        stabilizationEnabledRef.set(enabled)
        backgroundHandler?.post {
            aeLocked = false
            resetTrackingState()
            applyZoomAndTorch(forceRequest = true)
        }
    }

    fun setZoomLinear(linear: Float) {
        zoomLinearRef.set(linear.coerceIn(0f, 1f))
        backgroundHandler?.post {
            aeLocked = false
            resetTrackingState()
            if (captureModeRef.get() == CaptureMode.CONTINUOUS_TICK_RATE) {
                tickRateTracker.reset()
            }
            applyZoomAndTorch(forceRequest = true)
        }
    }

    fun setTorch(enabled: Boolean) {
        torchRef.set(enabled)
        backgroundHandler?.post {
            aeLocked = false
            applyZoomAndTorch(forceRequest = true)
        }
    }

    fun setTorchStrength(fraction: Float) {
        torchStrengthRef.set(fraction.coerceIn(0.05f, 1.0f))
        if (torchRef.get()) {
            backgroundHandler?.post { applyZoomAndTorch(forceRequest = false) }
        }
    }

    private fun resolvedTorchLevel(): Int {
        return (torchStrengthRef.get() * torchStrengthMaxLevel).roundToInt().coerceIn(1, torchStrengthMaxLevel)
    }

    fun setMacroMode(enabled: Boolean) {
        macroRequestedRef.set(enabled)
        userDisabledMacroManually = !enabled
        closeFocusStruggleSinceMs = 0L
        backgroundHandler?.post {
            if (macroPhysicalCameraIds.isEmpty()) return@post
            val wantPhysical = if (enabled) macroPhysicalCameraIds.getOrNull(macroCandidateIdx.coerceAtLeast(0)) else null
            if (wantPhysical != activePhysicalCameraId && cameraDevice != null) {
                if (enabled) macroCandidateIdx = 0
                OpticalDiagnosticsLog.record("AF", "User toggled macro mode: $enabled")
                reconfigureSessionForLens()
            }
        }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        val nx = normX.coerceIn(0.05f, 0.95f)
        val ny = normY.coerceIn(0.05f, 0.95f)
        backgroundHandler?.post {
            val session = captureSession ?: return@post
            val builder = previewBuilder ?: return@post
            val handler = backgroundHandler ?: return@post
            val crop = lastAppliedCropRect ?: activeArraySize ?: return@post
            try {
                aeLocked = false
                focusTargetNormX = nx
                focusTargetNormY = ny
                manualFocusLocked = true
                manualFocusLockedAtMs = SystemClock.elapsedRealtime()
                focusStatusRef.set(FocusStatus.FOCUSING)

                val meteringRect = buildMeteringRectangle(nx, ny, crop, regionFraction = 0.22f)
                if (maxAfRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(meteringRect))
                }
                if (maxAeRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRect))
                }
                val afMode = when {
                    supportsMacroAf -> CaptureRequest.CONTROL_AF_MODE_MACRO
                    supportsAutoAf -> CaptureRequest.CONTROL_AF_MODE_AUTO
                    else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                }
                builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                applyPipelineQualityKeys(builder)
                session.setRepeatingRequest(builder.build(), captureCallback, handler)

                val triggerBuilder = cameraDevice?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW) ?: return@post
                previewSurface?.let { triggerBuilder.addTarget(it) }
                imageReader?.surface?.let { triggerBuilder.addTarget(it) }
                val zoom = (effectiveMinZoom + zoomLinearRef.get() * (effectiveMaxZoom - effectiveMinZoom))
                    .coerceIn(zoomRatioRange.lower, zoomRatioRange.upper)
                triggerBuilder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                targetFpsRange?.let { triggerBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                applyPipelineQualityKeys(triggerBuilder)
                if (hasFlash) {
                    if (torchRef.get()) {
                        triggerBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                        if (torchStrengthMaxLevel > 1) {
                            triggerBuilder.set(CaptureRequest.FLASH_STRENGTH_LEVEL, resolvedTorchLevel())
                        }
                    } else {
                        triggerBuilder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                    }
                }
                if (maxAfRegions > 0) {
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(meteringRect))
                }
                if (maxAeRegions > 0) {
                    triggerBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRect))
                }
                triggerBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
                triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                session.capture(triggerBuilder.build(), captureCallback, handler)

                OpticalDiagnosticsLog.record(
                    "AF",
                    "Tap-to-focus at (${String.format(Locale.US, "%.2f", nx)},${String.format(Locale.US, "%.2f", ny)})"
                )
            } catch (e: Exception) {
                Log.w(TAG, "tapToFocus failed: ${e.message}")
            }
        }
    }

    fun resetAutofocus() {
        backgroundHandler?.post {
            unlockToContinuousReticleAf()
        }
    }

    private fun unlockToContinuousReticleAf() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val handler = backgroundHandler ?: return
        val crop = lastAppliedCropRect ?: activeArraySize
        try {
            manualFocusLocked = false
            focusTargetNormX = 0.50f
            focusTargetNormY = 0.50f
            focusStatusRef.set(FocusStatus.CONTINUOUS)

            if (crop != null) {
                val centerRect = buildMeteringRectangle(0.50f, 0.50f, crop, regionFraction = 0.28f)
                if (maxAfRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(centerRect))
                }
                if (maxAeRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(centerRect))
                }
            }
            if (supportsContinuousAf) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), captureCallback, handler)
            OpticalDiagnosticsLog.record("AF", "Returned to continuous center-reticle AF")
        } catch (e: Exception) {
            Log.w(TAG, "unlockToContinuousReticleAf failed: ${e.message}")
        }
    }

    private fun buildMeteringRectangle(
        nx: Float,
        ny: Float,
        crop: Rect,
        regionFraction: Float
    ): MeteringRectangle {
        val vp = visibleViewportRef.get()
        val box = computeSensorMeteringBox(
            nx = nx,
            ny = ny,
            vpLeft = vp.left,
            vpTop = vp.top,
            vpWidth = vp.width(),
            vpHeight = vp.height(),
            sensorOrientation = sensorOrientation,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropWidth = crop.width(),
            cropHeight = crop.height(),
            regionFraction = regionFraction
        )
        return MeteringRectangle(
            box.left,
            box.top,
            max(1, box.right - box.left),
            max(1, box.bottom - box.top),
            MeteringRectangle.METERING_WEIGHT_MAX
        )
    }

    fun onTextureSizeChanged(textureView: TextureView) {
        configurePreviewTransform(textureView)
    }

    fun resumeAfterCapture(cooldownMs: Long = 1000L) {
        cooldownUntilElapsedMs = SystemClock.elapsedRealtime() + cooldownMs
        backgroundHandler?.post {
            resetTrackingState()
            paused.set(false)
        } ?: run {
            resetTrackingState()
            paused.set(false)
        }
    }

    private fun resetTrackingState() {
        aligner.clearReference()
        cadenceLocker.reset()
        consecutiveAlignLost = 0
        alignLostSinceMs = 0L
        lastLiveDigits = ""
        liveOcrFrameCounter = 0
        updateAeLock(false)
    }

    private fun isPreviewStabActive(): Boolean {
        return stabilizationEnabledRef.get() && supportsPreviewStabilization && !previewStabFailedForLens
    }

    private fun currentStabilizationLabel(): String {
        if (!stabilizationEnabledRef.get()) return "Stab Off"
        if (isPreviewStabActive()) return "Preview EIS + Lock"
        return if (supportsOis) "OIS + Sub-Pixel Lock" else "Sub-Pixel Lock"
    }

    private fun applyPipelineQualityKeys(builder: CaptureRequest.Builder) {
        if (isPreviewStabActive()) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            )
            // Disable separate OIS override while Preview EIS manages stabilization, per Camera2 spec
            if (supportsOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                )
            }
        } else {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
            if (supportsOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    if (stabilizationEnabledRef.get()) {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                    } else {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                    }
                )
            }
        }
        if (supportsAutoAntibanding) {
            builder.set(
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
            )
        }
        if (supportsFastNoiseReduction) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        }
        if (supportsFastEdge) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }
        if (supportsAeLock) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, aeLocked)
        }
    }

    private fun updateAeLock(wantLock: Boolean) {
        if (!supportsAeLock) return
        val effectiveWant = wantLock && lastAeConvergedRef.get()
        if (effectiveWant == aeLocked) return
        aeLocked = effectiveWant
        if (captureSession != null && previewBuilder != null) {
            applyZoomAndTorch(forceRequest = false)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(textureView: TextureView) {
        stop()
        activeTextureView = textureView
        val thread = HandlerThread("Camera2OpticalThread").apply { start() }
        backgroundThread = thread
        val handler = Handler(thread.looper)
        backgroundHandler = handler

        val cameraId = selectCameraId() ?: run {
            onError("No suitable camera hardware found on this device.")
            return
        }
        logicalCameraId = cameraId
        val logicalChars = cameraManager.getCameraCharacteristics(cameraId)
        mainMinFocusDiopters = logicalChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        macroPhysicalCameraIds = discoverMacroPhysicalCameras(cameraId)
        macroCandidateIdx = 0
        closeFocusStruggleSinceMs = 0L
        activePhysicalCameraId = if (macroRequestedRef.get() && macroPhysicalCameraIds.isNotEmpty()) {
            macroPhysicalCameraIds[0]
        } else {
            null
        }

        val effectiveId = activePhysicalCameraId ?: cameraId
        loadCharacteristicsForActiveLens(effectiveId)

        val minFocusCm = if (minFocusDistanceDiopters > 0.1f) "${(100f / minFocusDistanceDiopters).toInt()}cm" else "fixed"
        OpticalDiagnosticsLog.record(
            "CAM",
            "Start id=$cameraId phys=${activePhysicalCameraId ?: "logical"} macroPool=$macroPhysicalCameraIds " +
                "rot=$sensorOrientation prev=${previewSize.width}x${previewSize.height} " +
                "yuv=${analysisSize.width}x${analysisSize.height} fps=$targetFpsRange ois=$supportsOis " +
                "afReg=$maxAfRegions minFocus=$minFocusCm torchMax=$torchStrengthMaxLevel " +
                "streamUseCase=$supportsPreviewStreamUseCase zoomOverride=$supportsZoomSettingsOverride " +
                "prevStab=$supportsPreviewStabilization antiband=$supportsAutoAntibanding " +
                "fastNr=$supportsFastNoiseReduction aeLock=$supportsAeLock " +
                "tsSrc=${if (usesRealtimeSensorClock) "REALTIME" else "FALLBACK"} " +
                "zoom=${String.format(Locale.US, "%.2f..%.2f", effectiveMinZoom, effectiveMaxZoom)}x"
        )

        configurePreviewTransform(textureView)
        rebuildImageReader(handler)

        val surfaceTexture = textureView.surfaceTexture ?: run {
            onError("Camera preview surface not ready.")
            return
        }
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface = Surface(surfaceTexture)

        try {
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        createCaptureSession(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDevice = null
                        OpticalDiagnosticsLog.record("CAM", "Hardware error code=$error")
                        onError("Camera error (code $error).")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open Camera2", e)
            OpticalDiagnosticsLog.record("CAM", "openCamera failed: ${e.message}")
            onError(e.localizedMessage ?: "Unable to open camera.")
        }
    }

    private fun discoverMacroPhysicalCameras(logicalId: String): List<String> {
        return try {
            val logicalChars = cameraManager.getCameraCharacteristics(logicalId)
            val physicalIds = logicalChars.physicalCameraIds
            if (physicalIds.isEmpty()) return emptyList()

            data class Candidate(
                val id: String,
                val minFocus: Float,
                val fovNarrowScore: Float
            )

            val candidates = mutableListOf<Candidate>()
            for (pid in physicalIds) {
                val chars = runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                if (minFocus < 15.0f || minFocus <= mainMinFocusDiopters * 1.4f) continue
                val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                if (!afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) continue
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
                if (map.getOutputSizes(SurfaceTexture::class.java).isNullOrEmpty()) continue
                if (map.getOutputSizes(ImageFormat.YUV_420_888).isNullOrEmpty()) continue

                val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 2f
                val sensorW = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 5f
                val fovNarrowScore = focal / max(0.5f, sensorW)
                candidates.add(Candidate(pid, minFocus, fovNarrowScore))
            }
            if (candidates.isEmpty()) return emptyList()
            val maxMinFocus = candidates.maxOf { it.minFocus }
            candidates
                .sortedWith(
                    compareByDescending<Candidate> { it.minFocus >= maxMinFocus * 0.85f }
                        .thenByDescending { it.fovNarrowScore }
                        .thenByDescending { it.minFocus }
                )
                .map { it.id }
        } catch (e: Exception) {
            Log.w(TAG, "discoverMacroPhysicalCameras failed: ${e.message}")
            emptyList()
        }
    }

    private fun loadCharacteristicsForActiveLens(cameraId: String) {
        val characteristics = cameraManager.getCameraCharacteristics(cameraId)
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        activeArraySize = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        torchStrengthMaxLevel = (characteristics.get(CameraCharacteristics.FLASH_TORCH_STRENGTH_MAX_LEVEL) ?: 1)
            .coerceAtLeast(1)

        val streamUseCases = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES)
        supportsPreviewStreamUseCase = streamUseCases?.contains(
            CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW.toLong()
        ) == true

        val settingsOverrides = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_SETTINGS_OVERRIDES)
        supportsZoomSettingsOverride = settingsOverrides?.contains(
            CameraMetadata.CONTROL_SETTINGS_OVERRIDE_ZOOM
        ) == true

        val oisModes = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        supportsOis = oisModes?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val videoStabModes = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
        supportsPreviewStabilization = videoStabModes.contains(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
        )
        previewStabFailedForLens = false
        val antibandModes = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: intArrayOf()
        supportsAutoAntibanding = antibandModes.contains(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        val nrModes = characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
        supportsFastNoiseReduction = nrModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        val edgeModes = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
        supportsFastEdge = edgeModes.contains(CaptureRequest.EDGE_MODE_FAST)
        supportsAeLock = characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        aeLocked = false
        lastAeConvergedRef.set(false)
        val tsSource = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        usesRealtimeSensorClock = (tsSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
        maxAfRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        maxAeRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        supportsAutoAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO)
        supportsMacroAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO)
        supportsContinuousAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        minFocusDistanceDiopters = characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        targetFpsRange = chooseOptimalFpsRange(
            characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        )

        val range = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 1f)
        zoomRatioRange = range
        effectiveMinZoom = max(1f, range.lower)
        val maxCap = if (activePhysicalCameraId != null) 4.5f else 4.0f
        effectiveMaxZoom = min(range.upper, maxCap).coerceAtLeast(effectiveMinZoom)

        manualFocusLocked = false
        focusTargetNormX = 0.50f
        focusTargetNormY = 0.50f
        focusStatusRef.set(FocusStatus.CONTINUOUS)

        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            val previewChoices = map.getOutputSizes(SurfaceTexture::class.java)
            previewSize = chooseOptimal4x3Size(previewChoices, targetWidth = 1280, targetHeight = 960)
            val targetAspect = previewSize.width.toFloat() / max(1, previewSize.height)
            val yuvChoices = map.getOutputSizes(ImageFormat.YUV_420_888)
            analysisSize = chooseAspectMatchedSize(
                choices = yuvChoices,
                targetAspect = targetAspect,
                targetWidth = 960,
                targetHeight = 720
            )
        }
    }

    private fun rebuildImageReader(handler: Handler) {
        val prevReader = imageReader
        if (prevReader != null &&
            prevReader.width == analysisSize.width &&
            prevReader.height == analysisSize.height
        ) {
            return
        }
        try {
            prevReader?.close()
        } catch (_: Exception) {
        }
        val reader = ImageReader.newInstance(
            analysisSize.width,
            analysisSize.height,
            ImageFormat.YUV_420_888,
            3
        )
        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                processCamera2Frame(image)
            } catch (e: Exception) {
                Log.w(TAG, "Frame processing warning: ${e.message}")
            } finally {
                image.close()
            }
        }, handler)
        imageReader = reader
    }

    private fun reconfigureSessionForLens() {
        val camera = cameraDevice ?: return
        val logId = logicalCameraId ?: return
        val handler = backgroundHandler ?: return
        val tv = activeTextureView ?: return

        val nextPhysical = if (macroRequestedRef.get() && macroCandidateIdx in macroPhysicalCameraIds.indices) {
            macroPhysicalCameraIds[macroCandidateIdx]
        } else {
            null
        }
        activePhysicalCameraId = nextPhysical
        closeFocusStruggleSinceMs = 0L

        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        previewBuilder = null

        loadCharacteristicsForActiveLens(nextPhysical ?: logId)
        val minFocusCm = if (minFocusDistanceDiopters > 0.1f) "${(100f / minFocusDistanceDiopters).toInt()}cm" else "fixed"
        OpticalDiagnosticsLog.record(
            "CAM",
            "Switch lens phys=${nextPhysical ?: "logical"} prev=${previewSize.width}x${previewSize.height} " +
                "yuv=${analysisSize.width}x${analysisSize.height} minFocus=$minFocusCm ois=$supportsOis " +
                "prevStab=$supportsPreviewStabilization aeLock=$supportsAeLock"
        )

        rebuildImageReader(handler)
        val st = tv.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        try {
            previewSurface?.release()
        } catch (_: Exception) {
        }
        previewSurface = Surface(st)
        configurePreviewTransform(tv)
        resetTrackingState()
        createCaptureSession(camera)
    }

    fun stop() {
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
        try {
            previewSurface?.release()
        } catch (_: Exception) {
        }
        previewSurface = null
        previewBuilder = null
        activeTextureView = null
        activePhysicalCameraId = null

        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join(400)
        } catch (_: Exception) {
        }
        backgroundThread = null
        backgroundHandler = null
        lastAppliedCropRect = null
        resetTrackingState()
    }

    fun release() {
        stop()
        ocrExecutor.shutdown()
        ocrEngine.close()
    }

    private fun createCaptureSession(camera: CameraDevice) {
        val pSurface = previewSurface ?: return
        val aSurface = imageReader?.surface ?: return
        val handler = backgroundHandler ?: return

        fun buildSessionStateCallback(): CameraCaptureSession.StateCallback {
            return object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null) return
                    captureSession = session
                    applyZoomAndTorch(forceRequest = true)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (isPreviewStabActive()) {
                        previewStabFailedForLens = true
                        OpticalDiagnosticsLog.record(
                            "CAM",
                            "Preview stabilization configure failed; retrying session without EIS"
                        )
                        createCaptureSession(camera)
                        return
                    }
                    val failedPhys = activePhysicalCameraId
                    if (failedPhys != null) {
                        OpticalDiagnosticsLog.record("CAM", "Physical macro lens $failedPhys configure failed; trying fallback")
                        macroCandidateIdx++
                        if (macroCandidateIdx >= macroPhysicalCameraIds.size) {
                            macroRequestedRef.set(false)
                        }
                        reconfigureSessionForLens()
                    } else {
                        OpticalDiagnosticsLog.record("CAM", "CaptureSession configure failed")
                        onError("Camera preview configuration failed.")
                    }
                }
            }
        }

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
                addTarget(aSurface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                targetFpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                applyPipelineQualityKeys(this)
            }
            previewBuilder = builder

            val physId = activePhysicalCameraId
            val pCfg = OutputConfiguration(pSurface).apply {
                if (physId != null) setPhysicalCameraId(physId)
                if (supportsPreviewStreamUseCase) {
                    setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW.toLong())
                }
            }
            val aCfg = OutputConfiguration(aSurface).apply {
                if (physId != null) setPhysicalCameraId(physId)
                if (supportsPreviewStreamUseCase) {
                    setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW.toLong())
                }
            }
            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(pCfg, aCfg),
                { runnable -> handler.post(runnable) },
                buildSessionStateCallback()
            ).apply {
                sessionParameters = builder.build()
            }
            camera.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            Log.e(TAG, "Capture session error", e)
            val failedPhys = activePhysicalCameraId
            if (failedPhys != null) {
                OpticalDiagnosticsLog.record("CAM", "Physical macro lens $failedPhys session error: ${e.message}")
                macroCandidateIdx++
                if (macroCandidateIdx >= macroPhysicalCameraIds.size) {
                    macroRequestedRef.set(false)
                }
                reconfigureSessionForLens()
            } else {
                onError(e.localizedMessage ?: "Failed to start camera preview.")
            }
        }
    }

    private fun applyZoomAndTorch(forceRequest: Boolean) {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val handler = backgroundHandler ?: return
        try {
            applyPipelineQualityKeys(builder)

            if (supportsZoomSettingsOverride) {
                builder.set(
                    CaptureRequest.CONTROL_SETTINGS_OVERRIDE,
                    CameraMetadata.CONTROL_SETTINGS_OVERRIDE_ZOOM
                )
            }

            val active = activeArraySize
            if (active != null && effectiveMaxZoom > effectiveMinZoom) {
                val zoom = (effectiveMinZoom + zoomLinearRef.get() * (effectiveMaxZoom - effectiveMinZoom))
                    .coerceIn(zoomRatioRange.lower, zoomRatioRange.upper)
                val cropW = (active.width() / zoom).toInt().coerceIn(64, active.width())
                val cropH = (active.height() / zoom).toInt().coerceIn(64, active.height())
                val left = (active.width() - cropW) / 2
                val top = (active.height() - cropH) / 2
                val virtualCropRect = Rect(left, top, left + cropW, top + cropH)
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                lastAppliedCropRect = virtualCropRect

                val regionFrac = if (manualFocusLocked) 0.22f else 0.28f
                val metering = buildMeteringRectangle(focusTargetNormX, focusTargetNormY, virtualCropRect, regionFrac)
                if (maxAfRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(metering))
                }
                if (maxAeRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(metering))
                }
            } else if (active != null) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, effectiveMinZoom.coerceIn(zoomRatioRange.lower, zoomRatioRange.upper))
                lastAppliedCropRect = active
                val metering = buildMeteringRectangle(focusTargetNormX, focusTargetNormY, active, 0.28f)
                if (maxAfRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(metering))
                }
                if (maxAeRegions > 0) {
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(metering))
                }
            }

            if (hasFlash) {
                if (torchRef.get()) {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                    if (torchStrengthMaxLevel > 1) {
                        builder.set(CaptureRequest.FLASH_STRENGTH_LEVEL, resolvedTorchLevel())
                    }
                } else {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }
            }
            if (forceRequest) {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
            session.setRepeatingRequest(builder.build(), captureCallback, handler)
        } catch (e: Exception) {
            Log.w(TAG, "applyZoomAndTorch failed: ${e.message}")
        }
    }

    /**
     * Converts Camera2 hardware image.timestamp (nanoseconds at start-of-exposure) plus half of
     * SENSOR_EXPOSURE_TIME to the SystemClock.elapsedRealtime() mid-exposure millisecond base.
     */
    private fun resolveFrameExposureElapsedMs(imageTimestampNs: Long, callbackElapsedMs: Long): Long {
        if (usesRealtimeSensorClock && imageTimestampNs > 0L) {
            val sensorStartMs = imageTimestampNs / 1_000_000L
            val lagMs = callbackElapsedMs - sensorStartMs
            if (lagMs in 0L..500L) {
                val halfExpMs = lastExposureTimeNs.get() / 2_000_000L
                return (sensorStartMs + halfExpMs).coerceAtMost(callbackElapsedMs)
            }
        }
        return callbackElapsedMs - 50L
    }

    private fun resolveFrameExposureElapsedPreciseMs(imageTimestampNs: Long, callbackElapsedMs: Long): Double {
        if (usesRealtimeSensorClock && imageTimestampNs > 0L) {
            val sensorStartMs = imageTimestampNs / 1_000_000.0
            val lagMs = callbackElapsedMs.toDouble() - sensorStartMs
            if (lagMs in 0.0..500.0) {
                val halfExpMs = lastExposureTimeNs.get() / 2_000_000.0
                return min(sensorStartMs + halfExpMs, callbackElapsedMs.toDouble())
            }
        }
        return (callbackElapsedMs - 50L).toDouble()
    }

    private fun processCamera2Frame(image: Image) {
        val callbackElapsedMs = SystemClock.elapsedRealtime()
        val nowElapsedMs = resolveFrameExposureElapsedMs(image.timestamp, callbackElapsedMs)
        val stabLabel = currentStabilizationLabel()
        val lowContrastMode = (forceInvertLcdRef.get() == true)
        val hasMacro = macroPhysicalCameraIds.isNotEmpty()
        val macroActive = (activePhysicalCameraId != null)
        val hasTorchStrength = (torchStrengthMaxLevel > 1)
        val baseThreshold = 0.028f + (1f - sensitivityRef.get()) * 0.050f
        val thresholdDisplay = if (lowContrastMode) baseThreshold * 0.65f else baseThreshold

        if (paused.get()) {
            onTelemetry(
                OpticalLiveTelemetry(
                    phase = DetectorPhase.PAUSED,
                    secondsDelta = 0f,
                    anchorMotion = 0f,
                    threshold = thresholdDisplay,
                    isSteady = false,
                    livePreviewDigits = lastLiveDigits,
                    ticksLocked = 0,
                    stabilizationLabel = stabLabel,
                    focusStatus = focusStatusRef.get(),
                    hasMacroLens = hasMacro,
                    isMacroActive = macroActive,
                    supportsTorchStrength = hasTorchStrength
                )
            )
            return
        }

        if (callbackElapsedMs < cooldownUntilElapsedMs) {
            if (cadenceLocker.frameCount() > 0) {
                resetTrackingState()
            }
            onTelemetry(
                OpticalLiveTelemetry(
                    phase = DetectorPhase.COOLDOWN,
                    secondsDelta = 0f,
                    anchorMotion = 0f,
                    threshold = thresholdDisplay,
                    isSteady = false,
                    livePreviewDigits = lastLiveDigits,
                    ticksLocked = 0,
                    stabilizationLabel = stabLabel,
                    focusStatus = focusStatusRef.get(),
                    hasMacroLens = hasMacro,
                    isMacroActive = macroActive,
                    supportsTorchStrength = hasTorchStrength
                )
            )
            return
        }

        val vp = visibleViewportRef.get()
        val uLeft = (vp.left + RETICLE_LEFT * vp.width()).coerceIn(0f, 1f)
        val uRight = (vp.left + RETICLE_RIGHT * vp.width()).coerceIn(0f, 1f)
        val vTop = (vp.top + RETICLE_TOP * vp.height()).coerceIn(0f, 1f)
        val vBottom = (vp.top + RETICLE_BOTTOM * vp.height()).coerceIn(0f, 1f)

        extractUprightRoiLuma(
            image = image,
            leftFrac = uLeft,
            rightFrac = uRight,
            topFrac = vTop,
            bottomFrac = vBottom,
            outW = TRACK_W,
            outH = TRACK_H,
            out = rawFrameBuf
        )

        val frameForLocker: ByteArray
        val alignMad: Float

        if (!stabilizationEnabledRef.get()) {
            frameForLocker = rawFrameBuf
            alignMad = 0f
        } else {
            if (!aligner.isReady()) {
                aligner.setReference(rawFrameBuf)
                consecutiveAlignLost = 0
                alignLostSinceMs = 0L
                System.arraycopy(rawFrameBuf, 0, alignedFrameBuf, 0, rawFrameBuf.size)
                frameForLocker = alignedFrameBuf
                alignMad = 0f
            } else {
                val align = aligner.align(rawFrameBuf)
                if (align.valid) {
                    consecutiveAlignLost = 0
                    alignLostSinceMs = 0L
                    aligner.warpToReference(rawFrameBuf, align, alignedFrameBuf)
                    frameForLocker = alignedFrameBuf
                    alignMad = align.residualMad

                    // Re-anchor only if early in buffer and framing drifted substantially
                    if (cadenceLocker.frameCount() < 45 &&
                        (abs(align.dx) > 40f || abs(align.dy) > 24f)
                    ) {
                        aligner.setReference(rawFrameBuf)
                        cadenceLocker.reset()
                    }
                } else {
                    updateAeLock(false)
                    consecutiveAlignLost++
                    if (consecutiveAlignLost == 1) {
                        alignLostSinceMs = nowElapsedMs
                    }
                    if (consecutiveAlignLost > 6 && (nowElapsedMs - alignLostSinceMs) > 350L) {
                        OpticalDiagnosticsLog.record(
                            "ALIGN",
                            "Re-anchoring keyframe after ${consecutiveAlignLost} lost frames " +
                                "(mad=${(align.residualMad * 1000).toInt()} conf=${String.format(Locale.US, "%.1f", align.peakConfidence)})"
                        )
                        aligner.setReference(rawFrameBuf)
                        cadenceLocker.reset()
                        consecutiveAlignLost = 0
                        alignLostSinceMs = 0L
                    }

                    // If user deliberately re-aimed (>2.5s after tap focus), return to continuous AF
                    if (manualFocusLocked && (callbackElapsedMs - manualFocusLockedAtMs) > 2500L &&
                        consecutiveAlignLost > 6
                    ) {
                        unlockToContinuousReticleAf()
                    }

                    if (captureModeRef.get() == CaptureMode.CONTINUOUS_TICK_RATE) {
                        onTickRateUpdate?.invoke(
                            tickRateTracker.onAlignmentLost(historicalDriftRef.get())
                        )
                    }

                    onTelemetry(
                        OpticalLiveTelemetry(
                            phase = DetectorPhase.SCANNING,
                            secondsDelta = 0f,
                            anchorMotion = align.residualMad,
                            threshold = thresholdDisplay,
                            isSteady = false,
                            livePreviewDigits = lastLiveDigits,
                            ticksLocked = 0,
                            stabilizationLabel = stabLabel,
                            focusStatus = focusStatusRef.get(),
                            hasMacroLens = hasMacro,
                            isMacroActive = macroActive,
                            supportsTorchStrength = hasTorchStrength
                        )
                    )
                    return
                }
            }
        }

        val sharpness = aligner.computeSharpness(frameForLocker, TRACK_W, TRACK_H)

        if (captureModeRef.get() == CaptureMode.CONTINUOUS_TICK_RATE) {
            if (pendingTickReset.getAndSet(false)) {
                tickRateTracker.reset()
            }
            val preciseElapsedMs = resolveFrameExposureElapsedPreciseMs(image.timestamp, callbackElapsedMs)
            val tickSnap = tickRateTracker.pushAlignedFrame(
                timestampMs = preciseElapsedMs,
                alignedLuma = frameForLocker,
                alignmentMad = alignMad,
                sharpnessScore = sharpness,
                sensitivity = sensitivityRef.get(),
                lowContrastMode = lowContrastMode,
                historicalDriftSecPerDay = historicalDriftRef.get()
            )
            onTickRateUpdate?.invoke(tickSnap)
            val mappedPhase = when (tickSnap.phase) {
                TickRatePhase.ACQUIRING_LOCK ->
                    if (tickSnap.lockProgressTicks >= 2 && tickSnap.detectedSecondsRoi != null) {
                        DetectorPhase.CADENCE_LOCKING
                    } else {
                        DetectorPhase.SCANNING
                    }
                TickRatePhase.TRACKING -> DetectorPhase.WATCHING
                TickRatePhase.PAUSED -> DetectorPhase.PAUSED
            }
            updateAeLock(tickSnap.phase == TickRatePhase.TRACKING || mappedPhase == DetectorPhase.CADENCE_LOCKING)
            onTelemetry(
                OpticalLiveTelemetry(
                    phase = mappedPhase,
                    secondsDelta = 0f,
                    anchorMotion = alignMad,
                    threshold = thresholdDisplay,
                    isSteady = true,
                    livePreviewDigits = "",
                    ticksLocked = tickSnap.lockProgressTicks,
                    stabilizationLabel = stabLabel,
                    focusStatus = focusStatusRef.get(),
                    detectedSecondsRoi = tickSnap.detectedSecondsRoi,
                    hasMacroLens = hasMacro,
                    isMacroActive = macroActive,
                    supportsTorchStrength = hasTorchStrength
                )
            )
            return
        }

        val status = cadenceLocker.pushAlignedFrame(
            timestampMs = nowElapsedMs,
            alignedLuma = frameForLocker,
            alignmentMad = alignMad,
            sharpnessScore = sharpness,
            sensitivity = sensitivityRef.get(),
            lowContrastMode = lowContrastMode
        )

        // Purely cosmetic HUD preview (~2-4 Hz), never gates cadence lock!
        liveOcrFrameCounter++
        if (liveOcrFrameCounter % 15 == 0 && status.lockResult == null) {
            val fastRead = SevenSegmentDigitReader.analyzeLumaCore(
                grayLuma = frameForLocker,
                width = TRACK_W,
                height = TRACK_H,
                forceInvertedLcd = forceInvertLcdRef.get(),
                secondsRoiHint = status.detectedSecondsRoi
            )
            lastLiveDigits = when {
                fastRead.detected -> formatMmSs(fastRead.minutes * 60 + fastRead.seconds)
                fastRead.rawDigits.isNotEmpty() -> fastRead.rawDigits.takeLast(5)
                else -> ""
            }
        }

        val lockResult = status.lockResult
        val phase = when {
            lockResult != null -> DetectorPhase.CAPTURING
            status.candidateTicks >= 2 && status.detectedSecondsRoi != null -> DetectorPhase.CADENCE_LOCKING
            status.bufferSpanMs >= 600L -> DetectorPhase.WATCHING
            else -> DetectorPhase.SCANNING
        }
        updateAeLock(phase == DetectorPhase.CADENCE_LOCKING)

        if (phase != lastLoggedPhase) {
            OpticalDiagnosticsLog.record(
                "PHASE",
                "$phase (span=${status.bufferSpanMs}ms ticks=${status.candidateTicks} mad=${(alignMad * 1000).toInt()})"
            )
            lastLoggedPhase = phase
        }

        onTelemetry(
            OpticalLiveTelemetry(
                phase = phase,
                secondsDelta = status.liveSecondsDelta,
                anchorMotion = alignMad,
                threshold = thresholdDisplay,
                isSteady = true,
                livePreviewDigits = lastLiveDigits,
                ticksLocked = lockResult?.ticksFound ?: status.candidateTicks,
                stabilizationLabel = stabLabel,
                focusStatus = focusStatusRef.get(),
                detectedSecondsRoi = status.detectedSecondsRoi,
                phaseJitterMs = lockResult?.phaseJitterMs,
                hasMacroLens = hasMacro,
                isMacroActive = macroActive,
                supportsTorchStrength = hasTorchStrength
            )
        )

        if (lockResult != null) {
            paused.set(true)
            val capturedInvert = forceInvertLcdRef.get()
            OpticalDiagnosticsLog.record(
                "LOCK",
                "1.000 Hz LOCKED! ticks=${lockResult.ticksFound} jitter=${String.format(Locale.US, "%.1f", lockResult.phaseJitterMs)}ms " +
                    "ratio=${String.format(Locale.US, "%.1f", lockResult.peakToOffPhaseRatio)}x " +
                    "fusedSec=${lockResult.settledSeconds.size} roi=(${String.format(Locale.US, "%.2f", lockResult.secondsRoi.left)}.." +
                    "${String.format(Locale.US, "%.2f", lockResult.secondsRoi.right)})"
            )
            ocrExecutor.execute {
                try {
                    val ocrResult = ocrEngine.analyzeSequenceBlocking(
                        settledSeconds = lockResult.settledSeconds,
                        fusedStaticLuma = lockResult.fusedStaticLuma,
                        width = TRACK_W,
                        height = TRACK_H,
                        secondsRoi = lockResult.secondsRoi,
                        forceInvertedLcd = capturedInvert
                    )
                    val seqVerified = ocrResult.ocrSource.startsWith("7-Seg Seq")
                    onAutomaticCapture(
                        AutomaticTickCapture(
                            elapsedRealtimeMs = lockResult.latestTickOnsetMs,
                            readerResult = ocrResult,
                            spikeRatio = lockResult.peakToOffPhaseRatio,
                            projectedTick2Sec = if (ocrResult.detected) ocrResult.minutes * 60 + ocrResult.seconds else null,
                            cadenceVerifiedMatch = seqVerified || (ocrResult.detected && ocrResult.confidence >= FINAL_OCR_MIN_CONF),
                            ticksLocked = lockResult.ticksFound,
                            phaseJitterMs = lockResult.phaseJitterMs,
                            sequenceVerified = seqVerified
                        )
                    )
                } catch (e: Exception) {
                    OpticalDiagnosticsLog.record("OCR", "Worker error: ${e.message}")
                    resumeAfterCapture(cooldownMs = 400L)
                }
            }
        }
    }

    private fun extractUprightRoiLuma(
        image: Image,
        leftFrac: Float,
        rightFrac: Float,
        topFrac: Float,
        bottomFrac: Float,
        outW: Int,
        outH: Int,
        out: ByteArray
    ) {
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val srcW = image.width
        val srcH = image.height
        val limit = buf.limit()
        val rot = ((sensorOrientation % 360) + 360) % 360

        for (oy in 0 until outH) {
            val v = topFrac + (oy.toFloat() / outH) * (bottomFrac - topFrac)
            val dstRow = oy * outW
            for (ox in 0 until outW) {
                val u = leftFrac + (ox.toFloat() / outW) * (rightFrac - leftFrac)

                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> {
                        sx = (v * (srcW - 1)).toInt()
                        sy = ((1f - u) * (srcH - 1)).toInt()
                    }

                    180 -> {
                        sx = ((1f - u) * (srcW - 1)).toInt()
                        sy = ((1f - v) * (srcH - 1)).toInt()
                    }

                    270 -> {
                        sx = ((1f - v) * (srcW - 1)).toInt()
                        sy = (u * (srcH - 1)).toInt()
                    }

                    else -> {
                        sx = (u * (srcW - 1)).toInt()
                        sy = (v * (srcH - 1)).toInt()
                    }
                }
                val offset = sy.coerceIn(0, srcH - 1) * rowStride +
                    sx.coerceIn(0, srcW - 1) * pixelStride
                out[dstRow + ox] = if (offset in 0 until limit) buf.get(offset) else 0
            }
        }
    }

    private fun selectCameraId(): String? {
        val ids = cameraManager.cameraIdList
        var fallback: String? = null
        for (id in ids) {
            val chars = cameraManager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
            if (fallback == null) fallback = id
        }
        return fallback
    }

    private fun chooseOptimalFpsRange(ranges: Array<Range<Int>>?): Range<Int>? {
        if (ranges.isNullOrEmpty()) return null
        ranges.firstOrNull { it.lower == 60 && it.upper == 60 }?.let { return it }
        ranges.firstOrNull { it.lower >= 30 && it.upper == 60 }?.let { return it }
        ranges.firstOrNull { it.lower == 30 && it.upper == 30 }?.let { return it }
        return ranges
            .filter { it.upper <= 60 }
            .maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
            ?: ranges.maxByOrNull { it.upper }
    }

    private fun chooseOptimal4x3Size(
        choices: Array<Size>?,
        targetWidth: Int,
        targetHeight: Int
    ): Size {
        if (choices.isNullOrEmpty()) return Size(targetWidth, targetHeight)
        val targetRatio = 4f / 3f
        val matchingRatio = choices.filter { s ->
            val r = s.width.toFloat() / max(1, s.height)
            abs(r - targetRatio) <= 0.08f
        }
        val pool = matchingRatio.ifEmpty { choices.toList() }
        return pool.minByOrNull { s ->
            abs(s.width - targetWidth) + abs(s.height - targetHeight)
        } ?: Size(targetWidth, targetHeight)
    }

    private fun chooseAspectMatchedSize(
        choices: Array<Size>?,
        targetAspect: Float,
        targetWidth: Int,
        targetHeight: Int
    ): Size {
        if (choices.isNullOrEmpty()) return Size(targetWidth, targetHeight)
        val sameAspect = choices.filter { s ->
            val r = s.width.toFloat() / max(1, s.height)
            abs(r - targetAspect) <= 0.05f
        }
        val pool = sameAspect.ifEmpty { choices.toList() }
        return pool.minByOrNull { s ->
            abs(s.width - targetWidth) + abs(s.height - targetHeight)
        } ?: Size(targetWidth, targetHeight)
    }

    private fun configurePreviewTransform(textureView: TextureView) {
        val viewW = textureView.width.toFloat()
        val viewH = textureView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val rot = ((sensorOrientation % 360) + 360) % 360
        val swapped = (rot == 90 || rot == 270)
        val bufW = if (swapped) previewSize.height.toFloat() else previewSize.width.toFloat()
        val bufH = if (swapped) previewSize.width.toFloat() else previewSize.height.toFloat()

        val scale = max(viewW / bufW, viewH / bufH)
        val scaledW = bufW * scale
        val scaledH = bufH * scale

        val visW = (viewW / scaledW).coerceIn(0.05f, 1f)
        val visH = (viewH / scaledH).coerceIn(0.05f, 1f)
        val visLeft = (1f - visW) / 2f
        val visTop = (1f - visH) / 2f
        visibleViewportRef.set(RectF(visLeft, visTop, visLeft + visW, visTop + visH))

        val matrix = Matrix()
        matrix.setScale(scaledW / viewW, scaledH / viewH, viewW / 2f, viewH / 2f)
        textureView.post { textureView.setTransform(matrix) }
    }
}
