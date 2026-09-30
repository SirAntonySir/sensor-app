package com.bluewinglabs.sensorapp.sensor

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PressureReadingTimestampTest {
    @Test
    fun defaultsNanosFromMillis() {
        val r = PressureReading(pressure = 1000.0, timestampMs = 42L)
        assertEquals(42_000_000L, r.timestampNs)
    }

    @Test
    fun mockSourceEmitsMonotonicNanos() = runTest {
        val source = MockSensorSource()
        source.start()
        val a = source.pressureFlow.first()
        val b = source.pressureFlow.first()
        source.stop()
        assertTrue(b.timestampNs > a.timestampNs, "expected monotonic timestampNs, got ${a.timestampNs} -> ${b.timestampNs}")
    }
}
