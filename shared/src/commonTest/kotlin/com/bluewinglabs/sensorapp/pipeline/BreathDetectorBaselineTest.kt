package com.bluewinglabs.sensorapp.pipeline

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BreathDetectorBaselineTest {

    private suspend fun detect(trace: List<Double>) = BreathDetector(ScriptedSensorSource(trace)).breathFlow.toList()

    @Test
    fun exhaleReportsOverpressureAgainstBaseline() = runTest {
        val events = detect(TraceBuilder().hold(0.0, 1.0).hold(1.5, 0.5).build())
        val exhale = assertIs<BreathEvent.Exhale>(events.last())
        assertEquals(1.5, exhale.deltaHpa, 1e-9)
        assertEquals(BreathDetector.calculateVelocity(1.5), exhale.velocity, 1e-9)
    }

    @Test
    fun inhaleReportsUnderpressureMagnitude() = runTest {
        val events = detect(TraceBuilder().hold(0.0, 1.0).hold(-0.8, 0.5).build())
        val inhale = assertIs<BreathEvent.Inhale>(events.last())
        assertEquals(0.8, inhale.deltaHpa, 1e-9)
    }

    @Test
    fun slowAmbientDriftIsTrackedWhileIdle() = runTest {
        // +0.5 hPa over a minute (weather/HVAC scale) — five times the detection
        // tolerance. A fixed first-sample baseline would report a phantom exhale.
        val trace = TraceBuilder().hold(0.0, 1.0).ramp(0.5, 60.0).hold(0.5, 1.0).build()
        val events = detect(trace)
        assertTrue(events.takeLast(50).all { it is BreathEvent.Idle }, "drifted rest must stay Idle")
    }

    @Test
    fun exhaleAfterDriftIsMeasuredFromDriftedBaseline() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).ramp(0.5, 60.0).hold(0.5, 2.0).hold(1.5, 0.5).build()
        val exhale = assertIs<BreathEvent.Exhale>(detect(trace).last())
        assertEquals(1.0, exhale.deltaHpa, 0.05)
    }

    @Test
    fun sustainedBlowIsNotAbsorbedIntoBaseline() = runTest {
        val events = detect(TraceBuilder().hold(0.0, 1.0).hold(1.0, 10.0).build())
        val blow = events.drop(50)
        assertTrue(blow.all { it is BreathEvent.Exhale }, "a 10 s blow must stay an exhale")
        assertEquals(1.0, (blow.last() as BreathEvent.Exhale).deltaHpa, 1e-9)
    }

    @Test
    fun persistentStepChangeIsReZeroed() = runTest {
        // Pressure steps by +2 hPa and stays (phone moved into the box, a door
        // slammed shut): nobody blows for half a minute, so it becomes the new rest.
        val trace = TraceBuilder().hold(0.0, 1.0).hold(2.0, 25.0).build()
        val events = detect(trace)
        assertIs<BreathEvent.Exhale>(events[60])
        assertTrue(events.takeLast(50).all { it is BreathEvent.Idle }, "stuck offset must be re-zeroed")
    }
}
