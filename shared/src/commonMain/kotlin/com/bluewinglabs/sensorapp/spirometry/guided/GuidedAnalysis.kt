package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_K_L_PER_HPA_S
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurve
import com.bluewinglabs.sensorapp.spirometry.analysis.FlowVolumeCurveBuilder
import com.bluewinglabs.sensorapp.spirometry.analysis.SignalProcessing
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.analysis.DEFAULT_BOX_TAU_S
import com.bluewinglabs.sensorapp.spirometry.store.BoxCheckStatus
import com.bluewinglabs.sensorapp.spirometry.store.SpirometrySessionStore
import com.bluewinglabs.sensorapp.spirometry.store.boxTauS

/** Volume scale of a guided session in L/(hPa*s) (flow-meter model, v7); [id] names the calibration it came from. */
data class CalibrationSetting(val id: String, val kLPerHpaS: Double)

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

    /**
     * A stored attempt's flow-volume curve, plus whether its volume scale is still uncalibrated
     * and the vent time constant it was derived with ([boxTauMeasured] = from the box check).
     */
    data class StoredCurve(
        val attemptIndex: Int,
        val curve: FlowVolumeCurve,
        val uncalibrated: Boolean,
        val calibrationId: String?,
        val boxTauS: Double,
        val boxTauMeasured: Boolean,
    )

    /**
     * [calibration] is the developer factor; it only applies to attempts without their own
     * flow-meter calibration. Legacy L/hPa factors (analysis <= v6) are ignored.
     */
    fun storedCurve(
        store: SpirometrySessionStore,
        sessionId: String,
        index: Int,
        calibration: CalibrationSetting? = null,
    ): StoredCurve? {
        val meta = store.attemptMeta(sessionId, index) ?: return null
        val samples = store.attemptSamples(sessionId, index)
        val window = exhaleWindowS(samples, meta.exhaleStartNs, meta.exhaleEndNs) ?: return null
        val baseline = meta.baselinePressureHpa ?: return null
        val own = meta.calibrationLPerHpaS?.takeIf { meta.calibrationId != null }
        val k = own ?: calibration?.kLPerHpaS ?: DEFAULT_K_L_PER_HPA_S
        val boxCheck = store.session(sessionId)?.boxCheck
        val tau = boxCheck?.boxTauS() ?: meta.boxTauS ?: DEFAULT_BOX_TAU_S
        val curve = runCatching {
            FlowVolumeCurveBuilder.build(
                SignalProcessing.toSeries(samples, baseline, k, boxTauS = tau),
                window,
                forcedInhaleWindowS(samples, meta.forcedInhaleStartNs, meta.forcedInhaleEndNs),
            )
        }.getOrNull() ?: return null
        return StoredCurve(
            attemptIndex = index,
            curve = curve,
            uncalibrated = own == null && calibration == null,
            calibrationId = if (own != null) meta.calibrationId else calibration?.id,
            boxTauS = tau,
            boxTauMeasured = boxCheck?.tauS != null && boxCheck.status == BoxCheckStatus.Ok,
        )
    }
}
