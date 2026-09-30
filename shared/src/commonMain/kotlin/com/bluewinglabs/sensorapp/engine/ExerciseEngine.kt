package com.bluewinglabs.sensorapp.engine

import kotlinx.coroutines.flow.StateFlow

/**
 * Full-scale exhale when no calibration has been done yet. Same order as the
 * spirometry fallback (`GuidedTuning.REF_PEAK_FALLBACK_HPA`); a real box blow
 * peaks around 5–10 hPa.
 */
const val DEFAULT_MAX_EXHALE_HPA = 5.0

/**
 * Per-user breath strength, measured at the start of a session. Engines work in
 * percent of [maxExhaleHpa] — the same 0..100 `breath` scale the animations
 * take — so every target adapts to the user and the sensor setup.
 */
data class CalibrationData(
    /** Peak under-pressure of the strongest inhale, hPa (positive magnitude). */
    val maxInhaleHpa: Double = DEFAULT_MAX_EXHALE_HPA,
    /** Peak over-pressure of the strongest exhale, hPa. Defines breath = 100. */
    val maxExhaleHpa: Double = DEFAULT_MAX_EXHALE_HPA,
    val inhaleTimeMs: Long = 3000,
    val exhaleTimeMs: Long = 3000,
) {
    /** Exhale over-pressure as percent of [maxExhaleHpa], clamped to 0..100. */
    fun exhalePercent(deltaHpa: Double): Double = (deltaHpa / maxExhaleHpa * 100).coerceIn(0.0, 100.0)
}

sealed class ExerciseState {
    data object Idle : ExerciseState()
    data class Active(val animationState: AnimationState) : ExerciseState()
    data class Complete(val result: ExerciseResultData) : ExerciseState()
}

data class ExerciseResultData(
    val success: Boolean,
    /** Peak exhale in percent of the calibrated max (Dandelion: sum over both blows). */
    val capacity: Double? = null,
    val inhale: Double? = null,
    val exhale: Double? = null,
    val breathCount: Int? = null,
    val timeInGreenMs: Long? = null,
)

interface ExerciseEngine {
    val state: StateFlow<ExerciseState>
    fun start(calibration: CalibrationData? = null)
    fun stop()
    fun onVirtualBlow()

    /**
     * Continuous virtual-input variant of [onVirtualBlow]: the UI reports a
     * normalized intensity (0..100) every time it changes. Engines that don't
     * model continuous input ignore it; [DandelionEngine] maps it to pressure
     * + stage so a slider can drive the animation directly.
     */
    fun onVirtualIntensity(intensity: Float) {}
}
