package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class QualityCheckerTest {
    private fun analyzed(samples: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>):
        Pair<FlowVolumeSeries, SpiroMetrics> {
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        return s to assertNotNull(ManoeuvreAnalyzer.analyze(s))
    }

    @Test
    fun cleanBlowIsAcceptable() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace())
        val q = QualityChecker.check(s, m)
        assertTrue(q.acceptable, "unexpected issues: ${q.issues}")
    }

    @Test
    fun slowLeakInStartIsHesitant() {
        // 0.35 L/s dribble for 1 s before the real blow => BEV ≈ 0.35 L (> 0.10 L and > 5 % of 4 L)
        val samples = SyntheticManoeuvre.pressureTrace(leadInS = 2.0) { te, v ->
            if (te < 0) 0.0 else v
        }.let { trace ->
            trace.map { sample ->
                val t = sample.timestampNs / 1e9
                val dribble = when {
                    t < 1.0 -> 0.0
                    t < 2.0 -> 0.35 * (t - 1.0)
                    else -> 0.35
                }
                sample.copy(pressureHpa = sample.pressureHpa + dribble / 0.01)
            }
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.HesitantStart in QualityChecker.check(s, m).issues)
    }

    @Test
    fun truncatedBlowIsTooShort() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace(totalS = 2.2))
        assertTrue(QualityIssue.TooShort in QualityChecker.check(s, m).issues)
    }

    @Test
    fun coughNotchDetected() {
        // Freeze volume for 150 ms at te=0.4 (flow collapses), then snap back (flow spike).
        val samples = SyntheticManoeuvre.pressureTrace { te, v ->
            if (te in 0.4..0.55) SyntheticManoeuvre.volumeAt(0.4, 4.0, 8.0, 0.08) else v
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.Cough in QualityChecker.check(s, m).issues)
    }

    @Test
    fun pressureCollapseIsLeak() {
        // After te=1.5 s the volume signal decays 0.3 L/s for 0.5 s — box is leaking.
        val samples = SyntheticManoeuvre.pressureTrace { te, v ->
            when {
                te < 1.5 -> v
                te < 2.0 -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.3 * (te - 1.5)
                else -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.15
            }
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.Leak in QualityChecker.check(s, m).issues)
    }

    @Test
    fun leakCheckSuspendedForWindowedGuidedAnalyses() {
        // Same collapsing trace: with skipLeakCheck (guided capture on a leaky
        // box, v3 interim) the Leak flag must not fire.
        val samples = SyntheticManoeuvre.pressureTrace { te, v ->
            when {
                te < 1.5 -> v
                te < 2.0 -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.3 * (te - 1.5)
                else -> SyntheticManoeuvre.volumeAt(1.5, 4.0, 8.0, 0.08) - 0.15
            }
        }
        val (s, m) = analyzed(samples)
        assertTrue(QualityIssue.Leak !in QualityChecker.check(s, m, skipLeakCheck = true).issues)
    }

    @Test
    fun weakBlowVsSessionBestIsLowEffortButStillAcceptable() {
        val (s, m) = analyzed(SyntheticManoeuvre.pressureTrace(pefLs = 4.0, fvcL = 3.8))
        val q = QualityChecker.check(s, m, sessionBestPefLs = 8.0)
        assertTrue(QualityIssue.LowEffort in q.issues)
        assertTrue(q.acceptable)
    }

    @Test
    fun feedbackStringsMatchSpec() {
        kotlin.test.assertEquals(
            "Beginnen Sie kräftiger — sofort nach dem Einatmen ausstoßen.",
            feedbackDe(QualityIssue.HesitantStart),
        )
        kotlin.test.assertEquals(
            "Pusten Sie länger weiter, auch wenn kaum noch Luft kommt.",
            feedbackDe(QualityIssue.TooShort),
        )
        kotlin.test.assertEquals(
            "Der Versuch war durch Husten gestört. Bitte wiederholen.",
            feedbackDe(QualityIssue.Cough),
        )
        kotlin.test.assertEquals(
            "Umschließen Sie das Mundstück fester mit den Lippen.",
            feedbackDe(QualityIssue.Leak),
        )
        kotlin.test.assertEquals(
            "Atmen Sie beim nächsten Mal noch kräftiger aus.",
            feedbackDe(QualityIssue.LowEffort),
        )
    }
}
