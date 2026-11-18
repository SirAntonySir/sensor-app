package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BoxCheckMachineTest {
    private fun run(trace: List<SpiroSample>): Pair<BoxCheckMachine, List<PromptEvent>> {
        val m = BoxCheckMachine(referencePeakHpa = null)
        val events = mutableListOf<PromptEvent>()
        trace.forEach { events += m.onSample(it) }
        return m to events
    }

    @Test
    fun tightBoxGivesOkWithTau() {
        val (m, events) = run(GuidedTraceBuilder().boxCheck(tauS = 8.0).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.Ok, meta.status)
        assertEquals(8.0, assertNotNull(meta.tauS), 0.8)
        assertEquals(1000.0, meta.baselineHpa, 0.01)
        assertTrue(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_HOLD) in events)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_OK), events.last())
    }

    @Test
    fun continuedBlowingAfterBarFullStillFitsFromThePeak() {
        // Bar fills at ~2 s into the 4.5 s blow; the person keeps blowing 2 s more, then holds.
        val trace = GuidedTraceBuilder().quiet(3.0).overpressure(4.5, 3.0).decay(6.0, 3.0, 8.0).build()
        val (m, _) = run(trace)
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.Ok, meta.status)
        assertEquals(8.0, assertNotNull(meta.tauS), 0.8)
    }

    @Test
    fun holdEndsAtTheCapWhenPressureKeepsRising() {
        val trace = GuidedTraceBuilder().quiet(3.0).overpressure(20.0, 3.0).build()
        val (m, _) = run(trace)
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
    }

    @Test
    fun leakyBoxIsFlagged() {
        val (m, events) = run(GuidedTraceBuilder().boxCheck(tauS = 1.5).build())
        assertEquals(BoxCheckStatus.Leaky, assertNotNull(m.result).meta.status)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_LEAKY), events.last())
    }

    @Test
    fun reInhaleDuringHoldIsPoorFit() {
        val trace = GuidedTraceBuilder().quiet(3.0).overpressure(2.5, 3.0)
            .decay(1.5, 3.0, 8.0).overpressure(4.0, -2.0).build()
        val (m, events) = run(trace)
        assertEquals(BoxCheckStatus.PoorFit, assertNotNull(m.result).meta.status)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED), events.last())
    }

    @Test
    fun noBlowTimesOut() {
        val (m, events) = run(GuidedTraceBuilder().quiet(20.0).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        assertEquals(BoxCheckStatus.NoBlow, assertNotNull(m.result).meta.status)
        assertTrue(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED) in events)
    }

    @Test
    fun noisyZeroingTimesOut() {
        val (m, events) = run(GuidedTraceBuilder().tidal(4, 2.0).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.PoorFit, meta.status)
        assertEquals(null, meta.tauS)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED), events.last())
    }

    @Test
    fun samplesAreKept() {
        val m = BoxCheckMachine(referencePeakHpa = null)
        var fed = 0
        for (sample in GuidedTraceBuilder().boxCheck().build()) {
            if (m.phase == BoxCheckMachine.Phase.Done) break
            m.onSample(sample)
            fed++
        }
        assertEquals(fed, assertNotNull(m.result).samples.size)
    }
}
