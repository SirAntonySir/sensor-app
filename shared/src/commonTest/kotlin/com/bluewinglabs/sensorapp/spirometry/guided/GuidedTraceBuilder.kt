package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Builds 40 Hz guided-session pressure traces segment by segment. Test-only.
 *
 * The `vent*` segments model the flow-meter box (analysis v7): the box pressure follows the
 * mouth flow Q through a first-order lag, `tau * dp/dt + p = Q / K`. Their state carries
 * across consecutive vent segments, so a blow decays naturally into the next one.
 */
class GuidedTraceBuilder(
    private val baselineHpa: Double = 1000.0,
    private val dtS: Double = 0.025,
    t0S: Double = 0.0,
) {
    private val samples = mutableListOf<SpiroSample>()
    private val dtNs = (dtS * 1e9).toLong()
    private var tNs = (t0S * 1e9).toLong()
    private var ventP = 0.0

    /** Current timestamp of the next sample, seconds. */
    val nowS: Double get() = tNs / 1e9

    private fun add(pressure: Double) {
        samples += SpiroSample(tNs, pressure)
        tNs += dtNs
    }

    private fun segment(durationS: Double, pressureAt: (teS: Double) -> Double) = apply {
        var te = 0.0
        while (te < durationS) {
            add(pressureAt(te))
            te += dtS
        }
        ventP = 0.0
    }

    fun quiet(durationS: Double) = segment(durationS) { baselineHpa }

    fun overpressure(durationS: Double, hpa: Double) = segment(durationS) { baselineHpa + hpa }

    fun tidal(cycles: Int, amplitudeHpa: Double, periodS: Double = 4.0) =
        segment(cycles * periodS) { te -> baselineHpa + amplitudeHpa * sin(2 * PI * te / periodS) }

    /** Exponential decay of an overpressure of [startHpa] above baseline with time constant [tauS]. */
    fun decay(durationS: Double, startHpa: Double, tauS: Double) =
        segment(durationS) { te -> baselineHpa + startHpa * exp(-te / tauS) }

    /** Hands-free box check: lid settles and zeroing (8.5 s quiet), 2.5 s blow at 3 hPa, then the vent decay (6 s). */
    fun boxCheck(tauS: Double = 0.2) = quiet(8.5).overpressure(2.5, 3.0).decay(6.0, 3.0, tauS)

    /** Mouth flow [flowLs] (L/s, + = into the box) through the vent for [durationS]. */
    fun ventFlow(
        durationS: Double,
        tauS: Double = VENT_TAU_S,
        kLPerHpaS: Double = VENT_K,
        flowLs: (teS: Double) -> Double,
    ) = apply {
        val decay = exp(-dtS / tauS)
        var te = 0.0
        while (te < durationS) {
            val target = flowLs(te) / kLPerHpaS
            ventP = target + (ventP - target) * decay
            add(baselineHpa + ventP)
            te += dtS
        }
    }

    /** No mouth flow: the box empties through the vent (or stays at ambient). */
    fun ventQuiet(durationS: Double) = ventFlow(durationS) { 0.0 }

    /**
     * Ideal forced exhale: flow rises linearly to [pefLs] over 80 ms, then decays
     * exponentially so the exhaled volume tends to [fvcL]; flow stops after [durationS].
     */
    fun ventBlow(fvcL: Double = 4.0, pefLs: Double = 8.0, durationS: Double = 8.0): GuidedTraceBuilder {
        val riseS = 0.08
        val tau = (fvcL - 0.5 * pefLs * riseS) / pefLs
        return ventFlow(durationS) { te -> if (te < riseS) pefLs * te / riseS else pefLs * exp(-(te - riseS) / tau) }
    }

    /** Steady blow at [flowLs] for [durationS] (no decay; ends abruptly). */
    fun ventSteady(durationS: Double, flowLs: Double) = ventFlow(durationS) { flowLs }

    /** Forced inspiration of [volumeL] through the mouthpiece (flow decays with [tauS]). */
    fun ventInhale(volumeL: Double = 4.0, durationS: Double = 3.0, tauS: Double = 0.4) =
        ventFlow(durationS) { te -> -volumeL / tauS * exp(-te / tauS) }

    fun build(): List<SpiroSample> = samples.toList()

    companion object {
        const val VENT_TAU_S = 0.2

        // 8 L/s peak flow -> 16 hPa, the scale of the field blow (2026-11-29).
        const val VENT_K = 0.5
    }
}
