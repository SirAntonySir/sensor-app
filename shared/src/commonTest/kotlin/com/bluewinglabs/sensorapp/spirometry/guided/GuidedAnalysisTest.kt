package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuidedAnalysisTest {
    private val conductorTest = GuidedSessionConductorTest()

    @Test
    fun storedAttemptReproducesLiveMetricsAsCurve() {
        val io = FakeSpiroFileIo()
        val c = conductorTest.conductor(io)
        // Leaky box -> no leak correction, so live and stored analysis share the v5 path.
        val t0 = conductorTest.startSession(c, tauS = 1.5)
        assertNull(c.leakTauS)
        conductorTest.feed(c, conductorTest.happyAttemptTrace(t0))
        val live = assertNotNull(assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).metrics)

        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), c.sessionId!!, 0))
        assertTrue(stored.uncalibrated, "no calibration id yet -> uncalibrated")
        assertEquals(live.fvcL, stored.curve.metrics.fvcL, 1e-9)
        assertEquals(live.pefLs, stored.curve.metrics.pefLs, 1e-9)
        assertTrue(stored.curve.expiratory.isNotEmpty())
    }

    @Test
    fun storedForcedInhaleWindowYieldsInspiratoryLimb() {
        val io = FakeSpiroFileIo()
        val c = conductorTest.conductor(io)
        val t0 = conductorTest.startSession(c)
        // Real-box scale: 4 L blow at k = 0.4, then breathe the box back in.
        val trace = GuidedTraceBuilder(t0S = t0)
            .quiet(0.5).overpressure(2.5, 4.0).quiet(3.0)
            .tidal(3, 0.8).quiet(0.3).inhale(1.5).forcedExhale(kLPerHpa = 0.4)
            .forcedInhale(fromL = 4.0, toL = 0.0, kLPerHpa = 0.4).quiet(6.0)
            .build()
        conductorTest.feed(c, trace)
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        val sid = c.sessionId!!
        val meta = assertNotNull(SpirometrySessionStore(io).attemptMeta(sid, 0))
        assertNotNull(meta.forcedInhaleStartNs)
        assertNotNull(meta.forcedInhaleEndNs)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertTrue(stored.curve.inspiratory.isNotEmpty())
        assertTrue(assertNotNull(stored.curve.pifLs) > 1.0)
    }

    @Test
    fun missingAttemptGivesNoCurve() {
        assertNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(FakeSpiroFileIo()), "session-1", 0))
    }
}
