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
    private const val DROP_WINDOW_S = 0.5
    private const val DROP_FRACTION = 0.5
    private const val DROP_MIN_HPA = 0.2
    private const val START_FRACTION = 0.95
    private const val FLOOR_FRACTION = 0.3
    private const val TAIL_AT_S = 0.8
    private const val TAIL_MAX_FRACTION = 0.9
    private const val VENT_FIT_MAX_S = 1.0
    private const val VENT_MIN_POINTS = 4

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
        return regress(xs, ys)
    }

    /**
     * Vent time constant of the box check (flow-meter box, v7). The person often keeps
     * pressure up after the blow (lung air draining through the vent), so the vent shows only
     * in the RELEASE: the first fast drop to half the running maximum of the preceding 0.5 s.
     * The fit starts at the last sample before it still within 95 % of that maximum and runs
     * for at most 1 s while the pressure is above 30 % of the start. The slow mouth/lung tail
     * is subtracted as a constant: its level 0.8 s after the start (field 2026-11-29: ~25 % of
     * the drop). Without such a drop (blocked vent, slow decay) the plain [fitTau] applies.
     */
    fun fitVentTau(samples: List<SpiroSample>, baselineHpa: Double): LeakFit? {
        val over = DoubleArray(samples.size) { samples[it].pressureHpa - baselineHpa }
        var windowStart = 0
        for (i in samples.indices) {
            while ((samples[i].timestampNs - samples[windowStart].timestampNs) / 1e9 > DROP_WINDOW_S) windowStart++
            var localMax = over[windowStart]
            var maxIdx = windowStart
            for (j in windowStart..i) {
                if (over[j] > localMax) {
                    localMax = over[j]
                    maxIdx = j
                }
            }
            if (localMax <= DROP_MIN_HPA || over[i] >= DROP_FRACTION * localMax) continue
            var start = i - 1
            while (start > maxIdx && over[start] < START_FRACTION * localMax) start--
            return fitLogLinear(samples, over, start, tailLevel(samples, over, start))
        }
        return fitTau(samples, baselineHpa)
    }

    private fun tailLevel(samples: List<SpiroSample>, over: DoubleArray, start: Int): Double {
        val t0 = samples[start].timestampNs
        val i = (start until samples.size).firstOrNull { (samples[it].timestampNs - t0) / 1e9 >= TAIL_AT_S }
            ?: samples.lastIndex
        return over[i].coerceIn(0.0, TAIL_MAX_FRACTION * over[start])
    }

    private fun fitLogLinear(samples: List<SpiroSample>, over: DoubleArray, start: Int, tail: Double): LeakFit? {
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        val t0 = samples[start].timestampNs
        val floor = FLOOR_FRACTION * (over[start] - tail)
        for (i in start until samples.size) {
            val t = (samples[i].timestampNs - t0) / 1e9
            val fast = over[i] - tail
            if (fast < floor || t > VENT_FIT_MAX_S) break
            xs += t
            ys += ln(fast)
        }
        if (xs.size < VENT_MIN_POINTS) return null
        return regress(xs, ys)
    }

    private fun regress(xs: List<Double>, ys: List<Double>): LeakFit? {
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
}
