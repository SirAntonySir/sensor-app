package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignalProcessingTest {
    @Test
    fun baselineAveragesLeadIn() {
        val samples = (0 until 100).map { SpiroSample(it * 20_000_000L, if (it < 50) 1000.0 else 1010.0) }
        assertEquals(1000.0, SignalProcessing.baseline(samples, windowCount = 50), 1e-9)
    }

    @Test
    fun constantPressureIsConstantFlowThroughTheVent() {
        // Flow meter (v7): 10 hPa for 2 s through a vent with K = 0.1 L/(hPa*s) = 1 L/s.
        val samples = (0..80).map { SpiroSample(it * 25_000_000L, if (it == 0) 1000.0 else 1010.0) }
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.1, boxTauS = 0.2)
        assertEquals(0.0, s.volumeL[0], 1e-9)
        // Integral 10 hPa * 2 s * 0.1 = 2.0 L, plus the compliance term K*tau*p = 0.2 L.
        assertEquals(2.2, s.volumeL.last(), 0.05)
        val mid = s.flowLs.slice(20..60)
        assertTrue(mid.all { abs(it - 1.0) < 0.02 }, "expected ~1 L/s, got ${mid.take(5)}")
    }

    @Test
    fun ventDecayAfterTheBlowAddsNoVolume() {
        // Pressure decaying with the box's own tau carries no inflow: q = p + tau*dp/dt = 0.
        val tau = 0.2
        val samples = (0..80).map { SpiroSample(it * 25_000_000L, 1000.0 + 10.0 * kotlin.math.exp(-it * 0.025 / tau)) }
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.1, boxTauS = tau)
        assertEquals(0.0, s.volumeL.last(), 0.03)
    }

    @Test
    fun duplicateTimestampsAreDroppedNotNaN() {
        val samples = listOf(
            SpiroSample(0L, 1000.0),
            SpiroSample(20_000_000L, 1000.5),
            // batched duplicate
            SpiroSample(20_000_000L, 1000.6),
            SpiroSample(40_000_000L, 1001.0),
            SpiroSample(60_000_000L, 1001.5),
        )
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpaS = 0.01)
        assertEquals(4, s.timeS.size)
        assertTrue(s.flowLs.none { it.isNaN() }, "flow must not contain NaN: ${s.flowLs.toList()}")
        assertTrue(s.volumeL.none { it.isNaN() })
    }

    @Test
    fun samplingStatsDetectsRateAndGaps() {
        val samples = (0 until 100).map { SpiroSample(it * 25_000_000L, 1000.0) } // 40 Hz
        val stats = samplingStats(samples)
        assertEquals(40.0, stats.meanHz, 0.5)
        assertEquals(25.0, stats.minIntervalMs, 0.1)
        assertEquals(0.0, stats.batchedShare, 1e-9)
    }
}
