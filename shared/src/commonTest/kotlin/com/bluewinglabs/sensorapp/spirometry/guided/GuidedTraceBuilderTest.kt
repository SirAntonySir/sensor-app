package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuidedTraceBuilderTest {
    @Test
    fun timestampsAreMonotonicAt40Hz() {
        val t = GuidedTraceBuilder().quiet(1.0).overpressure(0.5, 120.0).build()
        assertEquals(60, t.size)  // 1.5 s at 40 Hz
        assertTrue(t.zipWithNext().all { (a, b) -> b.timestampNs - a.timestampNs == 25_000_000L })
        assertEquals(1000.0, t.first().pressureHpa, 1e-9)
        assertEquals(1120.0, t.last().pressureHpa, 1e-9)
    }

    @Test
    fun tidalOscillatesAroundBaseline() {
        val t = GuidedTraceBuilder().tidal(2, 30.0).build()
        assertTrue(t.any { it.pressureHpa > 1020.0 } && t.any { it.pressureHpa < 980.0 })
    }

    @Test
    fun ventSteadySettlesAtFlowOverK() {
        val t = GuidedTraceBuilder().ventSteady(2.0, 3.0).build()
        assertEquals(1000.0 + 3.0 / GuidedTraceBuilder.VENT_K, t.last().pressureHpa, 0.01)
    }

    @Test
    fun t0OffsetsTimestamps() {
        val t = GuidedTraceBuilder(t0S = 100.0).quiet(0.1).build()
        assertTrue(t.first().timestampNs >= 100_000_000_000L)
    }
}
