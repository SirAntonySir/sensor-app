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

sealed interface CalibrationState {
    data object WaitingForBlow : CalibrationState

    /** A blow is in progress; [peakHpa] is its strongest over-pressure so far. */
    data class Blowing(val peakHpa: Double) : CalibrationState

    data class Done(val calibration: CalibrationData) : CalibrationState

    /** Nothing above [ExhaleCalibrator.MIN_BLOW_HPA] within [ExhaleCalibrator.NO_BLOW_TIMEOUT_MS]. */
    data object NoBlow : CalibrationState
}

/**
 * Start-of-session calibration: the user blows once as hard as they can, and
 * that blow's peak over-pressure becomes [CalibrationData.maxExhaleHpa] — the
 * 100 % every exercise target is scaled against. Timing uses sensor timestamps.
 */
class ExhaleCalibrator(
    private val breathDetector: BreathDetector,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<CalibrationState>(CalibrationState.WaitingForBlow)
    val state: StateFlow<CalibrationState> = _state.asStateFlow()
    private var job: Job? = null

    fun start() {
        job?.cancel()
        _state.value = CalibrationState.WaitingForBlow
        var waitingSinceMs: Long? = null
        var peakHpa = 0.0

        job = scope.launch {
            breathDetector.breathFlow.takeWhile { !_state.value.isFinal() }.collect { event ->
                val nowMs = event.reading.timestampMs
                val deltaHpa = (event as? BreathEvent.Exhale)?.deltaHpa ?: 0.0

                if (peakHpa == 0.0) {
                    val since = waitingSinceMs ?: nowMs.also { waitingSinceMs = it }
                    when {
                        deltaHpa >= MIN_BLOW_HPA -> peakHpa = deltaHpa
                        nowMs - since >= NO_BLOW_TIMEOUT_MS -> {
                            _state.value = CalibrationState.NoBlow
                            return@collect
                        }
                        else -> return@collect
                    }
                }

                if (deltaHpa < peakHpa * BLOW_END_FRACTION) {
                    val maxExhale = peakHpa.coerceAtLeast(MIN_MAX_EXHALE_HPA)
                    _state.value = CalibrationState.Done(CalibrationData(maxExhaleHpa = maxExhale))
                } else {
                    if (deltaHpa > peakHpa) peakHpa = deltaHpa
                    _state.value = CalibrationState.Blowing(peakHpa)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    private fun CalibrationState.isFinal() = this is CalibrationState.Done || this is CalibrationState.NoBlow

    companion object {
        /** A deliberate blow, not breathing near the sensor (same as Dandelion's 10 % of the default). */
        const val MIN_BLOW_HPA = 0.5

        /**
         * Floor for the calibrated max: a very weak (or sensor-starved) blow
         * would otherwise make every target a hair-trigger.
         */
        const val MIN_MAX_EXHALE_HPA = 1.0

        /** The blow is over once pressure falls below this fraction of its peak. */
        const val BLOW_END_FRACTION = 0.5

        const val NO_BLOW_TIMEOUT_MS = 10_000L
    }
}
