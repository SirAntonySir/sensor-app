package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GuidedAttemptMachineTest {

    private fun machine(policy: PromptPolicy = PromptPolicy.ContinuousCoaching) =
        GuidedAttemptMachine(policy, referencePeakHpa = 400.0)

    private fun feed(m: GuidedAttemptMachine, trace: List<SpiroSample>): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        trace.forEach { events += m.onSample(it) }
        return events
    }

    @Test
    fun startGestureLeadsToZeroingWithConfirm() {
        val m = machine()
        val events = feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.3, 120.0).build())
        assertIs<GuidedAttemptMachine.Phase.Zeroing>(m.phase)
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Confirm)))
        assertTrue(events.contains(PromptEvent.Haptic(HapticKind.Confirm)))
    }

    @Test
    fun zeroingRestartsUntilQuietThenReachesTidal() {
        val m = machine()
        // Gesture blow bleeds into zeroing; only after the quiet segment can 2 s complete.
        val events = feed(
            m,
            GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0).build(),
        )
        assertIs<GuidedAttemptMachine.Phase.Tidal>(m.phase)
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Start)))
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.TIDAL)))
        assertTrue(events.contains(PromptEvent.Tone(ToneKind.Countdown)))
    }

    @Test
    fun threeTidalCyclesReachMaxInhale() {
        val m = machine()
        val events = feed(
            m,
            GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
                .tidal(3, 30.0).quiet(0.5).build(),
        )
        assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.MAX_INHALE)))
    }

    @Test
    fun instructionTextFollowsPhase() {
        val m = machine()
        assertEquals(GuidedPromptsDe.READY, m.instructionDe)
        feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.3, 120.0).build())
        assertEquals(GuidedPromptsDe.ZEROING, m.instructionDe)
    }

    // Reaches MaxInhale, then continues per-test.
    private fun toInhale() = GuidedTraceBuilder()
        .quiet(0.5).overpressure(2.5, 120.0).quiet(3.0).tidal(3, 30.0).quiet(0.3)

    @Test
    fun fullHappyPathEndsInDoneWithExhaleWindow() {
        val m = machine()
        feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        val r = assertNotNull(m.result)
        assertNotNull(r.exhaleStartNs)
        assertNotNull(r.exhaleEndNs)
        assertTrue(r.exhaleEndNs!! > r.exhaleStartNs!!)
        assertTrue(r.peakOverpressureHpa > 300.0, "peak ~400 hPa, got ${r.peakOverpressureHpa}")
        assertTrue(r.samples.size > 500)
    }

    @Test
    fun forcedInhaleAfterBlowIsDetectedAndStored() {
        val m = machine()
        val events = feed(
            m,
            toInhale().inhale(60.0).forcedExhale().forcedInhale(fromL = 4.0, toL = 0.0).quiet(6.0).build(),
        )
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.FORCED_INHALE)))
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        val r = assertNotNull(m.result)
        val start = assertNotNull(r.forcedInhaleStartNs)
        assertTrue(start > r.exhaleEndNs!!)
        assertTrue(assertNotNull(r.forcedInhaleEndNs) > start)
    }

    @Test
    fun missingForcedInhaleSkipsToRecoveryWithoutAbort() {
        val m = machine()
        // Exhale plateau simply holds: no inhale within the wait timeout.
        feed(m, toInhale().inhale(60.0).forcedExhale(durationS = 8.0 + GuidedTuning.FORCED_INHALE_WAIT_S + 6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        val r = assertNotNull(m.result)
        assertNotNull(r.exhaleEndNs)
        assertEquals(null, r.forcedInhaleStartNs)
        assertEquals(null, r.forcedInhaleEndNs)
    }

    @Test
    fun exhaleTimeoutRetriesInhaleThenAborts() {
        // Field request 2026-09-29: repeat the step before giving up.
        val m = machine()
        val t1 = toInhale().inhale(60.0).quiet(9.0).build()
        val events1 = feed(m, t1)
        // First timeout: back to MaxInhale with a retry announcement, not Aborted.
        assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
        assertTrue(events1.any { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.RETRY_INHALE })
        // Second timeout (MaxInhale wait): still retrying.
        feed(m, GuidedTraceBuilder(t0S = t1.last().timestampNs / 1e9 + 0.025).quiet(16.0).build())
        assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
        // Third timeout: retries exhausted -> Aborted.
        feed(m, GuidedTraceBuilder(t0S = t1.last().timestampNs / 1e9 + 16.0 + 0.05).quiet(16.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Aborted, m.phase)
        assertNotNull(m.result) // partial samples still available for persistence
    }

    @Test
    fun boxOpenedMidExhaleEndsAttemptCleanly() {
        val m = machine()
        // Blow 2 s, then pressure steps to ambient (box opened). No forced inhale
        // follows the exhale end, so P5b waits out its timeout before Recovery.
        feed(
            m,
            toInhale().inhale(60.0).forcedExhale(durationS = 2.0).quiet(3.0)
                .quiet(9.0 + GuidedTuning.FORCED_INHALE_WAIT_S).build(),
        )
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        assertNotNull(m.result?.exhaleEndNs)
    }

    @Test
    fun timestampGapDoesNotCrashOrCorrupt() {
        val m = machine()
        val part1 = toInhale().build()
        feed(m, part1)
        // 3 s gap, then continue normally.
        val t0 = part1.last().timestampNs / 1e9 + 3.0
        feed(m, GuidedTraceBuilder(t0S = t0).inhale(60.0).forcedExhale().quiet(6.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
    }

    @Test
    fun continuousPolicyEncouragesWithSpeechEvery1500ms() {
        val m = machine(PromptPolicy.ContinuousCoaching)
        val events = feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        val says = events.count { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE_MORE }
        assertTrue(says >= 2, "expected repeated Weiter! prompts, got $says")
    }

    @Test
    fun preBowWaitEmitsExhaleRepeatNotExhaleMore() {
        // §3 P5: during the pre-blow wait the machine must repeat the start prompt
        // ("Ausstoßen! Weiter! Weiter!"), not the continuation ("Weiter! Weiter!").
        val m = machine(PromptPolicy.ContinuousCoaching)
        // Feed up through the inhale + 3.5 s wait (exhaleStartNs still null).
        val preBlow = toInhale().inhale(60.0).quiet(3.5).build()
        val preBlowEvents = feed(m, preBlow)
        // Phase must be ForcedExhale (machine entered it at end of inhale plateau).
        assertIs<GuidedAttemptMachine.Phase.ForcedExhale>(m.phase)
        // At least one EXHALE repeat fired during the wait (beyond the phase-entry one).
        val exhaleRepeats = preBlowEvents.count { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE }
        assertTrue(exhaleRepeats >= 2, "expected ≥2 EXHALE prompts (entry + ≥1 repeat), got $exhaleRepeats")
        // No EXHALE_MORE before the blow.
        assertTrue(
            preBlowEvents.none { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE_MORE },
            "EXHALE_MORE must not appear before the blow starts",
        )
        // Now blow — EXHALE_MORE should appear after exhaleStartNs is set.
        val postBlowEvents = feed(
            m,
            GuidedTraceBuilder(t0S = preBlow.last().timestampNs / 1e9 + 0.025)
                .forcedExhale().quiet(6.0).build(),
        )
        val exhaleMoreCount = postBlowEvents.count { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE_MORE }
        assertTrue(exhaleMoreCount >= 1, "expected EXHALE_MORE after blow, got $exhaleMoreCount")
    }

    @Test
    fun maxInhaleTimeoutsRetryTwiceThenAbort() {
        // Finding 2 + field request: never stall, but repeat the step before aborting.
        val m = machine()
        val preamble = toInhale().build()
        feed(m, preamble)
        assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
        var t = preamble.last().timestampNs / 1e9 + 0.025
        // Two timeouts = two retries, still in MaxInhale.
        repeat(2) {
            val ev = feed(m, GuidedTraceBuilder(t0S = t).quiet(16.0).build())
            assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase, "retry ${'$'}it should stay in MaxInhale")
            assertTrue(ev.any { e -> e is PromptEvent.Say && e.textDe == GuidedPromptsDe.RETRY_INHALE })
            t += 16.0 + 0.025
        }
        // Third timeout: give up.
        feed(m, GuidedTraceBuilder(t0S = t).quiet(16.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Aborted, m.phase)
        assertNotNull(m.result)
    }

    @Test
    fun maxInhaleProgressTracksInhaleDepth() {
        // The bar fills as the user inhales (live depth / required depth).
        val m = machine()
        val preamble = toInhale().build()
        feed(m, preamble)
        // Inhale to half the required depth (required = 0.10 * 400 = 40 hPa).
        feed(
            m,
            GuidedTraceBuilder(t0S = preamble.last().timestampNs / 1e9 + 0.025)
                .inhale(20.0, fallS = 0.5, holdS = 0.1).build(),
        )
        val p = assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
        assertTrue(p.progress in 0.35..0.65, "half-depth inhale should half-fill the bar, got ${'$'}{p.progress}")
    }

    @Test
    fun earlyBlowDuringTidalStartsForcedExhale() {
        // Field 2026-09-29 (sessions 18:22/18:36): users blow early during the
        // calm phases; that is an eager manoeuvre, not an abort wish.
        val m = machine()
        feed(
            m,
            GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(3.0)
                .tidal(1, 30.0).overpressure(2.5, 150.0).build(),
        )
        assertIs<GuidedAttemptMachine.Phase.ForcedExhale>(m.phase)
        val start = assertNotNull(m.exhaleStartNsOrNull, "early blow must mark the exhale start")
        // The start marker must sit near the blow ONSET, not at gesture completion ~1.5 s later.
        val blowOnsetNs = ((0.5 + 2.5 + 3.0 + 4.0) * 1e9).toLong() // segments before the blow
        assertTrue(
            start - blowOnsetNs < 500_000_000L,
            "exhale start ${((start - blowOnsetNs) / 1e6)} ms after blow onset — too late",
        )
    }

    @Test
    fun earlyBlowDuringMaxInhaleStartsForcedExhale() {
        val m = machine()
        feed(m, toInhale().overpressure(2.5, 150.0).build())
        assertIs<GuidedAttemptMachine.Phase.ForcedExhale>(m.phase)
        assertNotNull(m.exhaleStartNsOrNull)
    }

    @Test
    fun readyPhaseIsAnnouncedByVoice() {
        // Field 2026-09-29: users waited 8-13 s in Ready because the start
        // instruction was screen-only inside the closed box.
        val m = machine()
        val events = feed(m, GuidedTraceBuilder().quiet(0.2).build())
        assertEquals(1, events.count { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.READY })
    }

    @Test
    fun pausesOnlyPolicyEncouragesWithTonesNotSpeech() {
        val m = machine(PromptPolicy.PausesOnly)
        val events = feed(m, toInhale().inhale(60.0).forcedExhale().quiet(6.0).build())
        assertTrue(events.none { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE_MORE })
        assertTrue(events.count { it == PromptEvent.Tone(ToneKind.Encourage) } >= 2)
        // Phase announcements are policy-independent (design §2).
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.EXHALE)))
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.RECOVERY)))
    }

    @Test
    fun phaseExitWaitsForInstructionGrace() {
        // Field feedback 2026-09-29: transitions fired while the announcement
        // was still being spoken. A phase may not exit before
        // INSTRUCTION_GRACE_S even if its signal condition is already met.
        val m = machine()
        // Zeroing completes at a known time; the quiet segment is exactly the
        // 2 s window, so Tidal entry coincides with the end of the prefix.
        val prefix = GuidedTraceBuilder().quiet(0.5).overpressure(2.5, 120.0).quiet(2.0).build()
        feed(m, prefix)
        assertIs<GuidedAttemptMachine.Phase.Tidal>(m.phase)
        // Three very fast breath cycles: signal condition met after ~2.4 s.
        val t0 = prefix.last().timestampNs / 1e9 + 0.025
        feed(m, GuidedTraceBuilder(t0S = t0).tidal(3, 30.0, periodS = 0.8).build())
        assertIs<GuidedAttemptMachine.Phase.Tidal>(
            m.phase,
            "exit before the 3 s instruction grace must not happen",
        )
        // After the grace elapses the pending condition releases the phase.
        feed(m, GuidedTraceBuilder(t0S = t0 + 2.4 + 0.025).tidal(1, 30.0, periodS = 0.8).quiet(0.5).build())
        assertIs<GuidedAttemptMachine.Phase.MaxInhale>(m.phase)
    }

    @Test
    fun realBoxBlowIsNotTruncatedAtOneSecond() {
        // Regression for the 2026-09-29 field failure: a real box produces
        // ~11 hPa peak overpressure (not the synthetic 400), so the old
        // absolute 2.5 hPa/s live-plateau threshold ended this very blow
        // after 1.2 s while pressure was still rising.
        val base = RealBoxTraces.BASELINE_HPA
        val m = GuidedAttemptMachine(
            PromptPolicy.ContinuousCoaching,
            referencePeakHpa = RealBoxTraces.REFERENCE_PEAK_HPA,
        )
        // Synthetic approach phases at real-box scale...
        val prefix = GuidedTraceBuilder(baselineHpa = base)
            .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0)
            .tidal(3, 1.0).quiet(0.3).inhale(2.0).build()
        feed(m, prefix)
        assertIs<GuidedAttemptMachine.Phase.ForcedExhale>(m.phase)
        // ...then the REAL recorded blow, spliced onto the timeline.
        val real = RealBoxTraces.attempt0Exhale(prefix.last().timestampNs + 25_000_000L)
        feed(m, real)
        // Finish the exhale window (6 s minimum), the forced-inhale wait and recovery with quiet at baseline.
        feed(
            m,
            GuidedTraceBuilder(baselineHpa = base, t0S = real.last().timestampNs / 1e9 + 0.025)
                .quiet(6.5 + GuidedTuning.FORCED_INHALE_WAIT_S).build(),
        )
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
        val r = assertNotNull(m.result)
        val windowS = (assertNotNull(r.exhaleEndNs) - assertNotNull(r.exhaleStartNs)) / 1e9
        assertTrue(windowS >= 2.5, "real blow truncated: exhale window only $windowS s (field bug: 1.2 s)")
    }
}
