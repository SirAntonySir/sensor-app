package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DandelionEngineTest {

    private fun kotlinx.coroutines.test.TestScope.run(trace: TraceBuilder) =
        DandelionEngine(detectorFor(trace), scope = this).also {
            it.start(TEST_CALIBRATION)
            advanceUntilIdle()
        }

    @Test
    fun twoBlowsCompleteTheExercise() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0)
            .holdPct(40.0, 1.0).hold(0.0, 1.5)
            .holdPct(40.0, 1.0).hold(0.0, 1.0)
        val result = run(trace).completeResult()
        assertTrue(result.success)
        assertEquals(80.0, result.capacity!!, 0.5)
    }

    @Test
    fun firstBlowLeavesThePartialStage() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).holdPct(40.0, 1.0).hold(0.0, 1.0)
        assertEquals(DandelionStage.Partial, run(trace).activeAnimation<AnimationState.Dandelion>().stage)
    }

    @Test
    fun blowIsPublishedLive() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).holdPct(40.0, 0.5)
        val dandelion = run(trace).activeAnimation<AnimationState.Dandelion>()
        assertEquals(DandelionStage.Still, dandelion.stage)
        assertEquals(40f, dandelion.pressure, 0.01f)
    }

    @Test
    fun faintBreathIsNotABlow() = runTest {
        val trace = TraceBuilder().hold(0.0, 1.0).holdPct(5.0, 1.0).hold(0.0, 1.0)
        assertEquals(DandelionStage.Still, run(trace).activeAnimation<AnimationState.Dandelion>().stage)
    }
}
