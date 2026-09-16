package com.cloudhaus.sensorapp.spirometry.analysis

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
)

object ManoeuvreAnalyzer {
    const val END_FLOW_LS = 0.025
    const val PLATEAU_VOLUME_L = 0.025
    private const val END_SUSTAIN_S = 0.2
    private const val MIN_PEF_LS = 0.5   // below this there was no forced exhale

    fun volumeAt(series: FlowVolumeSeries, t: Double): Double {
        val ts = series.timeS
        if (t <= ts.first()) return series.volumeL.first()
        if (t >= ts.last()) return series.volumeL.last()
        var i = 1
        while (ts[i] < t) i++
        val f = (t - ts[i - 1]) / (ts[i] - ts[i - 1])
        return series.volumeL[i - 1] + f * (series.volumeL[i] - series.volumeL[i - 1])
    }

    fun analyze(series: FlowVolumeSeries): SpiroMetrics? {
        val n = series.timeS.size
        if (n < 10) return null
        var pefIdx = 0
        for (i in 0 until n) if (series.flowLs[i] > series.flowLs[pefIdx]) pefIdx = i
        val pef = series.flowLs[pefIdx]
        if (pef < MIN_PEF_LS) return null

        // Back-extrapolation: tangent with slope PEF through (t_pef, v_pef), crossing V=0.
        val timeZero = series.timeS[pefIdx] - series.volumeL[pefIdx] / pef
        val bev = volumeAt(series, timeZero).coerceAtLeast(0.0)

        // End of forced exhale: last index where flow has been sustained below threshold for
        // END_SUSTAIN_S. The loop keeps updating endIdx as long as the criterion stays met,
        // so endIdx tracks the trailing edge of the exhale rather than its onset.
        var endIdx = n - 1
        var belowSince = -1.0
        for (i in pefIdx until n) {
            if (series.flowLs[i] < END_FLOW_LS) {
                if (belowSince < 0) belowSince = series.timeS[i]
                if (series.timeS[i] - belowSince >= END_SUSTAIN_S) endIdx = i
            } else belowSince = -1.0
        }

        var fvc = 0.0
        for (i in 0..endIdx) if (series.volumeL[i] > fvc) fvc = series.volumeL[i]
        if (fvc <= 0.0) return null

        val fev1 = volumeAt(series, timeZero + 1.0)
        val fet = series.timeS[endIdx] - timeZero
        val plateau = fvc - volumeAt(series, series.timeS[endIdx] - 1.0) < PLATEAU_VOLUME_L

        val t25 = timeOfVolume(series, 0.25 * fvc, endIdx)
        val t75 = timeOfVolume(series, 0.75 * fvc, endIdx)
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
        )
    }

    private fun timeOfVolume(series: FlowVolumeSeries, target: Double, endIdx: Int): Double? {
        for (i in 1..endIdx) {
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
