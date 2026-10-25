package com.bluewinglabs.sensorapp.spirometry.analysis

/**
 * Forced expiratory spirometry metrics computed from a flow-volume curve.
 *
 * @param fetS Forced exhalation time (time-zero → [endIdx]). **Recording-bounded:**
 *   On a recording that continues past the blow (i.e., beyond the manoeuvre window),
 *   [fetS] measures blow start to end-of-quiet-tail, not the true forced-exhalation time.
 *   Consequence: quality checks keyed on FET (e.g., "plateau detection") can under-fire
 *   on long lab captures. Phase 2's guided measurement flow must delimit the manoeuvre
 *   window before FET is clinically meaningful.
 *
 * @param endIdx Trailing edge of the sustained low-flow run (the last index where flow
 *   has been below [ManoeuvreAnalyzer.END_FLOW_LS] for ≥ [ManoeuvreAnalyzer.END_SUSTAIN_S]).
 *   Measures quiet tail, not true expiration end. Measuring plateau at the first low-flow
 *   crossing instead is mathematically unpassable: flow exceeds the threshold throughout
 *   the prior second, so volume gain is always > 25 ml.
 */
data class SpiroMetrics(
    val fvcL: Double,
    val fev1L: Double,
    val ratioPercent: Double,
    val pefLs: Double,
    val fef2575Ls: Double?,
    val fetS: Double,
    val bevL: Double,
    val timeZeroS: Double,
    val endIdx: Int,
    val plateauReached: Boolean,
    /** Volume zero point: index of maximal inhalation (windowed) or 0 (unbounded recordings). */
    val zeroIdx: Int = 0,
)

object ManoeuvreAnalyzer {
    const val END_FLOW_LS = 0.025
    const val PLATEAU_VOLUME_L = 0.025
    private const val END_SUSTAIN_S = 0.2
    private const val MIN_PEF_LS = 0.5 // below this there was no forced exhale

    // Flow (L/s) below minus this marks inspiration; well above smoothed sensor noise.
    private const val INSPIRATION_FLOW_LS = 0.2

    fun volumeAt(series: FlowVolumeSeries, t: Double): Double {
        val ts = series.timeS
        if (t <= ts.first()) return series.volumeL.first()
        if (t >= ts.last()) return series.volumeL.last()
        var i = 1
        while (ts[i] < t) i++
        val f = (t - ts[i - 1]) / (ts[i] - ts[i - 1])
        return series.volumeL[i - 1] + f * (series.volumeL[i] - series.volumeL[i - 1])
    }

    /**
     * [series] rebased to the attempt's volume zero point ([SpiroMetrics.zeroIdx]) — the frame
     * every volume in [SpiroMetrics] is measured in.
     */
    fun rebased(series: FlowVolumeSeries, metrics: SpiroMetrics): FlowVolumeSeries = series.rebasedAt(metrics.zeroIdx)

    fun analyze(rawSeries: FlowVolumeSeries, exhaleWindowS: ClosedFloatingPointRange<Double>? = null): SpiroMetrics? {
        val n = rawSeries.timeS.size
        if (n < 10) return null
        val lo = exhaleWindowS?.let { w ->
            rawSeries.timeS.indices.firstOrNull { rawSeries.timeS[it] >= w.start }
        } ?: 0
        val hi = exhaleWindowS?.let { w ->
            rawSeries.timeS.indices.lastOrNull { rawSeries.timeS[it] <= w.endInclusive }
        } ?: (n - 1)
        if (hi - lo < 10) return null

        var pefIdx = lo
        for (i in lo..hi) if (rawSeries.flowLs[i] > rawSeries.flowLs[pefIdx]) pefIdx = i
        val pef = rawSeries.flowLs[pefIdx]
        if (pef < MIN_PEF_LS) return null

        // v4 zero-point rebase. A guided manoeuvre starts from a max inhale BELOW the
        // zeroing baseline; measuring from the baseline made FVC systematically low by
        // the inhaled-from-box volume. The volume minimum between window start and PEF
        // is the point of maximal inhalation. Unbounded lab recordings keep the baseline.
        // v5: only the LAST inhale before the blow counts. Walking back from PEF, the
        // first clearly inspiratory sample bounds the search, so an earlier exhale +
        // re-inhale inside the window (field 2026-09-29, double manoeuvre) is skipped.
        var zeroIdx = 0
        if (exhaleWindowS != null) {
            var from = pefIdx
            while (from > lo && rawSeries.flowLs[from] > -INSPIRATION_FLOW_LS) from--
            zeroIdx = from
            for (i in from..pefIdx) if (rawSeries.volumeL[i] < rawSeries.volumeL[zeroIdx]) zeroIdx = i
        }
        val series = rawSeries.rebasedAt(zeroIdx)

        // Back-extrapolation: tangent with slope PEF through (t_pef, v_pef), crossing V=0.
        val timeZero = series.timeS[pefIdx] - series.volumeL[pefIdx] / pef
        val bev = volumeAt(series, timeZero).coerceAtLeast(0.0)

        // End of forced exhale. WITH a window hint (guided capture) the live
        // activity end IS the manoeuvre end: on a real, leaky box the pressure
        // decays while air still flows, so the model-flow criterion below ends
        // the manoeuvre far too early (field 2026-09-29: FET 2.3 s inside an
        // 8.9 s window). WITHOUT a hint, fall back to the sustained-low-flow
        // trailing edge (Phase 1 semantics for unbounded lab recordings).
        var endIdx = hi
        if (exhaleWindowS == null) {
            var belowSince = -1.0
            for (i in pefIdx..hi) {
                if (series.flowLs[i] < END_FLOW_LS) {
                    if (belowSince < 0) belowSince = series.timeS[i]
                    if (series.timeS[i] - belowSince >= END_SUSTAIN_S) endIdx = i
                } else {
                    belowSince = -1.0
                }
            }
        }

        var fvc = 0.0
        for (i in zeroIdx..endIdx) if (series.volumeL[i] > fvc) fvc = series.volumeL[i]
        if (fvc <= 0.0) return null

        val fev1 = volumeAt(series, timeZero + 1.0)
        val fet = series.timeS[endIdx] - timeZero
        val plateau = fvc - volumeAt(series, series.timeS[endIdx] - 1.0) < PLATEAU_VOLUME_L

        val t25 = timeOfVolume(series, 0.25 * fvc, zeroIdx, endIdx)
        val t75 = timeOfVolume(series, 0.75 * fvc, zeroIdx, endIdx)
        val fef2575 = if (t25 != null && t75 != null && t75 > t25) 0.5 * fvc / (t75 - t25) else null

        return SpiroMetrics(
            fvcL = fvc,
            fev1L = fev1,
            ratioPercent = fev1 / fvc * 100.0,
            pefLs = pef,
            fef2575Ls = fef2575,
            fetS = fet,
            bevL = bev,
            timeZeroS = timeZero,
            endIdx = endIdx,
            plateauReached = plateau,
            zeroIdx = zeroIdx,
        )
    }

    private fun timeOfVolume(series: FlowVolumeSeries, target: Double, fromIdx: Int, endIdx: Int): Double? {
        for (i in maxOf(1, fromIdx)..endIdx) {
            if (series.volumeL[i] >= target) {
                val dv = series.volumeL[i] - series.volumeL[i - 1]
                if (dv == 0.0) return series.timeS[i]
                val f = (target - series.volumeL[i - 1]) / dv
                return series.timeS[i - 1] + f * (series.timeS[i] - series.timeS[i - 1])
            }
        }
        return null
    }
}
