package com.bluewinglabs.sensorapp.spirometry.guided

import kotlin.math.max
import kotlin.math.min

/**
 * §4 blow-to-start / abort gesture: sustained overpressure fills a bar over
 * [GuidedTuning.GESTURE_HOLD_S]; interruptions drain it gradually instead of
 * resetting. Overpressure is measured against a slow EMA baseline that tracks
 * ambient drift but not the blow itself.
 */
class StartGestureDetector(private val thresholdHpa: Double) {
    var progress: Double = 0.0
        private set
    private var lastNs: Long = -1L
    private var emaBaseline: Double? = null

    fun onSample(timestampNs: Long, pressureHpa: Double): Boolean {
        val base = emaBaseline ?: pressureHpa.also { emaBaseline = it }
        val dtS = if (lastNs < 0) 0.0 else (timestampNs - lastNs) / 1e9
        lastNs = timestampNs
        emaBaseline = base + (pressureHpa - base) * min(1.0, dtS / GuidedTuning.GESTURE_EMA_TAU_S)
        progress = if (pressureHpa - base > thresholdHpa) {
            min(1.0, progress + dtS / GuidedTuning.GESTURE_HOLD_S)
        } else {
            max(0.0, progress - dtS * GuidedTuning.GESTURE_DRAIN_PER_S)
        }
        return progress >= 1.0
    }

    fun reset() {
        progress = 0.0
        lastNs = -1L
    }
}
