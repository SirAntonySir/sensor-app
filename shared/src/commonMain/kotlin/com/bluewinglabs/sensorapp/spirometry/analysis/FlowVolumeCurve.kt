package com.bluewinglabs.sensorapp.spirometry.analysis

/** One point of a flow-volume plot: exhaled volume (x, L) against flow (y, L/s, expiration > 0). */
data class FlowVolumePoint(val volumeL: Double, val flowLs: Double)

enum class FlowVolumeMarkerKind { PEF, MEF75, MEF50, MEF25, FEV1 }

data class FlowVolumeMarker(val kind: FlowVolumeMarkerKind, val volumeL: Double, val flowLs: Double)

/**
 * Plot data for one attempt. x = volume exhaled since the point of maximal
 * inhalation ([SpiroMetrics.zeroIdx], ≈ TLC), y = flow with expiration upward.
 * The chart turns x into lung volume above RV (FVC − x) for the clinical loop.
 *
 * @param expiratory zero point → FVC point (first volume maximum before [SpiroMetrics.endIdx]).
 *   Whatever follows the FVC point loses volume — box leak or re-inhalation, not expiration —
 *   and would fold the limb back over itself, so it is not part of the plot.
 * @param inspiratory the forced inspiration RV → TLC recorded right after the blow
 *   (negative flow, x running from FVC back toward 0), ending at its volume minimum.
 *   Empty for recordings without a forced-inhale window. Left open as measured: the box
 *   leaks while it holds the exhaled overpressure (E3), so it rarely lands exactly at 0.
 * @param fivcL forced inspiratory vital capacity (FVC point → inspiration end), null without limb.
 * @param pifLs peak inspiratory flow (positive number), null without limb.
 * @param markers PEF, MEF75/50/25 (flow with 75/50/25 % of FVC still in the lungs,
 *   i.e. at 25/50/75 % exhaled) and the FEV1 point; a MEF is missing if the limb
 *   never reaches its volume.
 */
data class FlowVolumeCurve(
    val expiratory: List<FlowVolumePoint>,
    val inspiratory: List<FlowVolumePoint>,
    val markers: List<FlowVolumeMarker>,
    val metrics: SpiroMetrics,
    val fivcL: Double? = null,
    val pifLs: Double? = null,
) {
    fun marker(kind: FlowVolumeMarkerKind): FlowVolumeMarker? = markers.firstOrNull { it.kind == kind }
}

object FlowVolumeCurveBuilder {
    // An inspiratory limb is only "present" if it reaches this inspiratory flow.
    private const val MIN_INSPIRATORY_PEAK_LS = 0.2

    // The plotted expiratory limb starts at the last sample with flow at or below this.
    private const val ONSET_FLOW_LS = 0.05

    /**
     * Builds the plot from the same analysis the metrics come from, so curve and
     * printed numbers always agree. Returns null when [ManoeuvreAnalyzer.analyze] does.
     * [forcedInhaleWindowS] (same time base) delimits the forced inspiration after the blow.
     */
    fun build(
        series: FlowVolumeSeries,
        exhaleWindowS: ClosedFloatingPointRange<Double>?,
        forcedInhaleWindowS: ClosedFloatingPointRange<Double>? = null,
    ): FlowVolumeCurve? {
        val m = ManoeuvreAnalyzer.analyze(series, exhaleWindowS) ?: return null
        val s = ManoeuvreAnalyzer.rebased(series, m)

        var fvcIdx = m.zeroIdx
        for (i in m.zeroIdx..m.endIdx) if (s.volumeL[i] > s.volumeL[fvcIdx]) fvcIdx = i
        // The zero point often sits right at the exhale onset, where the smoothed flow
        // already carries the rise — the curve would start mid-air. Walk the plot start
        // back to flow ≈ 0 (not before the window) and pin those points to TLC (x = 0).
        // Plot data only: metrics and markers keep the zero point.
        val windowLo = exhaleWindowS?.let { w -> s.timeS.indices.firstOrNull { s.timeS[it] >= w.start } } ?: 0
        var plotStart = m.zeroIdx
        while (plotStart > windowLo && s.flowLs[plotStart] > ONSET_FLOW_LS) plotStart--
        val expiratory = (plotStart..fvcIdx).map {
            FlowVolumePoint(if (it < m.zeroIdx) 0.0 else s.volumeL[it], s.flowLs[it])
        }

        var pefIdx = m.zeroIdx
        for (i in m.zeroIdx..fvcIdx) if (s.flowLs[i] > s.flowLs[pefIdx]) pefIdx = i
        val markers = buildList {
            add(FlowVolumeMarker(FlowVolumeMarkerKind.PEF, s.volumeL[pefIdx], s.flowLs[pefIdx]))
            listOf(
                FlowVolumeMarkerKind.MEF75 to 0.25,
                FlowVolumeMarkerKind.MEF50 to 0.50,
                FlowVolumeMarkerKind.MEF25 to 0.75,
            ).forEach { (kind, exhaledFraction) ->
                flowAtExhaledVolume(s, exhaledFraction * m.fvcL, m.zeroIdx, fvcIdx)
                    ?.let { add(FlowVolumeMarker(kind, exhaledFraction * m.fvcL, it)) }
            }
            val tFev1 = m.timeZeroS + 1.0
            if (tFev1 <= s.timeS[m.endIdx]) {
                add(FlowVolumeMarker(FlowVolumeMarkerKind.FEV1, m.fev1L, flowAtTime(s, tFev1)))
            }
        }

        val inspiratory = forcedInhaleWindowS?.let { inspiratoryLimb(s, fvcIdx, it) }.orEmpty()
        val fivc = inspiratory.takeIf { it.isNotEmpty() }?.let { s.volumeL[fvcIdx] - it.last().volumeL }
        val pif = inspiratory.takeIf { it.isNotEmpty() }?.let { -it.minOf { p -> p.flowLs } }
        return FlowVolumeCurve(expiratory, inspiratory, markers, m, fivc, pif)
    }

    /**
     * FVC point → volume minimum inside the forced-inhale window. Starting at the FVC point
     * keeps the loop continuous across the short pause between blow end and inhale onset.
     */
    private fun inspiratoryLimb(
        s: FlowVolumeSeries,
        fvcIdx: Int,
        window: ClosedFloatingPointRange<Double>,
    ): List<FlowVolumePoint> {
        val endIdx = s.timeS.indices.lastOrNull { s.timeS[it] <= window.endInclusive } ?: return emptyList()
        if (endIdx <= fvcIdx) return emptyList()
        var minIdx = fvcIdx
        for (i in fvcIdx..endIdx) if (s.volumeL[i] < s.volumeL[minIdx]) minIdx = i
        if (minIdx == fvcIdx) return emptyList()
        var minFlow = 0.0
        for (i in fvcIdx..minIdx) if (s.flowLs[i] < minFlow) minFlow = s.flowLs[i]
        if (minFlow > -MIN_INSPIRATORY_PEAK_LS) return emptyList()
        return (fvcIdx..minIdx).map { FlowVolumePoint(s.volumeL[it], s.flowLs[it]) }
    }

    // Flow at the first crossing of the exhaled volume. On a normal blow PEF comes before 25 %
    // exhaled, so this lands on the descending limb; on a hesitant blow with a late PEF it still
    // reads the curve where it is (field data 2026-09-29: a PEF-only search put MEF75 off-curve).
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
