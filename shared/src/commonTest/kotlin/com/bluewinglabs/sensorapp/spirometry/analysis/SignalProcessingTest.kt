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
    fun constantSlopeGivesConstantFlow() {
        // pressure rises 0.5 hPa per 20 ms => with k=0.01 L/hPa: 0.25 L/s
        val samples = (0 until 200).map { SpiroSample(it * 20_000_000L, 1000.0 + it * 0.5) }
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
        val mid = s.flowLs.slice(20..180)
        assertTrue(mid.all { abs(it - 0.25) < 0.01 }, "expected ~0.25 L/s, got ${mid.take(5)}")
        assertEquals(0.0, s.volumeL[0], 1e-6)
        assertEquals(199 * 0.5 * 0.01, s.volumeL.last(), 0.01)
    }

    @Test
    fun duplicateTimestampsAreDroppedNotNaN() {
        val samples = listOf(
            SpiroSample(0L, 1000.0),
            SpiroSample(20_000_000L, 1000.5),
            SpiroSample(20_000_000L, 1000.6), // batched duplicate
            SpiroSample(40_000_000L, 1001.0),
            SpiroSample(60_000_000L, 1001.5),
        )
        val s = SignalProcessing.toSeries(samples, baselineHpa = 1000.0, kLPerHpa = 0.01)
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
