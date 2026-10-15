package com.bluewinglabs.sensorapp.spirometry.analysis

/** One point of a flow-volume plot: exhaled volume (x, L) against flow (y, L/s, expiration > 0). */
data class FlowVolumePoint(val volumeL: Double, val flowLs: Double)

enum class FlowVolumeMarkerKind { PEF, MEF75, MEF50, MEF25, FEV1 }

data class FlowVolumeMarker(val kind: FlowVolumeMarkerKind, val volumeL: Double, val flowLs: Double)

/**
 * Plot data for one attempt, in the clinical frame: x = volume exhaled since the
 * point of maximal inhalation ([SpiroMetrics.zeroIdx]), y = flow with expiration
 * plotted upward.
 *
 * @param expiratory zero point → FVC point (first volume maximum before [SpiroMetrics.endIdx]).
 *   Whatever follows the FVC point loses volume — box leak or re-inhalation, not expiration —
 *   and would fold the limb back over itself, so it is not part of the plot.
 * @param inspiratory the max-inhale leading into the zero point (negative flow,
 *   x from inhale start down to 0); empty when no inhale is visible (lab recordings).
 * @param markers PEF, MEF75/50/25 (flow with 75/50/25 % of FVC still in the lungs,
 *   i.e. at 25/50/75 % exhaled) and the FEV1 point; a MEF is missing if the limb
 *   never reaches its volume.
 */
data class FlowVolumeCurve(
    val expiratory: List<FlowVolumePoint>,
    val inspiratory: List<FlowVolumePoint>,
    val markers: List<FlowVolumeMarker>,
    val metrics: SpiroMetrics,
) {
    fun marker(kind: FlowVolumeMarkerKind): FlowVolumeMarker? = markers.firstOrNull { it.kind == kind }
}

object FlowVolumeCurveBuilder {
    // Flow below this (L/s) counts as inspiration when walking back from the zero point;
    // the small positive margin tolerates sensor noise on the inhale plateau.
    private const val INSPIRATION_FLOW_LS = 0.05
    // An inspiratory limb is only "present" if it reaches this inspiratory flow.
    private const val MIN_INSPIRATORY_PEAK_LS = 0.2
    private const val MAX_INHALE_LOOKBACK_S = 10.0
    // Covers the smoothing smear of the onset (window 5 at 40–50 Hz ≈ ±0.05 s) with margin.
    private const val MAX_ONSET_SKIP_S = 0.2

    /**
     * Builds the plot from the same analysis the metrics come from, so curve and
     * printed numbers always agree. Returns null when [ManoeuvreAnalyzer.analyze] does.
     */
    fun build(series: FlowVolumeSeries, exhaleWindowS: ClosedFloatingPointRange<Double>?): FlowVolumeCurve? {
        val m = ManoeuvreAnalyzer.analyze(series, exhaleWindowS) ?: return null
        val s = ManoeuvreAnalyzer.rebased(series, m)

        var fvcIdx = m.zeroIdx
        for (i in m.zeroIdx..m.endIdx) if (s.volumeL[i] > s.volumeL[fvcIdx]) fvcIdx = i
        val expiratory = (m.zeroIdx..fvcIdx).map { FlowVolumePoint(s.volumeL[it], s.flowLs[it]) }

        var pefIdx = m.zeroIdx
        for (i in m.zeroIdx..fvcIdx) if (s.flowLs[i] > s.flowLs[pefIdx]) pefIdx = i
        val markers = buildList {
            add(FlowVolumeMarker(FlowVolumeMarkerKind.PEF, s.volumeL[pefIdx], s.flowLs[pefIdx]))
            listOf(
                FlowVolumeMarkerKind.MEF75 to 0.25,
                FlowVolumeMarkerKind.MEF50 to 0.50,
                FlowVolumeMarkerKind.MEF25 to 0.75,
            ).forEach { (kind, exhaledFraction) ->
                flowAtExhaledVolume(s, exhaledFraction * m.fvcL, pefIdx, fvcIdx)
                    ?.let { add(FlowVolumeMarker(kind, exhaledFraction * m.fvcL, it)) }
            }
            val tFev1 = m.timeZeroS + 1.0
            if (tFev1 <= s.timeS[m.endIdx]) {
                add(FlowVolumeMarker(FlowVolumeMarkerKind.FEV1, m.fev1L, flowAtTime(s, tFev1)))
            }
        }

        return FlowVolumeCurve(expiratory, inspiratoryLimb(s, m.zeroIdx), markers, m)
    }

    /** Walks back from the zero point while the subject was breathing in. */
    private fun inspiratoryLimb(s: FlowVolumeSeries, zeroIdx: Int): List<FlowVolumePoint> {
        val earliest = s.timeS[zeroIdx] - MAX_INHALE_LOOKBACK_S
        var start = zeroIdx
        // The zero point often sits right at the exhale onset, and the smoothed flow
        // just before it already contains the steep rise. Step back over that first.
        val onsetLimit = s.timeS[zeroIdx] - MAX_ONSET_SKIP_S
        while (start > 0 && s.flowLs[start - 1] >= INSPIRATION_FLOW_LS && s.timeS[start - 1] >= onsetLimit) start--
        while (start > 0 && s.flowLs[start - 1] < INSPIRATION_FLOW_LS && s.timeS[start - 1] >= earliest) start--
        // Drop the quiet head (zeroing hold) so the limb starts where inspiration starts.
        while (start < zeroIdx && s.flowLs[start] > -INSPIRATION_FLOW_LS) start++
        if (start >= zeroIdx) return emptyList()
        var minFlow = 0.0
        for (i in start..zeroIdx) if (s.flowLs[i] < minFlow) minFlow = s.flowLs[i]
        if (minFlow > -MIN_INSPIRATORY_PEAK_LS) return emptyList()
        return (start..zeroIdx).map { FlowVolumePoint(s.volumeL[it], s.flowLs[it]) }
    }

    // MEFs are read on the descending limb after PEF (ATS convention), first crossing.
    private fun flowAtExhaledVolume(s: FlowVolumeSeries, target: Double, fromIdx: Int, endIdx: Int): Double? {
        if (s.volumeL[fromIdx] >= target) return s.flowLs[fromIdx]
        for (i in (fromIdx + 1)..endIdx) {
            if (s.volumeL[i] >= target) {
                val dv = s.volumeL[i] - s.volumeL[i - 1]
                val f = if (dv == 0.0) 1.0 else (target - s.volumeL[i - 1]) / dv
                return s.flowLs[i - 1] + f * (s.flowLs[i] - s.flowLs[i - 1])
            }
        }
        return null
    }

    private fun flowAtTime(s: FlowVolumeSeries, t: Double): Double {
        val ts = s.timeS
        if (t <= ts.first()) return s.flowLs.first()
        if (t >= ts.last()) return s.flowLs.last()
        var i = 1
        while (ts[i] < t) i++
        val f = (t - ts[i - 1]) / (ts[i] - ts[i - 1])
        return s.flowLs[i - 1] + f * (s.flowLs[i] - s.flowLs[i - 1])
    }
}
