package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA_S
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurveBuilder
import com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessing
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        assertNull(c.boxTauS)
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
            .tidal(3, 0.8).quiet(0.3).inhale(1.5).forcedExhale(kLPerHpaS = 0.4)
            .forcedInhale(fromL = 4.0, toL = 0.0, kLPerHpaS = 0.4).quiet(6.0)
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

    /** Runs one happy attempt; returns the io, session id and the store. */
    private fun recorded(tauS: Double): Triple<FakeSpiroFileIo, String, GuidedSessionConductor> {
        val io = FakeSpiroFileIo()
        val c = conductorTest.conductor(io)
        val t0 = conductorTest.startSession(c, tauS = tauS)
        conductorTest.feed(c, conductorTest.happyAttemptTrace(t0))
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        return Triple(io, c.sessionId!!, c)
    }

    /** Rewrites attempt 0's calibration fields to simulate older / calibrated recordings. */
    private fun setCalibration(io: FakeSpiroFileIo, sid: String, id: String?, k: Double?) {
        val store = SpirometrySessionStore(io)
        val meta = assertNotNull(store.attemptMeta(sid, 0))
        store.appendAttempt(
            sid,
            store.attemptSamples(sid, 0),
            meta.copy(calibrationId = id, calibrationLPerHpaS = k),
        )
    }

    @Test
    fun correctedStoredMatchesLiveMetrics() {
        val (io, sid, c) = recorded(tauS = 8.0)
        assertNotNull(c.boxTauS, "tight box must yield a correction")
        val live = assertNotNull(assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).metrics)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertTrue(stored.boxTauMeasured)
        assertEquals(live.fvcL, stored.curve.metrics.fvcL, 1e-9)
        assertEquals(live.pefLs, stored.curve.metrics.pefLs, 1e-9)
    }

    @Test
    fun legacyAttemptMatchesV5() {
        val (io, sid, _) = recorded(tauS = 1.5)
        setCalibration(io, sid, null, null)
        val store = SpirometrySessionStore(io)
        val meta = assertNotNull(store.attemptMeta(sid, 0))
        val samples = store.attemptSamples(sid, 0)
        val expected = assertNotNull(
            FlowVolumeCurveBuilder.build(
                SignalProcessing.toSeries(samples, assertNotNull(meta.baselinePressureHpa), DEFAULT_K_L_PER_HPA_S),
                assertNotNull(GuidedAnalysis.exhaleWindowS(samples, meta.exhaleStartNs, meta.exhaleEndNs)),
                GuidedAnalysis.forcedInhaleWindowS(samples, meta.forcedInhaleStartNs, meta.forcedInhaleEndNs),
            ),
        )
        val stored = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertTrue(stored.uncalibrated)
        assertFalse(stored.boxTauMeasured)
        assertNull(stored.calibrationId)
        assertEquals(expected.metrics.fvcL, stored.curve.metrics.fvcL, 1e-12)
        assertEquals(expected.metrics.pefLs, stored.curve.metrics.pefLs, 1e-12)
    }

    @Test
    fun developerFactorAppliesToUncalibrated() {
        val (io, sid, _) = recorded(tauS = 1.5)
        setCalibration(io, sid, null, null)
        val store = SpirometrySessionStore(io)
        val a = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0, CalibrationSetting("x", 0.2)))
        val b = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0, CalibrationSetting("x", 0.4)))
        assertEquals(b.curve.metrics.fvcL / 2, a.curve.metrics.fvcL, 1e-6)
        assertFalse(a.uncalibrated)
        assertEquals("x", a.calibrationId)
    }

    @Test
    fun ownCalibrationWins() {
        val (io, sid, _) = recorded(tauS = 1.5)
        setCalibration(io, sid, "a", 0.3)
        val store = SpirometrySessionStore(io)
        val withSetting = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0, CalibrationSetting("x", 0.2)))
        val without = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertEquals(without.curve.metrics.fvcL, withSetting.curve.metrics.fvcL, 1e-12)
        assertEquals("a", withSetting.calibrationId)
        assertFalse(withSetting.uncalibrated)
    }

    @Test
    fun okBoxCheckCorrects() {
        val (io, sid, _) = recorded(tauS = 8.0)
        val store = SpirometrySessionStore(io)
        val corrected = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertTrue(corrected.boxTauMeasured)
        val session = assertNotNull(store.session(sid))
        store.updateSession(session.copy(boxCheck = null))
        val plain = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertFalse(plain.boxTauMeasured)
        assertTrue(corrected.curve.metrics.fvcL > plain.curve.metrics.fvcL)
    }

    @Test
    fun leakyBoxCheckDoesNotCorrect() {
        val (io, sid, _) = recorded(tauS = 1.5)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertFalse(stored.boxTauMeasured)
    }

    @Test
    fun missingAttemptGivesNoCurve() {
        assertNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(FakeSpiroFileIo()), "session-1", 0))
    }
}
