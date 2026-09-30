package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandleEngineTest {

    private fun kotlinx.coroutines.test.TestScope.run(
        trace: TraceBuilder,
        calibration: CalibrationData? = TEST_CALIBRATION,
    ): CandleEngine = CandleEngine(detectorFor(trace), scope = this).also {
        it.start(calibration)
        advanceUntilIdle()
    }

    @Test
    fun onTargetBlowBlowsOutTheCandle() = runTest {
        val engine = run(TraceBuilder().hold(0.0, 1.0).holdPct(60.0, 4.0))
        val result = engine.completeResult()
        assertTrue(result.success)
        assertEquals(60.0, result.capacity!!, 0.5)
    }

    @Test
    fun weakBlowNeverBlowsItOut() = runTest {
        val engine = run(TraceBuilder().hold(0.0, 1.0).holdPct(20.0, 20.0))
        val candle = engine.activeAnimation<AnimationState.Candle>()
        assertFalse(candle.isBlownOut)
        assertEquals(ColorZone.Red, candle.colorZone)
    }

    @Test
    fun briefOnTargetPuffOnlyShrinksTheFlame() = runTest {
        val candle = run(TraceBuilder().hold(0.0, 1.0).holdPct(60.0, 0.5)).activeAnimation<AnimationState.Candle>()
        assertFalse(candle.isBlownOut)
        assertTrue(candle.flameScale < 1f)
        assertEquals(ColorZone.Green, candle.colorZone)
    }

    @Test
    fun pressureIsPercentOfCalibratedMax() = runTest {
        val candle = run(TraceBuilder().hold(0.0, 1.0).hold(1.0, 0.1)).activeAnimation<AnimationState.Candle>()
        assertEquals(25f, candle.pressure, 0.01f)
    }

    @Test
    fun uncalibratedFallsBackToDefaultMax() = runTest {
        val half = DEFAULT_MAX_EXHALE_HPA / 2
        val candle = run(TraceBuilder().hold(0.0, 1.0).hold(half, 0.1), calibration = null)
            .activeAnimation<AnimationState.Candle>()
        assertEquals(50f, candle.pressure, 0.01f)
    }

    @Test
    fun pressureClampsAtFullScale() = runTest {
        val candle = run(TraceBuilder().hold(0.0, 1.0).holdPct(250.0, 0.1)).activeAnimation<AnimationState.Candle>()
        assertEquals(100f, candle.pressure)
    }
}
