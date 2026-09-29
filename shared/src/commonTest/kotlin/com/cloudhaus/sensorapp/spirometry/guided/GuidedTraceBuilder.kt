package com.cloudhaus.sensorapp.spirometry.guided

import com.cloudhaus.sensorapp.spirometry.analysis.SyntheticManoeuvre
import com.cloudhaus.sensorapp.spirometry.capture.SpiroSample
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
        while (te < durationS) { add(pressureAt(te), te); te += dtS }
    }

    fun quiet(durationS: Double) = segment(durationS) { baselineHpa }

    fun overpressure(durationS: Double, hpa: Double) = segment(durationS) { baselineHpa + hpa }

    fun tidal(cycles: Int, amplitudeHpa: Double, periodS: Double = 4.0) =
        segment(cycles * periodS) { te -> baselineHpa + amplitudeHpa * sin(2 * PI * te / periodS) }

    fun inhale(depthHpa: Double, fallS: Double = 1.0, holdS: Double = 0.8) =
        segment(fallS + holdS) { te ->
            if (te < fallS) baselineHpa - depthHpa * (te / fallS) else baselineHpa - depthHpa
        }

    /** Forced exhale using the Phase 1 synthetic blow (k = 0.01 L/hPa -> 4 L peaks at +400 hPa). */
    fun forcedExhale(fvcL: Double = 4.0, pefLs: Double = 8.0, durationS: Double = 8.0) =
        segment(durationS) { te ->
            baselineHpa + SyntheticManoeuvre.volumeAt(te, fvcL, pefLs, 0.08) / 0.01
        }

    fun build(): List<SpiroSample> = samples.toList()
}
