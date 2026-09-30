package com.bluewinglabs.sensorapp.engine

import com.bluewinglabs.sensorapp.pipeline.BreathDetector
import com.bluewinglabs.sensorapp.pipeline.BreathEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class DandelionEngine(
    private val breathDetector: BreathDetector,
    private val difficulty: Int = 0,
    private val scope: CoroutineScope,
) : ExerciseEngine {

    private val _state = MutableStateFlow<ExerciseState>(ExerciseState.Idle)
    override val state: StateFlow<ExerciseState> = _state.asStateFlow()
    private var job: Job? = null

    private var firstBlowCapacity = 0.0
    private var secondBlowCapacity = 0.0
    private var firstBlowDone = false

    /**
     * Two blows scatter the seed head: a blow starts above [BLOW_START_PCT] and
     * ends once pressure falls below half its peak. The live pressure is
     * published throughout so the animation reacts while the user blows.
     * All pressures are percent of the calibrated max exhale.
     */
    override fun start(calibration: CalibrationData?) {
        val cal = calibration ?: CalibrationData()
        val targetPct = TARGET_PCT * (1 + difficulty / 100.0)
        var stage = DandelionStage.Still

        _state.value = ExerciseState.Active(AnimationState.Dandelion())

        job = scope.launch {
            var peakPct = 0.0
            var blowDetected = false

            // Stop at Complete: cancel() alone lets already-emitted events
            // through, which would overwrite the Complete state again.
            breathDetector.breathFlow.takeWhile { _state.value !is ExerciseState.Complete }.collect { event ->
                val pct = if (event is BreathEvent.Exhale) cal.exhalePercent(event.deltaHpa) else 0.0

                if (pct > BLOW_START_PCT) {
                    blowDetected = true
                    if (pct > peakPct) peakPct = pct
                    _state.value = ExerciseState.Active(AnimationState.Dandelion(stage, pct.toFloat()))
                } else if (blowDetected && pct < peakPct * 0.5) {
                    // Blow ended
                    if (!firstBlowDone) {
                        firstBlowCapacity = peakPct
                        firstBlowDone = true
                        _state.value = ExerciseState.Active(
                            AnimationState.Dandelion(DandelionStage.Blow, peakPct.toFloat()),
                        )
                        delay(750)
                        stage = DandelionStage.Partial
                        _state.value = ExerciseState.Active(AnimationState.Dandelion(stage, pct.toFloat()))
                        peakPct = 0.0
                        blowDetected = false
                    } else {
                        secondBlowCapacity = peakPct
                        _state.value = ExerciseState.Active(
                            AnimationState.Dandelion(DandelionStage.FullBlown, peakPct.toFloat()),
                        )
                        delay(1500)
                        val totalCapacity = firstBlowCapacity + secondBlowCapacity
                        _state.value = ExerciseState.Complete(
                            ExerciseResultData(success = totalCapacity > targetPct * 0.7, capacity = totalCapacity),
                        )
                    }
                } else {
                    _state.value = ExerciseState.Active(AnimationState.Dandelion(stage, pct.toFloat()))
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
        val stage = when {
            clamped < 30f -> DandelionStage.Still
            clamped < 70f -> DandelionStage.Blow
            clamped < 95f -> DandelionStage.Partial
            else -> DandelionStage.FullBlown
        }
        _state.value = ExerciseState.Active(
            AnimationState.Dandelion(stage = stage, pressure = clamped),
        )
    }

    override fun onVirtualBlow() {
        job?.cancel()
        job = null
        if (!firstBlowDone) {
            firstBlowCapacity = 85.0
            firstBlowDone = true
            _state.value = ExerciseState.Active(
                AnimationState.Dandelion(DandelionStage.Blow, 85f),
            )
            scope.launch {
                delay(750)
                _state.value = ExerciseState.Active(
                    AnimationState.Dandelion(DandelionStage.Partial, 85f),
                )
            }
        } else {
            secondBlowCapacity = 95.0
            _state.value = ExerciseState.Active(
                AnimationState.Dandelion(DandelionStage.FullBlown, 95f),
            )
            scope.launch {
                delay(1500)
                _state.value = ExerciseState.Complete(
                    ExerciseResultData(success = true, capacity = 180.0),
                )
            }
        }
    }

    companion object {
        /** Target blow strength, percent of the calibrated max exhale. */
        const val TARGET_PCT = 60.0

        /** Below this a breath is just breathing, not a blow. */
        const val BLOW_START_PCT = 10.0
    }
}
