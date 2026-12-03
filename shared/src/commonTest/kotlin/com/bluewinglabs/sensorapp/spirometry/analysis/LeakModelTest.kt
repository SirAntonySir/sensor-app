package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LeakModelTest {
    private fun trace(durationS: Double, hz: Int = 40, f: (Double) -> Double): List<SpiroSample> {
        val n = (durationS * hz).toInt()
        return List(n) { i ->
            val t = i.toDouble() / hz
            SpiroSample((t * 1e9).toLong(), f(t))
        }
    }

    @Test
    fun fitRecoversTauFromExponentialDecay() {
        val s = trace(3.0) { t -> 1000.0 + 8.0 * exp(-t / 6.0) }
        val fit = assertNotNull(LeakModel.fitTau(s, 1000.0))
        assertTrue(abs(fit.tauS - 6.0) / 6.0 < 0.05, "tau=${fit.tauS}")
        assertTrue(fit.r2 > 0.99, "r2=${fit.r2}")
    }

    @Test
    fun fitRejectsReInhale() {
        val s = trace(3.0) { t -> if (t < 1.0) 1000.0 + 8.0 * exp(-t / 6.0) else 999.0 }
        assertNull(LeakModel.fitTau(s, 1000.0))
    }

    @Test
    fun fitReturnsNullBelowNoiseFloor() {
        val s = trace(3.0) { t -> 1000.0 + 0.04 * exp(-t / 6.0) }
        assertNull(LeakModel.fitTau(s, 1000.0))
    }

    @Test
    fun ventFitFindsTheFastDropAfterAHeldPressure() {
        // 1.5 s of slowly sagging "hold" (lung air through the vent), then the release:
        // a 0.2 s vent decay that hands over to a slow 25 % tail.
        val s = trace(4.0) { t ->
            when {
                t < 1.5 -> 1000.0 + 3.0 - 0.3 * t
                else -> {
                    val te = t - 1.5
                    1000.0 + 2.55 * (0.75 * exp(-te / 0.2) + 0.25 * exp(-te / 1.5))
                }
            }
        }
        val fit = assertNotNull(LeakModel.fitVentTau(s, 1000.0))
        assertTrue(abs(fit.tauS - 0.2) / 0.2 < 0.3, "tau=${fit.tauS}")
    }

    @Test
    fun ventFitOnASlowDecayReportsTheLargeTau() {
        val s = trace(6.0) { t -> if (t < 1.0) 1003.0 else 1000.0 + 3.0 * exp(-(t - 1.0) / 2.0) }
        val fit = assertNotNull(LeakModel.fitVentTau(s, 1000.0))
        assertTrue(fit.tauS > 1.0, "tau=${fit.tauS}")
    }
}
