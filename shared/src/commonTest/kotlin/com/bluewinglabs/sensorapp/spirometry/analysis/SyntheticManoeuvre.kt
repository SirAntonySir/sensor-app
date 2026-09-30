package com.bluewinglabs.sensorapp.spirometry.analysis

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.exp

/** Ideal FVC blow: linear flow rise to PEF over riseS, then exponential decay. */
object SyntheticManoeuvre {
    fun volumeAt(te: Double, fvcL: Double, pefLs: Double, riseS: Double): Double {
        val riseVol = 0.5 * pefLs * riseS
        val tau = (fvcL - riseVol) / pefLs
        return when {
            te <= 0 -> 0.0
            te < riseS -> 0.5 * pefLs * te * te / riseS
            else -> riseVol + pefLs * tau * (1 - exp(-(te - riseS) / tau))
        }
    }

    fun pressureTrace(
        fvcL: Double = 4.0,
        pefLs: Double = 8.0,
        riseS: Double = 0.08,
        dtS: Double = 0.025,           // 40 Hz, like the real setup
        kLPerHpa: Double = 0.01,
        baselineHpa: Double = 1000.0,
        leadInS: Double = 1.0,
        totalS: Double = 9.0,
        mutate: (te: Double, volumeL: Double) -> Double = { _, v -> v },
    ): List<SpiroSample> {
        val samples = mutableListOf<SpiroSample>()
        var t = 0.0
        while (t < totalS) {
            val te = t - leadInS
            val v = mutate(te, volumeAt(te, fvcL, pefLs, riseS))
            samples += SpiroSample((t * 1e9).toLong(), baselineHpa + v / kLPerHpa)
            t += dtS
        }
        return samples
    }
}
