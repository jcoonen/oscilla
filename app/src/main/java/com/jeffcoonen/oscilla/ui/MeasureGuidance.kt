package com.jeffcoonen.oscilla.ui

import com.jeffcoonen.oscilla.camera.DetectorPhase
import com.jeffcoonen.oscilla.camera.FocusStatus
import com.jeffcoonen.oscilla.camera.OpticalLiveTelemetry
import com.jeffcoonen.oscilla.data.Watch

enum class GuidanceTone {
    NEUTRAL,
    POSITIVE,
    ACTIVE,
    CAUTION,
    WARNING
}

data class MeasureGuidanceState(
    val instruction: String,
    val detailHint: String,
    val tone: GuidanceTone,
    val progressSteps: Int = 0,
    val totalSteps: Int = 3,
    val showProgressDots: Boolean = false
)

object MeasureGuidance {

    fun resolve(
        telemetry: OpticalLiveTelemetry,
        isPaused: Boolean,
        watchingSecondsElapsed: Int
    ): MeasureGuidanceState {
        if (isPaused || telemetry.phase == DetectorPhase.PAUSED) {
            return MeasureGuidanceState(
                instruction = "Paused",
                detailHint = "Tap Resume when ready",
                tone = GuidanceTone.NEUTRAL
            )
        }

        if (telemetry.phase == DetectorPhase.COOLDOWN) {
            return MeasureGuidanceState(
                instruction = "Ready for next reading…",
                detailHint = "Keep the watch display inside the box",
                tone = GuidanceTone.ACTIVE
            )
        }

        if (telemetry.focusStatus == FocusStatus.TOO_CLOSE) {
            val detailHint = if (telemetry.hasMacroLens && !telemetry.isMacroActive) {
                "Pull back a little, or tap Macro"
            } else {
                "Pull back a little and increase Zoom"
            }
            return MeasureGuidanceState(
                instruction = "Move slightly back",
                detailHint = detailHint,
                tone = GuidanceTone.WARNING
            )
        }

        return when (telemetry.phase) {
            DetectorPhase.CAPTURING -> MeasureGuidanceState(
                instruction = "Got it — reading time…",
                detailHint = "Almost done",
                tone = GuidanceTone.POSITIVE,
                progressSteps = 3,
                showProgressDots = true
            )

            DetectorPhase.CADENCE_LOCKING -> MeasureGuidanceState(
                instruction = "Keep holding still",
                detailHint = "Reading the ticking seconds…",
                tone = GuidanceTone.ACTIVE,
                progressSteps = telemetry.ticksLocked.coerceIn(1, 3),
                showProgressDots = true
            )

            DetectorPhase.SCANNING -> {
                if (!telemetry.isSteady || telemetry.anchorMotion >= 0.045f) {
                    MeasureGuidanceState(
                        instruction = "Hold steadier",
                        detailHint = "Rest your wrist or elbows for a steady shot",
                        tone = GuidanceTone.CAUTION
                    )
                } else {
                    MeasureGuidanceState(
                        instruction = "Center watch in box",
                        detailHint = "Fit the time display inside the frame · Tap to focus",
                        tone = GuidanceTone.NEUTRAL
                    )
                }
            }

            DetectorPhase.WATCHING -> {
                if (!telemetry.isSteady) {
                    MeasureGuidanceState(
                        instruction = "Hold steadier",
                        detailHint = "Small movement slows down reading",
                        tone = GuidanceTone.CAUTION
                    )
                } else if (watchingSecondsElapsed >= 5) {
                    MeasureGuidanceState(
                        instruction = "Hold steady — check glare or focus",
                        detailHint = "Tap the display to focus, or tilt to reduce glare",
                        tone = GuidanceTone.CAUTION
                    )
                } else {
                    MeasureGuidanceState(
                        instruction = "Hold still",
                        detailHint = "Waiting for the seconds to tick · Tap to focus",
                        tone = GuidanceTone.POSITIVE
                    )
                }
            }

            DetectorPhase.COOLDOWN,
            DetectorPhase.PAUSED -> error("Handled above")
        }
    }

    fun resolvePulseStatus(isSteady: Boolean, phase: DetectorPhase): Pair<String, Boolean> {
        return when {
            !isSteady -> "Too much movement" to true
            phase == DetectorPhase.CADENCE_LOCKING || phase == DetectorPhase.CAPTURING -> "Tick locked" to false
            else -> "Steady" to false
        }
    }

    fun resolveNextWatch(watches: List<Watch>, currentWatchId: String?): Watch? {
        if (currentWatchId == null || watches.isEmpty()) return null
        val index = watches.indexOfFirst { it.id == currentWatchId }
        if (index < 0 || index + 1 >= watches.size) return null
        return watches[index + 1]
    }
}
