package com.bluewinglabs.sensorapp.spirometry.guided

/**
 * Live mouth-flow estimate on the vented box (flow-meter model, analysis v7), in hPa:
 * `q = p + tau * dp/dt`. A blow holds q up, the box emptying through its vent after the
 * blow reads as q ~ 0, an inhale through the mouthpiece as q < 0. p and dp/dt both come
 * from the least-squares line over the last [window] samples, taken at the window centre
 * (damps barometer noise; ~2 samples of latency, but p and slope stay consistent).
 */
class VentFlow(private val tauS: Double, private val window: Int = 5) {
    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Double>()

    /** [overHpa] = pressure above the attempt's zero point. */
    fun next(tNs: Long, overHpa: Double): Double {
        times.addLast(tNs)
        values.addLast(overHpa)
        if (times.size > window) {
            times.removeFirst()
            values.removeFirst()
        }
        if (times.size < 2) return overHpa
        val t0 = times.first()
        val xs = times.map { (it - t0) / 1e9 }
        val mx = xs.average()
        val my = values.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in xs.indices) {
            sxx += (xs[i] - mx) * (xs[i] - mx)
            sxy += (xs[i] - mx) * (values[i] - my)
        }
        val slope = if (sxx > 0.0) sxy / sxx else 0.0
        return my + tauS * slope
    }
}
