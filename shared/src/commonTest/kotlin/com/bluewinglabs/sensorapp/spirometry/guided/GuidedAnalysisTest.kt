package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_BOX_TAU_S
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

    /** Runs one happy attempt; returns the io, session id and the conductor. */
    private fun recorded(tauS: Double = 0.2): Triple<FakeSpiroFileIo, String, GuidedSessionConductor> {
        val io = FakeSpiroFileIo()
        val c = conductorTest.conductor(io)
        val t0 = conductorTest.startSession(c, tauS = tauS)
        conductorTest.feed(c, conductorTest.happyAttemptTrace(t0))
        assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase)
        return Triple(io, c.sessionId!!, c)
    }

    /** Rewrites attempt 0's calibration fields to simulate older / calibrated recordings. */
    private fun setCalibration(io: FakeSpiroFileIo, sid: String, id: String?, k: Double?, legacyK: Double? = null) {
        val store = SpirometrySessionStore(io)
        val meta = assertNotNull(store.attemptMeta(sid, 0))
        store.appendAttempt(
            sid,
            store.attemptSamples(sid, 0),
            meta.copy(calibrationId = id, calibrationLPerHpaS = k, calibrationLPerHpa = legacyK),
        )
    }

    @Test
    fun storedAttemptReproducesLiveMetricsAsCurve() {
        val (io, sid, c) = recorded()
        val live = assertNotNull(assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).metrics)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertTrue(stored.uncalibrated, "no calibration id yet -> uncalibrated")
        assertTrue(stored.boxTauMeasured)
        assertEquals(c.boxTauS, stored.boxTauS)
        assertEquals(live.fvcL, stored.curve.metrics.fvcL, 1e-9)
        assertEquals(live.pefLs, stored.curve.metrics.pefLs, 1e-9)
        assertTrue(stored.curve.expiratory.isNotEmpty())
    }

    @Test
    fun storedForcedInhaleWindowYieldsInspiratoryLimb() {
        val (io, sid, _) = recorded()
        val meta = assertNotNull(SpirometrySessionStore(io).attemptMeta(sid, 0))
        assertNotNull(meta.forcedInhaleStartNs)
        assertNotNull(meta.forcedInhaleEndNs)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertTrue(stored.curve.inspiratory.isNotEmpty())
        assertTrue(assertNotNull(stored.curve.pifLs) > 1.0)
    }

    @Test
    fun uncalibratedAttemptUsesTheDefaultFactor() {
        val (io, sid, c) = recorded()
        setCalibration(io, sid, null, null)
        val store = SpirometrySessionStore(io)
        val meta = assertNotNull(store.attemptMeta(sid, 0))
        val samples = store.attemptSamples(sid, 0)
        val expected = assertNotNull(
            FlowVolumeCurveBuilder.build(
                SignalProcessing.toSeries(
                    samples,
                    assertNotNull(meta.baselinePressureHpa),
                    DEFAULT_K_L_PER_HPA_S,
                    boxTauS = c.boxTauS,
                ),
                assertNotNull(GuidedAnalysis.exhaleWindowS(samples, meta.exhaleStartNs, meta.exhaleEndNs)),
                GuidedAnalysis.forcedInhaleWindowS(samples, meta.forcedInhaleStartNs, meta.forcedInhaleEndNs),
            ),
        )
        val stored = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertTrue(stored.uncalibrated)
        assertNull(stored.calibrationId)
        assertEquals(expected.metrics.fvcL, stored.curve.metrics.fvcL, 1e-12)
    }

    @Test
    fun legacyLitreFactorIsIgnored() {
        val (io, sid, _) = recorded()
        setCalibration(io, sid, null, null)
        val store = SpirometrySessionStore(io)
        val plain = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        // A v6 attempt calibrated in L/hPa: the factor no longer applies.
        setCalibration(io, sid, "old", null, legacyK = 0.05)
        val legacy = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertTrue(legacy.uncalibrated)
        assertNull(legacy.calibrationId)
        assertEquals(plain.curve.metrics.fvcL, legacy.curve.metrics.fvcL, 1e-12)
    }

    @Test
    fun developerFactorAppliesToUncalibrated() {
        val (io, sid, _) = recorded()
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
        val (io, sid, _) = recorded()
        setCalibration(io, sid, "a", 0.3)
        val store = SpirometrySessionStore(io)
        val withSetting = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0, CalibrationSetting("x", 0.2)))
        val without = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertEquals(without.curve.metrics.fvcL, withSetting.curve.metrics.fvcL, 1e-12)
        assertEquals("a", withSetting.calibrationId)
        assertFalse(withSetting.uncalibrated)
    }

    @Test
    fun withoutSessionBoxCheckTheAttemptTauIsUsed() {
        val (io, sid, c) = recorded()
        val store = SpirometrySessionStore(io)
        store.updateSession(assertNotNull(store.session(sid)).copy(boxCheck = null))
        val stored = assertNotNull(GuidedAnalysis.storedCurve(store, sid, 0))
        assertFalse(stored.boxTauMeasured)
        assertEquals(c.boxTauS, stored.boxTauS)
    }

    @Test
    fun blockedVentFallsBackToTheDefaultTau() {
        val (io, sid, _) = recorded(tauS = 2.0)
        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), sid, 0))
        assertFalse(stored.boxTauMeasured)
        assertEquals(DEFAULT_BOX_TAU_S, stored.boxTauS)
    }

    @Test
    fun missingAttemptGivesNoCurve() {
        assertNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(FakeSpiroFileIo()), "session-1", 0))
    }
}
