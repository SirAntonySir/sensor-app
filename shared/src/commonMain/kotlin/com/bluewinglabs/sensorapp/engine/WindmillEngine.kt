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

class WindmillEngine(
    private val breathDetector: BreathDetector,
    private val difficulty: Int = 0,
    private val scope: CoroutineScope,
) : ExerciseEngine {

    private val _state = MutableStateFlow<ExerciseState>(ExerciseState.Idle)
    override val state: StateFlow<ExerciseState> = _state.asStateFlow()
    private var job: Job? = null

    /**
     * Keep the pinwheel spinning: hold a moderate blow (50–150 % of the target)
     * for more than half of the exercise duration. Time is taken from the
     * sensor timestamps; pressures are percent of the calibrated max exhale.
     */
    override fun start(calibration: CalibrationData?) {
        val cal = calibration ?: CalibrationData()
        val targetPct = TARGET_PCT * (1 + difficulty / 100.0 * 0.5)
        val durationMs = BASE_DURATION_MS + BASE_DURATION_MS * difficulty / 100
        var startMs: Long? = null
        var lastGreenMs: Long? = null
        var timeInGreenMs = 0L

        _state.value = ExerciseState.Active(AnimationState.Windmill())

        job = scope.launch {
            // Stop at Complete: cancel() alone lets already-emitted events
            // through, which would overwrite the Complete state again.
            breathDetector.breathFlow.takeWhile { _state.value !is ExerciseState.Complete }.collect { event ->
                val nowMs = event.reading.timestampMs
                val elapsedMs = nowMs - (startMs ?: nowMs.also { startMs = it })
                val pct = if (event is BreathEvent.Exhale) cal.exhalePercent(event.deltaHpa) else 0.0

                val (colorZone, speed) = when {
                    pct >= targetPct * 0.5 && pct <= targetPct * 1.5 -> {
                        lastGreenMs?.let { timeInGreenMs += nowMs - it }
                        lastGreenMs = nowMs
                        ColorZone.Green to RotationSpeed.Fast
                    }
                    pct >= targetPct * 0.3 -> {
                        lastGreenMs = null
                        ColorZone.Orange to RotationSpeed.Medium
                    }
                    else -> {
                        lastGreenMs = null
                        ColorZone.Red to RotationSpeed.Slow
                    }
                }

                _state.value = ExerciseState.Active(
                    AnimationState.Windmill(speed, colorZone, pct.toFloat()),
                )

                if (elapsedMs >= durationMs) {
                    _state.value = ExerciseState.Complete(
                        ExerciseResultData(success = timeInGreenMs > durationMs / 2, timeInGreenMs = timeInGreenMs),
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
        // between slider events; the slider becomes the sole writer to _state.
        job?.cancel()
        job = null
        val clamped = intensity.coerceIn(0f, 100f)
        val (zone, speed) = when {
            clamped >= 70f -> ColorZone.Green to RotationSpeed.Fast
            clamped >= 35f -> ColorZone.Orange to RotationSpeed.Medium
            else -> ColorZone.Red to RotationSpeed.Slow
        }
        _state.value = ExerciseState.Active(
            AnimationState.Windmill(speed, zone, clamped),
        )
    }

    override fun onVirtualBlow() {
        job?.cancel()
        job = null
        _state.value = ExerciseState.Active(
            AnimationState.Windmill(RotationSpeed.Fast, ColorZone.Green, 50f),
        )
    }

    companion object {
        /** Target blow strength, percent of the calibrated max exhale. */
        const val TARGET_PCT = 30.0
        const val BASE_DURATION_MS = 15_000L
    }
}
