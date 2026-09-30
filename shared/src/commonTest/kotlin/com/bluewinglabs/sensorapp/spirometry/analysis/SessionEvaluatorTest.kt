package com.bluewinglabs.sensorapp.spirometry.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionEvaluatorTest {
    private fun metrics(fvc: Double, fev1: Double) = SpiroMetrics(
        fvcL = fvc, fev1L = fev1, ratioPercent = fev1 / fvc * 100, pefLs = 8.0,
        fef2575Ls = null, fetS = 7.0, bevL = 0.05, timeZeroS = 1.0, endIdx = 100, plateauReached = true,
    )
    private val ok = AttemptQuality(acceptable = true, issues = emptyList())
    private val bad = AttemptQuality(acceptable = false, issues = listOf(QualityIssue.Cough))

    @Test
    fun completeSession() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.00, 3.20) to ok,
            metrics(4.10, 3.30) to ok,
            metrics(4.05, 3.25) to ok,
        ))
        assertEquals(3, e.acceptableCount)
        assertEquals(1, e.bestAttemptIndex)   // 4.10 + 3.30 is largest
        assertTrue(e.reproducible)            // 4.10 vs 4.05 = 50 ml; 3.30 vs 3.25 = 50 ml
        assertTrue(e.complete)
    }

    @Test
    fun scatteredFvcIsNotReproducible() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.40, 3.30) to ok,
            metrics(4.00, 3.28) to ok,
            metrics(3.60, 3.26) to ok,
        ))
        assertFalse(e.reproducible)   // 4.40 vs 4.00 = 400 ml > 150 ml
        assertFalse(e.complete)
    }

    @Test
    fun rejectedAttemptsDoNotCount() {
        val e = SessionEvaluator.evaluate(listOf(
            metrics(4.0, 3.2) to ok,
            metrics(4.0, 3.2) to bad,
            metrics(4.0, 3.2) to ok,
        ))
        assertEquals(2, e.acceptableCount)
        assertFalse(e.complete)
    }

    @Test
    fun attemptLimit() {
        val attempts = List(8) { metrics(4.0, 3.2) to bad }
        assertTrue(SessionEvaluator.evaluate(attempts).attemptLimitReached)
    }
}
