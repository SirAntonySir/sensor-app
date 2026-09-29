package com.cloudhaus.sensorapp.spirometry.guided

import com.cloudhaus.sensorapp.spirometry.capture.SpiroSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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
        assertEquals(GuidedAttemptMachine.Phase.MaxInhale, m.phase)
        assertTrue(events.contains(PromptEvent.Say(GuidedPromptsDe.MAX_INHALE)))
    }

    @Test
    fun instructionTextFollowsPhase() {
        val m = machine()
        assertEquals(GuidedPromptsDe.READY, m.instructionDe)
        feed(m, GuidedTraceBuilder().quiet(0.5).overpressure(2.3, 120.0).build())
        assertEquals(GuidedPromptsDe.ZEROING, m.instructionDe)
    }
}
