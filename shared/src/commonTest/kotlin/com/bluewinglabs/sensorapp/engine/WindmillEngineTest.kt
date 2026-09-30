package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindmillEngineTest {

    private fun kotlinx.coroutines.test.TestScope.run(trace: TraceBuilder) =
        WindmillEngine(detectorFor(trace), scope = this).also {
            it.start(TEST_CALIBRATION)
            advanceUntilIdle()
        }

    @Test
    fun steadyModerateBlowSucceeds() = runTest {
        val result = run(TraceBuilder().hold(0.0, 1.0).holdPct(30.0, 15.0)).completeResult()
        assertTrue(result.success)
        assertTrue(result.timeInGreenMs!! >= 14_000, "time in green: ${result.timeInGreenMs}")
    }

    @Test
    fun noBlowRunsOutTheClockAndFails() = runTest {
        val result = run(TraceBuilder().hold(0.0, 16.0)).completeResult()
        assertFalse(result.success)
        assertEquals(0L, result.timeInGreenMs)
    }

    @Test
    fun overblowingIsNotGreen() = runTest {
        val windmill = run(TraceBuilder().hold(0.0, 1.0).holdPct(90.0, 2.0)).activeAnimation<AnimationState.Windmill>()
        assertEquals(ColorZone.Orange, windmill.colorZone)
        assertEquals(RotationSpeed.Medium, windmill.rotationSpeed)
    }

    @Test
    fun onTargetBlowSpinsFast() = runTest {
        val windmill = run(TraceBuilder().hold(0.0, 1.0).holdPct(30.0, 2.0)).activeAnimation<AnimationState.Windmill>()
        assertEquals(ColorZone.Green, windmill.colorZone)
        assertEquals(RotationSpeed.Fast, windmill.rotationSpeed)
        assertEquals(30f, windmill.pressure, 0.01f)
    }
}
