package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.BreathDetector
import com.bluewinglabs.sensorapp.pipeline.BreathEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class CandleEngine(
    private val breathDetector: BreathDetector,
    private val difficulty: Int = 0,
    private val scope: CoroutineScope,
) : ExerciseEngine {

    private val _state = MutableStateFlow<ExerciseState>(ExerciseState.Idle)
    override val state: StateFlow<ExerciseState> = _state.asStateFlow()
    private var job: Job? = null
    private var flameSize = 1f

    /**
     * Blow out the candle: every second spent at or above 70 % of the target
     * erodes the flame by [FLAME_EROSION_PER_S]; at [BLOWN_OUT_SCALE] it's out.
     * All pressures are percent of the calibrated max exhale.
     */
    override fun start(calibration: CalibrationData?) {
        val cal = calibration ?: CalibrationData()
        val targetPct = (TARGET_PCT * (1 + difficulty / 100.0)).coerceAtMost(MAX_TARGET_PCT)
        var peakPct = 0.0
        var lastMs: Long? = null

        _state.value = ExerciseState.Active(AnimationState.Candle())

        job = scope.launch {
            // Stop at Complete: cancel() alone lets already-emitted events
            // through, which would overwrite the Complete state again.
            breathDetector.breathFlow.takeWhile { _state.value !is ExerciseState.Complete }.collect { event ->
                val nowMs = event.reading.timestampMs
                val dtS = (nowMs - (lastMs ?: nowMs)) / 1000f
                lastMs = nowMs

                val pct = if (event is BreathEvent.Exhale) cal.exhalePercent(event.deltaHpa) else 0.0
                if (pct > peakPct) peakPct = pct

                val colorZone = when {
                    pct >= targetPct * 0.7 -> ColorZone.Green
                    pct >= targetPct * 0.4 -> ColorZone.Orange
                    else -> ColorZone.Red
                }
                if (colorZone == ColorZone.Green) {
                    flameSize = (flameSize - FLAME_EROSION_PER_S * dtS).coerceAtLeast(0f)
                }
                val isBlownOut = flameSize <= BLOWN_OUT_SCALE

                _state.value = ExerciseState.Active(
                    AnimationState.Candle(
                        isBlownOut = isBlownOut,
                        flameScale = flameSize,
                        colorZone = colorZone,
                        pressure = pct.toFloat(),
                    ),
                )

                if (isBlownOut) {
                    _state.value = ExerciseState.Complete(
                        ExerciseResultData(success = peakPct >= targetPct * 0.7, capacity = peakPct),
                    )
                }
            }
        }
    }

    override fun stop() {
        job?.cancel()
    }

    override fun onVirtualIntensity(intensity: Float) {
        // Cancel the breath-detector loop so it stops overwriting `pressure`
        // back to 0 between slider events; from here the slider is the sole
        // writer to _state.
        job?.cancel()
        job = null
        // The Candle composable runs its own flame-erosion sim driven by
        // breath, so the engine only has to publish the slider value as
        // pressure. The composable handles guttering, snuffing, and relight
        // via its `gutterStart` / `snuffStart` / `relightDelay` config.
        val clamped = intensity.coerceIn(0f, 100f)
        _state.value = ExerciseState.Active(
            AnimationState.Candle(
                isBlownOut = false,
                flameScale = 1f,
                colorZone = ColorZone.Green,
                pressure = clamped,
            ),
        )
    }

    override fun onVirtualBlow() {
        job?.cancel()
        job = null
        flameSize = (flameSize - 0.15f).coerceAtLeast(0f)
        val isBlownOut = flameSize <= 0.1f
        _state.value = ExerciseState.Active(
            AnimationState.Candle(
                isBlownOut = isBlownOut,
                flameScale = flameSize,
                colorZone = ColorZone.Green,
                pressure = 50f,
            ),
        )
        if (isBlownOut) {
            _state.value = ExerciseState.Complete(
                ExerciseResultData(success = true, capacity = 50.0),
            )
        }
    }

    companion object {
        /** Target blow strength, percent of the calibrated max exhale. */
        const val TARGET_PCT = 60.0
        const val MAX_TARGET_PCT = 95.0

        /** ≈ 2 s of on-target blowing takes the flame from 1.0 to [BLOWN_OUT_SCALE]. */
        const val FLAME_EROSION_PER_S = 0.33f
        const val BLOWN_OUT_SCALE = 0.35f
    }
}
