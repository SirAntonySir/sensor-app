package com.bluewinglabs.sensorapp.model

import kotlinx.serialization.Serializable

@Serializable
enum class ExerciseType {
    CountingBreaths,
    TimedBreaths,
    Candle,
    Windmill,
    Dandelion,
    FloatBall,
}

/**
 * Per-step exercise parameters. [breathType] is "inhale" or "exhale";
 * [inhaleDuration], [exhaleDuration] and [holdDuration] are in seconds.
 */
@Serializable
data class StepConfig(
    val breathType: String? = null,
    val breathCount: Int? = null,
    val inhaleDuration: Int? = null,
    val exhaleDuration: Int? = null,
    val holdDuration: Int? = null,
)
