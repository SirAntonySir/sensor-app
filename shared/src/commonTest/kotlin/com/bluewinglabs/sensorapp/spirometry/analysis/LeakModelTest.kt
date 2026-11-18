package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        assertFalse(LeakModel.usable(LeakModel.fitTau(s, 1000.0)))
    }

    @Test
    fun fitReturnsNullBelowNoiseFloor() {
        val s = trace(3.0) { t -> 1000.0 + 0.04 * exp(-t / 6.0) }
        assertNull(LeakModel.fitTau(s, 1000.0))
    }

    @Test
    fun usableRequiresMinTauAndR2() {
        assertFalse(LeakModel.usable(LeakFit(2.0, 0.99)))
        assertFalse(LeakModel.usable(LeakFit(6.0, 0.5)))
        assertTrue(LeakModel.usable(LeakFit(6.0, 0.95)))
        assertFalse(LeakModel.usable(null))
    }

    @Test
    fun toSeriesWithoutTauIsUnchanged() {
        val s = trace(4.0) { t -> 1000.0 + 5.0 * exp(-t / 3.0) }
        val a = SignalProcessing.toSeries(s, 1000.0)
        val b = SignalProcessing.toSeries(s, 1000.0, leakTauS = null)
        assertContentEquals(a.volumeL, b.volumeL)
    }

    @Test
    fun toSeriesCorrectsLeakingPlateau() {
        val s = trace(5.0) { t -> if (t < 1.0) 1000.0 else 1000.0 + 10.0 * exp(-(t - 1.0) / 6.0) }
        val k = DEFAULT_K_L_PER_HPA
        val target = 10.0 * k
        val raw = SignalProcessing.toSeries(s, 1000.0).volumeL.last()
        val corrected = SignalProcessing.toSeries(s, 1000.0, leakTauS = 6.0).volumeL.last()
        assertTrue(raw < 0.6 * target, "raw=$raw")
        assertEquals(target, corrected, 0.02 * target)
    }
}
