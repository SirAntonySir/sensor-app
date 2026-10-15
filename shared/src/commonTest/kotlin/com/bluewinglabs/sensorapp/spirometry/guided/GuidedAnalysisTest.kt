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
        c.confirmPreparation()
        conductorTest.feed(c, conductorTest.happyAttemptTrace())
        val live = assertNotNull(assertIs<GuidedSessionConductor.SessionPhase.Feedback>(c.phase).metrics)

        val stored = assertNotNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(io), c.sessionId!!, 0))
        assertTrue(stored.uncalibrated, "no calibration id yet -> uncalibrated")
        assertEquals(live.fvcL, stored.curve.metrics.fvcL, 1e-9)
        assertEquals(live.pefLs, stored.curve.metrics.pefLs, 1e-9)
        assertTrue(stored.curve.expiratory.isNotEmpty())
    }

    @Test
    fun missingAttemptGivesNoCurve() {
        assertNull(GuidedAnalysis.storedCurve(SpirometrySessionStore(FakeSpiroFileIo()), "session-1", 0))
    }
}
