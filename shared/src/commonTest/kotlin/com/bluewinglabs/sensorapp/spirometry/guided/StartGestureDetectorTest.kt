package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartGestureDetectorTest {
    private fun feed(d: StartGestureDetector, trace: List<com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample>): Boolean {
        var done = false
        trace.forEach { if (d.onSample(it.timestampNs, it.pressureHpa)) done = true }
        return done
    }

    @Test
    fun completesAfterSustainedOverpressure() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        val trace = GuidedTraceBuilder().quiet(0.5).overpressure(2.2, 150.0).build()
        assertTrue(feed(d, trace))
    }

    @Test
    fun neverCompletesBelowThreshold() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        val trace = GuidedTraceBuilder().overpressure(3.0, 50.0).build()
        assertFalse(feed(d, trace))
        assertEquals(0.0, d.progress, 1e-9)
    }

    @Test
    fun drainsGraduallyOnInterruption() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        feed(d, GuidedTraceBuilder().quiet(0.2).overpressure(1.0, 150.0).build())
        val afterBlow = d.progress
        assertTrue(afterBlow > 0.4, "half the hold should fill ~half the bar, got $afterBlow")
        feed(d, GuidedTraceBuilder(t0S = 1.2).quiet(0.5).build())
        assertTrue(d.progress < afterBlow && d.progress > 0.0, "should drain gradually, got ${d.progress}")
    }

    @Test
    fun resetClearsProgress() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        feed(d, GuidedTraceBuilder().overpressure(1.0, 150.0).build())
        d.reset()
        assertEquals(0.0, d.progress, 1e-9)
    }

    @Test
    fun neverCompletesWhenPressureJustBelowThresholdAgainstStableBaseline() {
        val d = StartGestureDetector(thresholdHpa = 100.0)
        // Establish stable baseline at 1000 hPa for 1.0 second
        val trace = GuidedTraceBuilder().quiet(1.0).overpressure(3.0, 99.0).build()
        assertFalse(feed(d, trace))
        assertEquals(0.0, d.progress, 1e-9)
    }
}
