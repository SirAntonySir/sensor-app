package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FloatBallEngineTest {

    @Test
    fun publishesExhaleAsPercentOfCalibratedMax() = runTest {
        val engine = FloatBallEngine(detectorFor(TraceBuilder().hold(0.0, 1.0).holdPct(50.0, 0.5)), scope = this)
        engine.start(TEST_CALIBRATION)
        advanceUntilIdle()
        assertEquals(50f, engine.activeAnimation<AnimationState.FloatBall>().pressure, 0.01f)
    }

    @Test
    fun inhaleDoesNotLiftTheBall() = runTest {
        val engine = FloatBallEngine(detectorFor(TraceBuilder().hold(0.0, 1.0).holdPct(-50.0, 0.5)), scope = this)
        engine.start(TEST_CALIBRATION)
        advanceUntilIdle()
        assertEquals(0f, engine.activeAnimation<AnimationState.FloatBall>().pressure)
    }
}
