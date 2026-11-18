package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import com.bluewinglabs.sensorapp.spirometry.guided.GuidedTuning
import kotlin.math.ln

/** Exponential box-leak fit: overpressure decays as `exp(-t / tauS)`; [r2] is the log-linear fit quality. */
data class LeakFit(val tauS: Double, val r2: Double)

object LeakModel {
    private const val NOISE_FLOOR_HPA = 0.05
    private const val PLATEAU_FRACTION = 0.98
    private const val MIN_POINTS = 10

    /**
     * Fits the leak time constant from a closed-box hold: least-squares line through
     * `ln(p - baseline)` vs. time, starting [GuidedTuning.LEAK_SETTLE_S] after the last sample
     * within 2 % of the maximum. Null when there is too little signal, the pressure falls
     * below the baseline (re-inhale), or the slope is not decaying.
     */
    fun fitTau(samples: List<SpiroSample>, baselineHpa: Double): LeakFit? {
        if (samples.size < MIN_POINTS) return null
        val over = DoubleArray(samples.size) { samples[it].pressureHpa - baselineHpa }
        val max = over.max()
        if (max <= NOISE_FLOOR_HPA) return null
        val plateauEnd = over.indexOfLast { it >= PLATEAU_FRACTION * max }
        val startNs = samples[plateauEnd].timestampNs + (GuidedTuning.LEAK_SETTLE_S * 1e9).toLong()
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        for (i in plateauEnd until samples.size) {
            if (samples[i].timestampNs < startNs) continue
            // Air drawn back in: the decay is no longer a pure leak.
            if (over[i] < -NOISE_FLOOR_HPA) return null
            if (over[i] > NOISE_FLOOR_HPA) {
                xs += (samples[i].timestampNs - startNs) / 1e9
                ys += ln(over[i])
            }
        }
        if (xs.size < MIN_POINTS) return null
        val n = xs.size
        val mx = xs.average()
        val my = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for (i in 0 until n) {
            sxx += (xs[i] - mx) * (xs[i] - mx)
            sxy += (xs[i] - mx) * (ys[i] - my)
            syy += (ys[i] - my) * (ys[i] - my)
        }
        if (sxx <= 0.0) return null
        val slope = sxy / sxx
        if (slope >= 0.0) return null
        val r2 = if (syy <= 0.0) 1.0 else (sxy * sxy) / (sxx * syy)
        return LeakFit(tauS = -1.0 / slope, r2 = r2)
    }

    fun usable(fit: LeakFit?): Boolean =
        fit != null && fit.tauS >= GuidedTuning.LEAK_MIN_TAU_S && fit.r2 >= GuidedTuning.LEAK_MIN_R2
}
