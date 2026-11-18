package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurve
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurveBuilder
import com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessing
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore

/** Volume scale of a guided session; [id] names the calibration it came from (null id = uncalibrated). */
data class CalibrationSetting(val id: String, val kLPerHpa: Double)

/** Re-derives guided-attempt analyses from stored raw data (re-runnable after version bumps). */
object GuidedAnalysis {
    /**
     * Analyzer window (seconds relative to the first sample) for a live-detected
     * exhale; null if the attempt never reached a forced exhale.
     */
    fun exhaleWindowS(
        samples: List<SpiroSample>,
        exhaleStartNs: Long?,
        exhaleEndNs: Long?,
    ): ClosedFloatingPointRange<Double>? {
        if (exhaleStartNs == null || exhaleEndNs == null || samples.isEmpty()) return null
        val t0 = samples.first().timestampNs
        return ((exhaleStartNs - t0) / 1e9 - GuidedTuning.EXHALE_WINDOW_LEAD_S)
            .coerceAtLeast(0.0)..((exhaleEndNs - t0) / 1e9)
    }

    /** Forced-inhale window (seconds relative to the first sample), small lead like the exhale's. */
    fun forcedInhaleWindowS(
        samples: List<SpiroSample>,
        startNs: Long?,
        endNs: Long?,
    ): ClosedFloatingPointRange<Double>? = exhaleWindowS(samples, startNs, endNs)

    /** A stored attempt's flow-volume curve, plus whether its volume scale is still uncalibrated. */
    data class StoredCurve(val attemptIndex: Int, val curve: FlowVolumeCurve, val uncalibrated: Boolean)

    fun storedCurve(store: SpirometrySessionStore, sessionId: String, index: Int): StoredCurve? {
        val meta = store.attemptMeta(sessionId, index) ?: return null
        val samples = store.attemptSamples(sessionId, index)
        val window = exhaleWindowS(samples, meta.exhaleStartNs, meta.exhaleEndNs) ?: return null
        val baseline = meta.baselinePressureHpa ?: return null
        val k = meta.calibrationLPerHpa ?: DEFAULT_K_L_PER_HPA
        val curve = runCatching {
            FlowVolumeCurveBuilder.build(
                SignalProcessing.toSeries(samples, baseline, k),
                window,
                forcedInhaleWindowS(samples, meta.forcedInhaleStartNs, meta.forcedInhaleEndNs),
            )
        }.getOrNull() ?: return null
        return StoredCurve(index, curve, uncalibrated = meta.calibrationId == null)
    }
}
