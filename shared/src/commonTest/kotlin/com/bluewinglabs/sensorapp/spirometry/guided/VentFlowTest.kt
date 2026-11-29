package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VentFlowTest {
    private fun run(tau: Double, p: (Double) -> Double): List<Double> {
        val f = VentFlow(tau)
        return (0 until 80).map { i -> f.next(i * 25_000_000L, p(i * 0.025)) }
    }

    @Test
    fun constantPressureIsItsOwnFlow() {
        assertEquals(5.0, run(0.2) { 5.0 }.last(), 1e-9)
    }

    @Test
    fun ventDecayReadsAsNoFlow() {
        val q = run(0.2) { t -> 10.0 * exp(-t / 0.2) }
        assertTrue(q.drop(5).all { abs(it) < 0.6 }, "q=${q.drop(5).take(5)}")
    }

    @Test
    fun rampAddsTauTimesSlope() {
        // p = 4 t: q = p(window centre, 2 samples back) + 0.2 * 4
        val q = run(0.2) { t -> 4.0 * t }
        assertEquals(4.0 * 77 * 0.025 + 0.8, q.last(), 1e-6)
    }
}
