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

    /**
     * Box overpressure for a target volume curve through the vented box (flow-meter model,
     * analysis v7): solves `p + tau * dp/dt = Q / K` exactly per sample for the flow Q that
     * moves the volume from one sample to the next. Inverse of [SignalProcessing.toSeries].
     */
    class Vent(private val kLPerHpaS: Double, private val tauS: Double) {
        private var p = 0.0
        private var lastV: Double? = null

        fun next(volumeL: Double, dtS: Double): Double {
            val prev = lastV
            lastV = volumeL
            if (prev == null) return p
            val target = (volumeL - prev) / dtS / kLPerHpaS
            // Exact step of the first-order lag towards `target`, but chosen so that the
            // trapezoid volume of toSeries matches: solve K*(dt*(p0+p1)/2 + tau*(p1-p0)) = dV.
            val p1 = (target * dtS - p * (dtS / 2 - tauS)) / (dtS / 2 + tauS)
            p = p1
            return p
        }
    }

    fun pressureTrace(
        fvcL: Double = 4.0,
        pefLs: Double = 8.0,
        riseS: Double = 0.08,
        // 40 Hz, like the real setup
        dtS: Double = 0.025,
        kLPerHpaS: Double = 0.01,
        tauS: Double = 0.2,
        baselineHpa: Double = 1000.0,
        leadInS: Double = 1.0,
        totalS: Double = 9.0,
        mutate: (te: Double, volumeL: Double) -> Double = { _, v -> v },
    ): List<SpiroSample> {
        val samples = mutableListOf<SpiroSample>()
        val vent = Vent(kLPerHpaS, tauS)
        var t = 0.0
        while (t < totalS) {
            val te = t - leadInS
            val v = mutate(te, volumeAt(te, fvcL, pefLs, riseS))
            samples += SpiroSample((t * 1e9).toLong(), baselineHpa + vent.next(v, dtS))
            t += dtS
        }
        return samples
    }
}
