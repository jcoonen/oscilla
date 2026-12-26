package com.jeffcoonen.oscilla

import com.jeffcoonen.oscilla.camera.DetectorPhase
import com.jeffcoonen.oscilla.camera.FocusStatus
import com.jeffcoonen.oscilla.camera.OpticalLiveTelemetry
import com.jeffcoonen.oscilla.data.Watch
import com.jeffcoonen.oscilla.ui.GuidanceTone
import com.jeffcoonen.oscilla.ui.MeasureGuidance
import com.jeffcoonen.oscilla.ui.VAULT_HEADER_ITEM_COUNT
import com.jeffcoonen.oscilla.ui.resolveVaultScrollTargetIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasureGuidanceTest {

    private fun telemetry(
        phase: DetectorPhase = DetectorPhase.SCANNING,
        isSteady: Boolean = true,
        anchorMotion: Float = 0.01f,
        focusStatus: FocusStatus = FocusStatus.CONTINUOUS,
        ticksLocked: Int = 0,
        hasMacroLens: Boolean = false,
        isMacroActive: Boolean = false
    ) = OpticalLiveTelemetry(
        phase = phase,
        secondsDelta = 0f,
        anchorMotion = anchorMotion,
        threshold = 0.032f,
        isSteady = isSteady,
        livePreviewDigits = "",
        ticksLocked = ticksLocked,
        focusStatus = focusStatus,
        hasMacroLens = hasMacroLens,
        isMacroActive = isMacroActive
    )

    @Test
    fun resolve_pausedFlagOrPausedPhase_returnsPausedGuidance() {
        val fromFlag = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.CAPTURING, focusStatus = FocusStatus.TOO_CLOSE),
            isPaused = true,
            watchingSecondsElapsed = 10
        )
        assertEquals("Paused", fromFlag.instruction)
        assertEquals("Tap Resume when ready", fromFlag.detailHint)
        assertEquals(GuidanceTone.NEUTRAL, fromFlag.tone)
        assertFalse(fromFlag.showProgressDots)

        val fromPhase = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.PAUSED),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Paused", fromPhase.instruction)
        assertEquals("Tap Resume when ready", fromPhase.detailHint)
        assertEquals(GuidanceTone.NEUTRAL, fromPhase.tone)
    }

    @Test
    fun resolve_cooldownPhase_returnsReadyForNextReading() {
        val state = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.COOLDOWN, focusStatus = FocusStatus.TOO_CLOSE),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Ready for next reading…", state.instruction)
        assertEquals("Keep the watch display inside the box", state.detailHint)
        assertEquals(GuidanceTone.ACTIVE, state.tone)
        assertFalse(state.showProgressDots)
    }

    @Test
    fun resolve_tooCloseFocus_promptsMacroWhenAvailableAndInactive() {
        val withMacroAvailable = MeasureGuidance.resolve(
            telemetry = telemetry(
                phase = DetectorPhase.WATCHING,
                focusStatus = FocusStatus.TOO_CLOSE,
                hasMacroLens = true,
                isMacroActive = false
            ),
            isPaused = false,
            watchingSecondsElapsed = 8
        )
        assertEquals("Move slightly back", withMacroAvailable.instruction)
        assertEquals("Pull back a little, or tap Macro", withMacroAvailable.detailHint)
        assertEquals(GuidanceTone.WARNING, withMacroAvailable.tone)

        val withoutMacro = MeasureGuidance.resolve(
            telemetry = telemetry(
                phase = DetectorPhase.SCANNING,
                focusStatus = FocusStatus.TOO_CLOSE,
                hasMacroLens = false,
                isMacroActive = false
            ),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Move slightly back", withoutMacro.instruction)
        assertEquals("Pull back a little and increase Zoom", withoutMacro.detailHint)
        assertEquals(GuidanceTone.WARNING, withoutMacro.tone)

        val macroAlreadyActive = MeasureGuidance.resolve(
            telemetry = telemetry(
                phase = DetectorPhase.CADENCE_LOCKING,
                focusStatus = FocusStatus.TOO_CLOSE,
                hasMacroLens = true,
                isMacroActive = true
            ),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Move slightly back", macroAlreadyActive.instruction)
        assertEquals("Pull back a little and increase Zoom", macroAlreadyActive.detailHint)
        assertEquals(GuidanceTone.WARNING, macroAlreadyActive.tone)
    }

    @Test
    fun resolve_capturingPhase_showsAllThreeProgressDots() {
        val state = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.CAPTURING, ticksLocked = 2),
            isPaused = false,
            watchingSecondsElapsed = 2
        )
        assertEquals("Got it — reading time…", state.instruction)
        assertEquals("Almost done", state.detailHint)
        assertEquals(GuidanceTone.POSITIVE, state.tone)
        assertTrue(state.showProgressDots)
        assertEquals(3, state.progressSteps)
        assertEquals(3, state.totalSteps)
    }

    @Test
    fun resolve_cadenceLocking_clampsProgressDotsBetweenOneAndThree() {
        listOf(0 to 1, 1 to 1, 2 to 2, 3 to 3, 5 to 3).forEach { (ticks, expectedDots) ->
            val state = MeasureGuidance.resolve(
                telemetry = telemetry(phase = DetectorPhase.CADENCE_LOCKING, ticksLocked = ticks),
                isPaused = false,
                watchingSecondsElapsed = 1
            )
            assertEquals("Keep holding still", state.instruction)
            assertEquals("Reading the ticking seconds…", state.detailHint)
            assertEquals(GuidanceTone.ACTIVE, state.tone)
            assertTrue(state.showProgressDots)
            assertEquals(expectedDots, state.progressSteps)
            assertEquals(3, state.totalSteps)
        }
    }

    @Test
    fun resolve_scanningPhase_handlesUnsteadyAnchorMotionAndSteadyCentering() {
        val unsteady = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.SCANNING, isSteady = false, anchorMotion = 0.01f),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Hold steadier", unsteady.instruction)
        assertEquals("Rest your wrist or elbows for a steady shot", unsteady.detailHint)
        assertEquals(GuidanceTone.CAUTION, unsteady.tone)

        val highMotion = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.SCANNING, isSteady = true, anchorMotion = 0.045f),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Hold steadier", highMotion.instruction)
        assertEquals("Rest your wrist or elbows for a steady shot", highMotion.detailHint)
        assertEquals(GuidanceTone.CAUTION, highMotion.tone)

        val steady = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.SCANNING, isSteady = true, anchorMotion = 0.044f),
            isPaused = false,
            watchingSecondsElapsed = 0
        )
        assertEquals("Center watch in box", steady.instruction)
        assertEquals("Fit the time display inside the frame · Tap to focus", steady.detailHint)
        assertEquals(GuidanceTone.NEUTRAL, steady.tone)
    }

    @Test
    fun resolve_watchingPhase_handlesUnsteadyGlareTipAfterFiveSecondsAndHoldStill() {
        val unsteady = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.WATCHING, isSteady = false),
            isPaused = false,
            watchingSecondsElapsed = 10
        )
        assertEquals("Hold steadier", unsteady.instruction)
        assertEquals("Small movement slows down reading", unsteady.detailHint)
        assertEquals(GuidanceTone.CAUTION, unsteady.tone)

        val glareHint = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.WATCHING, isSteady = true),
            isPaused = false,
            watchingSecondsElapsed = 5
        )
        assertEquals("Hold steady — check glare or focus", glareHint.instruction)
        assertEquals("Tap the display to focus, or tilt to reduce glare", glareHint.detailHint)
        assertEquals(GuidanceTone.CAUTION, glareHint.tone)

        val waiting = MeasureGuidance.resolve(
            telemetry = telemetry(phase = DetectorPhase.WATCHING, isSteady = true),
            isPaused = false,
            watchingSecondsElapsed = 4
        )
        assertEquals("Hold still", waiting.instruction)
        assertEquals("Waiting for the seconds to tick · Tap to focus", waiting.detailHint)
        assertEquals(GuidanceTone.POSITIVE, waiting.tone)
    }

    @Test
    fun resolvePulseStatus_returnsExpectedLabelAndWarningFlag() {
        DetectorPhase.entries.forEach { phase ->
            assertEquals(
                "Too much movement" to true,
                MeasureGuidance.resolvePulseStatus(isSteady = false, phase = phase)
            )
        }

        assertEquals(
            "Tick locked" to false,
            MeasureGuidance.resolvePulseStatus(isSteady = true, phase = DetectorPhase.CADENCE_LOCKING)
        )
        assertEquals(
            "Tick locked" to false,
            MeasureGuidance.resolvePulseStatus(isSteady = true, phase = DetectorPhase.CAPTURING)
        )

        listOf(
            DetectorPhase.SCANNING,
            DetectorPhase.WATCHING,
            DetectorPhase.COOLDOWN,
            DetectorPhase.PAUSED
        ).forEach { phase ->
            assertEquals(
                "Steady" to false,
                MeasureGuidance.resolvePulseStatus(isSteady = true, phase = phase)
            )
        }
    }

    @Test
    fun resolveNextWatch_returnsImmediateSuccessorOrNull() {
        val w1 = Watch(id = "w1", brand = "DigitalLab", model = "Chrono-01")
        val w2 = Watch(id = "w2", brand = "DigitalLab", model = "Chrono-02")
        val w3 = Watch(id = "w3", brand = "DigitalLab", model = "Chrono-03")
        val watches = listOf(w1, w2, w3)

        assertEquals(w2, MeasureGuidance.resolveNextWatch(watches, "w1"))
        assertEquals(w3, MeasureGuidance.resolveNextWatch(watches, "w2"))
        assertNull(MeasureGuidance.resolveNextWatch(watches, "w3"))
        assertNull(MeasureGuidance.resolveNextWatch(watches, null))
        assertNull(MeasureGuidance.resolveNextWatch(watches, "unknown"))
        assertNull(MeasureGuidance.resolveNextWatch(emptyList(), "w1"))
        assertNull(MeasureGuidance.resolveNextWatch(listOf(w1), "w1"))
    }

    @Test
    fun resolvedGuidanceAndPulseStrings_containNoBannedInternalJargon() {
        val bannedTerms = listOf("1 Hz", "1.000 Hz", "PHASE LOCKED", "COOLDOWN", "ALIGNING", "Δ")
        val allStrings = mutableListOf<String>()

        for (phase in DetectorPhase.entries) {
            for (focus in FocusStatus.entries) {
                for (paused in listOf(false, true)) {
                    for (steady in listOf(false, true)) {
                        for (macroLens in listOf(false, true)) {
                            for (macroActive in listOf(false, true)) {
                                for (ticks in listOf(0, 1, 2, 3)) {
                                    for (motion in listOf(0.01f, 0.05f)) {
                                        for (elapsed in listOf(0, 5)) {
                                            val state = MeasureGuidance.resolve(
                                                telemetry = telemetry(
                                                    phase = phase,
                                                    isSteady = steady,
                                                    anchorMotion = motion,
                                                    focusStatus = focus,
                                                    ticksLocked = ticks,
                                                    hasMacroLens = macroLens,
                                                    isMacroActive = macroActive
                                                ),
                                                isPaused = paused,
                                                watchingSecondsElapsed = elapsed
                                            )
                                            allStrings += state.instruction
                                            allStrings += state.detailHint
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            allStrings += MeasureGuidance.resolvePulseStatus(isSteady = true, phase = phase).first
            allStrings += MeasureGuidance.resolvePulseStatus(isSteady = false, phase = phase).first
        }

        allStrings.distinct().forEach { text ->
            bannedTerms.forEach { banned ->
                assertFalse(
                    "Guidance string '$text' must not contain banned jargon '$banned'",
                    text.contains(banned, ignoreCase = true)
                )
            }
        }
    }

    @Test
    fun resolveVaultScrollTargetIndex_mapsFirstWatchToTopAndLaterWatchesPastHeader() {
        val watchIds = listOf("w1", "w2", "w3", "w4")

        assertNull(resolveVaultScrollTargetIndex(watchIds, null))
        assertNull(resolveVaultScrollTargetIndex(watchIds, "missing"))
        assertNull(resolveVaultScrollTargetIndex(emptyList(), "w1"))

        assertEquals(0, resolveVaultScrollTargetIndex(watchIds, "w1"))
        assertEquals(VAULT_HEADER_ITEM_COUNT + 1, resolveVaultScrollTargetIndex(watchIds, "w2"))
        assertEquals(VAULT_HEADER_ITEM_COUNT + 3, resolveVaultScrollTargetIndex(watchIds, "w4"))
    }
}
