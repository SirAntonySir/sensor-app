package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuidedAttemptMachineTest {
    private fun machine(policy: PromptPolicy = PromptPolicy.ContinuousCoaching) =
        GuidedAttemptMachine(policy, referencePeakHpa = null)

    /**
     * Feeds [trace]; every identified announcement "finishes speaking" [speechS] seconds of
     * sample time after it was emitted (null = the platform never reports it).
     */
    private fun feed(m: GuidedAttemptMachine, trace: List<SpiroSample>, speechS: Double? = 2.0): List<PromptEvent> {
        val events = mutableListOf<PromptEvent>()
        val speaking = mutableMapOf<String, Long>()
        for (s in trace) {
            if (speechS != null) {
                speaking.filterValues { (s.timestampNs - it) / 1e9 >= speechS }.keys.forEach {
                    speaking.remove(it)
                    m.onSpeechFinished(it)
                }
            }
            val out = m.onSample(s)
            out.filterIsInstance<PromptEvent.Say>().mapNotNull { it.id }.forEach { speaking[it] = s.timestampNs }
            events += out
        }
        return events
    }

    /** Prepare (quiet, speech 2 s) -> armed; [nowS] of the builder is then just past arming. */
    private fun armed() = GuidedTraceBuilder().quiet(4.0)

    @Test
    fun prepareZeroesThenArmsAfterSpeechWithStartTone() {
        val m = machine()
        val trace = GuidedTraceBuilder().quiet(6.0).build()
        val early = feed(m, trace.take(40), speechS = 3.0) // 1 s: still speaking, zero not ready
        assertIs<GuidedAttemptMachine.Phase.Prepare>(m.phase)
        assertTrue(early.any { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.PREPARE && it.id != null })
        val m2 = machine()
        val events = feed(m2, trace, speechS = 3.0)
        assertIs<GuidedAttemptMachine.Phase.Armed>(m2.phase)
        assertTrue(PromptEvent.Tone(ToneKind.Start) in events)
    }

    @Test
    fun armsOnlyAfterTheAnnouncementFinished() {
        val m = machine()
        // Zero is ready after 2 s, but the announcement runs 5 s.
        feed(m, GuidedTraceBuilder().quiet(4.5).build(), speechS = 5.0)
        assertIs<GuidedAttemptMachine.Phase.Prepare>(m.phase)
    }

    @Test
    fun blowDuringAnnouncementIsIgnored() {
        val m = machine()
        val trace = GuidedTraceBuilder().quiet(1.0).ventSteady(2.0, 3.0).ventQuiet(5.0).build()
        feed(m, trace, speechS = 5.0)
        assertIs<GuidedAttemptMachine.Phase.Armed>(m.phase)
        assertNull(m.exhaleStartNsOrNull)
    }

    @Test
    fun armsByFallbackWhenSpeechNeverFinishes() {
        val m = machine()
        feed(m, GuidedTraceBuilder().quiet(GuidedTuning.SPEECH_FALLBACK_MAX_S + 1.0).build(), speechS = null)
        assertIs<GuidedAttemptMachine.Phase.Armed>(m.phase)
    }

    @Test
    fun longExhaleIsNotCutEarly() {
        val m = machine()
        val b = armed().quiet(2.0)
        val blowStartS = b.nowS
        feed(m, b.ventSteady(10.0, 3.0).ventInhale().ventQuiet(8.0).build())
        val r = assertNotNull(m.result)
        val start = assertNotNull(r.exhaleStartNs) / 1e9
        val end = assertNotNull(r.exhaleEndNs) / 1e9
        assertEquals(blowStartS, start, 0.2)
        assertTrue(end - start >= 9.5, "exhale ${end - start} s")
    }

    @Test
    fun exhaleEndedByInhaleMarksBothPhases() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0)
        val blowEndS = b.nowS
        feed(m, b.ventInhale().ventQuiet(8.0).build())
        val r = assertNotNull(m.result)
        assertEquals(blowEndS, assertNotNull(r.exhaleEndNs) / 1e9, 0.3)
        assertEquals(r.exhaleEndNs, r.forcedInhaleStartNs)
        assertNotNull(r.forcedInhaleEndNs)
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
    }

    @Test
    fun exhaleEndsOnFlowStopWithoutInhale() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0)
        val blowEndS = b.nowS
        val events = feed(m, b.ventQuiet(GuidedTuning.FORCED_INHALE_WAIT_S + 8.0).build())
        val r = assertNotNull(m.result)
        assertEquals(blowEndS, assertNotNull(r.exhaleEndNs) / 1e9, 0.3)
        assertNull(r.forcedInhaleStartNs)
        assertTrue(events.any { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.FORCED_INHALE })
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
    }

    @Test
    fun mouthOffSpikeAfterInhaleDoesNotRestartExhale() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0)
        val blowEndS = b.nowS
        // Mouth comes off mid-inhale: the suction snaps to ambient with a small puff.
        feed(m, b.ventInhale(durationS = 0.8).overpressure(0.15, 2.0).quiet(10.0).build())
        val r = assertNotNull(m.result)
        assertEquals(blowEndS, assertNotNull(r.exhaleEndNs) / 1e9, 0.3)
        assertNotNull(r.forcedInhaleEndNs)
        assertEquals(GuidedAttemptMachine.Phase.Done, m.phase)
    }

    @Test
    fun longInhaleIsNotCutAtEightSeconds() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0)
        val inhaleStartS = b.nowS
        b.ventFlow(10.0) { -2.0 }
        val inhaleEndS = b.nowS
        feed(m, b.ventQuiet(8.0).build())
        val r = assertNotNull(m.result)
        assertEquals(inhaleStartS, assertNotNull(r.forcedInhaleStartNs) / 1e9, 0.3)
        assertEquals(inhaleEndS, assertNotNull(r.forcedInhaleEndNs) / 1e9, 0.4)
    }

    @Test
    fun inhaleEndIgnoresTheSlowTailAfterTheMouthComesOff() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0).ventFlow(6.0) { -3.0 }
        val mouthOffS = b.nowS
        // Field 2026-11-29: the suction snaps most of the way back, then creeps to zero over seconds.
        feed(m, b.decay(4.0, -2.0, 1.5).quiet(8.0).build())
        val r = assertNotNull(m.result)
        assertEquals(mouthOffS, assertNotNull(r.forcedInhaleEndNs) / 1e9, 1.0)
    }

    @Test
    fun waitsForALateInhale() {
        val m = machine()
        val b = armed().quiet(2.0).ventSteady(6.0, 3.0).ventQuiet(10.0)
        val inhaleStartS = b.nowS
        feed(m, b.ventFlow(4.0) { -2.0 }.ventQuiet(8.0).build())
        val r = assertNotNull(m.result)
        assertEquals(inhaleStartS, assertNotNull(r.forcedInhaleStartNs) / 1e9, 0.3)
    }

    @Test
    fun armedTimeoutRetriesThenAborts() {
        val m = machine()
        val events = feed(m, GuidedTraceBuilder().quiet(100.0).build())
        assertEquals(GuidedAttemptMachine.Phase.Aborted, m.phase)
        val retries = events.count { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.RETRY_INHALE }
        assertEquals(GuidedTuning.STEP_RETRY_MAX, retries)
    }

    @Test
    fun noisyPrepareFallsBackToAverageZero() {
        val m = machine()
        // Breathing near the mouthpiece keeps the box from ever being quiet.
        feed(m, GuidedTraceBuilder().tidal(4, 1.0).build())
        assertIs<GuidedAttemptMachine.Phase.Armed>(m.phase)
        assertNull(m.exhaleStartNsOrNull)
    }

    @Test
    fun continuousPolicyEncouragesDuringBlow() {
        val m = machine()
        val events = feed(m, armed().quiet(2.0).ventSteady(6.0, 3.0).build())
        val more = events.filter { it == PromptEvent.Say(GuidedPromptsDe.EXHALE_MORE, interrupt = false) }
        assertTrue(more.size >= 3, "encouragements: ${more.size}")
    }

    @Test
    fun pausesOnlyPolicyEncouragesWithTones() {
        val m = machine(PromptPolicy.PausesOnly)
        val events = feed(m, armed().quiet(2.0).ventSteady(6.0, 3.0).build())
        assertTrue(events.count { it == PromptEvent.Tone(ToneKind.Encourage) } >= 3)
        assertTrue(events.none { it is PromptEvent.Say && it.textDe == GuidedPromptsDe.EXHALE_MORE })
    }

    @Test
    fun peakOverpressureIsTheBlowPeak() {
        val m = machine()
        feed(m, armed().quiet(2.0).ventSteady(6.0, 3.0).ventInhale().ventQuiet(8.0).build())
        // 3 L/s through K = 0.5 L/(hPa*s) -> 6 hPa.
        assertEquals(6.0, assertNotNull(m.result).peakOverpressureHpa, 0.2)
    }
}
