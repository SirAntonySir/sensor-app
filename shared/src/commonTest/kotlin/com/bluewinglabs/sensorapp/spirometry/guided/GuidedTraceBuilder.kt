package com.bluewinglabs.sensorapp.spirometry.guided

import com.bluewinglabs.sensorapp.spirometry.analysis.SyntheticManoeuvre
import com.bluewinglabs.sensorapp.spirometry.capture.SpiroSample
import kotlin.math.PI
import kotlin.math.sin

/** Builds 40 Hz guided-session pressure traces segment by segment. Test-only. */
class GuidedTraceBuilder(
    private val baselineHpa: Double = 1000.0,
    private val dtS: Double = 0.025,
    t0S: Double = 0.0,
) {
    private val samples = mutableListOf<SpiroSample>()
    private val dtNs = (dtS * 1e9).toLong()
    private var tNs = (t0S * 1e9).toLong()

    private fun add(pressure: Double, teS: Double) {
        samples += SpiroSample(tNs, pressure)
        tNs += dtNs
    }

    private fun segment(durationS: Double, pressureAt: (teS: Double) -> Double) = apply {
        var te = 0.0
        while (te < durationS) {
            add(pressureAt(te), te)
            te += dtS
        }
    }

    fun quiet(durationS: Double) = segment(durationS) { baselineHpa }

    fun overpressure(durationS: Double, hpa: Double) = segment(durationS) { baselineHpa + hpa }

    fun tidal(cycles: Int, amplitudeHpa: Double, periodS: Double = 4.0) =
        segment(cycles * periodS) { te -> baselineHpa + amplitudeHpa * sin(2 * PI * te / periodS) }

    fun inhale(depthHpa: Double, fallS: Double = 1.0, holdS: Double = 0.8) = segment(fallS + holdS) { te ->
        if (te < fallS) baselineHpa - depthHpa * (te / fallS) else baselineHpa - depthHpa
    }

    /**
     * Forced exhale using the Phase 1 synthetic blow. Default k = 0.01 L/hPa
     * (4 L peak at +400 hPa, the original rigid-box assumption); pass the
     * current DEFAULT_K_L_PER_HPA_S for realistic ~10 hPa peaks.
     */
    fun forcedExhale(fvcL: Double = 4.0, pefLs: Double = 8.0, durationS: Double = 8.0, kLPerHpaS: Double = 0.01) =
        segment(durationS) { te ->
            baselineHpa + SyntheticManoeuvre.volumeAt(te, fvcL, pefLs, 0.08) / kLPerHpaS
        }

    /**
     * Forced inspiration right after [forcedExhale]: volume above baseline falls
     * exponentially from [fromL] (the exhaled FVC) to [toL], then holds.
     */
    fun forcedInhale(
        fromL: Double = 4.0,
        toL: Double = 0.0,
        tauS: Double = 0.4,
        durationS: Double = 3.0,
        kLPerHpaS: Double = 0.01,
    ) = segment(durationS) { te ->
        baselineHpa + (toL + (fromL - toL) * kotlin.math.exp(-te / tauS)) / kLPerHpaS
    }

    /** Exponential leak decay of an overpressure of [startHpa] above baseline with time constant [tauS]. */
    fun decay(durationS: Double, startHpa: Double, tauS: Double) =
        segment(durationS) { te -> baselineHpa + startHpa * kotlin.math.exp(-te / tauS) }

    /** Hands-free box check: quiet 3 s, 2.5 s blow at 3 hPa, then the vent decay (6 s). */
    fun boxCheck(tauS: Double = 0.2) = quiet(3.0).overpressure(2.5, 3.0).decay(6.0, 3.0, tauS)

    fun build(): List<SpiroSample> = samples.toList()
}
