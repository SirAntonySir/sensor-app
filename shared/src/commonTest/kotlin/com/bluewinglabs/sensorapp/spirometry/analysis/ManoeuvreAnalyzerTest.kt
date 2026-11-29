package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ManoeuvreAnalyzerTest {
    private fun series(samples: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>) =
        SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.01)

    @Test
    fun recoversMetricsOfIdealBlow() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace())))
        val expectedFev1 = SyntheticManoeuvre.volumeAt(1.0, 4.0, 8.0, 0.08)
        assertEquals(4.0, m.fvcL, 0.05)                       // FVC within ~1 %
        assertEquals(expectedFev1, m.fev1L, 0.12)             // FEV1 within ~3 %
        assertEquals(m.fev1L / m.fvcL * 100, m.ratioPercent, 0.01)
        assertTrue(m.pefLs > 8.0 * 0.75, "PEF too low: ${m.pefLs}") // smoothing shaves the peak
        assertTrue(m.pefLs <= 8.0 * 1.05)
        assertTrue(m.bevL < 0.10, "clean start should have tiny BEV, got ${m.bevL}")
        assertTrue(m.plateauReached)
        assertNotNull(m.fef2575Ls)
    }

    @Test
    fun timeZeroNearRealStart() {
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace(leadInS = 1.0))))
        assertEquals(1.0, m.timeZeroS, 0.15)
    }

    @Test
    fun truncatedBlowHasNoPlateau() {
        val m = assertNotNull(
            ManoeuvreAnalyzer.analyze(series(SyntheticManoeuvre.pressureTrace(totalS = 1.0 + 1.2)))
        )
        assertTrue(!m.plateauReached)
        assertTrue(m.fetS < 6.0)
    }

    @Test
    fun windowHintMakesWindowEndTheManoeuvreEnd() {
        // v3: with a hint, the live activity end IS the manoeuvre end — the
        // model-flow criterion ends far too early on leaky-box decay
        // (field 2026-09-29: FET 2.3 s inside an 8.9 s window).
        val samples = SyntheticManoeuvre.pressureTrace(totalS = 12.0)
        val series = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.01)
        val m = assertNotNull(ManoeuvreAnalyzer.analyze(series, exhaleWindowS = 0.5..8.0))
        // endIdx = window end -> FET spans to 8.0 s minus timeZero (~1.0 s).
        assertEquals(7.0, m.fetS, 0.15)
    }

    @Test
    fun windowHintBoundsFetOnNoisyLongRecording() {
        // Late post-blow drift starting at te>13.0 s (well after the 9.0 s window end, before the 20 s
        // recording end). The natural blow decays below END_FLOW_LS at te≈2.74 s; the quiet run then extends
        // from te≈2.74 to te≈13.0 before the drift lifts flow above threshold. The unbounded trailing-edge
        // search therefore lands at the drift onset (~13 s), giving fetS ≈ 13 - timeZero > 12.
        // The window-bounded search is capped at 9.0 s, giving bounded.fetS < 9.
        // Deleting the window logic would make bounded.fetS ≈ 13 and fail the < 9.0 assertion,
        // confirming the window hint is load-bearing.
        val samples = SyntheticManoeuvre.pressureTrace(
            totalS = 20.0,
            mutate = { te, v -> if (te > 13.0) v + (te - 13.0) * 0.15 else v },
        )
        val series = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.01)
        val unbounded = assertNotNull(ManoeuvreAnalyzer.analyze(series))
        val bounded = assertNotNull(ManoeuvreAnalyzer.analyze(series, exhaleWindowS = 0.5..9.0))
        assertTrue(unbounded.fetS > 12.0, "drift at te>13.0 should inflate unbounded FET past 12, got ${unbounded.fetS}")
        assertTrue(bounded.fetS < 9.0, "window must bound FET, got ${bounded.fetS}")
        assertEquals(unbounded.pefLs, bounded.pefLs, 0.01)
    }
}
