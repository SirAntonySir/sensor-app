package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample

// v2: DEFAULT_K raised 0.01 -> 0.4 after the first real box session showed
// ~11 hPa peak overpressure for a full blow (Pixel 7a, 2026-09-29) — the
// rigid-10L assumption behind 0.01 was ~40x off. Still an interim value:
// the real k comes from the Phase 4 calibration mode (spec §8).
// v3: with an exhale-window hint the window end is the manoeuvre end (leaky
// boxes break the model-flow end criterion), and the lip-leak check is
// suspended for windowed analyses pending the E3 leak model.
// v4: FVC zero-point rebase — windowed (guided) analyses measure volume from
// the point of maximal inhalation (volume minimum between window start and
// PEF) instead of the zeroing baseline, and FVC / FEF25-75 only look inside
// the window (the start gesture before it no longer leaks into either).
// v5: the zero point is the last inhale before the blow — the volume minimum is
// searched only back to the nearest inspiratory flow before PEF, so a short
// exhale + re-inhale before the real blow no longer inflates FVC.
// v6: optional per-session leak correction (box check)
const val SPIRO_ANALYSIS_VERSION = 6
const val DEFAULT_K_L_PER_HPA = 0.4

class FlowVolumeSeries(val timeS: DoubleArray, val volumeL: DoubleArray, val flowLs: DoubleArray) {
    /** Same series with volume shifted so that `volumeL[idx]` becomes 0. Flow is unaffected. */
    fun rebasedAt(idx: Int): FlowVolumeSeries {
        val offset = volumeL[idx]
        if (offset == 0.0) return this
        return FlowVolumeSeries(timeS, DoubleArray(volumeL.size) { volumeL[it] - offset }, flowLs)
    }
}

object SignalProcessing {
    fun baseline(samples: List<SpiroSample>, windowCount: Int = 50): Double =
        samples.take(windowCount).map { it.pressureHpa }.average()

    fun movingAverage(values: DoubleArray, window: Int): DoubleArray {
        if (window <= 1) return values.copyOf()
        val half = window / 2
        return DoubleArray(values.size) { i ->
            var sum = 0.0
            var n = 0
            for (j in (i - half)..(i + half)) {
                if (j in values.indices) {
                    sum += values[j]
                    n++
                }
            }
            sum / n
        }
    }

    /**
     * Converts a raw list of [SpiroSample]s into a [FlowVolumeSeries].
     *
     * **Pipeline design:** volume (`volumeL`) is intentionally NOT pre-smoothed. Volume is derived
     * directly from the pressure signal and is never differentiated, so noise is not amplified, and
     * this keeps `volumeL[0]` exactly 0. Smoothing is applied to *flow* after differentiation,
     * because differentiation amplifies noise and that is where smoothing is beneficial.
     * Changing this pipeline order requires bumping [SPIRO_ANALYSIS_VERSION].
     *
     * **Duplicate timestamps:** batched sensor delivery can repeat timestamps, which would produce
     * NaN flow values (division by zero dt). Duplicate samples are silently dropped (first sample
     * of any duplicate run is kept) before any computation.
     *
     * **Leak correction:** when [leakTauS] is set, the leak integral is added back to volume (see body). Use [samplingStats]`.batchedShare` to
     * observe batching in the original data.
     */
    fun toSeries(
        samples: List<SpiroSample>,
        baselineHpa: Double,
        kLPerHpa: Double = DEFAULT_K_L_PER_HPA,
        smoothWindow: Int = 5,
        leakTauS: Double? = null,
    ): FlowVolumeSeries {
        val clean = ArrayList<SpiroSample>(samples.size)
        for (s in samples) {
            if (clean.isEmpty() || s.timestampNs > clean.last().timestampNs) clean += s
        }
        require(clean.size >= 2) { "need at least 2 samples with distinct timestamps" }
        val t0 = clean.first().timestampNs
        val t = DoubleArray(clean.size) { (clean[it].timestampNs - t0) / 1e9 }
        val v = DoubleArray(clean.size) { (clean[it].pressureHpa - baselineHpa) * kLPerHpa }
        if (leakTauS != null) {
            // Leak: dV_measured/dt = flow - V_measured/tau, so add back the integral of V_measured/tau
            // (trapezoid, from the first sample; constant offsets cancel at the v5 rebase).
            var acc = 0.0
            val raw = v.copyOf()
            for (i in 1 until v.size) {
                acc += 0.5 * (raw[i] + raw[i - 1]) / leakTauS * (t[i] - t[i - 1])
                v[i] = raw[i] + acc
            }
        }
        val flow = DoubleArray(clean.size) { i ->
            when (i) {
                0 -> 0.0
                clean.lastIndex -> (v[i] - v[i - 1]) / (t[i] - t[i - 1])
                else -> (v[i + 1] - v[i - 1]) / (t[i + 1] - t[i - 1])
            }
        }
        return FlowVolumeSeries(t, v, movingAverage(flow, smoothWindow))
    }
}

data class SamplingStats(
    val count: Int,
    val meanHz: Double,
    val minIntervalMs: Double,
    val maxIntervalMs: Double,
    val batchedShare: Double,
)

fun samplingStats(samples: List<SpiroSample>): SamplingStats {
    if (samples.size < 2) return SamplingStats(samples.size, 0.0, 0.0, 0.0, 0.0)
    val intervalsMs = (1 until samples.size).map {
        (samples[it].timestampNs - samples[it - 1].timestampNs) / 1e6
    }
    val spanS = (samples.last().timestampNs - samples.first().timestampNs) / 1e9
    return SamplingStats(
        count = samples.size,
        meanHz = (samples.size - 1) / spanS,
        minIntervalMs = intervalsMs.min(),
        maxIntervalMs = intervalsMs.max(),
        batchedShare = intervalsMs.count { it < 2.0 }.toDouble() / intervalsMs.size,
    )
}
