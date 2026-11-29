package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BoxCheckMachineTest {
    private fun run(trace: List<SpiroSample>): Pair<BoxCheckMachine, List<PromptEvent>> {
        val m = BoxCheckMachine()
        val events = mutableListOf<PromptEvent>()
        trace.forEach { events += m.onSample(it) }
        return m to events
    }

    @Test
    fun freeVentGivesOkWithTau() {
        val (m, events) = run(GuidedTraceBuilder().boxCheck(tauS = 0.2).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.Ok, meta.status)
        assertEquals(0.2, assertNotNull(meta.tauS), 0.06)
        assertEquals(1000.0, meta.baselineHpa, 0.01)
        assertTrue(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_HOLD) in events)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_OK), events.last())
    }

    @Test
    fun continuedBlowingAfterBarFullStillFitsFromThePeak() {
        // Bar fills at ~2 s into the 4.5 s blow; the person keeps blowing 2 s more, then holds.
        val trace = GuidedTraceBuilder().quiet(8.5).overpressure(4.5, 3.0).decay(3.0, 3.0, 0.2).build()
        val (m, _) = run(trace)
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.Ok, meta.status)
        assertEquals(0.2, assertNotNull(meta.tauS), 0.06)
    }

    @Test
    fun holdEndsAtTheCapWhenPressureKeepsRising() {
        val trace = GuidedTraceBuilder().quiet(8.5).overpressure(20.0, 3.0).build()
        val (m, _) = run(trace)
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
    }

    @Test
    fun closingTheLidDoesNotEnterTheZeroPoint() {
        // Lid pressed shut 1 s after the tap: +0.8 hPa for a second, then the box is quiet.
        val trace = GuidedTraceBuilder().quiet(1.0).overpressure(1.0, 0.8).quiet(7.0)
            .overpressure(2.5, 3.0).decay(3.0, 3.0, 0.2).build()
        val m = BoxCheckMachine()
        var zeroingAnnouncedAtS: Double? = null
        for (s in trace) {
            val events = m.onSample(s)
            if (PromptEvent.Say(GuidedPromptsDe.ZEROING) in events) zeroingAnnouncedAtS = s.timestampNs / 1e9
        }
        assertTrue(assertNotNull(zeroingAnnouncedAtS) >= GuidedTuning.BOX_SETTLE_MIN_S)
        val meta = assertNotNull(m.result).meta
        assertEquals(1000.0, meta.baselineHpa, 0.01)
        assertEquals(BoxCheckStatus.Ok, meta.status)
    }

    @Test
    fun boxCloseIsAnnouncedFirst() {
        val events = BoxCheckMachine().onSample(SpiroSample(0L, 1000.0))
        assertEquals(listOf<PromptEvent>(PromptEvent.Say(GuidedPromptsDe.BOX_CLOSE)), events)
    }

    @Test
    fun blockedVentIsFlagged() {
        val (m, events) = run(GuidedTraceBuilder().boxCheck(tauS = 2.0).build())
        assertEquals(BoxCheckStatus.Blocked, assertNotNull(m.result).meta.status)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_BLOCKED), events.last())
    }

    @Test
    fun fieldBoxCheckMeasuresTheVentNotTheLungTail() {
        val (m, _) = run(FieldBoxCheck20261129.samples())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.Ok, meta.status)
        assertTrue(assertNotNull(meta.tauS) < 0.5, "tau=${meta.tauS}")
    }

    @Test
    fun reInhaleDuringHoldIsPoorFit() {
        val trace = GuidedTraceBuilder().quiet(8.5).overpressure(2.5, 3.0)
            .decay(0.1, 3.0, 2.0).overpressure(4.0, -2.0).build()
        val (m, events) = run(trace)
        assertEquals(BoxCheckStatus.PoorFit, assertNotNull(m.result).meta.status)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED), events.last())
    }

    @Test
    fun noBlowTimesOut() {
        val (m, events) = run(GuidedTraceBuilder().quiet(30.0).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        assertEquals(BoxCheckStatus.NoBlow, assertNotNull(m.result).meta.status)
        assertTrue(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED) in events)
    }

    @Test
    fun noisyZeroingTimesOut() {
        val (m, events) = run(GuidedTraceBuilder().tidal(8, 2.0).build())
        assertEquals(BoxCheckMachine.Phase.Done, m.phase)
        val meta = assertNotNull(m.result).meta
        assertEquals(BoxCheckStatus.PoorFit, meta.status)
        assertEquals(null, meta.tauS)
        assertEquals(PromptEvent.Say(GuidedPromptsDe.BOX_CHECK_FAILED), events.last())
    }

    @Test
    fun samplesAreKept() {
        val m = BoxCheckMachine()
        var fed = 0
        for (sample in GuidedTraceBuilder().boxCheck().build()) {
            if (m.phase == BoxCheckMachine.Phase.Done) break
            m.onSample(sample)
            fed++
        }
        assertEquals(fed, assertNotNull(m.result).samples.size)
    }
}
