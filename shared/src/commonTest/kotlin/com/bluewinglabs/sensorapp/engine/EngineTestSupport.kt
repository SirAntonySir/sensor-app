package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.BreathDetector
import com.bluewinglabs.sensorapp.pipeline.ScriptedSensorSource
import com.bluewinglabs.sensorapp.pipeline.TraceBuilder
import kotlin.test.assertIs

/** Calibration used across engine tests: the user's strongest blow is 4 hPa. */
val TEST_CALIBRATION = CalibrationData(maxExhaleHpa = 4.0)

/** [TraceBuilder] in percent of [TEST_CALIBRATION]'s max exhale instead of hPa. */
fun TraceBuilder.holdPct(percent: Double, seconds: Double) =
    hold(percent / 100 * TEST_CALIBRATION.maxExhaleHpa, seconds)

fun detectorFor(trace: TraceBuilder) = BreathDetector(ScriptedSensorSource(trace.build()))

inline fun <reified T : AnimationState> ExerciseEngine.activeAnimation(): T =
    assertIs<T>(assertIs<ExerciseState.Active>(state.value).animationState)

fun ExerciseEngine.completeResult(): ExerciseResultData = assertIs<ExerciseState.Complete>(state.value).result
