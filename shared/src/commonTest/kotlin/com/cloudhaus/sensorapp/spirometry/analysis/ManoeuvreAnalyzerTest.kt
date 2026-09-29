package com.cloudhaus.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ManoeuvreAnalyzerTest {
    private fun series(samples: List<com.cloudhaus.sensorapp.spirometry.capture.SpiroSample>) =
        SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)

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
    fun windowHintBoundsFetOnNoisyLongRecording() {
        // Drift starting post-blow at te>7.5 s (after the natural blow ends, when flow is in its quiet tail)
        // with slope 0.15 L/s keeps flow above END_FLOW_LS throughout the tail. The unbounded
        // trailing-edge search reaches end-of-recording and FET runs long. The window hint must cap it to < 9 s.
        val samples = SyntheticManoeuvre.pressureTrace(
            totalS = 20.0,
            mutate = { te, v -> if (te > 7.5) v + (te - 7.5) * 0.15 else v },
        )
        val series = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        val unbounded = assertNotNull(ManoeuvreAnalyzer.analyze(series))
        val bounded = assertNotNull(ManoeuvreAnalyzer.analyze(series, exhaleWindowS = 0.5..9.0))
        assertTrue(unbounded.fetS > 7.0, "drift should inflate unbounded FET, got ${unbounded.fetS}")
        assertTrue(bounded.fetS < 9.0, "window must bound FET, got ${bounded.fetS}")
        assertEquals(unbounded.pefLs, bounded.pefLs, 0.01)
    }
}
