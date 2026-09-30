package com.bluewinglabs.sensorapp.spirometry.analysis

enum class QualityIssue { HesitantStart, Cough, TooShort, Leak, LowEffort }

data class AttemptQuality(val acceptable: Boolean, val issues: List<QualityIssue>)

object QualityChecker {
    // Spec §5 limits
    private const val BEV_ABS_L = 0.10
    private const val BEV_FVC_FRACTION = 0.05
    private const val MIN_FET_S = 6.0
    // Engineering choices (spec gives no numbers) — tune against real recordings
    private const val COUGH_DROP_FRACTION = 0.5
    private const val COUGH_REBOUND_FRACTION = 0.8
    private const val COUGH_WINDOW_S = 0.3
    private const val COUGH_MIN_PEAK_LS = 1.0
    private const val LEAK_DROP_L = 0.05
    private const val LEAK_SUSTAIN_S = 0.3
    private const val LOW_EFFORT_PEF_FRACTION = 0.6

    private val DISQUALIFYING = setOf(
        QualityIssue.HesitantStart, QualityIssue.Cough, QualityIssue.TooShort, QualityIssue.Leak,
    )

    fun check(
        series: FlowVolumeSeries,
        metrics: SpiroMetrics,
        sessionBestPefLs: Double? = null,
        skipLeakCheck: Boolean = false,
    ): AttemptQuality {
        val issues = mutableListOf<QualityIssue>()
        val bevOk = metrics.bevL < BEV_FVC_FRACTION * metrics.fvcL || metrics.bevL < BEV_ABS_L
        if (!bevOk) issues += QualityIssue.HesitantStart
        if (metrics.fetS < MIN_FET_S && !metrics.plateauReached) issues += QualityIssue.TooShort
        if (coughInFirstSecond(series, metrics.timeZeroS)) issues += QualityIssue.Cough
        // skipLeakCheck: on a leaky BOX the pressure decays while air still
        // flows — indistinguishable from a lip leak in this model, and the
        // §5 advice ("Mundstück fester umschließen") misleads. Guided
        // analyses suspend the check until the E3 leak model exists.
        if (!skipLeakCheck && leakDetected(series, metrics)) issues += QualityIssue.Leak
        if (sessionBestPefLs != null && metrics.pefLs < LOW_EFFORT_PEF_FRACTION * sessionBestPefLs) {
            issues += QualityIssue.LowEffort
        }
        return AttemptQuality(acceptable = issues.none { it in DISQUALIFYING }, issues = issues)
    }

    internal fun coughInFirstSecond(series: FlowVolumeSeries, timeZeroS: Double): Boolean {
        var peak = 0.0
        var dropAt = -1.0
        for (i in series.timeS.indices) {
            val t = series.timeS[i]
            if (t < timeZeroS) continue
            if (t > timeZeroS + 1.0) break
            val f = series.flowLs[i]
            if (f > peak) { peak = f; dropAt = -1.0; continue }
            if (peak > COUGH_MIN_PEAK_LS && f < COUGH_DROP_FRACTION * peak && dropAt < 0) dropAt = t
            if (dropAt >= 0 && f > COUGH_REBOUND_FRACTION * peak && t - dropAt <= COUGH_WINDOW_S) return true
        }
        return false
    }

    internal fun leakDetected(series: FlowVolumeSeries, metrics: SpiroMetrics): Boolean {
        var runningMax = 0.0
        var belowSince = -1.0
        for (i in series.timeS.indices) {
            val t = series.timeS[i]
            if (t < metrics.timeZeroS) continue
            if (i > metrics.endIdx) break
            val v = series.volumeL[i]
            if (v >= runningMax - LEAK_DROP_L) {
                if (v > runningMax) runningMax = v
                belowSince = -1.0
            } else if (belowSince < 0) {
                belowSince = t
            } else if (t - belowSince > LEAK_SUSTAIN_S) {
                return true
            }
        }
        return false
    }
}

/** Spec §5: concrete, actionable, never an error message. */
fun feedbackDe(issue: QualityIssue): String = when (issue) {
    QualityIssue.HesitantStart -> "Beginnen Sie kräftiger — sofort nach dem Einatmen ausstoßen."
    QualityIssue.TooShort -> "Pusten Sie länger weiter, auch wenn kaum noch Luft kommt."
    QualityIssue.Cough -> "Der Versuch war durch Husten gestört. Bitte wiederholen."
    QualityIssue.Leak -> "Umschließen Sie das Mundstück fester mit den Lippen."
    QualityIssue.LowEffort -> "Atmen Sie beim nächsten Mal noch kräftiger aus."
}
